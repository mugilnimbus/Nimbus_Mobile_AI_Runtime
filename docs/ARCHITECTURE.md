# Architecture

Nimbus AI · 2.0 · **Status: design approved, not implemented.** The design of 1.x is in [HIGH_LEVEL_ARCHITECTURE.md](project/HIGH_LEVEL_ARCHITECTURE.md).

It answers the [requirements](REQUIREMENTS.md) and serves the [client contract](API.md). The [architecture model](architecture/README.md) draws each part and each path of a request: open `docs/architecture/index.html` in a browser.

## Shape

| Option | Gives | Costs | Result |
|---|---|---|---|
| One app, one process (as 1.x) | The least code | An engine crash closes the screen and the server together. Fails NFR-010 | Rejected |
| **One app, two processes: screen and server** | The screen survives an engine crash. Ending the server process returns all its memory | The two processes cannot share objects or settings files | **Chosen** |
| One app, three processes: screen, server, engine | Clients keep their connection when the engine crashes | One more process to keep alive, one more copy of each streamed text | Rejected: the SDK already reconnects after a crash |

## Parts

```text
Client app ── SDK ──┐                    ┌── Screen process: Home, Models, Apps, Settings, Try it
                    │ client contract    │ client contract (Try it) + private control interface
                    ▼                    ▼
Server process:  gate ──▶ queue ──▶ conversation ──▶ engine ──▶ LiteRT-LM (GPU, CPU)
                            │                          │
                            └──── lifecycle ───────────┘      control · embed
Picture process: pictures (isolated, only while a request has a picture)
```

| Part | Layer | Owns | Must not |
|---|---|---|---|
| `gate` | Core | Caller identity, access grants, input limits, crash marks, one ending for each request | Know the engine |
| `queue` | Core | Order, fairness, time limits, cancel | Read content |
| `conversation` | Core | Request to engine turns, cache lookup by app and key | Store text on disk |
| `engine` | Platform | The adapter for LiteRT-LM, GPU and CPU choice, the one live chat | Know apps or access |
| `lifecycle` | Platform | Load, idle timer, memory watch, heat, foreground notification | Be changed by a client |
| `control` | Platform | The control interface, the settings record, model files: catalog, download, checksum, import, deletion | Be reached by another app |
| `pictures` | Platform | Decoding of pictures in an isolated process | Have a permission, a file or a network |
| `embed` | Platform | EmbeddingGemma 2 on the CPU | Use the answer lane |
| `sdk` | Public | Connect, signature check, events, one retry | Depend on the app's code |

## Rules

- The screen has no short cut to the engine. Try it uses the client contract.
- One state holder owns "which model is loaded". The metrics only show it.
- The engine keeps one live chat. Another chat is rebuilt from its request, because a switch between two live chats took 10 to 17 s. A rebuild took 0.3 to 0.4 s for a short chat and 1.5 s with a picture.
- After a crash, each side makes a new connection. HyperOS refuses the automatic restart.
- `conversation` breaks up the model's control marks in every client string.
- `engine` compares the output count with the limit, because LiteRT-LM reports `stop` for a cut answer.
- A cancelled chat leaves the cache.
- The place of a request is reserved before its first byte is read.
- A grant is checked again just before the engine starts.
- A different model leaves memory before the memory check for the new one.
- Nimbus AI's own user ID needs no grant, so Try it works. All other limits apply to it.
- The client sends its pictures again with each request, so the server keeps none.
- An idle model also leaves memory when available memory falls by 1 GB, because `lowMemory` comes too late on HyperOS.
- Embeddings have their own lane on the CPU, so a search does not wait for an answer on the GPU.
- One function ends a request. It sends the final event and starts the idle timer again.
- The client interface and the control interface are two services. Only Nimbus AI's own user ID can call the control interface.

## Token count and context

| Moment | Rule |
|---|---|
| Before the request | Output and reasoning together get at most half of the context. Reasoning is lowered first |
| The conversation alone is longer than the context | The engine refuses it before it reads it. The client gets `CONTEXT_EXCEEDED` with the exact count |
| The conversation fits, but leaves little space | It is accepted. The ending is `length` when the context is full |
| The answer is complete | `completed` holds the engine's own counts: `getTokenCount()` for the whole context, and its counts of read and written tokens. A missing count is left out, never estimated. The server never reads the count during an answer, because that call stops the stream |

## When the server runs in the foreground

A foreground service shows a notification, and Android does not freeze it.

| Case | Rule |
|---|---|
| A request starts | The server becomes a foreground service of the type `specialUse`, and stops 60 s after the last request |
| Android refuses, for example because the client is in the background | The request continues as a bound service, with the priority of the client |
| No model, no connected app, no download | The process ends |

## Control interface

`INimbusControl` is AIDL in `ai-runtime`. The service is not exported, and each method checks the user ID.

| Method | Use |
|---|---|
| `void command(String json, ParcelFileDescriptor file)` | One command. `file` is only for `import_model` |
| `void watch(INimbusStateCallback callback)` | Sends the state at once, and after each change, at most 4 times in a second |

| `action` | Other fields |
|---|---|
| `grant`, `revoke` | `package`, `uid`, `key`, `permissions` |
| `load_model`, `unload_model` | `model_id` |
| `set_default_model`, `delete_model` | `model_id` |
| `download_model`, `cancel_download` | `model_id` |
| `import_model` | `name`, and the open file |
| `set_setting` | `key`, `value` |

| State field | Content |
|---|---|
| `model` | ID, name, loaded, backend, chosen, and the reason of the last unload |
| `models` | Installed models with size, and `checked` or `not checked` |
| `download` | Model, bytes, total, state |
| `running`, `waiting` | App, start time, number |
| `recent` | The last 50 requests: app, time, tokens, duration, ending. In memory only, without content |
| `apps` | Grants |
| `settings`, `problem` | The settings record, and one error with its code |

A refused command gives a `problem` in the state. The screen never reads a file of the server.

## Settings and data from 1.x

The server reads the 1.x files once, writes its own record, and leaves the old files until the full 2.0.

| 2.0 setting | Values | Default | From 1.x |
|---|---|---|---|
| `default_model` | An installed chat model | E4B on every phone | `active_id` |
| `context_tokens` | 4,096, 8,192, 16,384 | 8,192 | `context`, raised to the next value |
| `idle_minutes` | 0 (never) to 240 | 5 | `idle_unload_minutes`. If `keep_warm` is off: 1 |
| `backend` | `AUTO`, `GPU`, `CPU` | `AUTO` | `backend` |
| `mtp` | On, off | On | `mtp` |
| `try_it_instructions` | Text | The 1.x text | `system_prompt` |

| 1.x data | In 2.0 |
|---|---|
| Sampling, output limit, reasoning, schema | Leave Settings. The client sends them |
| Limits for sessions, queue, attachments and time | Leave Settings. They are fixed in [API.md](API.md#request) |
| Colours and theme | Stay with the screen |
| Access grants | Kept, also with an expired token. `VISION` becomes `IMAGES`, `SESSIONS` goes away |
| The key of a grant | 1.x stored one digest of all current keys. It must be equal to the current keys of the app, or, for an app with one key, to an entry in its key history on Android 9 and later |
| Model files | Stay where they are on Android 11 and later. On older versions they move to private storage, one at a time, if there is space |

## What 2.0 removes from 1.x

| 1.x component | Instead |
|---|---|
| HTTP (`EndpointService`), its tokens and `REQUEST_ACCESS` | The Binder contract and the Allow screen |
| `WakeService` | Binding starts the server |
| Binder protocol 3 (`InferenceService`) | The Binder contract |
| Chats that the server keeps and shortens | The client sends the whole conversation |

## Downloads

Android's download manager reports a finished download to a receiver in the server process. The server also looks for a finished download at each start. So the screen does not have to stay open.

## Open points

| Point | Why it is open | Needed |
|---|---|---|
| Memory need of E4B with 4K and 16K | Only 8K was measured in the app. Until then, 4K uses the value of 8K | Slice 4 measures each one, plus a margin |
| Memory need of an imported model | Not known. Provisional: 1.6 times its file size, from E4B | Slice 4 |
| Stop a load or the reading of a long chat | Not known if LiteRT-LM can do it. Until then the next request waits | Slice 2 tests it |
| Foreground service when the client is hidden | Android 12 and later can refuse it | Slice 0 tests it |
| Delay of the picture process | Not measured | Slice 3 |
| Control marks in client text, and the rebuild of a long chat | Tested only with a smaller model | Slice 3 repeats both with E4B |

## Decisions

| ADR | Decision |
|---|---|
| [0001](adr/0001-two-processes.md) | The screen and the server run in two processes |
| [0002](adr/0002-binder-and-sdk.md) | Apps connect through Binder with an SDK |
| [0003](adr/0003-client-owns-the-conversation.md) | The client sends the whole conversation |
| [0004](adr/0004-one-live-chat.md) | The engine holds one live chat |
| [0005](adr/0005-gpu-and-e4b.md) | The GPU runs every model, and E4B is the default |
| [0006](adr/0006-refuse-when-memory-is-short.md) | A load that does not fit is refused |
| [0007](adr/0007-engine-checks-the-length.md) | The engine checks the length of a conversation, and only its counts are used |
| [0008](adr/0008-isolated-picture-decoder.md) | Pictures are decoded in an isolated process |

The threats and their controls are in [SECURITY.md](SECURITY.md).

## Model call contract

| Field | Content |
|---|---|
| Input | `chat_turns`: instructions, tools and turns of one request, with control marks broken up |
| Token budget | See [Token count and context](#token-count-and-context) |
| Output | Text, tool calls, or JSON that LiteRT-LM keeps to the schema. A complete schema reply is checked again before `stop` |
| Quality | Facts found in a 3,549-token chat ≥ 11 of 12. Tool calls, schema replies and pictures get a threshold when their dataset has run on 1.3 |
| Fallback | The GPU returns an error: the CPU at once. The server process crashed in the engine: the CPU after the next start. An app update, a model change or a phone update gives the GPU a new try. Schema not kept: `ENGINE_FAILED` |

## What the server reports

| Signal | Part | Where |
|---|---|---|
| Request ID, app, ending, error code, duration, tokens | `gate` | Log and the screen, never with content |
| Waiting requests and waiting time | `queue` | Log and the screen |
| Load time, unload reason, free memory at each load | `lifecycle` | Log and the screen |
| Backend, first text, tokens in a second | `engine` | Log and the screen |

## Test strategy

| Level | Proves | Runs |
|---|---|---|
| Unit tests | Queue order, limits, sizes, endings, grants, control marks | On each change, without a phone |
| Contract tests | Each event, ending and error code, SDK against server and an older SDK against a newer server | On each change, with a test engine |
| Phone tests | Processes, Binder, memory, unload, kills, two apps at once | Nimbus AI Dev and the sample client, before each beta |
| Quality set | Recall, tool calls, schema replies, pictures | On the phone, before each beta |
| Battery | NFR-001 and NFR-003 | On the phone, before 2.0 |

| Risk | First proof |
|---|---|
| The server does not stay alive while the client is visible (NFR-009) | Slice 0, with the sample client for 30 minutes |
| A request ends twice, or never | Slice 0: a test for each ending, and a kill at each step |
| One app reads content of another app | Slice 1: two sample clients with the same `conversation_key` |
| E4B does not reach 45 tokens for each mAh for 10 minutes | Slice 6 |

## Build order

`server/` and `ui/` are packages in `ai-runtime`. `sdk/`, `sdk-testing/` and `sample/` are new modules. The slices run one after the other, because 1.3 holds queue, chats, engine, idle time and memory in one file, `RuntimeEngine.kt`.

| Order | Slice | Owns | Proves |
|---|---|---|---|
| 0 | Walking skeleton: AIDL, SDK interface, control interface, `RuntimeEngine.kt` split into the parts, the server process, HTTP and protocol 3 removed. A sample app gets a streamed answer | `ai-contract/`, `sdk/`, `sample/`, manifest, Gradle files, all part interfaces | US-005, US-007, US-009, NFR-018, NFR-004, NFR-008, NFR-009, NFR-010 |
| 1 | Access: Allow screen, grants and 1.x grants, removal, limits, crash marks | `server/gate/`, `ui/access/` | US-006, US-015, AC-008.6, AC-010.5, AC-010.7, AC-010.8, NFR-012 |
| 2 | Queue: turns, priority, time limit, cancel, both lanes | `server/queue/`, `server/embed/` | US-010, US-013 |
| 3 | Conversation: live chat, rebuild, tools, schema, pictures, audio | `server/conversation/`, `server/engine/`, `server/pictures/` | US-001, US-004, US-008, NFR-005, NFR-014 |
| 4 | Lifecycle, settings, models, downloads | `server/lifecycle/`, `server/control/` | US-002, US-003, US-011, NFR-002, NFR-006, NFR-007 |
| 5 | Screens: Home, Models, Apps, Settings, Try it | `ui/` | US-014, BASE-10 |
| 6 | Quality and documents: test sets with thresholds from 1.3, SDK test double, integration guide, runbook, pinned release steps, full phone and battery tests | `sdk-testing/`, `bench/`, `docs/`, `.github/` | US-012, NFR-001, NFR-003, NFR-011, NFR-013, NFR-015 to NFR-017, AI-10, AI-11, BASE-09 |

The 2.0 beta needs all slices. Each slice also brings the tests of its threats in [SECURITY.md](SECURITY.md).

## Evidence

| Spike | Result | Open |
|---|---|---|
| [binder-alive](../.spikes/binder-alive/README.md) | A stopped server started 40 of 40 times with autostart off | 30 minutes with a separate client app |
| [chat-rebuild](../.spikes/chat-rebuild/README.md) | Passed | — |
| [server-process](../.spikes/server-process/README.md) | Passed, 10 of 10 crashes | — |
| [control-marks](../.spikes/control-marks/README.md) | Failed: marks in client text become control tokens. Breaking them up works, 11 of 11 | — |
| [gpu-budget](../.spikes/gpu-budget/README.md) | E4B failed the first targets, which were made for a smaller model. It has its own in NFR-003, NFR-006 and NFR-007 | E4B: a 10-minute run, the idle current, and more than one cold start |
| [context-limit](../.spikes/context-limit/README.md) | Passed | Pictures, a live chat that becomes too long, 8K of context |
