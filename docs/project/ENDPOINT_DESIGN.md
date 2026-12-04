# Runtime endpoint design

Status: **Implemented** in runtime 1.0.0, except where a row says Planned.

| Check on the reference phone | Result |
|---|---|
| No token, wrong token | 401 |
| Browser `Origin` header, foreign `Host` | 403 |
| `GET /v1/models` | 200 |
| `POST /v1/chat/completions` with earlier turns | 200, used the earlier turns |
| Streaming (SSE) | 200, chunks then `[DONE]` |
| Image part (`data:image/png;base64`) | 200, correct answer |
| `/v1/nimbus/sessions` open, two turns, delete | Context kept between turns |
| OpenAI Python SDK 1.109.1 | `models.list`, `chat.completions.create`, streaming work unchanged |
| LocalSocket with a token from another app | 403 `wrong_app` |
| `POST /v1/embeddings` | 501 until an embedding model is added (Planned) |

The runtime serves any app on the phone through one API. That API is the same API that cloud and desktop LLM servers use. An app changes only the base URL and the token to move between the phone, a private server and a cloud provider.

```text
 App ──(1) consent intent──▶ Runtime "Allow access?" screen ──▶ token for that app
 App ──(2) HTTPS-style call─▶ http://127.0.0.1:8765/v1/...  Authorization: Bearer nrt_...
 App ──(2') same calls─────▶ LocalSocket "nimbus-runtime"   (the runtime also checks the caller's UID)
 App ──(2'') legacy────────▶ Binder contract v3 (same-signature apps, kept working)
```

## Decisions

| # | Decision | Reason |
|---|---|---|
| 1 | **API:** OpenAI-compatible `/v1` (chat completions, models, embeddings), plus Nimbus extensions under `/v1/nimbus/` | Existing SDKs (OpenAI, LangChain, LlamaIndex, Flutter and React Native clients) work without change; local, private server and cloud share one client |
| 2 | **Transport:** HTTP on `127.0.0.1` for compatibility, and the same HTTP over an Android `LocalSocket` for the strongest identity check | On TCP loopback the runtime cannot see which app connects, so the token is the identity. On a `LocalSocket` the runtime also reads the caller's UID |
| 3 | **Access:** an app gets a token only after the user approves it on a runtime screen | The user decides which app may use the model, with which inputs and limits |
| 4 | **Binder contract v3 stays** | Finance and other same-signature apps keep working; it remains the lowest-overhead path |
| 5 | **One scheduler for all transports** | HTTP, socket and Binder requests share one queue, one engine and the same limits |

## Access and tokens

1. The app starts the runtime's `com.nimbus.ai.action.REQUEST_ACCESS` intent. The request names the scopes and a reason.
2. The runtime reads the calling package from the intent result channel and its signing certificate.
3. The runtime shows "Allow *App* to use the on-device model?" with the scopes in plain words.
4. If the user allows it, the runtime returns a token to that app only.
5. The app sends `Authorization: Bearer <token>` on each request.

| Property | Value |
|---|---|
| Token format | `nrt_` + 256 random bits, base64url |
| Stored by the runtime | SHA-256 hash only, with package name and certificate digest |
| Lifetime | Access token 24 h; renewed through the intent or the Binder call, where the runtime verifies the app |
| Revocation | Apps screen; uninstalling the app revokes its tokens |
| Scopes | `chat`, `vision`, `audio`, `embeddings`, `sessions`, `tools` |
| Limits per app | Requests per minute, tokens per day, maximum context, priority (foreground or background) |

## HTTP API

| Method and path | Purpose | Compatible with |
|---|---|---|
| `GET /v1/models` | Installed models and their capabilities | OpenAI |
| `POST /v1/chat/completions` | Chat, streaming with server-sent events (SSE), tool calls, image and audio content parts | OpenAI |
| `POST /v1/embeddings` | Vectors for personal RAG (retrieval-augmented generation) | OpenAI |
| `POST /v1/nimbus/sessions` | Open a session that keeps its context on the device, so later turns skip re-reading the history | Nimbus |
| `POST /v1/nimbus/sessions/{id}/messages` | Send one turn to a session (streaming) | Nimbus |
| `DELETE /v1/nimbus/sessions/{id}` | Close a session | Nimbus |
| `GET /v1/nimbus/status` | Ready state, backend, queue length, thermal state | Nimbus |
| Planned: `POST /v1/nimbus/collections/...` | On-device vector store for RAG: add, search, delete documents | Nimbus |

Errors use the OpenAI error shape: `{"error": {"type", "code", "message"}}`. HTTP status codes follow common practice: 401 bad token, 403 missing scope, 429 limit reached, 503 model not ready or phone too hot.

## Threats and controls

| Threat | Control |
|---|---|
| A web page in the phone's browser calls `127.0.0.1` | Reject any request with an `Origin` header, and any `Host` other than `127.0.0.1` or `localhost` (DNS rebinding) |
| Another device on Wi-Fi calls the port | Bind to `127.0.0.1` only, never to `0.0.0.0` |
| An app steals another app's token | Tokens live in each app's private storage; they are short-lived; the `LocalSocket` path also checks the UID |
| An app reads another app's sessions | Every session belongs to one token and one package; other callers get 404 |
| An app uses the model all day and drains the battery | Per-app limits, background priority, thermal policy, usage shown on the Apps screen |
| A port scan finds the runtime | The server runs only while at least one app has a grant and the user has turned the endpoint on |
| Prompts or answers leak into logs | No request or response text is logged; only counts and timings |

## Server lifecycle on the phone

| State | Behaviour |
|---|---|
| Endpoint off | No socket is open |
| On, idle | Socket open; model not loaded; no foreground service |
| Request arrives | Foreground service starts, model loads, request runs |
| Idle for N minutes | Model unloads; the service stops; the socket stays open |

## Scheduler (needed by every transport)

**Implemented:** one engine per model widens to the union of the open sessions' capabilities and their largest context. Sessions keep their history across the reload. Tested on the reference phone with Finance (text) and the bench app (vision) at the same time.

| Rule | Behaviour |
|---|---|
| One engine, superset profile | Implemented: the engine widens when a session needs more; it never refuses a session for its profile |
| Context per session | Each session keeps its own context limit inside the engine maximum |
| Queue | Foreground before background; one request at a time in the engine |
| Fairness | No app gets more than its share while others wait |

## Future paths this design keeps open

| Future need | How it fits |
|---|---|
| Personal RAG app | `/v1/embeddings` plus the planned collections API, all on the device |
| Several models (small fast, larger smart) | `model` field in each request; `/v1/models` lists them |
| Hybrid routing | Planned: the runtime forwards a request to the user's private server when the phone is hot or the model is too small, with the same API |
| Apps on other platforms (Flutter, React Native, web views in apps) | They use plain HTTP and an OpenAI client |

## Slice

This becomes slice 6 in [RUNTIME_PLAN.md](RUNTIME_PLAN.md), after the scheduler work in slices 2 and 3.
