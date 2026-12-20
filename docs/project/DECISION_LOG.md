# Nimbus AI — decision log

## Unreleased — One loaded model, chosen only by the person

**Decision:** Nimbus AI keeps at most one chat model in memory. Apps request inference, never a model. The person sets a default model and may load another; the loaded model answers every app, and with none loaded the default model loads on the next request.

**Reason:** battery, memory and a simple runtime. Two models in memory would double the memory, and an app that picks its own model could load a large model the person did not choose.

| Rejected | Why |
|---|---|
| Apps choose the model with the `model` field | Apps could load models the person did not choose, and each switch costs a reload |
| Several models in memory at once | More memory and battery; not proven to run together on the reference phone |
| Apps may ask the runtime to load a model | Same cost as choosing; apps read status instead |

- A `model` field in a request is ignored, so OpenAI clients that always send one keep working.
- Status reports the answering model, whether it is loaded, its backend and context sizes.
- Idle unloading applies to a model the person loaded, as to any other.

## Unreleased — Engine adapters behind one API

**Decision:** Nimbus AI is an inference server with one stable API and replaceable engines.

```text
API layer   /v1/responses · /v1/chat/completions · /v1/embeddings · /v1/models
   ▼
Sessions    history, tool calls, limits
   ▼
Router      picks an engine by what the request needs
   ▼
TextEngine  capabilities · load · generate (stream) · cancel · close
   ├─ LiteRT-LM adapter   GPU or CPU; text, images, audio
   └─ GenieX adapter      NPU; text
```

| Rule | Reason |
|---|---|
| Clients use only the OpenAI-compatible API | A new engine needs no client change |
| Tool calls are native in the API | Each adapter maps tools to its engine: chat template, parser, grammar |
| Engine settings stay in Nimbus AI | MTP, backend, grammar and context are not part of the API |
| Local HTTP with a user-granted token is the app transport | It works whatever key signs each app |


## Unreleased — NPU backend through Qualcomm GenieX

**Decision:** text turns of Gemma 4 E2B run on the Snapdragon NPU through GenieX 0.13.0 when the "Gemma 4 E2B · NPU pack" is installed. LiteRT-LM stays the engine for images, audio, other models and phones without the pack.

| Choice | Reason |
|---|---|
| GenieX (llama.cpp Hexagon), not LiteRT-LM NPU | LiteRT-LM cannot compile Gemma 4 for SM8750 on the phone; GenieX runs a published GGUF file |
| An optional pack, not a new chat model | One chat model keeps images and audio; the pack only speeds up its text |
| AUTO routes, the user does not pick the NPU | A request with media, a schema the grammar cannot express, or thinking on stays on LiteRT-LM without a setting |
| One engine loaded at a time | Both models together would need about 5 GB of memory |
| A crash guard for the NPU, like the GPU's | A native crash ends the process; after one, AUTO stops using the NPU until the user tries again |
| minSdk 26 → 27 | GenieX needs Android 8.1 |

**Rejected:** writing a C++ engine (months of work for what GenieX already ships); GenieX on the GPU (slower than LiteRT-LM); hybrid mode (crashes).

## 1.0.0 — Two public repositories

**Decision:** Nimbus is two public repositories under the Apache-2.0 license.

| Repository | Holds |
|---|---|
| [Venusta](https://github.com/mugilnimbus/Venusta) | Finance Android app (`android/`), personal server (`server/`), docs |
| [Nimbus_Mobile_AI_Runtime](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime) | On-device LLM runtime app and its Binder client contract |

**Reason:** Finance is one product with one release. Nimbus AI is a general on-device LLM server that any app can use, so it has its own design and release cycle.

- This decision supersedes "Simplified repositories" and "Private sources, single public install hub" below.
- Release APKs are GitHub Release files. They are not tracked in git.
- The four earlier repositories are archived with a `-legacy` name or their original name.

## 1.0.0 — Simplified repositories and focused source files

The current distribution is two private Android source repositories, a public server source repository and a public APK hub with tracked dist downloads. This supersedes earlier private-server and image-only publishing plans. No CI, publisher credentials, SBOM plugin or scripted container audit is configured. Local tests, dependency verification, build tools and server backup/recovery remain.

Finance assistant settings moved into AssistantSettingsCard.kt; Nimbus AI chat/composer/rendering moved into RuntimeChatScreen.kt; server configuration and wire models moved into ServerConfig.kt and Protocol.kt. Financial semantics, persistent schemas and app signing identities are unchanged. Environment loading rejects invalid numeric bounds and empty secret files. Obsolete model/thread environment settings and the duplicate download CLI are removed; model controls stay in the dashboard.

Duplicate setup/GitHub guides were removed in favor of public READMEs. Build helpers no longer copy APKs into a personal OneDrive folder. Verification does not replace existing 1.0.0 APKs, restart services or test against a data-bearing phone.

## 1.0.0 — Owner-directed removal of GitHub automation

Removed GitHub publishing/verification/security workflows, dependency-update automation, repository audits and their supporting publishing/test scripts. This supersedes earlier automated-release decisions below. Builds and uploads are owner-operated; existing local APK builds, contract sharing, server setup, backup and restore helpers remain. No new automation may be introduced without asking the owner and receiving explicit approval. No recovery copies of the removed automation are retained.

## 1.0.0 — Private sources, single public install hub

The owner selected mugilnimbus/Venusta as the only public repository. All three source repositories remain private. Public artifacts are APKs and an image-only server installation bundle, with user instructions in README and SVG architecture diagrams. Personal project references remain private and must never cross the release boundary. Publishing is a deliberate workflow with signing/digest checks and draft approval, not copying source or pushing automatically.

## 1.0.0 — Nimbus 1.0.0 initial release

Nimbus AI is an independent private on-device inference application. It owns supported model loading, caller-isolated sessions and streaming. Same-signature Binder clients use the separately versioned contract. Nimbus AI never receives direct Finance ledger or write access. Chat supports capability-gated image/audio attachments.

Public product versions begin at 1.0.0. This repository starts with a clean initial history and contains no pre-release changelog or archived release assets. Keep this log current as product intent and architecture evolve.

Internal Android counters, signed package identities, protocol/library versions and database migrations remain independent compatibility mechanisms; changing a public version must not invalidate existing data or trusted-client access.
