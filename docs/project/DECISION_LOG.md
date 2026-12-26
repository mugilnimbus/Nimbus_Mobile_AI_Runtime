# Nimbus AI — decision log

## Unreleased — Gemma 4 E4B is the default on phones with 12 GB or more

**Decision:** Nimbus AI recommends Gemma 4 E4B on a phone with 12 GB of memory or more, and Gemma 4 E2B on a smaller phone. The recommended model is the default when the person did not choose one. An update does not change a default that is already set.

**Reason:** correct answers come first. With 7,024 tokens, [E4B found 6 of 6 facts and E2B 4 of 6](../../.spikes/gpu-recall/README.md).

**Cost** on the reference phone, [measured](../../.spikes/gpu-budget/README.md) with 8K of context:

| Cost | E4B | E2B |
|---|---|---|
| Tokens for each mAh, explanation | 50 | 73 |
| Graphics memory | 5.4 GB in the app | 2.6 GB, without the image and audio parts |
| First text when no model is loaded | About 12.5 s, one run | About 4 s |

| Rejected | Why |
|---|---|
| E4B on every phone | It does not fit in the memory of a smaller phone |
| E2B on every phone | It misses facts in long chats, also with 32-bit numbers |
| Change the default of existing users | E4B needs a download, more memory and more battery, so the person decides |

## Unreleased — No NPU

**Decision:** Nimbus AI runs every model on the GPU, with the CPU as the fallback. The NPU engines, the NPU pack and Qualcomm GenieX leave the app. This replaces every NPU decision below.

**Reason:** one engine keeps a chat in one place, and a loaded model that waits draws much less on the GPU: about 30 mA extra against 146 mA on the NPU (1.1.3).

**Cost:**

| Cost | GPU | NPU |
|---|---|---|
| First text for 1,459 tokens (1.1.3) | 726 ms | 51 ms |
| Tokens for each mAh while E2B writes | 104 with 16-bit numbers (1.1.3). [73 with the 32-bit numbers that E2B needs](../../.spikes/gpu-budget/README.md) | About 80 (1.1.3) |

The GPU is therefore not better in every battery measure: with 32-bit numbers it probably uses more than the NPU while it writes. The two were not measured side by side with 32-bit numbers.

| Rejected | Why |
|---|---|
| Keep the NPU as a choice | Two engines cannot share a chat, so an image question and the next text question ran on different engines |

## Unreleased — 32-bit numbers for E2B on the GPU

**Decision:** Gemma 4 E2B calculates with 32-bit numbers on the GPU. Gemma 4 E4B keeps LiteRT-LM's default of 16 bits.

**Reason:** with 16 bits, [E2B misread long chats](../../.spikes/gpu-recall/README.md): 3 of 12 facts at 3,549 tokens, against 11 of 12 with 32 bits.

| Rejected | Why |
|---|---|
| 32 bits for E4B | It already finds all facts, and 32 bits use 2.2 GB more memory |
| 16 bits for short chats only | The precision is set when the model loads, so a growing chat would need a reload |

## Unreleased — Larger models run on the GPU

**Decision:** a model runs on the NPU only when it has an NPU pack, and it gets a pack only after it survives the busy-phone test on the reference phone. Gemma 4 E2B has one. Gemma 4 E4B does not, so it runs on the GPU.

**Reason:** [E4B on the NPU](../../.spikes/npu-e4b/README.md) used 3.7 GB of NPU buffers. Android stopped Nimbus AI in 2 of 2 runs when the camera opened. On the GPU it stayed alive and wrote faster.

| Rejected | Why |
|---|---|
| A limit on the file size | Part of the file never goes to the NPU: E4B is 4.6 GB, with 2.9 GB of weights on the NPU |
| A limit on the NPU memory | The safe value is known only to lie between 1.7 GB (E2B) and 3.7 GB (E4B) |

## Unreleased — No QNN libraries in the app

**Decision:** the APK leaves out Qualcomm's QNN libraries and GenieX's QAIRT plugin, the only part that uses them.

**Reason:** the NPU runs through llama.cpp's own Hexagon libraries. [Without QNN](../../.spikes/no-qnn/README.md) it loads and writes as fast. The APK falls from 142 MB to 66 MB.

**Cost:** a model made for QAIRT cannot run. Nimbus AI offers none.

## Unreleased — A dev app and a beta before each release

**Decision:** a change is tested first in the dev app (`-Pdev`), which installs beside the released app. Then a tag with a beta version, such as `v1.2.1-beta.1`, publishes a GitHub pre-release. The release follows after the beta passes its checks on the phone, installed over the previous release.

**Reason:** the dev app keeps test work away from the released app and its models. Only a signed build can update a release install, and some faults show only in an update.

## Unreleased — Own NPU engine for the Snapdragon 8 Elite

**Decision:** on the Snapdragon 8 Elite, Gemma 4 E2B text runs on Nimbus AI's own llama.cpp build, with 8K of context. Other Snapdragon phones keep GenieX, with 4K.

**Reason:** it writes faster, stops when the caller leaves, and refuses a prompt that is too long. Numbers: [NPU engine design](NPU_ENGINE_DESIGN.md#slice-1-results).

**Cost:** 11 MB of libraries, a native build in Docker, and a load that takes 1.5 to 2.5 s longer than GenieX.

| Rule | Reason |
|---|---|
| A turn that fails on this engine moves to the GPU, not to GenieX | GenieX drops a part of a long chat without an error |
| If the model does not load, GenieX serves the NPU until Nimbus AI restarts | A chat never waits for the same failure twice |
| 8K of context | 1,663 MB of NPU buffers, against 1,635 MB at 4K and 3,364 MB for GenieX at 4K. This is still over the 1.5 GB limit of HyperOS, which did not stop the app in two minutes in the background |

## Unreleased — A service wakes a frozen Nimbus AI

**Decision:** Nimbus AI exports a bound service with no calls (`com.nimbus.ai.action.WAKE`). An app binds it to wake Nimbus AI.

**Reason:** opening the access screen also wakes Nimbus AI, but closing that screen brings the calling app back to the front. On the reference phone (Xiaomi 15 Ultra, HyperOS) that froze Nimbus AI again about 40 ms later, each time.

**Cost:** any app on the phone can wake Nimbus AI. It gets nothing else: a request without a token is refused.

| Rejected | Why |
|---|---|
| Access screen only | Nimbus AI can freeze again at once |
| Limit the service to apps with the same signing key | Apps that the user allowed but that others signed could not wake it |

## Unreleased — 8K context, 4K on the NPU with GenieX

**Decision:** a chat gets 8,192 tokens of context by default. The person can set up to 16,384. When the serving model's text runs on the NPU through GenieX, a chat gets 4,096 tokens. Status reports the context a new chat gets, so apps size their requests to it.

**Cost:** on the GPU, a larger context needs much more memory. Gemma 4 E4B on the reference phone (16 GB):

| Context | Graphics memory |
|---|---|
| 4K | 3.5 GB |
| 8K | 4.5 GB |
| 10K | 5.0 GB |
| 12K | 5.9 GB |
| 16K | 7.0 GB |

These are the whole phone's GPU memory (`dumpsys meminfo`, the `GPU` line) with the model loaded, less the value without it. The memory that Android reports for Nimbus AI alone (about 1.4 GB at 16K) leaves most of it out.

**Reason:** at 4K a tool-using app such as Venusta has about 1,800 tokens of fixed prompt and tools, so a chat fills after a few turns. On the reference phone (Xiaomi 15 Ultra, HyperOS), Gemma 4 E2B on the NPU at 16K used 3.6 GB of NPU buffers and HyperOS stopped the app at its 1.5 GB limit. At 4K it was not stopped, although it also uses 3.4 GB. When HyperOS applies the limit is not known.

| Rejected | Why |
|---|---|
| 4K everywhere | A tool-using chat fills after a few turns |
| 16K by default | With Gemma 4 E4B, about 2.3 GB of the phone's 16 GB stayed free. HyperOS closed other apps while the model loaded |
| 16K on the NPU | HyperOS stops Nimbus AI about 40 s after the load |
| 8K on the NPU with GenieX | The phone ran out of memory while E2B loaded: Android's low-memory killer stopped other apps, then Nimbus AI while it was on screen |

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
   ├─ Nimbus NPU adapter  NPU on the Snapdragon 8 Elite; text
   └─ GenieX adapter      NPU on other Snapdragon chips; text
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
