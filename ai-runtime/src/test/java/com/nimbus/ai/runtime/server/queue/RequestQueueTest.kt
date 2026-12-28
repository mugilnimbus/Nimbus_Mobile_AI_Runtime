package com.nimbus.ai.runtime.server.queue

import com.nimbus.ai.runtime.server.engine.AnswerEngine
import com.nimbus.ai.runtime.server.engine.AnswerOutput
import com.nimbus.ai.runtime.server.engine.AnswerWork
import com.nimbus.ai.runtime.server.engine.requiredTokens
import com.nimbus.ai.runtime.server.requests.Answer
import com.nimbus.ai.runtime.server.requests.Caller
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerTurn
import com.nimbus.ai.runtime.server.requests.TokenUsage
import com.nimbus.ai.runtime.server.wire.EventStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** server.queue: places, one answer at a time, and one ending for each request whatever happens. */
class RequestQueueTest {
    /** Answers when the test says so. The text of the last turn names the request. */
    private class ScriptedEngine : AnswerEngine {
        val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val order: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val stopped: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var atOnce = 0
        @Volatile var most = 0
        fun gate(name: String) = gates.getOrPut(name) { CompletableDeferred() }
        private fun name(request: ServerRequest) = (request.turns.last() as ServerTurn.User).text

        override suspend fun answer(request: ServerRequest, output: AnswerOutput): Answer {
            val name = name(request)
            order += name
            most = maxOf(most, ++atOnce)
            try { gate(name).await() } finally { atOnce-- }
            if (name.startsWith("crash")) error("private words of the prompt")
            output.text("answer to $name")
            return Answer(Answer.STOP, TokenUsage(1, 0, 1, 2, 8_192), "m", "GPU")
        }

        override fun stop(request: ServerRequest) { stopped += name(request); gate(name(request)).complete(Unit) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = ScriptedEngine()
    /** Refuses the apps that the test names, and notes each start and end. */
    private class ScriptedGate : AnswerGate {
        val refused: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
        val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun begin(ticket: Ticket) {
            if (ticket.caller.packageName in refused) throw ServerFailure("ACCESS_REQUIRED", "removed")
            seen += "begin ${ticket.requestId}"
        }
        override fun end(ticket: Ticket) { seen += "end ${ticket.requestId}" }
    }

    private val gate = ScriptedGate()
    @Volatile private var now = 0L
    private val queue = RequestQueue(scope, gate) { now }
    private val events = ConcurrentHashMap<String, MutableList<JSONObject>>()
    private val left: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After fun end() = scope.cancel()

    private fun reserve(name: String, uid: Int = 1, lane: Lane = Lane.ANSWERS): Ticket {
        lateinit var ticket: Ticket
        val list = Collections.synchronizedList(mutableListOf<JSONObject>())
        ticket = Ticket(Caller(uid, "app$uid"), name, EventStream(name, { list += JSONObject(it) }) { queue.delivered(ticket) }, lane)
        ticket.left = { left += name }
        queue.reserve(ticket)
        events[name] = list
        return ticket
    }
    private fun send(name: String, uid: Int = 1, timeoutMs: Long = 60_000, background: Boolean = false, lane: Lane = Lane.ANSWERS) = reserve(name, uid, lane).also {
        queue.submit(it, AnswerWork(engine, ServerRequest(null, listOf(ServerTurn.User(name)), timeoutMs = timeoutMs, background = background)), 0)
    }
    private fun finals(name: String) = events.getValue(name).toList().filter { it.getString("type") in setOf("completed", "failed", "cancelled") }
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) { assertTrue("waited 5 s for: $what", System.nanoTime() < end); Thread.sleep(2) }
    }

    @Test fun `one answer runs at a time and in order`() {
        listOf("a", "b", "c").forEachIndexed { index, name -> send(name, uid = index) }
        listOf("a", "b", "c").forEach { engine.gate(it).complete(Unit) }
        until("all endings") { left.size == 3 }
        assertEquals(listOf("a", "b", "c"), engine.order)
        assertEquals(1, engine.most)
        assertEquals(1, events.getValue("b").first { it.getString("type") == "queued" }.getInt("position"))
    }

    @Test fun `the fourth request of one app is refused and another app still gets a place`() {
        repeat(3) { send("a$it") }
        val refused = assertThrows(ServerFailure::class.java) { send("a3") }
        assertEquals("BUSY", refused.code)
        assertEquals(2_000L, refused.retryAfterMs)
        send("b", uid = 2)
        assertEquals(4, queue.size)
    }

    @Test fun `the same requestId counts only inside one app`() {
        send("same")
        assertEquals("INVALID_REQUEST", assertThrows(ServerFailure::class.java) { reserve("same") }.code)
        reserve("same", uid = 2)
    }

    @Test fun `a cancelled waiting request never reaches the engine`() {
        send("a"); send("b")
        queue.stop(Caller(1, ""), "b") { it.cancelled() }
        engine.gate("a").complete(Unit)
        until("a ends") { "a" in left }
        assertEquals(listOf("a"), engine.order)
        assertEquals("cancelled", finals("b").single().getString("type"))
    }

    @Test fun `another app cannot cancel a request`() {
        send("a")
        queue.stop(Caller(2, ""), "a") { it.cancelled() }
        assertTrue(finals("a").isEmpty())
    }

    @Test fun `a cancelled running request ends at once, stops the engine and lets the next one run`() {
        send("a"); send("b")
        until("a runs") { engine.order == listOf("a") }
        queue.stop(Caller(1, ""), "a") { it.cancelled() }
        assertEquals("cancelled", finals("a").single().getString("type"))
        assertEquals(listOf("a"), engine.stopped)
        engine.gate("b").complete(Unit)
        until("b ends") { "b" in left }
        assertEquals("cancelled", finals("a").single().getString("type"))
        assertEquals("completed", finals("b").single().getString("type"))
        assertEquals("only a was stopped", listOf("a"), engine.stopped)
    }

    @Test fun `a request that waits too long ends with a timeout`() {
        send("a")
        send("b", timeoutMs = 50)
        until("b times out") { finals("b").isNotEmpty() }
        assertEquals("TIMEOUT", finals("b").single().getString("code"))
        assertTrue(finals("a").isEmpty())
    }

    @Test fun `a crash in the engine ends the request without the prompt and frees the place`() {
        send("crash"); send("next", uid = 2)
        engine.gate("crash").complete(Unit); engine.gate("next").complete(Unit)
        until("both end") { left.size == 2 }
        assertEquals("ENGINE_FAILED", finals("crash").single().getString("code"))
        assertTrue("private" !in finals("crash").single().toString())
        assertEquals("completed", finals("next").single().getString("type"))
        assertEquals(0, queue.size)
    }

    @Test fun `each request ends once when cancel races with the answer`() {
        repeat(200) { round ->
            now += 60_000
            val name = "r$round"
            val ticket = send(name)
            Thread { engine.gate(name).complete(Unit) }.start()
            queue.stop(ticket) { it.cancelled() }
            until("$name leaves") { name in left }
            assertEquals(name, 1, finals(name).size)
        }
        assertEquals("a place is given back once", 200, left.size)
        assertEquals(0, queue.size)
    }

    @Test fun `the screen sees who runs and who waits`() {
        send("a", uid = 1); send("b", uid = 2)
        until("a runs") { queue.open().running?.app == "app1" }
        assertEquals(listOf("app2"), queue.open().waiting.map { it.app })
        listOf("a", "b").forEach { engine.gate(it).complete(Unit) }
        until("both end") { left.size == 2 }
        until("nothing runs") { queue.open().running == null }
        assertTrue(queue.open().waiting.isEmpty())
    }

    @Test fun `each ending is recorded with its reason and exact counts`() {
        val done = send("a"); engine.gate("a").complete(Unit)
        until("a ends") { "a" in left }
        assertEquals("stop", done.record().ending)
        assertEquals(2, done.record().contextUsedTokens)
        val stopped = send("b"); queue.stop(stopped) { it.cancelled() }
        assertEquals("cancelled", stopped.record().ending)
        val gone = send("c"); queue.stop(gone) { it.abandon() }
        assertEquals("app_left", gone.record().ending)
        val vectors = send("d"); queue.stop(vectors) { it.embedded("e", 768) }
        assertEquals("embedded", vectors.record().ending)
        val crashed = send("crash"); engine.gate("crash").complete(Unit)
        until("crash ends") { "crash" in left }
        assertEquals("ENGINE_FAILED", crashed.record().ending)
        assertNull(crashed.record().outputTokens)
    }

    @Test fun `the exact length comes from the engine's refusal`() {
        val error = RuntimeException("x", IllegalStateException("Input token ids are too long. Exceeding the maximum number of tokens allowed: 3915 >= 1024"))
        assertEquals(3_915, requiredTokens(error))
        assertNull(requiredTokens(RuntimeException("another error 12 >= 3")))
    }

    @Test fun removingAnAppEndsAllItsRequestsAndNoOther() {
        send("runs", 1); until("runs starts") { "runs" in engine.order }
        send("waits", 1); send("other", 2)
        reserve("being read", 1)
        gate.refused += "app1"
        queue.stopAll("app1") { it.fail(ServerFailure("ACCESS_REQUIRED", "removed")) }
        listOf("runs", "waits", "being read").forEach { assertEquals(it, "ACCESS_REQUIRED", finals(it).single().getString("code")) }
        until("the other app starts") { "other" in engine.order }
        engine.gate("other").complete(Unit)
        until("the other app is answered") { finals("other").isNotEmpty() }
        assertEquals("completed", finals("other").single().getString("type"))
        assertTrue("waits" !in engine.order)
    }

    @Test fun anAppRemovedWhileItsRequestWaitsNeverReachesTheEngine() {
        send("first", 2); until("first starts") { "first" in engine.order }
        send("late", 1)
        gate.refused += "app1"
        engine.gate("first").complete(Unit)
        until("late ends") { finals("late").isNotEmpty() }
        assertEquals("ACCESS_REQUIRED", finals("late").single().getString("code"))
        assertEquals(listOf("first"), engine.order.toList())
        assertEquals("a refused request leaves no mark", listOf("begin first", "end first"), gate.seen.toList())
    }

    @Test fun theMarkOfAStartIsTakenBackAlsoAfterAFailure() {
        engine.gate("crash").complete(Unit)
        send("crash"); until("crash ends") { gate.seen.size == 2 }
        assertEquals(listOf("begin crash", "end crash"), gate.seen.toList())
    }

    @Test fun anAppStartsAtMost60RequestsInAMinute() {
        repeat(60) { n -> now = n * 500L; queue.stop(reserve("r$n")) { it.cancelled() } }
        now = 30_000
        val refused = assertThrows(ServerFailure::class.java) { reserve("one more") }
        assertEquals("BUSY", refused.code)
        assertEquals(30_000L, refused.retryAfterMs)
        reserve("another app", 2)
        now = 60_000
        reserve("after the wait")
    }

    private fun finish(vararg names: String) = names.forEach { name ->
        until("$name starts") { name in engine.order }
        engine.gate(name).complete(Unit)
        until("$name is answered") { finals(name).isNotEmpty() }
    }

    @Test fun anotherAppIsNextWhenOneAppFilledItsPlaces() {
        send("a1", 1); until("a1 starts") { "a1" in engine.order }
        send("a2", 1); send("a3", 1); send("b", 2)
        assertEquals("b passed the two of the other app", 1, events.getValue("b").first().getInt("position"))
        assertEquals(listOf("app2", "app1", "app1"), queue.open().waiting.map { it.app })
        finish("a1", "b", "a2", "a3")
        assertEquals(listOf("a1", "b", "a2", "a3"), engine.order.toList())
    }

    @Test fun aSearchDoesNotWaitForAnAnswer() {
        send("answer", 1); until("the answer starts") { "answer" in engine.order }
        send("search", 1, lane = Lane.EMBEDDINGS)
        finish("search")
        assertTrue("the answer still runs", finals("answer").isEmpty())
    }

    @Test fun eachLaneRunsOneRequestAndTheAppsTakeTurns() {
        send("e1", 1, lane = Lane.EMBEDDINGS); until("e1 starts") { "e1" in engine.order }
        send("e2", 1, lane = Lane.EMBEDDINGS); send("e3", 1, lane = Lane.EMBEDDINGS); send("other", 2, lane = Lane.EMBEDDINGS)
        finish("e1", "other", "e2", "e3")
        assertEquals(listOf("e1", "other", "e2", "e3"), engine.order.toList())
        assertEquals(1, engine.most)
    }

    @Test fun thePlacesOfAnAppCountInBothLanesTogether() {
        send("one", 1); send("two", 1, lane = Lane.EMBEDDINGS); send("three", 1, lane = Lane.EMBEDDINGS)
        assertEquals("BUSY", assertThrows(ServerFailure::class.java) { reserve("four", 1) }.code)
        reserve("another app", 2)
    }

    @Test fun oneFullLaneLeavesTheOtherOpen() {
        repeat(3) { app -> repeat(3) { send("e$app$it", app, lane = Lane.EMBEDDINGS) } }
        assertEquals("BUSY", assertThrows(ServerFailure::class.java) { reserve("no", 9, Lane.EMBEDDINGS) }.code)
        reserve("yes", 9)
    }

    @Test fun aBackgroundRequestWaitsAtMostAMinuteForItsTurn() {
        send("first", 1); until("first starts") { "first" in engine.order }
        send("index", 2, background = true); send("person", 3)
        now = 59_999
        assertEquals(listOf("app3", "app2"), queue.open().waiting.map { it.app })
        now = 60_000
        assertEquals(listOf("app2", "app3"), queue.open().waiting.map { it.app })
        finish("first", "index", "person")
        assertEquals(listOf("first", "index", "person"), engine.order.toList())
    }
}
