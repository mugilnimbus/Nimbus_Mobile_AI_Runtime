# Nimbus AI improvement plan

Status: **Built.** All six slices are done. A vector store stays in each RAG app ([SPIKES.md](SPIKES.md)).

Test device: Snapdragon 8 Elite (SM8750) · 16 GB RAM · Android 17 · Gemma 4 E2B · LiteRT-LM 0.16.1

## Goals

| Goal | Measured by |
|---|---|
| Faster answers | Time to first token, decode tokens per second |
| Less battery use | Energy per answer (mAh), idle drain per hour |
| Stable on a phone | No leaked sessions, no out-of-memory kills, no thermal shutdowns |
| Ready for future apps | Personal RAG, image input and audio input work through the same contract |
| Clear, seamless app | Status at a glance, controls in plain words, details on tap |

**Decision:** keep LiteRT-LM as the inference core. **Reason:** it is already compiled C++ with CPU, GPU and NPU backends. Native code is written only where profiling shows the runtime's own code is slow.

## Slices, in order

| # | Slice | Contents | State |
|---|---|---|---|
| 1 | Benchmark and baseline | `bench/` client app and host script; baseline numbers in the README | Done |
| 2 | Engine tuning | Backend choice by measurement, CPU threads, MTP, encoders loaded only when a session needs them, real token counts | Done: GPU first with a crash guard, MTP on, 4,096 context, exact token counts. NPU blocked |
| 3 | Mobile lifecycle | Client death detection, memory pressure, thermal policy, foreground service while generating, idle unload | Done |
| 4 | Inputs and RAG base | Image and audio checks in the benchmark; embeddings API and on-device vector store (spike first) | Done: image, audio, and `/v1/embeddings`; no vector store in the runtime |
| 5 | UI redesign | New screens and controls, agreed on the first screen | Done: Home, Chat, Models, Apps, Settings |
| 6 | Secure local endpoint | OpenAI-compatible `/v1` on `127.0.0.1` and a `LocalSocket`, per-app consent and tokens; see [ENDPOINT_DESIGN.md](ENDPOINT_DESIGN.md) | Done |

## Slice 1: benchmark

**Method:** a separate `bench` app binds to the runtime through the public contract, the same path as Finance. It runs scripted workloads and writes JSON results. `uv run python bench/run.py` installs it, runs it over adb, collects device counters, and writes the README tables.

| Workload | Input | Output cap | Why |
|---|---|---|---|
| Finance tool turn | About 1,000 prompt tokens of JSON | 128 tokens | The most common real request |
| Chat answer | 60 tokens | 400 tokens | Decode speed |
| Follow-up turn | Third message in one session | 128 tokens | Context reuse |
| Image question | One 1,024 px photo | 128 tokens | Vision path |
| Audio question | 10 s clip | 128 tokens | Audio path |
| Cold start | First request after load | 64 tokens | Model load time |

| Metric | Source |
|---|---|
| Model load time | Nimbus AI metrics |
| Time to first token, p50 and p95 | Bench client clock |
| Prefill and decode tokens per second | Nimbus AI metrics |
| Energy per answer | Battery charge counter, phone not charging |
| Peak memory (PSS) | `dumpsys meminfo` |
| Battery temperature and thermal status | `dumpsys battery`, `dumpsys thermalservice` |

| Setting under test | Values |
|---|---|
| Backend | CPU, GPU, NPU (if the model has an NPU build) |
| CPU threads | 4, 6, 8 |
| MTP (multi-token prediction) | On, off |
| Context size | 4,096, 8,192 |

Each case runs 5 times after one warm-up. Tables show the median and p95.

## Slice 3: mobile lifecycle

| Event | Planned behaviour |
|---|---|
| A client app dies | The runtime closes its sessions (`linkToDeath`, contract version 2) |
| Android reports low memory | The engine unloads when no request runs |
| The phone gets hot | Shorter outputs, then CPU only, then a clear "too hot" error |
| A long answer runs | A foreground service keeps the runtime alive |
| No request for N minutes | The engine unloads; N is a setting |

## Slice 5: UI screens

| Screen | Question it answers |
|---|---|
| Home | Is the runtime ready, and what does it cost me? |
| Models | Which model runs, and can I add or switch one? |
| Apps | Which apps use the runtime, and can I stop one? |
| Chat | Can I talk to the model directly? |
| Settings | Preset (Battery saver, Balanced, Fast) first; advanced values on tap |

## Risks

| Risk | Plan |
|---|---|
| No NPU build of Gemma 4 E2B for SM8750 | Spike in slice 2; GPU is the fallback |
| USB charging hides real energy use | Energy runs use wireless adb with the cable removed |
| An embedding model for RAG is not chosen | Done: EmbeddingGemma 2 Text 270M |
| A contract change breaks Finance | Contract version 2 keeps version 1 calls working |
