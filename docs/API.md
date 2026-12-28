# Client contract

Nimbus AI API version 2 · from Nimbus AI 2.0.0-beta.2 · **Status: implemented, tested on one phone.** Names and limits can still change until the full 2.0. The 1.x APIs are described in the tag [`v1.3.0-beta.1`](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/v1.3.0-beta.1/docs/AI_RUNTIME.md).

This page is for developers of any Android app that wants to use the model in Nimbus AI. Start with the [integration guide](INTEGRATION.md). The [requirements](REQUIREMENTS.md) say what must be true; this page says how a client uses it.

## Rules

- **The client owns the conversation.** Send all of it with each request. Nimbus AI keeps only a cache, which can disappear at any time.
- **The client owns its tools.** Nimbus AI returns a tool call. The client checks it, runs it and sends the result.
- **The person owns the model.** A client cannot choose or load a model. The status says which model answers.
- **Nothing is dropped silently.** An unknown option is an error. A conversation that is too long goes on without its oldest turns, and `leftOutTurns` says how many. See [Rolling context](#rolling-context).
- **Each request has one ending:** `completed`, `failed` or `cancelled`.

## Two ways to connect

| Way | For | You handle |
|---|---|---|
| Kotlin SDK `nimbus-ai-sdk` | Almost every app | Your conversation, tools and errors |
| AIDL files `nimbus-ai-contract` | Apps that cannot use the SDK | Also binding, the signature check, event order, reconnecting |

Nimbus AI needs Android 15 or later. The SDK works in apps from Android 8.1, and reports `NOT_INSTALLED` where Nimbus AI cannot be installed.

## Start with the SDK

1. Download the SDK archive and its SHA-256 file from the Nimbus AI release, and compare the checksum. Add the archive as a Maven repository. Then add `nimbus-ai-sdk`. Its manifest already declares that your app talks to Nimbus AI.
2. Create one client for your app.
3. If access is not granted, open the Allow screen from a visible activity.
4. Send a request and collect its events.

```kotlin
val nimbus = NimbusClient(context)

// In an activity: opens the Allow screen
val askAccess = registerForActivityResult(NimbusAccessContract()) { granted: Set<Permission> -> /* all that you may do now, or empty if refused */ }

when (nimbus.availability()) {
    Availability.NOT_INSTALLED -> showInstallHelp()
    Availability.ACCESS_REQUIRED -> askAccess.launch(AccessRequest(setOf(Permission.CHAT, Permission.IMAGES), reason = "Reads your receipts"))
    Availability.UPDATE_REQUIRED -> showUpdateHelp()
    Availability.READY -> Unit
    else -> showUpdateHelp() // values added later
}

val request = NimbusRequest(
    instructions = "Answer in two sentences.",
    conversation = listOf(Turn.User("What is compound interest?")),
    maxOutputTokens = 300
)

nimbus.respond(request).collect { event ->
    when (event) {
        is NimbusEvent.TextDelta -> show(event.text)
        is NimbusEvent.ToolCall -> pendingCalls += event
        is NimbusEvent.Completed -> if (event.finishReason == FinishReason.LENGTH) markAsCutOff()
        is NimbusEvent.Failed -> handle(event.error)
        else -> Unit // queued, loading, started, and events added later
    }
}
```

To cancel a request, cancel the coroutine that collects it. When your app no longer needs the model, call `nimbus.close()`. Nimbus AI can then free the memory.

### SDK interface

`NimbusClient` is an interface, so a test can replace it with `FakeNimbusClient`. `NimbusClient(context)` makes the real one.

```kotlin
interface NimbusClient : AutoCloseable {
    suspend fun availability(): Availability
    suspend fun status(): NimbusStatus                 // throws NimbusException
    fun respond(request: NimbusRequest): Flow<NimbusEvent>  // never throws; ends with one final event
    suspend fun embed(inputs: List<EmbeddingInput>, dimensions: Int = 768, priority: Priority = Priority.INTERACTIVE): Embeddings // throws NimbusException
}

data class EmbeddingInput(val text: String = "", val attachments: List<Attachment> = emptyList())
suspend fun EmbeddingInput.Companion.video(context: Context, video: Uri, text: String = ""): EmbeddingInput // throws NimbusException
class Embeddings(val vectors: List<FloatArray>, val embeddingModelId: String, val dimensions: Int)

data class NimbusRequest(
    val conversation: List<Turn>, val instructions: String? = null, val tools: List<Tool> = emptyList(),
    val toolChoice: ToolChoice = ToolChoice.AUTO, val responseSchema: String? = null, val maxOutputTokens: Int = 1024,
    val temperature: Double = 0.7, val topP: Double = 0.95, val topK: Int = 40, val seed: Int? = null,
    val reasoningTokens: Int = 0, val conversationKey: String? = null,
    val priority: Priority = Priority.INTERACTIVE, val timeoutMs: Long = 240_000
)

sealed interface Turn {
    data class User(val text: String, val attachments: List<Attachment> = emptyList()) : Turn
    data class Assistant(val text: String) : Turn
    data class ToolCall(val callId: String, val name: String, val arguments: String) : Turn
    data class ToolResult(val callId: String, val output: String) : Turn
}
class Attachment private constructor() {
    companion object { fun image(bytes: ByteArray): Attachment; fun audio(wav: ByteArray): Attachment }
}
data class Tool(val name: String, val description: String, val parametersJson: String)

sealed interface NimbusEvent {
    data class Queued(val position: Int) : NimbusEvent
    data class Loading(val modelName: String) : NimbusEvent
    data object Started : NimbusEvent
    data class ReasoningDelta(val text: String) : NimbusEvent
    data class TextDelta(val text: String) : NimbusEvent
    data class ToolCall(val callId: String, val name: String, val arguments: String) : NimbusEvent
    data class Completed(val finishReason: FinishReason, val usage: Usage, val modelId: String, val backend: String) : NimbusEvent
    data class Failed(val error: NimbusError) : NimbusEvent
    data object Cancelled : NimbusEvent
}
data class NimbusError(val code: String, val message: String, val retryable: Boolean, val retryAfterMs: Long? = null,
    val requiredTokens: Int? = null, val contextTokens: Int? = null)
```

| `Availability` | Meaning | Error code for a request |
|---|---|---|
| `READY` | The app can send requests | — |
| `NOT_INSTALLED` | Nimbus AI is not on the phone | `NOT_INSTALLED` |
| `UNTRUSTED_SERVER` | The installed app has a different key | `UNTRUSTED_SERVER` |
| `UPDATE_REQUIRED` | Nimbus AI is older than this SDK needs | `API_NOT_SUPPORTED` |
| `CANNOT_START` | Android did not start Nimbus AI in 10 seconds | `CANNOT_START` |
| `ACCESS_REQUIRED` | The person has not allowed the app | `ACCESS_REQUIRED` |

A debug build of your app can use Nimbus AI Dev: `NimbusClient(context, target = NimbusTarget.dev(certificateSha256))`. The SDK refuses this target in an app that is not debuggable. See [Test a client app against the dev app](DEVELOPMENT.md#test-a-client-app-against-the-dev-app).

## Access

| Permission | Allows |
|---|---|
| `CHAT` | Text requests and tool calls |
| `IMAGES` | Images in requests |
| `AUDIO` | Audio in requests |
| `EMBEDDINGS` | Vectors for search. Pictures and sound also need their own permission |

- Access belongs to your package name and signing key. There are no tokens. An update with a key rotation that Android accepts keeps the access.
- An app that shares its Android user ID with another package (`android:sharedUserId`) is refused with `UNSUPPORTED_CLIENT`.
- Each Android user and work profile needs its own Nimbus AI and its own access.
- If your app asks for one more permission and the person refuses, it keeps the permissions that it had.
- The person can remove access at any time. The next request then fails with `ACCESS_REQUIRED`.
- Do not open the Allow screen again on your own after a refusal. Wait until the person starts a feature that needs it.

## Request

The SDK builds this JSON. Its shape follows the OpenAI Responses API where possible.

```json
{
  "instructions": "Answer from the tool results only.",
  "input": [
    {"type": "message", "role": "user", "content": [
      {"type": "input_text", "text": "What does this receipt say?"},
      {"type": "input_image", "file": 0}
    ]},
    {"type": "function_call", "call_id": "call_1", "name": "find_entry", "arguments": "{\"amount\":4.5}"},
    {"type": "function_call_output", "call_id": "call_1", "output": "{\"found\":false}"}
  ],
  "tools": [
    {"type": "function", "name": "find_entry", "description": "Finds an entry by amount",
     "parameters": {"type": "object", "properties": {"amount": {"type": "number"}}, "required": ["amount"]}}
  ],
  "tool_choice": "auto",
  "max_output_tokens": 512,
  "temperature": 0.2,
  "conversation_key": "chat-42",
  "priority": "interactive",
  "timeout_ms": 120000
}
```

| Field | Required | Values | Default |
|---|---|---|---|
| `instructions` | No | Text, at most 32,000 characters | None |
| `input` | Yes | Items in order. The last one is a user message or a tool result | — |
| `tools` | No | At most 64 function tools and 64,000 characters | None |
| `tool_choice` | No | `auto`, `none` | `auto` |
| `response_schema` | No | One JSON schema, at most 16,000 characters. Not together with `tools` | None |
| `max_output_tokens` | No | 32 to 8,192. Nimbus AI lowers it to half of `contextTokens` if it is higher | 1,024 |
| `temperature` | No | 0 to 2 | 0.7 |
| `top_p` | No | 0.01 to 1 | 0.95 |
| `top_k` | No | 1 to 128 | 40 |
| `seed` | No | An integer. The chat is then read again for each request, so follow-ups are slower | Random |
| `reasoning_tokens` | No | 0 to 8,192. 0 turns reasoning off. Reasoning and output together get at most half of `contextTokens`; Nimbus AI lowers `reasoning_tokens` first | 0 |
| `conversation_key` | No | At most 64 characters. Use the same key for each turn of one chat, so its cache is found. The key counts only inside your app. See [Fast follow-ups](#fast-follow-ups) | None |
| `priority` | No | `interactive` when a person waits, else `background`. See [Order](#order-of-requests) | `interactive` |
| `timeout_ms` | No | 5,000 to 600,000, from the moment the request is accepted. Waiting counts | 240,000 |

| Input item | Fields |
|---|---|
| `message`, role `user` | `content`: `input_text`, `input_image`, `input_audio` parts |
| `message`, role `assistant` | `content`: `output_text` parts |
| `function_call` | `call_id`, `name`, `arguments` as JSON text |
| `function_call_output` | `call_id` of an earlier call, `output` as text |

`file` is the position of the attachment in the `files` list of the call. To let the model see an image again in a later turn, send the image again.

| Limit | Value |
|---|---|
| Request JSON | 1,048,576 bytes of UTF-8 |
| Attachments | 4 for each request, earlier turns included, and 16 for [embeddings](#embeddings). 25 MB (26,214,400 bytes) for a picture, 6 MB for a sound |
| Images | JPEG, PNG or WebP, at most 50 megapixels. Nimbus AI makes them smaller for the model |
| Audio | WAV, 16-bit PCM, 1 or 2 channels, 8 to 48 kHz, at most 30 seconds |
| Time to send the JSON and attachments | 10 seconds |
| Requests for each app | 1 running and 2 waiting, and 60 started in a minute. Each round of a tool call is a request, and embeddings count too |
| Requests waiting in total | 8 answers and 8 embedding requests |
| Data of all waiting requests together | 64 MB, counted after Nimbus AI made the pictures smaller. More fails with `BUSY` |
| Attachments and request | Only a pipe is accepted, not a file descriptor of a file |

A character is one UTF-16 unit, as in Kotlin's `String.length`. The limits can still change until the full 2.0.

### Reply schema

| Supported | Keywords |
|---|---|
| Types | `object`, `array`, `string`, `number`, `integer`, `boolean`, `null`, or a list such as `["string", "null"]` |
| Rules | `properties`, `required`, `items`, `enum`, `additionalProperties: false`, `minItems`, `maxItems`, `title`, `description` |

Another keyword fails with `UNSUPPORTED_OPTION`, and the message names it. The list can grow.

- The model can write only text that fits the schema, and Nimbus AI checks the complete answer again. An answer that does not fit ends with `ENGINE_FAILED`, never with `stop`.
- An answer with `finishReason: "length"` is cut off, so it is not complete JSON.
- Leave room. If a schema forbids what the model wants to write next, the answer gets worse: allow `null` for a value that can be missing, and set `maxItems` higher than the longest list that you expect.

### Tools

`parameters` can use any JSON schema keyword. The model reads the schema, but the engine does not enforce it, so check the arguments before you run a tool. The answer after a tool result can have no text if the model has nothing to add.

### Fast follow-ups

Nimbus AI keeps the last chat in memory, and then reads only the new turn. This works if all of these are true:

- The request has the same `conversation_key` as the last one, and no other request came between them.
- `instructions`, `tools`, `temperature`, `top_p` and `top_k` are equal. Both have a `response_schema`, or neither has. Both use reasoning, or neither does.
- The earlier turns are equal to what was sent and answered, pictures included.
- The new part is one user turn, or the results of all tool calls of the last answer.
- The last answer ended with `stop` or `tool_calls`.

Otherwise Nimbus AI reads the whole conversation again. The answer is right in both cases; only the first text comes later. `cachedInputTokens` in `usage` tells which case it was.

### Order of requests

1. One answer runs at a time. The next request waits until it ends, and gets `queued` with its position. Embeddings have their own lane, one request at a time.
2. Interactive requests go before background requests. A background request that has waited 60 seconds goes next.
3. Inside one priority, the apps take turns.

### Background use

Nimbus AI answers for as long as your app stays connected. But when the person leaves your app, Android can pause **your** app within seconds. Nimbus AI then keeps the rest of the answer in memory, and sends it when your app runs again, until `timeout_ms` passes. If an answer must finish while your app is hidden, run a foreground service in your app before the person leaves.

## Events

Events arrive in order. `sequence` starts at 1 and rises by 1. If a number is missing, the SDK cancels the request and reports `SERVER_STOPPED`.

| `type` | Fields | Meaning |
|---|---|---|
| `queued` | `position` | Other requests come first |
| `loading` | `modelName` | The model loads. This can take seconds |
| `started` | — | The model reads the request |
| `reasoning_delta` | `text` | Reasoning text, only with `reasoning_tokens` |
| `text_delta` | `text` | The next piece of the answer |
| `tool_call` | `call_id`, `name`, `arguments` | One complete tool call |
| `completed` | `finishReason`, `usage`, `modelId`, `backend` | Final. The answer is all `text_delta` pieces together |
| `failed` | `code`, `message`, `retryable`, `retryAfterMs` | Final. Text that arrived earlier is not a complete answer |
| `cancelled` | — | Final |

| `finishReason` | Meaning | Client action |
|---|---|---|
| `stop` | The model finished | Use the answer |
| `length` | The output limit or the context was reached. A conversation that almost fills the context is accepted, and can end this way after a few words | Mark the answer as cut off. Do not read it as JSON |
| `tool_calls` | The model waits for tool results | Run the tools, then send the conversation with the calls and results |

```json
{"type": "completed", "requestId": "0f8c2a52-5a0e-4a53-9a57-0b1f6c2a7d10", "sequence": 41,
 "finishReason": "stop", "modelId": "gemma-4-e4b-it", "backend": "GPU",
 "usage": {"inputTokens": 1510, "cachedInputTokens": 1459, "outputTokens": 38, "contextUsedTokens": 1548, "contextTokens": 8192, "leftOutTurns": 0}}
```

| `usage` field | Exact count of |
|---|---|
| `inputTokens` | The whole conversation that the model read: instructions, tools, turns, pictures and audio |
| `cachedInputTokens` | The part of `inputTokens` that was still in memory and was not read again |
| `outputTokens` | The answer, with reasoning and tool calls |
| `contextUsedTokens` | Everything in the context after the answer |
| `contextTokens` | The size of the context |
| `leftOutTurns` | The oldest items of `input` that the model did not read. 0 if it read all of them |

Each count comes from the engine. Nimbus AI never estimates one: if the engine gives no count, the field is missing. `cancelled` and `failed` have no `usage`.

A client must ignore event types and fields that it does not know.

## Rolling context

If the conversation and a full answer do not fit the context, Nimbus AI leaves out the oldest turns. This works for every app.

| Part of the request | What happens |
|---|---|
| `instructions` and `tools` | They always stay, complete |
| The newest question, with the tool calls and results after it | They always stay |
| Older questions | The oldest leave first. A question leaves together with its answer, tool calls and results |
| How many | About half of what can leave, so the next turns are fast again |
| What the client sees | `leftOutTurns` in `completed`. Nothing is removed from the client's own conversation |

- **Send the whole conversation as before.** Nimbus AI chooses the turns again when it needs to.
- **The model does not know what was left out.** Put facts that it must always know in `instructions`, or send them again with the question.
- **Only the person can turn it off,** in the Settings of Nimbus AI. A conversation that is too long then fails with `CONTEXT_EXCEEDED`. A client has no option for it.

## Errors

| Code | Retryable | Cause | Client action |
|---|---|---|---|
| `ACCESS_REQUIRED` | No | The person has not allowed the app, or removed it | Offer the Allow screen |
| `PERMISSION_MISSING` | No | For example, an image without `IMAGES` | Ask for the permission |
| `INVALID_REQUEST` | No | A field is wrong. `message` names it | Fix the client |
| `UNSUPPORTED_OPTION` | No | An unknown field, or fields that do not work together | Fix the client |
| `UNSUPPORTED_INPUT` | No | The model cannot read images or audio | Send text only |
| `UNSUPPORTED_CLIENT` | No | The app shares its Android user ID | Remove `sharedUserId` |
| `INPUT_TOO_LARGE` | No | A limit on this page was passed | Send less |
| `CONTEXT_EXCEEDED` | No | `instructions`, `tools` and the newest question do not fit the context, or the person turned the rolling context off. The event also holds `contextTokens` and, if it is known, the exact `requiredTokens` | Shorten the request |
| `NO_MODEL` | No | No model is installed, or its file was changed | Open Nimbus AI |
| `MODEL_LOAD_FAILED` | No | The model cannot start on this phone | Tell the person |
| `NOT_ENOUGH_MEMORY` | Yes | Too little free memory | Try later |
| `TOO_HOT` | Yes | Android reports the thermal status severe or higher | Wait `retryAfterMs`: 60,000 |
| `BUSY` | Yes | Your app or the queue has no free place, your app started 60 requests in a minute, or it is paused after two crashes | Wait `retryAfterMs`: 2,000 for a place, else the time that is left |
| `TIMEOUT` | Yes | `timeout_ms` passed | Try again, or ask for less |
| `ENGINE_FAILED` | Yes | The engine stopped during the answer | Send the request once more |
| `INTERNAL` | No | A fault in Nimbus AI | Report it with the `requestId` |

The SDK adds these codes itself:

| Code | Cause |
|---|---|
| `NOT_INSTALLED` | Nimbus AI is not on the phone |
| `UNTRUSTED_SERVER` | The installed app does not have the Nimbus AI signing key |
| `API_NOT_SUPPORTED` | Nimbus AI is too old for this SDK |
| `CANNOT_START` | The phone did not let Nimbus AI start in 10 seconds. Ask the person to open Nimbus AI and to allow autostart |
| `SERVER_STOPPED` | Nimbus AI stopped after a part of the answer had arrived, or again after the retry |

If the server stops before any reasoning, text or tool call arrives, the SDK reconnects and sends the request once more. It cannot tell a crash from a force-stop by the person. The repeat has the same `requestId`. The SDK repeats nothing else: your app decides, with `retryable` and `retryAfterMs`. If no final event arrives within `timeout_ms` plus 10 seconds, the SDK reports `SERVER_STOPPED`.

## Status

`nimbus.status()` needs access. It never loads the model.

```json
{"apiVersion": 2, "appVersion": "2.0.0", "ready": true, "modelId": "gemma-4-e4b-it", "modelName": "Gemma 4 E4B",
 "loaded": false, "inputs": ["text", "image", "audio"], "contextTokens": 8192, "embeddings": true,
 "granted": ["CHAT", "IMAGES"]}
```

`status()` without access fails with `ACCESS_REQUIRED`. Read the status before you size a conversation. The person can change the model and the context at any time.

## Embeddings

An embedding is a list of numbers, a vector, that stands for the meaning of an input. `nimbus.embed(inputs, dimensions, priority)` returns one normalized vector for each input, in order. All vectors of one model fit together, so a text can find a picture, a sound or a video.

```kotlin
val photos = nimbus.embed(listOf(EmbeddingInput(attachments = listOf(Attachment.image(photo)))))
val note = nimbus.embed(listOf(EmbeddingInput("title: none | text: The key is in the blue box.")))
val video = nimbus.embed(listOf(EmbeddingInput.video(context, uri)))
val question = nimbus.embed(listOf(EmbeddingInput("task: search result | query: a dog on the beach")))
```

| Input | How to send it |
|---|---|
| Text, code | `text` |
| Picture | `Attachment.image` |
| Sound | `Attachment.audio` |
| Video | `EmbeddingInput.video` in the SDK. It takes a picture of each second, at most 8 spread over the video, and the first 30 seconds of the sound. Your app decodes the video. Without the SDK, send the pictures and the sound |
| A mix | Text and attachments in one `EmbeddingInput`. They become one vector |

Pictures also need the permission `IMAGES`, and sound needs `AUDIO`. A video needs both.

Store `embeddingModelId` and `dimensions` beside your vectors. Vectors of different models or sizes cannot be compared: if `embeddingModelId` changes, make the vectors again. Without the search model, the call fails with `NO_MODEL`. Use `Priority.BACKGROUND` when you build an index, so that it does not delay a search.

| Limit | Value |
|---|---|
| Inputs for each request | 64 |
| Attachments for each request | 16, and at most 8 pictures in one input. The formats and sizes are those of [a chat request](#request) |
| Length of an input | 8,000 characters and 2,048 tokens. A longer input fails with `INPUT_TOO_LARGE`. If the tokens are too many, `requiredTokens` holds the exact count |
| Tokens | About 140 for a picture and 25 for a second of sound |
| `dimensions` | 128, 256, 512, 768. Default 768 |

Nimbus AI sends each text to the model as it is. The model finds more with a label in front of the text. Use the same labels for the whole index. Pictures and sounds need no label:

| Text | Label |
|---|---|
| A question, also for pictures, sounds and videos | `task: search result \| query: {question}` |
| A note or document | `title: {title} \| text: {content}`. Without a title: `title: none \| text: {content}` |
| A question about code | `task: code retrieval \| query: {question}` |
| Texts to compare with each other | `task: sentence similarity \| query: {content}`, for all of them |

| Search | Right one in the first five |
|---|---|
| [Notes](../bench/results/2.0.0-beta.1-embeddings.md) | 46 of 50 with labels, 43 of 50 without |
| [Photos from their name](../bench/results/embeddinggemma-2-740m.md) | 93 of 100 |
| Speech from five of its words | 71 of 73 |
| Python functions from their description | 129 of 136 |
| Everyday sounds from their name, such as rain | 46 of 100 |

- A search for everyday sounds is often wrong. Speech works well.
- Send up to 16 photos in one request. A photo then takes about 0.4 s on the reference phone, and 0.8 s alone. A video takes about 8 to 14 s.

## Test your app

`nimbus-ai-sdk-testing` holds `FakeNimbusClient`. It runs without a phone and can produce every event, ending and error code.

Before you release, check these cases:

| Case | Expected in your app |
|---|---|
| Nimbus AI is not installed | Help, not a crash |
| The person refuses access | The feature explains itself and does not ask again at once |
| The answer ends with `length` | It is not shown or stored as complete |
| Nimbus AI is force-stopped during an answer | Your app can ask again with the same conversation |
| The person changes the model during a chat | The chat continues |
| The conversation passes the context | The answer comes, and your app tells the person if `leftOutTurns` matters |

## Without the SDK

```java
package com.nimbus.ai.api;

interface INimbusService {
    /** Works before access is granted: apiVersion, appVersion and the caller's access. */
    String getInfo() = 1;
    String getStatus() = 2;
    /** request is UTF-8 JSON, read to its end. */
    void respond(String requestId, in ParcelFileDescriptor request, in ParcelFileDescriptor[] files, INimbusCallback callback) = 3;
    void cancel(String requestId) = 5;
    /** The client has handled every event up to sequence. */
    oneway void ack(String requestId, int sequence) = 6;
    void embed(String requestId, in ParcelFileDescriptor request, in ParcelFileDescriptor[] files, INimbusCallback callback) = 7;
}

oneway interface INimbusCallback {
    /** One event as JSON, at most 32,768 characters. */
    void onEvent(String event);
}
```

Keep the numbers. Number 4 is not used any more.

| `apiVersion` | Nimbus AI |
|---|---|
| 1 | 2.0.0-beta.1. `embed` took only texts |
| 2 | From 2.0.0-beta.2 |

`getInfo()` returns `{"apiVersion": 2, "appVersion": "2.0.0", "access": true, "granted": ["CHAT"]}`. `getStatus()` returns the object in [Status](#status), or `{"error": {"code": "ACCESS_REQUIRED"}}`.

1. Add the package to your manifest. Without it, Android hides Nimbus AI from your app.

   ```xml
   <queries><package android:name="com.nimbus.ai.runtime" /></queries>
   ```

2. Check the signing certificate of `com.nimbus.ai.runtime` before every bind and before you open the Allow screen. Its SHA-256 is `6b8360fc0d6159882b48774fec82db680eaf9a5ce2164d7a31f031dc9a0a573a`. On Android 9 and later, use `PackageManager.hasSigningCertificate`. On Android 8.1, compare the only entry of `GET_SIGNATURES`; refuse a package with more than one.
3. Bind with the action `com.nimbus.ai.action.SERVE`, `setPackage("com.nimbus.ai.runtime")`, and the flags `BIND_AUTO_CREATE` and `BIND_IMPORTANT`. If no connection arrives in half a second, also bind the action `com.nimbus.ai.action.WAKE` with the same package and flags. Some phones freeze Nimbus AI while its screen is in the background, and this wakes it. It gives no interface: unbind it when the first connection arrives. If none arrives in 10 seconds, unbind both and report it.
4. After the connection, check the signing certificate again, because the app could have been replaced. Then call `getInfo()`. Continue only if `apiVersion` is at least the version you need.
5. If access is missing, start `com.nimbus.ai.action.ALLOW_APP` with `setPackage("com.nimbus.ai.runtime")` and `startActivityForResult`. Put the permissions in the string array extra `permissions` and your reason, at most 200 characters, in `reason`. `RESULT_OK` holds the string array `granted`. `RESULT_CANCELED` holds the string `code`: `REFUSED` or `UNSUPPORTED_CLIENT`.
6. Call `respond` with a new UUID as `requestId`. Then write the JSON into the pipe on another thread, and close your end. If you write before the call, a full pipe (about 64 KB) blocks your app.
7. Check `requestId` and `sequence` on each event. Call `ack` at least once for every 32 events. After 64 events without an `ack`, Nimbus AI waits and joins the text into fewer events. The final event always arrives.
8. Watch the service with `linkToDeath`. Before you use a kept connection again, call `pingBinder()`: Android can tell a paused app late that the service stopped. If you send a request again after a stop, keep its `requestId`, so that a crash of both counts only once. A dead service sends no final event. Unbind and bind again yourself: some phones refuse the automatic restart. Do the same after `onBindingDied`, for example after an update of Nimbus AI.
9. Unbind when you no longer need the model.

To use Nimbus AI Dev in a debug build, write `com.nimbus.ai.runtime.dev` as the package in each step, and check the SHA-256 of the key that signed it. The actions stay the same.

`respond` and `embed` return at once. Errors arrive as a `failed` event, not as an exception.

| Case | Behaviour |
|---|---|
| Descriptors | Nimbus AI closes its copies. You close yours after the call |
| `requestId` used twice | The second request fails with `INVALID_REQUEST`. IDs count only inside your app |
| `cancel` with an unknown or finished ID | Nothing happens |
| `cancel` and the end of the answer at the same time | You get one final event: the one that came first |
| A long text | It arrives as several `text_delta` events |
| A tool call that does not fit in one event | The request fails with `ENGINE_FAILED` |
| Your app is paused and sends no `ack` | The answer continues in memory until `timeout_ms` |

The request of `embed`:

```json
{"input": [{"content": [{"type": "input_text", "text": "first text"}]},
           {"content": [{"type": "input_image", "file": 0}, {"type": "input_audio", "file": 1}]}],
 "dimensions": 768, "priority": "background", "timeout_ms": 120000}
```

Only `input` is required. `file` is the position in `files`, as in a chat request. The defaults are those of the SDK, and `priority` and `timeout_ms` work as in `respond`. Each vector arrives as an `embedding` event with `index` and `vector`, which is little-endian float32 data in Base64. The `completed` event then holds `embeddingModelId` and `dimensions`.

## Compatibility

| Change | Allowed inside 2.x |
|---|---|
| New optional field, event type, error code or method at the end of the interface | Yes. `apiVersion` rises by 1 |
| Removed or renamed field, changed meaning, lower limit, changed method order | No. It needs a new major version and a new bind action |
| New final event type | No. `completed`, `failed` and `cancelled` stay the only ones |

- A client that needs a newer feature must check `apiVersion` first. The SDK sends a new field only to a server that knows it.
- Every list of values can grow: error codes, finish reasons, permissions, availability. Handle an unknown error code by its `retryable` value. Handle an unknown finish reason like `length`.
- The AIDL methods have fixed transaction numbers.

## Move from 1.x

| 1.x | 2.0 |
|---|---|
| `http://127.0.0.1:8765/v1` and a token | A Binder connection from the SDK |
| `com.nimbus.ai.action.REQUEST_ACCESS` returns a token to renew every 24 hours | `com.nimbus.ai.action.ALLOW_APP` returns the granted permissions. Nothing to renew |
| Permissions `CHAT`, `AUDIO`, `EMBEDDINGS` | The same names |
| Permission `VISION` | `IMAGES` |
| Permission `SESSIONS` | Not needed. Nimbus AI stores no conversation |
| `com.nimbus.ai.action.WAKE` | The same action. The SDK binds it only when the server does not connect |
| `POST /v1/responses` with `previous_response_id` | `respond` with the whole conversation and the same `conversation_key` |
| `DELETE /v1/responses/{id}` | Not needed. There is no session to close |
| `POST /v1/chat/completions` | `respond` |
| `text.format` with a JSON schema | `response_schema` |
| Image as a `data:` URL | An attachment and its position in `file` |
| `status: completed` for every answer | `finishReason` |
| `POST /v1/embeddings` | `embed` |
| Binder protocol 3: `openSession`, `sendMessage`, `closeSession` | `respond` |
| Nimbus AI shortens a long chat | The same, and `leftOutTurns` says by how much |

The 2.0 beta has no 1.x API. An app that uses HTTP, a token or protocol 3 stops working until it uses this contract. See [Releases](REQUIREMENTS.md#releases).
