package com.nimbus.ai.sdk

/** One request. It holds the whole conversation, because Nimbus AI keeps none. The limits are in the contract. */
public data class NimbusRequest(
    val conversation: List<Turn>,
    val instructions: String? = null,
    val tools: List<Tool> = emptyList(),
    val toolChoice: ToolChoice = ToolChoice.AUTO,
    /** A JSON schema that the answer must match. Not together with [tools]. */
    val responseSchema: String? = null,
    val maxOutputTokens: Int = 1_024,
    val temperature: Double = 0.7,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val seed: Int? = null,
    val reasoningTokens: Int = 0,
    /** The same key for each turn of one chat makes the next turn faster. */
    val conversationKey: String? = null,
    val priority: Priority = Priority.INTERACTIVE,
    val timeoutMs: Long = 240_000
)

public sealed interface Turn {
    /** At most 4 attachments in one conversation. A later turn that needs one must send it again. */
    public data class User(val text: String, val attachments: List<Attachment> = emptyList()) : Turn
    public data class Assistant(val text: String) : Turn
    public data class ToolCall(val callId: String, val name: String, val arguments: String) : Turn
    public data class ToolResult(val callId: String, val output: String) : Turn
}

/** A picture or a sound. Send the same object again with the later turns of a chat. */
public class Attachment private constructor(internal val type: String, internal val bytes: ByteArray) {
    public companion object {
        /** A JPEG, PNG or WebP file. */
        public fun image(bytes: ByteArray): Attachment = Attachment("input_image", bytes)

        /** A WAV file with 16-bit PCM, at most 30 seconds. */
        public fun audio(wav: ByteArray): Attachment = Attachment("input_audio", wav)
    }

    override fun equals(other: Any?): Boolean = other is Attachment && other.type == type && other.bytes.contentEquals(bytes)
    override fun hashCode(): Int = 31 * type.hashCode() + bytes.contentHashCode()
    override fun toString(): String = "$type, ${bytes.size} bytes"
}

/**
 * What becomes one vector: a text, pictures, a sound, or all of them together. Send code as text.
 * [EmbeddingInput.Companion.video] makes one from a video.
 */
public data class EmbeddingInput(val text: String = "", val attachments: List<Attachment> = emptyList()) {
    public companion object
}

/** A function of your app that the model may ask for. [parametersJson] is a JSON schema. */
public data class Tool(val name: String, val description: String, val parametersJson: String)

public enum class ToolChoice { AUTO, NONE }

/** [INTERACTIVE] when a person waits for the answer. */
public enum class Priority { INTERACTIVE, BACKGROUND }
