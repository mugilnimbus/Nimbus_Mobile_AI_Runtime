# Nimbus AI

**How can an Android app use a language model when its data must never leave the phone?**

Nimbus AI is an Android app that runs language models on the phone and serves them to other apps as a local endpoint. Prompts, attachments and responses stay on the device.

How it works: Nimbus AI loads one model with LiteRT-LM and keeps an isolated session for each calling app. Apps connect through an OpenAI-compatible endpoint on `127.0.0.1` after the user allows them, or through a Binder interface if they share Nimbus AI's signing key.

## Install

1. On the phone, open the [latest release](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases/latest) and download `nimbus-ai-<version>.apk`.
2. Open the file and allow the install when Android asks.
3. Open Nimbus AI, go to **Models**, and download Gemma 4 E2B (2.4 GB).
4. To let another app use the model, turn the endpoint on in **Apps**. The app asks you once on an Allow screen.

An update installs over the old version and keeps the models. A debug build from source has a different key: Android refuses to update it with a release APK, and uninstalling it deletes the downloaded models.

## What it does

- Download a supported model, with a pinned revision and a SHA-256 check, or import a local model file.
- Chat with the model in the Nimbus AI app, with text, image or audio input when the model supports it.
- Serve any app through an OpenAI-compatible endpoint, after the user allows that app on a consent screen.
- Serve same-signature apps through a Binder session API: open a session, send messages, stream ordered events, cancel, close.
- Keep each client's sessions separate by Android user ID (UID), so two apps cannot read or close each other's sessions.
- Report status, token counts and generation time to the client.

Nimbus AI runs inference only. It never executes a client's tools and has no access to a client's data.

## Status

| Item | State |
|---|---|
| Version | 1.2.0 |
| Supported models | Gemma 4 E2B and E4B (LiteRT-LM, GPU or CPU); Gemma 4 E2B text on the Snapdragon NPU with the NPU pack; EmbeddingGemma 2 |
| Client apps | Any app the user allows (local endpoint); apps signed with the same certificate (Binder) |
| First client | [Venusta](https://github.com/mugilnimbus/Venusta) |

**Planned:** a published client SDK.

## Requirements

- Android 8.1 or later.
- Enough free memory and storage for the chosen model.

## Local endpoint

Turn the endpoint on in the **Apps** tab. An app asks for access with the intent `com.nimbus.ai.action.REQUEST_ACCESS`; the user sees an Allow screen, and the app gets a token that lasts 24 hours.

```python
from openai import OpenAI
client = OpenAI(base_url="http://127.0.0.1:8765/v1", api_key="nrt_...")
client.chat.completions.create(model="gemma-4-e2b-it", messages=[{"role": "user", "content": "Hello"}])
```

Apps never choose the model. Nimbus AI ignores the `model` field and answers with the model you chose:

| You do in the Models tab | Which model answers apps |
|---|---|
| Nothing loaded | The **Default** model; it loads on the next request |
| **Load** a model | That model, until you unload it or it unloads after the idle time in Settings |
| **Unload** | The default model again |

Only one model is in memory at a time. An app reads which model answers, and whether it is loaded, from `GET /v1/nimbus/status`.

| Path | Does |
|---|---|
| `GET /v1/models` | Lists the model that answers now, and the embedding model |
| `POST /v1/responses` | OpenAI Responses API: native tool calls, `previous_response_id`, JSON-schema replies, streaming |
| `DELETE /v1/responses/{id}` | Closes the chat that a response belongs to |
| `POST /v1/chat/completions` | Chat, with streaming, image and audio parts |
| `POST /v1/nimbus/sessions` | Opens a session that keeps its context on the phone |
| `GET /v1/nimbus/status` | The model that answers: `modelId`, `model`, `loaded`, `backend`, `isDefaultModel`, `capabilities`, `contextTokens`, `contextWindow` |
| `POST /v1/embeddings` | Text embeddings for search and RAG; install EmbeddingGemma 2 in the Models tab first |

For search, embed documents with the prefix `title: none | text: ` and queries with `task: search result | query: `, as the EmbeddingGemma model card recommends. Vectors are normalized, so the dot product is the cosine similarity. `dimensions` may be 128, 256, 512 or 768.

The endpoint listens only on `127.0.0.1`, refuses web pages, and stores only a hash of each token. The design and security checks are in [ENDPOINT_DESIGN.md](docs/project/ENDPOINT_DESIGN.md).

## Binder API

The Binder interface is in `ai-contract/`. Its package is `com.nimbus.mobile:nimbus-ai-contract`.

| Method | Does |
|---|---|
| `getStatusJson` | Returns the protocol version, model, capabilities and metrics |
| `openSession` | Opens a session with a system prompt and sampling limits |
| `getSessionStatusJson` | Returns the state of one session |
| `sendMessage` | Sends a user or tool message and streams events to a callback |
| `cancelSessionRequest` | Cancels a running request |
| `closeSession` | Closes a session and frees it |

The full protocol, session rules and limits are in [AI_RUNTIME.md](docs/AI_RUNTIME.md).

## Results

All results come from one phone. Method, every run, and the commands to reproduce them: [bench/results/](bench/results/).

### Test device

| Part | Specification |
|---|---|
| Phone | Xiaomi 15 Ultra, global model 25010PN30G |
| Chipset | Qualcomm Snapdragon 8 Elite (SM8750), 3 nm |
| CPU | 8 Oryon cores: 2 at 4.32 GHz, 6 at 3.53 GHz |
| GPU | Adreno 830 |
| NPU | Qualcomm Hexagon |
| RAM | 16 GB LPDDR5X, 8,533 Mbps (15.5 GB visible to Android) |
| Storage | 512 GB UFS 4.1 |
| Battery | 5,410 mAh rated, silicon-carbon; 4,842 mAh learned capacity on this phone |
| Software | Android 17, Xiaomi HyperOS 4.0, Linux kernel 6.6 |

### Battery: tokens from one charge

Runtime 1.1.3 · Gemma 4 E2B · chat answers back to back for 10 minutes · phone unplugged, screen on

| Backend | Output tokens per 5,000 mAh | Above idle only | Speed after 10 min |
|---|---|---|---|
| NPU (the default for text) | about 400,000 | about 445,000 | 34 tok/s (from 44) |
| GPU | about 518,000 | about 561,000 | 61 tok/s (from 63) |

"Above idle only" subtracts what the phone draws with the screen on and no model loaded (160 mA), so it counts only the model's share of the battery.

| State | Average current | Battery per hour |
|---|---|---|
| No model loaded | 160 mA | 3.3 % |
| Model loaded on the GPU, no requests | 190 mA | 4.0 % |
| Model loaded on the NPU, no requests | 306 mA | 6.3 % |
| Chat without pause on the NPU | 1,612 mA | 33 % |
| Chat without pause on the GPU | 2,087 mA | 43 % |

**Known issue:** a loaded NPU model draws about 146 mA with no requests, five times the GPU's idle cost. Nimbus AI unloads it after 10 idle minutes, or 2 minutes in Battery saver.

### Against runtime 1.0.0

Same phone, same benchmark app and inputs, phone unplugged. 1.0.0 ran text on the GPU; 1.1.3 runs text on the NPU by default.

| Workload | 1.0.0 first token | 1.1.3 first token (default) | 1.1.3 first token (GPU) | 1.0.0 decode tok/s | 1.1.3 decode tok/s (GPU) |
|---|---|---|---|---|---|
| Finance assistant (1,459-token prompt) | 725 ms | **51 ms** (NPU) | 726 ms | 47 | **65** |
| Chat | 157 ms | **54 ms** (NPU) | 139 ms | 48 | **63** |
| Follow-up in an open session | 211 ms | **55 ms** (NPU) | 131 ms | 99 | 97 |
| Image question | 995 ms | **808 ms** (GPU) | — | 61 | 70 |
| Audio question | **668 ms** | 1,485 ms (GPU) | — | 51 | 52 |
| Cold start (model not loaded) | 4.4 s | **3.6 s** (NPU) | — | 45 | — |

| Measure | 1.0.0 | 1.1.3 |
|---|---|---|
| Peak runtime memory | 995 MB | 1,045 MB in the default mix (NPU text, GPU image and audio); 910 MB GPU only |
| Battery drain while idle | Not measured | Measured, table above |
| Sustained use for 10 minutes | Not measured | Measured, table above |

Between the two versions the GPU engine moved from LiteRT-LM 0.16.1 to 0.21.0, and the NPU path was added. Audio's first token is slower than in 1.0.0.

### Tests

Fresh clone, empty Gradle cache, strict dependency verification: 64 unit tests pass, 0 fail, 0 skipped; the release and benchmark builds succeed.

| Test suite | Tests |
|---|---|
| Session protocol | 11 |
| Model contract | 10 |
| Chat presentation | 8 |
| NPU backend | 8 |
| Gemma 4 tool calls | 7 |
| JSON schema grammar | 6 |
| Model adoption after a reinstall | 6 |
| Endpoint security | 5 |
| Embedding input | 3 |

## Development

| Folder | Holds |
|---|---|
| `ai-runtime/` | Nimbus AI Android app (`com.nimbus.ai.runtime`) |
| `ai-contract/` | The AIDL client contract library |
| `bench/` | Benchmark app and script; see [bench/README.md](bench/README.md) |
| `docs/` | Protocol, product intent, architecture and decisions |

Requirements: JDK 17 and Android SDK Platform 35. Get the code with `git clone https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime.git`.

| Task | Command |
|---|---|
| Unit tests | `./gradlew :ai-runtime:testDebugUnitTest --dependency-verification=strict` |
| Publish the contract to the `.packages` folder beside this repository | `./gradlew :ai-contract:publishReleasePublicationToNimbusContractRepository` |
| Build the debug APK (Linux or macOS) | `./gradlew :ai-runtime:assembleDebug`, then `adb install -r ai-runtime/build/outputs/apk/debug/ai-runtime-debug.apk` |
| Build the APK (Windows helper) | `scripts\build-apk.ps1 -NoVersionBump` |
| Dev app, installed beside the released app | `./gradlew :ai-runtime:assembleDebug -Pdev` builds Nimbus AI Dev (`com.nimbus.ai.runtime.dev`, port 8766). It keeps its own models and serves [Venusta Dev](https://github.com/mugilnimbus/Venusta/blob/main/docs/DEVELOPMENT.md#dev-app) |
| Check a release APK: its engine libraries, size and package name | `scripts/check-apk.sh <file.apk>` |
| Beta | After the dev app passes its checks, set `versionName` to a beta version, such as `1.2.1-beta.1`, raise `versionCode`, describe the changes under Unreleased in `CHANGELOG.md`, then push the tag `v<version>`. The release workflow publishes a pre-release |
| Release | Set `versionName` in `ai-runtime/build.gradle.kts`, add its section to `CHANGELOG.md`, then push the tag `v<version>`. The release workflow builds the signed APK and creates the GitHub Release |

Without `-NoVersionBump`, the helper advances the patch version and version code. It writes APKs to the ignored `var/dist/` folder. Set `NIMBUS_CONTRACT_REPOSITORY` to publish the contract to another local folder.

## Credits

| Used | For | License |
|---|---|---|
| LiteRT-LM | On-device inference engine | Apache-2.0 |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) | The NPU engine on the Snapdragon 8 Elite, built with two [patches](ai-runtime/native/patches/) | MIT ([notices](ai-runtime/src/main/assets/licenses/llama.cpp.txt)) |
| Qualcomm GenieX | The NPU engine on other Snapdragon chips | BSD-3-Clause and Qualcomm Terms of Use |
| Gemma 4 E2B | Supported model, downloaded by the user | Gemma Terms of Use |
| Kotlin, Jetpack Compose | Android app | Apache-2.0 |

## License

[Apache-2.0](LICENSE). Models keep their own licenses.
