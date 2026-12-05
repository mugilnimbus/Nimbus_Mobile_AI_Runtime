# Nimbus AI

**How can an Android app use a language model when its data must never leave the phone?**

Nimbus AI is an Android app that runs language models on the phone and serves them to other apps as a local endpoint. Prompts, attachments and responses stay on the device.

How it works: Nimbus AI loads one model with LiteRT-LM and keeps an isolated session for each calling app. Apps connect through an OpenAI-compatible endpoint on `127.0.0.1` after the user allows them, or through a Binder interface if they share Nimbus AI's signing key.

```bash
git clone https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime.git
```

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
| Version | 1.0.0, debug-signed test build |
| Supported model | Gemma 4 E2B (LiteRT-LM) |
| Client apps | Any app the user allows (local endpoint); apps signed with the same certificate (Binder) |
| First client | [Venusta](https://github.com/mugilnimbus/Venusta) |

**Planned:** a published client SDK.

## Requirements

- Android 8.0 or later.
- Enough free memory and storage for the chosen model.

## Local endpoint

Turn the endpoint on in the **Apps** tab. An app asks for access with the intent `com.nimbus.ai.action.REQUEST_ACCESS`; the user sees an Allow screen, and the app gets a token that lasts 24 hours.

```python
from openai import OpenAI
client = OpenAI(base_url="http://127.0.0.1:8765/v1", api_key="nrt_...")
client.chat.completions.create(model="gemma-4-e2b-it", messages=[{"role": "user", "content": "Hello"}])
```

| Path | Does |
|---|---|
| `GET /v1/models` | Lists installed models |
| `POST /v1/chat/completions` | Chat, with streaming, image and audio parts |
| `POST /v1/nimbus/sessions` | Opens a session that keeps its context on the phone |
| `GET /v1/nimbus/status` | Ready state, backend and thermal state |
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

Snapdragon 8 Elite (SM8750) · 16 GB RAM · Android 17 · runtime 1.0.0 · Gemma 4 E2B · phone unplugged

| Workload | First token p50 | Whole answer p50 | Decode tok/s | Energy per answer |
|---|---|---|---|---|
| Finance assistant (1,459-token prompt) | 725 ms | 1.2 s | 47 | 0.67 mAh |
| Chat (228-token answer) | 157 ms | 4.9 s | 48 | 1.77 mAh |
| Follow-up in an open session | 211 ms | 0.5 s | 99 | 0.17 mAh |
| Image question | 995 ms | 1.4 s | 61 | 1.06 mAh |
| Audio question | 668 ms | 0.9 s | 51 | 0.56 mAh |
| Cold start (model not loaded) | 4.4 s | 4.9 s | 45 | 2.33 mAh |

Peak runtime memory: 995 MB. Against the first baseline, the Finance first token is 7.3× sooner and memory is 3.7× less. Method and all runs: [bench/results/](bench/results/).

## Development

| Folder | Holds |
|---|---|
| `ai-runtime/` | Nimbus AI Android app (`com.nimbus.ai.runtime`) |
| `ai-contract/` | The AIDL client contract library |
| `bench/` | Benchmark app and script; see [bench/README.md](bench/README.md) |
| `docs/` | Protocol, product intent, architecture and decisions |

Requirements: JDK 17 and Android SDK Platform 35.

| Task | Command |
|---|---|
| Unit tests | `./gradlew :ai-runtime:testDebugUnitTest --dependency-verification=strict` |
| Publish the contract to the `.packages` folder beside this repository | `./gradlew :ai-contract:publishReleasePublicationToNimbusContractRepository` |
| Build the debug APK (Linux or macOS) | `./gradlew :ai-runtime:assembleDebug`, then `adb install -r ai-runtime/build/outputs/apk/debug/ai-runtime-debug.apk` |
| Build the APK (Windows helper) | `scripts\build-apk.ps1 -NoVersionBump` |

Without `-NoVersionBump`, the helper advances the patch version and version code. It writes APKs to the ignored `var/dist/` folder. Set `NIMBUS_CONTRACT_REPOSITORY` to publish the contract to another local folder.

## Credits

| Used | For | License |
|---|---|---|
| LiteRT-LM | On-device inference engine | Apache-2.0 |
| Gemma 4 E2B | Supported model, downloaded by the user | Gemma Terms of Use |
| Kotlin, Jetpack Compose | Android app | Apache-2.0 |

## License

[Apache-2.0](LICENSE). Models keep their own licenses.
