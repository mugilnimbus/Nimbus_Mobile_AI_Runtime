package com.nimbus.ai.runtime.server.conversation

import com.nimbus.ai.runtime.server.requests.ChatOwner
import com.nimbus.ai.runtime.server.requests.Media
import com.nimbus.ai.runtime.server.requests.MediaData
import com.nimbus.ai.runtime.server.requests.MediaKind
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerToolCall
import com.nimbus.ai.runtime.server.requests.ServerTurn.Assistant
import com.nimbus.ai.runtime.server.requests.ServerTurn.ToolResult
import com.nimbus.ai.runtime.server.requests.ServerTurn.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** server.conversation: a chat in memory is used only for the chat that it holds. */
class LiveChatTest {
    private val first = ServerRequest("Be brief", listOf(User("One")), chat = ChatOwner(10_001, "chat"))
    private val held = LiveChat.after(first, Assistant("1"))!!
    private val next = first.copy(turns = first.turns + Assistant("1") + User("Two"))

    @Test fun `the next turn of the chat is read alone`() = assertEquals(listOf(User("Two")), held.newTurns(next))

    @Test fun `another app never gets the chat, even with the same key`() {
        assertNull(held.newTurns(next.copy(chat = ChatOwner(10_002, "chat"))))
        assertNull(held.newTurns(next.copy(chat = ChatOwner(10_001, "other"))))
        assertNull(held.newTurns(next.copy(chat = null)))
    }

    @Test fun `a chat that the app changed is read again`() {
        assertNull(held.newTurns(next.copy(instructions = "Be long")))
        assertNull(held.newTurns(next.copy(temperature = 0.1)))
        assertNull(held.newTurns(next.copy(responseSchema = "{}")))
        assertNull(held.newTurns(next.copy(reasoningTokens = 100)))
        assertNull(held.newTurns(next.copy(turns = listOf(User("Other"), Assistant("1"), User("Two")))))
        assertNull(held.newTurns(next.copy(turns = listOf(User("One"), Assistant("1 edited"), User("Two")))))
        assertNull("the same question again", held.newTurns(first))
        assertNull("two new user turns", held.newTurns(next.copy(turns = next.turns + User("Three"))))
    }

    @Test fun `a limit of one answer can change`() = assertEquals(listOf(User("Two")), held.newTurns(next.copy(maxOutputTokens = 40, timeoutMs = 5_000)))

    @Test fun `a seed always starts a new chat`() = assertNull(held.newTurns(next.copy(seed = 1)))

    @Test fun `a request without a key leaves nothing`() = assertNull(LiveChat.after(first.copy(chat = null), Assistant("1")))

    @Test fun `all results of a tool round go in together`() {
        val calls = Assistant("", listOf(ServerToolCall("a", "find", """{"n":1}"""), ServerToolCall("b", "find", "{}")))
        val spaced = Assistant("", listOf(ServerToolCall("a", "find", """{ "n" : 1 }"""), ServerToolCall("b", "find", "{}")))
        val results = listOf(ToolResult("a", "find", "x"), ToolResult("b", "find", "y"))
        val chat = LiveChat.after(first, calls)!!
        assertEquals(results, chat.newTurns(first.copy(turns = first.turns + spaced + results)))
        assertNull("results and a question", chat.newTurns(first.copy(turns = first.turns + calls + results + User("and?"))))
    }

    @Test fun `a picture is compared by its content`() {
        fun picture(file: Int, vararg bytes: Byte) = Media(MediaKind.IMAGE, file, MediaData(bytes))
        val asked = first.copy(turns = listOf(User("Read", listOf(picture(0, 1, 2)))))
        val chat = LiveChat.after(asked, Assistant("text"))!!
        fun follow(media: Media) = asked.copy(turns = listOf(User("Read", listOf(media)), Assistant("text"), User("Why")))
        assertEquals(listOf(User("Why")), chat.newTurns(follow(picture(1, 1, 2))))
        assertNull(chat.newTurns(follow(picture(0, 1, 3))))
    }
}
