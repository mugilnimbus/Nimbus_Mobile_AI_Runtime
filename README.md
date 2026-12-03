# Nimbus Mobile AI Runtime

**How can an Android app use a language model when its data must never leave the phone?**

Nimbus Mobile AI Runtime is an Android app that runs language models on the phone and serves them to other apps as a local endpoint. Prompts, attachments and responses stay on the device.

How it works: the Runtime loads one model with LiteRT-LM and keeps an isolated session for each calling app. Client apps connect through a Binder interface, not a network port, so Android tells the Runtime exactly which app is calling.

```bash
git clone https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime.git
```

## What it does

- Download a supported model, with a pinned revision and a SHA-256 check, or import a local model file.
- Chat with the model in the Runtime app, with text, image or audio input when the model supports it.
- Serve client apps through a session API: open a session, send messages, stream ordered events, cancel, close.
- Keep each client's sessions separate by Android user ID (UID), so two apps cannot read or close each other's sessions.
- Report status, token counts and generation time to the client.

The Runtime runs inference only. It never executes a client's tools and has no access to a client's data.

## Status

| Item | State |
|---|---|
| Version | 1.0.0, debug-signed test build |
| Supported model | Gemma 4 E2B (LiteRT-LM) |
| Client apps | Apps signed with the same certificate (`signature` permission) |
| First client | [Nimbus Finance](https://github.com/mugilnimbus/Nimbus_Finance) |

**Planned:** an endpoint that any app can use after the user approves it, an OpenAI-compatible request format, and a published client SDK. Today only apps signed with the same certificate can connect.

## Requirements

- Android 8.0 or later.
- Enough free memory and storage for the chosen model.

## Client API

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

## Development

| Folder | Holds |
|---|---|
| `ai-runtime/` | The Runtime Android app (`com.nimbus.ai.runtime`) |
| `ai-contract/` | The AIDL client contract library |
| `docs/` | Protocol, product intent, architecture and decisions |

Requirements: JDK 17 and Android SDK Platform 35.

| Task | Command |
|---|---|
| Unit tests | `./gradlew :ai-runtime:testDebugUnitTest --dependency-verification=strict` |
| Publish the contract to the `.packages` folder beside this repository | `./gradlew :ai-contract:publishReleasePublicationToNimbusContractRepository` |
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
