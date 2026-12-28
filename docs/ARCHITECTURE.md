# Architecture

Nimbus AI · 2.0 · **Status: implemented in 2.0.0-beta.1.**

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
| `embed` | Platform | EmbeddingGemma 2: text and sound on the CPU, pictures on the GPU | Use the answer lane |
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
- Embeddings have their own lane, so a search does not wait for an answer.
- The search model loads its parts for pictures and sound only when a request needs them. They stay until the model leaves memory.
- One function ends a request. It sends the final event and starts the idle timer again.
- The server process ends 1 s after the last app and the screen have left, if no model is loaded and no download runs. The next request starts it again.
- A model file is checked against its checksum again if its size or its time changed.
- The client interface and the control interface are two services. Only Nimbus AI's own user ID can call the control interface.

## Token count and context

| Moment | Rule |
|---|---|
| Before the request | Output and reasoning together get at most half of the context. Reasoning is lowered first |
| The conversation and a full answer do not fit | `RollingContext` leaves out the oldest questions with their answers, tool calls and results. Instructions, tools and the newest question stay |
| How much leaves | Half of what can leave. The engine must read the rest again, so many turns leave at once |
| The next turn of the same chat | It starts at the same turn while it has room, so the engine reads only the new turns |
| The newest question alone is longer than the context, or rolling is off | The engine refuses it before it reads it. The client gets `CONTEXT_EXCEEDED` with the exact count |
| The answer is complete | `completed` holds the engine's own counts: `getTokenCount()` for the whole context, and its counts of read and written tokens. A missing count is left out, never estimated. The server never reads the count during an answer, because that call stops the stream |

LiteRT-LM has no function that counts a chat, but it counts one before it refuses it. The server uses that: it asks for the chat with a filler as long as the context, and subtracts the filler. So the count is exact, and nothing is read.

## When the server runs in the foreground

A foreground service shows a notification, and Android does not freeze it. HyperOS froze the server 4 s after its notification ended. A frozen process cannot unload its model.

| Case | Rule |
|---|---|
| A request starts | The server becomes a foreground service of the type `specialUse`. It stays one until the model has left memory |
| Android refuses, for example because the client is in the background | The request continues as a bound service, with the priority of the client. The model leaves memory right after the answer, because Android can freeze the process |
| No model, no connected app, no download | The process ends |

## Control interface

`INimbusControl` is AIDL in `ai-runtime`. The service is not exported, and each method checks the user ID.

| Method | Use |
|---|---|
| `void command(String json, ParcelFileDescriptor file)` | One command. `file` is only for `import_model` |
| `void watch(INimbusStateCallback callback)` | Sends the state at once, and after each change, at most 4 times in a second |
| `void unwatch(INimbusStateCallback callback)` | Stops the updates. The server counts a watching screen as a connected app |

| `action` | Other fields |
|---|---|
| `grant`, `revoke` | `package`, `uid`, `key`, `permissions` |
| `load_model`, `unload_model` | `model_id` |
| `set_default_model`, `delete_model` | `model_id` |
| `download_model`, `cancel_download` | `model_id` |
| `import_model` | `name`, and the open file |
| `set_setting` | `key`, `value` |
| `retry_gpu` | None. Forgets a GPU crash, so `AUTO` tries the GPU again |

| State field | Content |
|---|---|
| `engine` | The loaded or loading model, backend, load time, if the person loaded it by hand, and the reason of the last unload |
| `models`, `default` | Installed models with size and checksum, and the ID of the default model |
| `download` | Model, bytes, total, state |
| `file_work` | What an import or a checksum is doing now |
| `running`, `waiting` | App, start time, number |
| `recent` | The last 50 requests: app, time, tokens, duration, ending. Without content |
| `apps` | Grants |
| `gpu_blocked` | `AUTO` uses the CPU, because the GPU crashed the server before |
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
| `rolling_context` | On, off | On | New |
| `try_it_instructions` | Text | The 1.x text | `system_prompt` |

| 1.x data | In 2.0 |
|---|---|
| Sampling, output limit, reasoning, schema | Leave Settings. The client sends them |
| Limits for sessions, queue, attachments and time | Leave Settings. They are fixed in [API.md](API.md#request) |
| Colours and theme | Stay with the screen |
| Access grants | Kept, also with an expired token. `VISION` becomes `IMAGES`, `SESSIONS` goes away |
| The key of a grant | 1.x stored one digest of all current keys. It must be equal to the current keys of the app, or, for an app with one key, to an entry in its key history |
| Model files | Stay where they are |

## What 2.0 removes from 1.x

| 1.x component | Instead |
|---|---|
| HTTP (`EndpointService`), its tokens and `REQUEST_ACCESS` | The Binder contract and the Allow screen |
| The `WakeService` of 1.x as the way to start the server | Binding starts the server. A smaller one stays, only to wake a frozen app: [ADR 0009](adr/0009-wake-a-frozen-app.md) |
| Binder protocol 3 (`InferenceService`) | The Binder contract |
| Chats that the server keeps and shortens | The client sends the whole conversation |

## Downloads

Android's download manager reports a finished download to a receiver in the server process. The server also looks for a finished download at each start. So the screen does not have to stay open. HyperOS does not start a stopped app for this report unless its autostart is on; the next start of the server then installs the model.

## Open points

| Point | Why it is open | Needed |
|---|---|---|
| Memory need of an imported model | Not known. Provisional: 1.6 times its file size, from E4B | A measurement of the model that someone needs |
| Stop a load or the reading of a long chat | LiteRT-LM cannot do it. The request ends at once for its app, but the next one waits until the engine is free: up to 8 s with 8K of context | A later LiteRT-LM version |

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
| [0009](adr/0009-wake-a-frozen-app.md) | The SDK wakes a frozen Nimbus AI |
| [0010](adr/0010-rolling-context.md) | A chat that is too long goes on without its oldest turns |
| [0011](adr/0011-one-model-for-every-search.md) | One search model for text, pictures, sound and video |

The threats and their controls are in [SECURITY.md](SECURITY.md).

## Model call contract

| Field | Content |
|---|---|
| Input | `chat_turns`: instructions, tools and turns of one request, with control marks broken up |
| Token budget | See [Token count and context](#token-count-and-context) |
| Output | Text, tool calls, or JSON that LiteRT-LM keeps to the schema. A complete schema reply is checked again before `stop` |
| Quality | Facts found in a 3,549-token chat ≥ 11 of 12. The other thresholds are in [REQUIREMENTS.md](REQUIREMENTS.md), AI-11. The set is `bench/quality.py` |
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
| Contract tests | The server and the SDK read the same [example files](../ai-contract/fixtures/README.md) of each API version, so neither can break the other | On each change, without a phone |
| Phone tests | Processes, Binder, memory, unload, kills, two apps at once | Nimbus AI Dev and the sample client, before each beta |
| Quality set | Recall, tool calls, schema replies, pictures | On the phone, before each beta |
| Battery | NFR-001 and NFR-003 | On the phone, before 2.0 |

## Evidence

| Spike | Result | Open |
|---|---|---|
| [binder-alive](../.spikes/binder-alive/README.md) | A stopped server started 40 of 40 times with autostart off | 30 minutes with a separate client app |
| [chat-rebuild](../.spikes/chat-rebuild/README.md) | Passed | — |
| [server-process](../.spikes/server-process/README.md) | Passed, 10 of 10 crashes | — |
| [control-marks](../.spikes/control-marks/README.md) | Failed: marks in client text become control tokens. Breaking them up works, 11 of 11 | — |
| [gpu-budget](../.spikes/gpu-budget/README.md) | E4B failed the first targets, which were made for a smaller model. It has its own in NFR-003, NFR-006 and NFR-007 | E4B: a 10-minute run, the idle current, and more than one cold start |
| [context-limit](../.spikes/context-limit/README.md) | Passed | Pictures, a live chat that becomes too long, 8K of context |
