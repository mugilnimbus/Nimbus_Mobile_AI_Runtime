package com.nimbus.ai.runtime.server.queue

import android.os.SystemClock
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.api.NimbusEventType
import com.nimbus.ai.runtime.control.OpenRequest
import com.nimbus.ai.runtime.control.RecentRequest
import com.nimbus.ai.runtime.server.requests.Caller
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.wire.EventStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One accepted request. The place is taken before its first byte is read. */
internal class Ticket(val caller: Caller, val requestId: String, val events: EventStream, val lane: Lane = Lane.ANSWERS) : InLine {
    /** Null until the request was read. */
    var work: Work? = null
    var timer: Job? = null
    /** Counted in [HeldData] until the request leaves. */
    @Volatile var heldBytes = 0L
    override var since = 0L
    override val uid get() = caller.uid
    override val background get() = work?.background == true
    private val arrivedAt = System.currentTimeMillis()

    fun open() = OpenRequest(caller.packageName, arrivedAt)

    /** What the screen shows about this request after its end. */
    fun record(): RecentRequest {
        val answer = events.answer
        val now = System.currentTimeMillis()
        val ending = when (val sent = events.ending) { null -> RecentRequest.APP_LEFT; NimbusEventType.COMPLETED -> RecentRequest.EMBEDDED; else -> sent }
        return RecentRequest(
            caller.packageName, now, (now - arrivedAt).coerceAtLeast(0), ending, answer?.usage?.inputTokens, answer?.usage?.outputTokens,
            answer?.usage?.contextUsedTokens, answer?.readPerSecond ?: 0.0, answer?.writtenPerSecond ?: 0.0
        )
    }

    /** Runs once, when the request has given its place back. */
    var left: () -> Unit = {}
}

/** Stands before the engine. [begin] throws the refusal of a request that must not start, and [end] follows each start. */
internal interface AnswerGate {
    fun begin(ticket: Ticket)
    fun end(ticket: Ticket)
}

/**
 * Runs one request at a time in each lane, in the order of [inTurn]. It limits each app and the total, ends a request
 * at its time limit, and stops one that the app cancelled.
 */
internal class RequestQueue(
    private val scope: CoroutineScope,
    private val gate: AnswerGate,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    private val lock = Any()
    private val tickets = LinkedHashMap<Pair<Int, String>, Ticket>()
    private val lines = Lane.entries.associateWith { Line() }
    /** When each app started its requests of the last minute. */
    private val starts = HashMap<Int, ArrayDeque<Long>>()

    /** Called when the running or the waiting requests changed, from any thread. */
    @Volatile var changed: () -> Unit = {}

    private inner class Line {
        /** In order of arrival. */
        val waiting = mutableListOf<Ticket>()
        var running: Ticket? = null
        private val lastTurn = HashMap<Int, Long>()
        private var turns = 0L

        fun order(): List<Ticket> = inTurn(waiting, lastTurn, clock())

        /** The next request takes its turn, if the lane is free. */
        fun take(): Ticket? {
            if (running != null) return null
            return order().firstOrNull()?.also { waiting.remove(it); lastTurn[it.uid] = ++turns; running = it }
        }
    }

    class Open(val running: OpenRequest?, val waiting: List<OpenRequest>)

    /** The answers that the screen shows: who runs, and who waits in which order. */
    fun open(): Open = synchronized(lock) { lines.getValue(Lane.ANSWERS).let { line -> Open(line.running?.open(), line.order().map { it.open() }) } }

    /** Requests that hold a place: being read, waiting or running. */
    val size: Int get() = synchronized(lock) { tickets.size }

    /** Runs [action] if the request still has its place. */
    fun holds(ticket: Ticket, action: () -> Unit): Boolean = synchronized(lock) { (tickets[key(ticket)] === ticket).also { if (it) action() } }

    /** Takes a place, or throws a [ServerFailure]. */
    fun reserve(ticket: Ticket) = synchronized(lock) {
        val key = key(ticket)
        if (key in tickets) throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, "This requestId is already in use")
        val ofApp = tickets.keys.count { it.first == ticket.caller.uid }
        if (ofApp >= PLACES_PER_APP || tickets.values.count { it.lane == ticket.lane } >= PLACES_PER_LANE) {
            throw ServerFailure(NimbusErrorCode.BUSY, "No place is free. Try again soon", retryAfterMs = BUSY_RETRY_MS)
        }
        val now = clock()
        starts.values.forEach { times -> while (times.isNotEmpty() && now - times.first() >= MINUTE_MS) times.removeFirst() }
        starts.values.removeAll { it.isEmpty() }
        val ofMinute = starts.getOrPut(ticket.caller.uid) { ArrayDeque() }
        if (ofMinute.size >= STARTS_PER_MINUTE) {
            throw ServerFailure(NimbusErrorCode.BUSY, "The app started $STARTS_PER_MINUTE requests in a minute", retryAfterMs = ofMinute.first() + MINUTE_MS - now)
        }
        ofMinute.addLast(now)
        tickets[key] = ticket
    }

    /** Puts a request that has a place in line. [elapsedMs] is the time since the app sent it. */
    fun submit(ticket: Ticket, work: Work, elapsedMs: Long) {
        val position = synchronized(lock) {
            if (tickets[key(ticket)] !== ticket || ticket.events.isFinished) return
            ticket.work = work
            ticket.since = clock()
            val line = lines.getValue(ticket.lane)
            line.waiting += ticket
            line.order().indexOf(ticket) + if (line.running == null) 0 else 1
        }
        ticket.timer = scope.launch {
            delay((work.timeoutMs - elapsedMs).coerceAtLeast(0))
            expire(ticket)
        }
        if (position > 0) ticket.events.queued(position)
        next(ticket.lane)
        changed()
    }

    /** Ends the request with [end], and stops its work. Later endings have no effect. */
    fun stop(caller: Caller, requestId: String, end: (EventStream) -> Unit) {
        val ticket = synchronized(lock) { tickets[caller.uid to requestId] } ?: return
        stop(ticket, end)
    }

    fun stop(ticket: Ticket, end: (EventStream) -> Unit) {
        end(ticket.events)
        val runs = synchronized(lock) { lines.getValue(ticket.lane).let { it.waiting.remove(ticket); it.running === ticket } }
        // The place of a running request becomes free when the engine has returned.
        if (runs) ticket.work?.stop() else leave(ticket)
    }

    /** Ends every request of the app: being read, waiting or running. */
    fun stopAll(packageName: String, end: (EventStream) -> Unit) {
        val ofApp = synchronized(lock) { tickets.values.filter { it.caller.packageName == packageName } }
        ofApp.forEach { stop(it, end) }
    }

    fun acknowledge(caller: Caller, requestId: String, sequence: Int) {
        synchronized(lock) { tickets[caller.uid to requestId] }?.events?.ack(sequence)
    }

    /** Called when the last event has left the server. */
    fun delivered(ticket: Ticket) {
        val runs = synchronized(lock) { lines.getValue(ticket.lane).running === ticket }
        if (!runs) leave(ticket)
    }

    private fun expire(ticket: Ticket) =
        stop(ticket) { it.expire(ServerFailure(NimbusErrorCode.TIMEOUT, "The time limit of the request passed")) }

    private fun next(lane: Lane) {
        val ticket = synchronized(lock) { lines.getValue(lane).take() } ?: return
        changed()
        scope.launch {
            try {
                if (!ticket.events.isFinished) run(ticket)
            } finally {
                synchronized(lock) { lines.getValue(lane).running = null }
                // An answer that the app has not read yet keeps its place, but the engine is free.
                if (ticket.events.isClosed) leave(ticket)
                next(lane)
                changed()
            }
        }
    }

    private suspend fun run(ticket: Ticket) {
        val events = ticket.events
        var begun = false
        try {
            gate.begin(ticket)
            begun = true
            ticket.work!!.run(events)
        } catch (failure: ServerFailure) {
            events.fail(failure)
        } catch (error: Throwable) {
            events.fail(ServerFailure(NimbusErrorCode.ENGINE_FAILED, "The engine stopped during the request"))
            if (error is Error && error !is OutOfMemoryError) throw error
        } finally {
            if (begun) gate.end(ticket)
        }
    }

    private fun leave(ticket: Ticket) {
        ticket.timer?.cancel()
        val removed = synchronized(lock) { tickets[key(ticket)] === ticket && tickets.remove(key(ticket)) != null }
        if (removed) ticket.left()
    }

    private fun key(ticket: Ticket) = ticket.caller.uid to ticket.requestId

    companion object {
        /** One running and two waiting, both lanes together. */
        const val PLACES_PER_APP = 3
        /** One running and eight waiting. */
        const val PLACES_PER_LANE = 9
        const val BUSY_RETRY_MS = 2_000L
        const val STARTS_PER_MINUTE = 60
        const val MINUTE_MS = 60_000L
    }
}
