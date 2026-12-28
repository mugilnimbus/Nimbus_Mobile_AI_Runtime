# Requirements

Nimbus AI · 2.0 baseline · **Status: approved. Implemented in 2.0.0-beta.3**

Nimbus AI is a private LLM server for Android. It runs one model on the phone's GPU and answers apps that the person allows. Apps connect through Binder, Android's built-in channel between apps. The client contract is in [API.md](API.md).

## Scope

| In scope | Out of scope |
|---|---|
| Nimbus AI, its client contract, its Kotlin SDK (client library), a sample client, integration documents | Changes to any client app. Each client team moves its own app |
| Text, image and audio input, tool calls, schema replies, embeddings | Running tools. The client runs its own tools and owns its data |
| Gemma 4 E4B on the GPU, with the CPU as fallback. Gemma 4 E2B stays as an optional download without tests or targets | NPU, cloud models, two chat models in memory, answers in parallel |
| Binder | HTTP |

## Users

| User type | Needs to do | Needs to see |
|---|---|---|
| Phone owner | Choose a model, allow or remove apps, free memory | What runs, for which app, and what it costs |
| App developer | Send a conversation and show the answer | A stable contract, clear errors, a sample |
| Client app | Get one clear ending for each request, also after a failure | Status, limits, model abilities |

## User stories

| ID | Story | Priority | Release |
|---|---|---|---|
| US-001 | As a phone owner, I want text, images and audio to run on one engine, so that a chat never moves between engines | Must | 1.3 |
| US-002 | As a phone owner, I want an idle model to leave memory after every kind of request, so that it does not drain the battery | Must | 1.3 |
| US-003 | As a phone owner, I want Nimbus AI to act before memory runs out, so that Android does not kill it | Must | 1.3 |
| US-004 | As an app developer, I want to know why an answer ended, so that I never use a cut-off answer as a complete one | Must | 1.3 |
| US-005 | As an app developer, I want to connect with an SDK, so that my app does not handle ports, tokens or wake-ups | Must | 2.0 beta |
| US-006 | As a phone owner, I want to allow each app once and remove it at any time, so that I control who uses the model | Must | 2.0 beta |
| US-007 | As an app developer, I want to send the whole conversation with each request, so that a restart of Nimbus AI loses nothing | Must | 2.0 beta |
| US-008 | As an app developer, I want streamed text, images, audio, tool calls and schema replies, so that one contract covers my features | Must | 2.0 beta |
| US-009 | As an app developer, I want one ending and a stable error code for each request, so that my app can recover | Must | 2.0 beta |
| US-010 | As a phone owner, I want one app not to block the others, so that every allowed app gets an answer | Must | 2.0 beta |
| US-011 | As a phone owner, I want to change settings and models at any time, so that an open app never locks me out | Must | 2.0 beta |
| US-012 | As an app developer, I want an integration guide, a sample and a test double, so that I can build without the Nimbus AI source | Must | 2.0 beta |
| US-013 | As an app developer, I want vectors of texts, pictures, sounds and videos, so that my app can search on the phone | Should | 2.0 beta |
| US-014 | As a phone owner, I want to try the model inside Nimbus AI, so that I can check it before I allow an app | Should | 2.0 beta |
| US-015 | As a phone owner, I want an app that I allowed in 1.x to stay allowed, so that I am not asked again | Should | 2.0 beta |
| US-016 | As an app developer, I want to count tokens before I send, so that I can fit the context | Could | Later |
| US-017 | As a developer, I want HTTP access for scripts | Won't | — |

## Acceptance criteria

| ID | Story | Given | When | Then |
|---|---|---|---|---|
| AC-001.1 | US-001 | An image question was answered | The person asks a text question about the image | The answer uses the image |
| AC-001.2 | US-001 | A release APK | Its files are listed | It holds no NPU library, and the catalog has no NPU pack |
| AC-001.3 | US-001 | An NPU pack is installed from 1.x | The person opens Models after the update | Nimbus AI offers to delete the pack and shows its size. It deletes nothing without a yes |
| AC-002.1 | US-002 | A model is loaded and the idle time is 5 minutes | A request completes, fails, is refused or is cancelled, and no other request comes | The model unloads 5 minutes later, within 10 s. This includes a model that the person loaded by hand |
| AC-002.2 | US-002 | The model is loaded for an app | The last connected app unbinds or dies, and none returns for 60 s | The model unloads within 10 s more. A model that the person loaded by hand waits for the 5 minutes |
| AC-003.1 | US-003 | Available memory (`MemoryInfo.availMem`) is below the measured need of the model at its context size | A request needs a load | The request fails with `NOT_ENOUGH_MEMORY`, and the process stays alive |
| AC-003.2 | US-003 | A model is loaded and idle, on each supported Android version | A test app takes memory until available memory has fallen by 1 GB, or `MemoryInfo.lowMemory` is true | The model unloads within 15 s |
| AC-004.1 | US-004 | An output limit of 32 tokens | The model has more to say | The ending is `length`, not `stop` |
| AC-005.1 | US-005 | Nimbus AI is installed and not running | An allowed app sends a request | Android starts Nimbus AI and the answer arrives, with no screen shown |
| AC-005.2 | US-005 | Another app has the Nimbus AI package name but a different key | The SDK connects | The SDK refuses with `UNTRUSTED_SERVER` and sends no content |
| AC-005.5 | US-005 | Nimbus AI is replaced by an app with another key during a request | The SDK connects again | It refuses with `UNTRUSTED_SERVER` and sends no content |
| AC-005.3 | US-005 | The phone blocks background starts of Nimbus AI | An allowed app sends a request | The SDK reports `CANNOT_START` within 10 s, and does not wait without an end |
| AC-005.4 | US-005 | An answer is running, and the client app has a foreground service | The person leaves the client app for 5 minutes | The answer continues and completes |
| AC-006.1 | US-006 | An app has no access | It sends a request | It fails with `ACCESS_REQUIRED`, and no model loads |
| AC-006.2 | US-006 | An app has a request that is being sent, waits, or runs, in either lane | The person removes its access | The request ends within 2 s with `ACCESS_REQUIRED`, and its cache is deleted |
| AC-006.3 | US-006 | An app was allowed | It is reinstalled with a different key | It has no access. An update with a key rotation that Android accepts keeps the access |
| AC-006.4 | US-006 | Another window covers the Allow button, or a part of the Allow screen, or the screen opened less than 1 s ago | The person taps Allow | Nothing is allowed |
| AC-006.5 | US-006 | Any request for access | The Allow screen opens | It shows the app name, the package name from Android, each permission, and the app's reason marked as not checked |
| AC-006.6 | US-006 | An app shares its Android user ID with another package | It asks for access | It is refused with `UNSUPPORTED_CLIENT`, because Android cannot tell the two apart |
| AC-006.7 | US-006 | An app has `CHAT` and asks for `IMAGES` | The person refuses | The app keeps `CHAT` |
| AC-007.1 | US-007 | An app has a chat of 6 turns | Nimbus AI is killed, and the app sends turn 7 with the whole conversation | The answer uses facts from turn 1 |
| AC-007.2 | US-007 | A conversation is longer than the context | The app sends it | The answer comes. The model reads the instructions, the tools and the newest turns, and `leftOutTurns` is the exact number of turns that it did not read |
| AC-007.4 | US-007 | A chat has rolled two times | The app asks again | The model still follows the instructions of the app |
| AC-007.5 | US-007 | The person turned the rolling context off, or the newest question alone is too long | The app sends a conversation that does not fit | It fails with `CONTEXT_EXCEEDED` and the exact count |
| AC-007.6 | US-007 | A tool call is old | It is left out | Its result is left out too |
| AC-007.3 | US-007 | A chat with text, a picture and a tool call | An answer completes | `contextUsedTokens` is equal to the engine's own count, and no count is an estimate |
| AC-008.1 | US-008 | A request with two tools | The model calls a tool, and the app sends the result with the conversation | The final answer uses the result |
| AC-008.2 | US-008 | A request with a JSON schema | The ending is `stop` | The text is valid against the schema |
| AC-008.3 | US-008 | A request with an option that API.md does not list | It is sent | It fails with `UNSUPPORTED_OPTION`, and the error names the option |
| AC-008.4 | US-008 | A photo of 20 MB | It is sent through the SDK | It arrives. No Binder size error occurs |
| AC-008.5 | US-008 | Client text holds the model's own turn marks, in any field | The request runs | The marks have no control effect. The answer shows that they were read as text |
| AC-008.6 | US-008 | An image, audio or JSON that passes a limit in API.md, also with a false size in its header | It is sent | It fails with `INPUT_TOO_LARGE`, and the server process stays alive |
| AC-009.1 | US-009 | Any request through the SDK | It ends in any way, also by the death of the server | The client gets exactly one final event |
| AC-009.2 | US-009 | No reasoning, text or tool call has arrived yet | The server process is killed | The SDK reconnects and sends the request once more |
| AC-009.4 | US-009 | A client app is paused by Android during a long answer | It runs again before the time limit | It gets the whole answer and the final event |
| AC-009.3 | US-009 | Some reasoning, text or a tool call has arrived | The server process is killed | The SDK reports `SERVER_STOPPED` within 2 s and does not repeat the request |
| AC-010.1 | US-010 | App A has its maximum of requests waiting | App B sends one request with the same priority | App B is next after the running answer |
| AC-010.4 | US-010 | Interactive requests keep coming | A background request has waited 60 s | It is next after the running answer |
| AC-010.5 | US-010 | A client never closes its end of the request pipe | 10 s pass | The request fails with `INVALID_REQUEST`, and other apps are not delayed |
| AC-010.2 | US-010 | A request passes its time limit | The limit is reached | It ends with `TIMEOUT` within 2 s. The next request starts when the engine is free: a load or the reading of a chat may have to finish first |
| AC-010.3 | US-010 | The app of a running request dies | Android reports the death | Work on the request stops within 2 s, or when a load or the reading of a chat ends |
| AC-010.6 | US-010 | App A fills its places with embedding requests | App B sends one embedding request | App B is next after the running one |
| AC-010.7 | US-010 | An app starts 40 requests with 25 MB pictures at once | The server receives them | It reads at most 3, refuses the others with `BUSY`, and stays alive |
| AC-010.8 | US-010 | Two requests of app A crashed the engine in 10 minutes | App A and app B each send a request | App A gets `BUSY`. App B gets an answer |
| AC-011.1 | US-011 | Two apps are connected | The person changes a setting or removes a model that is not in use | The change is accepted |
| AC-011.3 | US-011 | Another model is loaded, and E4B fits only without it | The person selects E4B | The other model leaves memory first, and E4B loads |
| AC-011.4 | US-011 | A model file was changed after its download | A request needs the model | It fails with `NO_MODEL`, and the screen says why |
| AC-011.2 | US-011 | An answer is running | The person changes a setting that needs a reload | The change applies after the answer |
| AC-012.1 | US-012 | A new Android project and only the published files | A developer follows the guide | The project gets a streamed answer |
| AC-012.2 | US-012 | The SDK's test double | A client runs unit tests without a phone | It can produce every ending and every error code |
| AC-013.1 | US-013 | EmbeddingGemma 2 is installed | An app sends 64 texts | It gets 64 vectors in the same order |
| AC-013.2 | US-013 | Three photos are in the index | An app searches with the name of one of them | That photo comes first |
| AC-013.3 | US-013 | A recording of speech is in the index | An app searches with its words | The recording comes before the other sounds |
| AC-013.4 | US-013 | A video with sound | An app sends it with the SDK | It gets one vector |
| AC-013.5 | US-013 | An app has `EMBEDDINGS` but not `AUDIO` | It sends a sound | The request fails with `PERMISSION_MISSING` |
| AC-013.6 | US-013 | An answer is running | An app sends a picture for its index | Both end correctly |
| AC-014.1 | US-014 | The Try it screen | The person sends a message | The message goes through the same contract as an app's message |
| AC-014.2 | US-014 | An answer was stopped or failed | The person sends the next message | The model still knows the messages on the screen, except the ones that AC-014.3 leaves out |
| AC-014.3 | US-014 | A chat in Try it has no room for another answer | The person sends the next message | The answer comes. The model reads only the newest messages, and a line on the screen marks the ones that it no longer reads |
| AC-014.4 | US-014 | One message alone is longer than the context | The person sends it | The screen says that the message is too long, with both counts |
| AC-015.1 | US-015 | An app was allowed in 1.x, with the same key | It connects to 2.0 | It has the matching permissions from [API.md](API.md#move-from-1x), and no Allow screen opens |

## Non-functional requirements

Reference phone: Xiaomi 15 Ultra · Snapdragon 8 Elite · 16 GB RAM · Android 17 · Gemma 4 E4B on the GPU · 8K context. **Each target is provisional.** A spike (a small experiment) measures it, and the design baseline fixes it.

Method: battery off the charger, screen on at a fixed brightness, no other app in front, 3 runs, median reported. A battery value is the difference from a run without Nimbus AI, over at least 30 minutes. Latency uses 50 requests.

| ID | Category | Requirement | Target |
|---|---|---|---|
| NFR-001 | Battery | Extra current with a loaded, idle model | ≤ 40 mA |
| NFR-002 | Battery | Nimbus AI with no model loaded, no client, and no download | No running process of its own, no wake lock, no foreground service |
| NFR-003 | Battery | Output tokens per mAh, sustained for 10 minutes, idle current included. Prompt: explain compound interest in about 300 words | ≥ 45 |
| NFR-004 | Performance | Time that Binder and the queue add before the engine starts, with an idle server | p95 ≤ 30 ms |
| NFR-005 | Performance | First text for a follow-up, with 1,500 cached and at most 100 new tokens | p95 ≤ 400 ms |
| NFR-006 | Performance | First text when the model is not loaded | p95 ≤ 13 s |
| NFR-007 | Memory | Rise of the phone's total GPU memory from before the load to a full 8K chat | ≤ 5.5 GB |
| NFR-008 | Reliability | Requests answered after a forced kill of the server process, with no action by the person | 20 of 20 |
| NFR-009 | Reliability | Requests answered while the client is visible and Nimbus AI is in the background, over 30 minutes | 100% |
| NFR-010 | Reliability | An engine crash does not close the Nimbus AI screen | 10 of 10 |
| NFR-011 | Quality | Facts found in a 3,549-token chat | ≥ 11 of 12 |
| NFR-012 | Security | Every call checks the caller's identity from Android, never from the request | 100% of methods |
| NFR-013 | Privacy | Prompts, answers and attachments in logs, on disk after the request, or in backups. Method: send marked text and pictures, kill the server during a request, then search the logs and the app's folders | None |
| NFR-014 | Privacy | One app can read, cancel or detect the content of another app's request | Never. No cache is shared between apps, and `conversation_key` counts only inside one app |
| NFR-015 | Compatibility | A client built for API version 2 works with every 2.x server, and a newer SDK works with an older 2.x server | Contract tests pass in both directions |
| NFR-016 | Platform | Android version | 15 or later, arm64. Release tests cover the newest version |
| NFR-017 | Size | Release APK | ≤ 45 MB |
| NFR-018 | Data protection | Backup | None. Models can be downloaded again, and chats belong to the clients |

## Baseline requirements

Risk tier: 3, because Nimbus AI handles private data of other apps. Distribution: public.

| ID | Requirement |
|---|---|
| BASE-01 | Clear error messages with an error code |
| BASE-02 | Settings are checked at start. A bad value returns to its default, and the log says so |
| BASE-03 | Timeout on every external call |
| BASE-04 | App version, API version and model state in the status call |
| BASE-05 | Structured logs with the request ID |
| BASE-06 | Size, time and rate limits on inputs. The values are in [API.md](API.md#request) |
| BASE-07 | No secrets in code or logs |
| BASE-08 | Dependabot alerts enabled |
| BASE-09 | Troubleshooting table in the README, and a runbook |
| BASE-10 | Request count, errors and duration, shown on the phone |
| BASE-11 | The SDK repeats a request once, and only if nothing had arrived. For every other error it gives the client `retryable` and `retryAfterMs` |

## AI baseline

| ID | Requirement |
|---|---|
| AI-01 | Every model call goes through one gateway: the server's queue |
| AI-02 | Model and parameters are logged for each call, without content |
| AI-03 | Each answer reports the engine's exact token counts, never an estimate, and its tool calls |
| AI-04 | A schema reply that ends with `stop` is valid against its schema |
| AI-05 | Timeouts, one safe repeat, and the CPU as fallback |
| AI-06 | A token limit for each request |
| AI-07 | Control marks of the model inside client text stay text |
| AI-08 | Nimbus AI changes no client data |
| AI-09 | Traces hold no content |
| AI-10 | A golden dataset for recall, tool calls, schema replies and images |
| AI-11 | A release is blocked if a golden dataset score falls below its threshold: recall 11 of 12, tool calls 9 of 10, schema replies 8 of 8 valid and 7 of 8 with the right values, pictures 5 of 6 |

## Exceptions

| ID | Reason |
|---|---|
| BASE-10 | No remote metrics or alerts: nothing leaves the phone |
| AI-02 | The prompt version belongs to the client. Nimbus AI does not see it |

## Releases

| Release | Scope | Main risk to prove |
|---|---|---|
| 1.3 | Remove the NPU. Fix idle unloading, memory handling and endings, with the 1.x APIs | The GPU alone gives acceptable battery use |
| 2.0 beta | Binder contract, SDK, server process, new screens, sample, documents. The 1.x APIs are removed | The phone keeps the server alive, and a chat can be rebuilt quickly |
| 2.0 | The beta with its faults fixed | Client apps work with the contract |

## Decisions

| ID | Question | Decision |
|---|---|---|
| Q-1 | When are HTTP and Binder protocol 3 removed? A client that still uses them stops working | In the 2.0 beta |
| Q-2 | Where is the SDK published? | As files on each GitHub Release first. Maven Central later |
| Q-3 | How long does an idle model stay loaded? | 5 minutes (10 minutes in 1.x) |
| Q-4 | Is the risk tier 3? | Yes |
| Q-5 | Does "Won't" for HTTP (US-017) hold? Termux, scripts and OpenAI libraries then cannot connect | Yes |
