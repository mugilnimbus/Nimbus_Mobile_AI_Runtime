# Integration guide

Build an Android app that uses the model in Nimbus AI. This page goes from an empty project to a streamed answer, then adds chats, tools, fixed JSON, pictures and tests. The [client contract](API.md) has every field, limit and error.

| You need | Version |
|---|---|
| Android Studio project with Kotlin | Kotlin 2.2 or later, `minSdk` 27 or later |
| Nimbus AI on a phone with Android 15 or later | 2.0.0-beta.2 or later, with a model |

## 1. Add the SDK

1. From the [release](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases), download `nimbus-ai-sdk-<version>.zip` and its `.sha256` file.
2. Compare the checksum.

   ```bash
   sha256sum -c nimbus-ai-sdk-2.0.0-beta.2.zip.sha256
   ```

3. Unpack it into the folder `nimbus-sdk` of your project.
4. In `settings.gradle.kts`, add the folder as a repository:

   <!-- file: settings.gradle.kts -->
   ```kotlin
   dependencyResolutionManagement {
       repositories {
           google()
           mavenCentral()
           maven { url = uri("nimbus-sdk/maven") }
       }
   }
   ```

5. In the `build.gradle.kts` of your app, add the SDK:

   <!-- file: app/build.gradle.kts -->
   ```kotlin
   dependencies {
       implementation("com.nimbus.mobile:nimbus-ai-sdk:2.0.0-beta.2")
       testImplementation("com.nimbus.mobile:nimbus-ai-sdk-testing:2.0.0-beta.2")
   }
   ```

Your manifest needs nothing: the SDK declares that your app talks to Nimbus AI.

## 2. Get a first answer

This activity asks for access when it has none, then shows an answer while it is written.

<!-- file: app/src/main/java/com/example/guide/FirstActivity.kt -->
```kotlin
package com.example.guide

import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.nimbus.ai.sdk.*
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class FirstActivity : ComponentActivity() {
    private val scope = MainScope()
    private lateinit var nimbus: NimbusClient
    private lateinit var text: TextView

    private val askAccess = registerForActivityResult(NimbusAccessContract()) { granted ->
        if (Permission.CHAT in granted) ask() else text.text = "Allow this app in Nimbus AI to get answers."
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        text = TextView(this).apply { fitsSystemWindows = true }
        setContentView(text)
        nimbus = NimbusClient(this)
        scope.launch {
            when (nimbus.availability()) {
                Availability.READY -> ask()
                Availability.ACCESS_REQUIRED -> askAccess.launch(AccessRequest(reason = "Answers your questions"))
                Availability.NOT_INSTALLED -> text.text = "Install Nimbus AI first."
                else -> text.text = "Open Nimbus AI, and update it if it is old."
            }
        }
    }

    private fun ask() {
        scope.launch {
            val answer = StringBuilder()
            nimbus.respond(NimbusRequest(listOf(Turn.User("What is compound interest?")))).collect { event ->
                when (event) {
                    is NimbusEvent.TextDelta -> { answer.append(event.text); text.text = answer }
                    is NimbusEvent.Completed -> if (event.finishReason == FinishReason.LENGTH) text.append("\n\n(cut off)")
                    is NimbusEvent.Failed -> text.text = "${event.error.code}: ${event.error.message}"
                    else -> Unit // queued, loading, started, and events of later versions
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        nimbus.close()
        super.onDestroy()
    }
}
```

| Rule | Reason |
|---|---|
| Ask for access only when the person starts a feature that needs it | The Allow screen shows your reason. After a refusal, wait until they start the feature again |
| Close the client when your app does not need the model | Nimbus AI then frees the memory after one minute |
| Stop collecting to stop the answer | The phone stops writing, and saves battery |

## 3. Keep a chat

Your app owns the conversation and sends all of it each time. With the same `conversationKey`, Nimbus AI reads only the new question.

<!-- file: app/src/main/java/com/example/guide/Assistant.kt -->
```kotlin
package com.example.guide

import com.nimbus.ai.sdk.*

class Assistant(private val nimbus: NimbusClient, private val tools: Map<Tool, suspend (String) -> String> = emptyMap()) {
    private val key = java.util.UUID.randomUUID().toString()
    var conversation = listOf<Turn>()
        private set

    /** Returns the answer, or null if there is none. [show] gets the text while it is written. */
    suspend fun ask(question: String, show: (String) -> Unit = {}): String? {
        var turns = conversation + Turn.User(question)
        repeat(MAX_ROUNDS) {
            val text = StringBuilder()
            val calls = mutableListOf<Turn.ToolCall>()
            var ending: NimbusEvent? = null
            nimbus.respond(NimbusRequest(turns, "Answer briefly.", tools.keys.toList(), conversationKey = key)).collect { event ->
                when (event) {
                    is NimbusEvent.TextDelta -> { text.append(event.text); show(text.toString()) }
                    is NimbusEvent.ToolCall -> calls += Turn.ToolCall(event.callId, event.name, event.arguments)
                    is NimbusEvent.Completed, is NimbusEvent.Failed, NimbusEvent.Cancelled -> ending = event
                    else -> Unit
                }
            }
            val end = ending
            if (end !is NimbusEvent.Completed) return null
            if (text.isNotEmpty()) turns = turns + Turn.Assistant(text.toString())
            if (end.finishReason != FinishReason.TOOL_CALLS) {
                conversation = turns
                return text.toString()
            }
            // Send every call back together with its result.
            turns = turns + calls + calls.map { call -> Turn.ToolResult(call.callId, run(call)) }
        }
        return null
    }

    private suspend fun run(call: Turn.ToolCall): String {
        val tool = tools.entries.firstOrNull { it.key.name == call.name } ?: return """{"error":"unknown tool"}"""
        return tool.value(call.arguments)
    }

    private companion object { const val MAX_ROUNDS = 6 }
}
```

Three details keep follow-ups fast:

- Send back the answer exactly as it came, without a change of spaces or line breaks.
- Keep `instructions`, `tools` and the sampling values the same during a chat.
- Do not set `seed` for a chat.

A long chat goes on by itself: Nimbus AI leaves out the oldest turns, and `usage.leftOutTurns` says how many the model did not read. Show this to the person if an old turn matters. Your `instructions` always stay, so put facts there that the model must always know. See [Rolling context](API.md#rolling-context).

## 4. Give the model tools

A tool is a function of your app. The model only asks for it; your app decides and runs it. The class above already does the loop.

<!-- file: app/src/main/java/com/example/guide/Tools.kt -->
```kotlin
package com.example.guide

import com.nimbus.ai.sdk.Tool
import org.json.JSONObject

val findExpense = Tool(
    name = "find_expense",
    description = "Finds saved expenses by their amount",
    parametersJson = """{"type":"object","properties":{"amount":{"type":"number"}},"required":["amount"]}"""
)

suspend fun runFindExpense(arguments: String): String {
    val amount = runCatching { JSONObject(arguments).getDouble("amount") }.getOrNull() ?: return """{"error":"amount is missing"}"""
    return JSONObject().put("found", amount == 42.5).toString()
}
```

Check the arguments, because the model can be wrong. Ask the person before a tool changes data, sends something or spends money.

## 5. Get fixed JSON, send a picture

<!-- file: app/src/main/java/com/example/guide/Receipts.kt -->
```kotlin
package com.example.guide

import com.nimbus.ai.sdk.*
import kotlinx.coroutines.flow.toList
import org.json.JSONObject

private const val RECEIPT = """{"type":"object","properties":{
  "shop":{"type":["string","null"]}, "total":{"type":["number","null"]}},"required":["shop","total"]}"""

/** The person must have allowed [Permission.IMAGES]. [photo] is a JPEG, PNG or WebP file. */
suspend fun readReceipt(nimbus: NimbusClient, photo: ByteArray): JSONObject? {
    val request = NimbusRequest(
        conversation = listOf(Turn.User("Read this receipt.", listOf(Attachment.image(photo)))),
        responseSchema = RECEIPT,
        temperature = 0.0
    )
    val events = nimbus.respond(request).toList()
    val end = events.last()
    if (end !is NimbusEvent.Completed || end.finishReason != FinishReason.STOP) return null
    return JSONObject(events.filterIsInstance<NimbusEvent.TextDelta>().joinToString("") { it.text })
}
```

- An answer that ends with `STOP` always fits the schema. Its values can still be wrong, so show them to the person.
- Allow `null` for each value that can be missing. If you do not, the model must invent one. Also check a zero: the model can write 0 for a missing number.

## 6. Search in notes, photos and videos

A vector is a list of numbers that stands for the meaning of an input. Your app makes one for each item, stores it, and compares it with the vector of the question.

<!-- file: app/src/main/java/com/example/guide/Search.kt -->
```kotlin
package com.example.guide

import android.content.Context
import android.net.Uri
import com.nimbus.ai.sdk.*

/** The person must have allowed EMBEDDINGS, IMAGES and AUDIO. Keep the vectors in your own storage. */
class Search(private val nimbus: NimbusClient) {
    private val index = mutableMapOf<String, FloatArray>()

    suspend fun addNote(id: String, note: String) = add(id, EmbeddingInput("title: none | text: $note"))
    suspend fun addPhoto(id: String, photo: ByteArray) = add(id, EmbeddingInput(attachments = listOf(Attachment.image(photo))))
    suspend fun addVideo(id: String, context: Context, video: Uri) = add(id, EmbeddingInput.video(context, video))

    private suspend fun add(id: String, input: EmbeddingInput) {
        index[id] = nimbus.embed(listOf(input), priority = Priority.BACKGROUND).vectors.single()
    }

    /** The five best items, the best one first. */
    suspend fun find(question: String): List<String> {
        val asked = nimbus.embed(listOf(EmbeddingInput("task: search result | query: $question"))).vectors.single()
        return index.entries.sortedByDescending { (_, item) -> asked.indices.sumOf { (asked[it] * item[it]).toDouble() } }.take(5).map { it.key }
    }
}
```

- The words `task:` and `title:` are labels for the model. [API.md](API.md#embeddings) lists them, and the limits.
- There is always a best item, also if nothing fits. Show the results as suggestions.
- Store `embeddingModelId` beside the vectors. If it changes, make them again.

## 7. Handle errors

| Error | Show or do |
|---|---|
| `ACCESS_REQUIRED`, `PERMISSION_MISSING` | A button that opens the Allow screen |
| `NOT_INSTALLED`, `NO_MODEL`, `CANNOT_START` | What the person must do in Nimbus AI |
| `CONTEXT_EXCEEDED` | Shorten the instructions, the tools or the question |
| Any code with `retryable` | A **Try again** button. Wait `retryAfterMs` first if it is there |
| Everything else | `message`, and a report to you |

The SDK already repeats a request once if Nimbus AI stopped before the first word. Do not add an automatic loop of your own.

## 8. Test without a phone

<!-- file: app/src/test/java/com/example/guide/AssistantTest.kt -->
```kotlin
package com.example.guide

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.Turn
import com.nimbus.ai.sdk.testing.FakeNimbusClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantTest {
    private val nimbus = FakeNimbusClient()

    @Test fun runsAToolAndSendsItsResult() = runBlocking {
        nimbus.willCallTools("find_expense" to """{"amount":42.5}""")
        nimbus.willAnswer("Yes, once.")
        val assistant = Assistant(nimbus, mapOf(findExpense to { _ -> """{"found":true}""" }))
        assertEquals("Yes, once.", assistant.ask("Did I pay 42.50?"))
        assertEquals(Turn.ToolResult("call_1", """{"found":true}"""), nimbus.requests.last().conversation.last())
    }

    @Test fun keepsTheChatAfterAFailure() = runBlocking {
        val assistant = Assistant(nimbus)
        nimbus.willFail(NimbusErrorCode.ENGINE_FAILED, afterText = "Half")
        assertNull(assistant.ask("Hello"))
        assertEquals(emptyList<Turn>(), assistant.conversation)
    }
}
```

## 9. Test on a phone

1. Install the released Nimbus AI, or [Nimbus AI Dev](DEVELOPMENT.md#test-a-client-app-against-the-dev-app) beside it.
2. Walk through the cases in [Test your app](API.md#test-your-app).

The [sample app](../sample/src/main/java/com/nimbus/ai/sample/SampleActivity.kt) is a complete small client.

## Without the SDK

If your app cannot use the SDK, copy the folder `aidl` of the archive into `src/main/aidl` and follow [Without the SDK](API.md#without-the-sdk).
