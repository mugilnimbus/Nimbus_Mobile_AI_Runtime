package com.nimbus.ai.runtime.server.conversation

import com.nimbus.ai.runtime.server.requests.Media
import com.nimbus.ai.runtime.server.requests.MediaKind
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerToolCall
import com.nimbus.ai.runtime.server.requests.ServerTurn
import com.nimbus.ai.runtime.server.requests.ServerTurn.Assistant
import com.nimbus.ai.runtime.server.requests.ServerTurn.ToolResult
import com.nimbus.ai.runtime.server.requests.ServerTurn.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AC-007.2: a chat that is too long goes on without its oldest turns. Each turn here has 100 tokens. */
class RollingContextTest {
    private fun chat(exchanges: Int): List<ServerTurn> = (1..exchanges).flatMap { listOf(User("q$it"), Assistant("a$it")) } + User("now")
    private fun start(turns: List<ServerTurn>, room: Int, fixed: Int = 0) = rollingStart(turns, room) { fixed + (turns.size - it) * 100 }

    @Test fun `a chat with room for the answer stays whole`() = assertEquals(0, start(chat(5), room = 1_100))

    @Test fun `half of what can leave goes at once`() = assertEquals(6, start(chat(5), room = 1_000))

    @Test fun `long instructions do not make the chat roll with each question`() {
        val turns = chat(5)
        val first = start(turns, room = 4_000, fixed = 3_000)
        assertEquals("the kept turns fill half of the room beside the instructions", 6, first)
        assertTrue("and the next two questions fit", 3_000 + (turns.size - first) * 100 + 400 <= 4_000)
    }

    @Test fun `the newest question always stays`() {
        assertEquals(10, start(chat(5), room = 50))
        assertEquals("a first question has nothing to leave out", 0, start(chat(0), room = 50))
    }

    @Test fun `a tool call and its result leave together`() {
        val turns = listOf(
            User("one"), Assistant("", listOf(ServerToolCall("a", "find", "{}"))), ToolResult("a", "find", "x"), Assistant("1"),
            User("two"), Assistant("", listOf(ServerToolCall("b", "find", "{}"))), ToolResult("b", "find", "y")
        )
        assertEquals(4, start(turns, room = 650))
        assertEquals("a tool round stays whole, also if it is too long", 4, start(turns, room = 100))
    }

    @Test fun `two messages in a row are one question`() =
        assertEquals(2, start(listOf(User("old"), Assistant("1"), User("a text"), User("what does it say?")), room = 150))

    @Test fun `without the engine's count nothing is left out`() = assertEquals(0, rollingStart(chat(5), 100) { null })

    @Test fun `a long chat needs few counts`() {
        val turns = chat(500)
        var counts = 0
        rollingStart(turns, 5_000) { counts++; (turns.size - it) * 100 }
        assertTrue("$counts counts", counts <= 12)
    }

    @Test fun `the newest question begins before its tool calls`() {
        assertEquals(2, newestQuestion(listOf(User("one"), Assistant("1"), User("two"), Assistant("", listOf(ServerToolCall("b", "find", "{}"))), ToolResult("b", "find", "y"))))
        assertEquals(0, newestQuestion(listOf(User("one"))))
    }

    @Test fun `the most tokens of a chat are more than the engine counted`() {
        val picture = User("Read it.", listOf(Media(MediaKind.IMAGE, 0)))
        assertTrue(mostTokens(ServerRequest("You are a helpful assistant.", listOf(picture, Assistant("TOTAL 42"), User("Which shop did I visit last? Answer with its number.")))) >= 305)
        assertTrue("a letter can be three tokens", mostTokens(listOf(User("மருந்து"))) >= 21)
    }
}
