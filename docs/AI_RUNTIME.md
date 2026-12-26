# Nimbus AI

Current runtime release: **1.0.0**
Current Finance client: **1.0.0**

Nimbus AI is a reusable, separately installable, private on-device inference application. It owns LiteRT-LM, model files, the native engine, Nimbus AI Chat, model configuration, monitoring, and a versioned signature-protected Binder endpoint. It does not contain Finance intent names, tools, prompts, ledger access, or business logic.

Venusta (formerly Nimbus Finance) may alternatively use its own self-hosted server inference profile for lower-memory phones. That path is not implemented inside this Nimbus AI APK: Finance talks to its authenticated Ktor API using the OpenAI Responses stream format, and the server hosts Gemma 4 E2B in an isolated llama.cpp container. The server owner profile—not a stale phone inference value—controls remote context, output, sampling and reasoning. The same Finance-owned prompt/tool loop is used, Finance tools still execute only on the phone, and Nimbus AI Chat settings do not affect server sessions.

## Standard session protocol

Protocol 3 has one application-neutral lifecycle:

1. A trusted client binds to `com.nimbus.ai.runtime.InferenceService`.
2. It calls `getStatusJson()` and requires `protocolVersion: 3`.
3. It calls `openSession(...)` with a UUID, client name, non-empty system prompt, and bounded sampling/output configuration.
4. It calls `sendMessage(...)` any number of times with a UUID request ID and `role: user` or `role: tool`.
5. Nimbus AI emits ordered `started`, `delta`, and `completed` events. Cancellation emits `cancelled`; validation or inference failure emits `error` with a stable code.
6. The client calls `closeSession(...)`. Nimbus AI never silently resets an open session.

Each native LiteRT conversation is keyed by `(Binder calling UID, session ID)`. Consequently, two trusted applications cannot read, send to, cancel, or close each other's sessions even if they use the same UUID. A repeated open is idempotent only when the complete configuration is identical. Each session has one immutable system prompt; changing it means explicitly closing that session and opening another.

An external session may request a subset of input capabilities, its context size, and whether optional multi-token prediction is enabled. It cannot choose the model: a `modelId` in the request is ignored. The loaded model answers every session; with no model loaded, the default model chosen in Nimbus AI loads and answers. Only one model is in memory at a time. A session keeps its history when the person loads another model, and continues on that model. Apps read the answering model from the status call (`getStatusJson` or `GET /v1/nimbus/status`). The Nimbus AI Chat context setting is the default only when a client omits its own request, while the selected model's declared context window remains the hard upper bound.

A session can also ask for thinking: `enableThinking` (true or false) and `thinkingTokens` (0–8,192). Without them, the session uses the Nimbus AI settings. The model's thinking is not part of the reply text.

A session can also send `responseSchema`: a JSON schema, as text, of at most 16,000 characters. LiteRT-LM then decodes only replies that match it.

Nimbus AI retains the native conversation, including every accepted user message, model response, and tool result, between requests. Clients therefore do not resend the system prompt or rebuild message history after every tool call. Tool output is accepted as a structured `role: tool` message with a required tool-call ID. Nimbus AI transports that content but does not know what the tool means and never executes application tools. A physical-device retained-context probe verifies that Gemma can recall information from an earlier user/model turn in the same session; a model can still fail to use available context, so each client must validate whether a model response is sufficiently grounded for its domain.

The engine is serialized because the mobile native backend is shared, but sessions remain logically isolated. An open session keeps its native conversation available. Nimbus AI rejects concurrent turns in one session, duplicate completed request IDs, excessive sessions, invalid roles/IDs, unsupported attachments, and projected context overflow. If cancellation or a native failure makes conversation state uncertain, the session becomes `restart_required`; the client must explicitly close and reopen it.

`IInferenceService` exposes only:

- `getStatusJson`
- `openSession`
- `getSessionStatusJson`
- `sendMessage`
- `cancelSessionRequest`
- `closeSession`

`IInferenceCallback` is one-way and exposes only `onEvent`. There is no one-shot generation endpoint and no Finance-specific task enum.

## Prompt ownership and application isolation

Nimbus AI has no global endpoint system prompt. The editable instruction on the Nimbus AI Chat page belongs only to Nimbus AI Chat's internal session. Every external session supplies its own prompt, which remains attached to that session until it closes.

Finance therefore owns its assistant policy/tool schema and its invoice transcription/categorization prompts. Another signed application can use the same contract with entirely different prompts and tools. Signature permission `com.nimbus.ai.permission.USE_INFERENCE` limits Binder access to applications signed by the same publisher. Other apps use the local endpoint after user consent; see [ENDPOINT_DESIGN.md](project/ENDPOINT_DESIGN.md).

## Finance and invoice use

Finance's generic `AiRuntimeSession` keeps one Binder connection and session ID alive across user and tool-result turns, streams deltas, validates protocol/session/request/sequence on every event, and closes only when Finance explicitly asks it to close.

Invoice scanning uses that exact protocol rather than a special bridge. Finance opens a short transcription session with its own receipt-reading instruction, sends the private image URI, receives the stream, and closes it. Categorization uses a separate short session because it has a different system prompt. Nimbus AI copies granted `content://` attachments into bounded temporary cache and deletes them after the request. Finance still owns OCR fallback, deterministic parsing, category validation, exact total reconciliation, review, and saving.

## Nimbus AI Chat, models, and settings

Nimbus AI Chat also uses a retained internal session. Clearing Chat closes it; the next message opens a new one. Stop cancels the native request and closes the uncertain conversation. UI history is only presentation state and is no longer replayed into every request.

Home, Chat, Models, Apps, and Settings share a bottom-aligned translucent navigation overlay rather than a reserved Material bottom bar. Scrollable pages carry explicit end clearance, and each destination reserves enough vertical space for a circular selected icon plus an unclipped label. Chat hides the dock while the keyboard is present. Its compact gradient-rimmed glass composer contains one capability-aware `+` menu for image/audio selection, a one-to-four-line text field, and an integrated Send/Stop action; selected attachments remain visible as removable chips immediately above it.

Model downloads, imports, capabilities, storage checks, SHA-256 verification, GPU/CPU fallback, reasoning presentation, responsive Markdown rendering, and attachment limits remain local to Nimbus AI. Nimbus AI refuses model activation or deletion while another application still has an open session. When a new session needs more capabilities or context than the loaded engine has, Nimbus AI reloads the engine with the union of all open sessions' needs and rebuilds each conversation from its history.

Runtime 4.0 exposes every supported LiteRT-LM loading/conversation control and every Runtime orchestration bound that is safe to vary: text/vision/audio component backends, context (up to 16K in the UI), maximum output, temperature, Top P, Top K, seed, Gemma MTP, thinking and budget, response-format support, prefill-preface behavior, image count, attachment size/text bounds, request timeout, queued requests, global/per-client sessions, native-history rotation/retention, and warm-engine retention. Native decoding workers remain visibly fixed at one because the shared mobile engine is serialized. **Restore all Runtime defaults** resets the complete persisted profile.

The curated download catalog contains Gemma 4 E2B and Gemma 4 E4B. E4B gives better answers, runs slower and needs a phone with 12 GB of memory or more. On such a phone Models marks E4B as recommended, and on a smaller phone E2B. The recommended model is the default when the person did not choose one. The standard Nimbus AI remains application-neutral and can still import compatible `.litertlm` bundles, and Venusta's assistant and invoice sessions use the model that is active here.

Every completed stream includes estimated prompt/output/context tokens, model ID/name, backend and elapsed generation time. Nimbus AI monitoring exposes the same safe operational values without logging prompt or response text. Connected applications may present those fields as their own session-telemetry view.

Clients bind active inference as an important Android service and release that priority on explicit session close/unbind. This prevents a waiting foreground client from leaving a multi-gigabyte model process at cached-process priority during initialization.

LiteRT-LM 0.21.0 requires `kotlinx-coroutines-android 1.11.0` for its published completion bridge. Its classes are Java 25 class files, so the root build pins R8 9.5 (`buildscript` in `build.gradle.kts`); the R8 inside AGP 8.7 cannot read them. A model file states the oldest LiteRT-LM it needs; the log shows a warning when the runtime is older. Build verification cannot prove a phone's RAM, GPU driver, or chosen model will work; text and multimodal sessions still require physical-device testing on target hardware.

## Endpoint and build

Nimbus AI package: `com.nimbus.ai.runtime`
Service: `com.nimbus.ai.runtime.InferenceService`
Action: `com.nimbus.ai.action.INFERENCE`
Permission: `com.nimbus.ai.permission.USE_INFERENCE` (`signature`)

The Binder endpoint is for same-signature apps. Other apps, Venusta included, use the local endpoint's OpenAI Responses API ([endpoint design](project/ENDPOINT_DESIGN.md)). While an app's request runs, and for one minute after, `InferenceWorkService` keeps Nimbus AI in the foreground with a low-priority notification, because some Android builds freeze a process that has only a bound service. The local endpoint (`127.0.0.1:8765` and LocalSocket `nimbus-runtime`) is for apps the user allows; it never listens on a LAN address. Prompts and responses are excluded from Nimbus AI logs.

Nimbus AI source and the Binder contract live in this repository. Clone [Venusta](https://github.com/mugilnimbus/Venusta) beside it, publish the contract first, then build Finance from its `android/` folder:

```powershell
.\scripts\build-apk.ps1 -NoVersionBump
..\Venusta\android\scripts\build-apk.ps1 -NoVersionBump
```

Each script runs its own unit tests, Android lint, and debug assembly. Nimbus AI publishes `com.nimbus.mobile:nimbus-ai-contract:1.0.0` into the `.packages` folder beside both repositories before Finance resolves it. Normal builds omit `-NoVersionBump` and advance that application's version automatically. Each script stages versioned APKs and checksums in its repository's ignored `var/dist/` folder, ready to attach to a GitHub Release.

## Engine, endings and memory

| Topic | Behavior |
|---|---|
| Engine | LiteRT-LM runs text, images and audio. Auto uses the GPU, with the CPU as the fallback |
| Reply schema | LiteRT-LM decodes only replies that match it. It applies when the chat has no tools |
| Cut-off answer | The finish reason is `length`. LiteRT-LM reports a normal end, so Nimbus AI compares the token counts with the limits |
| Idle model | It leaves memory after 5 minutes. It also leaves about 1 minute after the last Binder app disconnects, unless the person loaded it by hand |
| Apps on the local endpoint | HTTP shows no connection, so only the idle time applies |
| Low memory | An idle model leaves memory when Android reports low memory, or when available memory falls by 1 GB. A load that does not fit fails with `NOT_ENOUGH_MEMORY` |
| Control marks in client text | A zero-width space breaks them, so they stay plain text |
| After an unload | The chat is rebuilt from its history, with its newest attachments: at most 12 MB and the number of images per request. The model is told when an older attachment is gone |
| Two chats | The engine holds one chat. Another chat is rebuilt from its history, about 2 s for 1,500 tokens |
