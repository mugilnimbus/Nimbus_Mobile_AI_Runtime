# Spike: Qualcomm GenieX on the Snapdragon 8 Elite

Can Qualcomm's GenieX SDK run language models on the Hexagon NPU of the reference phone, and is it faster than the current LiteRT-LM GPU path?

**Result: yes.** Gemma 4 E2B runs on the NPU through GenieX's llama.cpp Hexagon path. It gives the first token about three times sooner than the current engine, and it writes about as fast with MTP.

## What it takes

| Item | Value |
|---|---|
| Package | `com.qualcomm.qti:geniex-android:0.13.0` (Maven Central, 95 MB, "Developer Preview") |
| Licence | BSD-3-Clause, plus the Qualcomm Terms of Use |
| Holds | QNN runtime with Hexagon V79 and V81, llama.cpp with Hexagon (HTP), OpenCL and CPU backends |
| App settings | `useLegacyPackaging = true`, `<uses-native-library android:name="libcdsprpc.so">` |
| Chipset name in GenieX | "Samsung Galaxy S25" (`qualcomm-snapdragon-8-elite-for-galaxy`); the SM8750 name is not in its list |
| Runtimes | `llama_cpp` for GGUF files (NPU, GPU, CPU); `qairt` for Qualcomm AI Hub bundles (NPU only) |

## Results

Snapdragon 8 Elite (SM8750) · HyperOS · GenieX 0.13.0 · greedy sampling, up to 128 output tokens · median of 3 runs after 1 warm-up · phone on USB charge · the same budget-notes prompt as the LiteRT spike

### Venusta-sized prompt (about 1,600 tokens)

| Engine | Model | Unit | Prompt tokens | First token | Prefill tok/s | Decode tok/s |
|---|---|---|---|---|---|---|
| **GenieX llama.cpp** | Gemma 4 E2B Q4_0 + MTP draft | **NPU** | 1,625 | **222 ms** | **7,326** | 46.1 |
| LiteRT-LM (current Nimbus AI) | Gemma 4 E2B | GPU | 1,459 | 725 ms | about 2,000 | 47.3 |
| GenieX qairt | Qwen3 1.7B (AI Hub bundle) | NPU | 1,591 | 727 ms | 2,187 | 27.7 |
| GenieX qairt | Qwen3 4B Instruct 2507 (AI Hub bundle) | NPU | 1,586 | 1,283 ms | 1,236 | 14.5 |

The LiteRT-LM row comes from `bench/results/1.0.0-final-energy.md` (Finance workload, MTP on), not from this run.

### Short prompt (533 tokens), Gemma 4 E2B Q4_0 in GenieX

| Unit | Setting | Load | First token | Prefill tok/s | Decode tok/s |
|---|---|---|---|---|---|
| NPU | default | 3.0 s | 94 ms | 5,661 | 30.3 |
| NPU | MTP draft, up to 3 tokens | 2.7 s | 94 ms | 5,680 | **45.7** (42 of 72 drafts accepted) |
| NPU | MTP draft, up to 2 tokens | 2.5 s | 105 ms | 5,076 | 46.1 |
| NPU | MTP draft, up to 4 tokens | 2.5 s | 114 ms | 4,682 | 38.2 |
| NPU | W8A8 HMX matmul and attention | 2.1 s | 92 ms | 5,820 | 30.5 |
| NPU | FP16 HMX matmul and attention | 2.0 s | 132 ms | 4,060 | 30.5 |
| GPU | OpenCL | 6.0 s | 532 ms | 1,003 | 24.8 |
| CPU | | 3.6 s | 1,189 ms | 449 | 25.2 |
| Hybrid | NPU + GPU + CPU scheduler | crash | | | |

## Findings

| Finding | Detail |
|---|---|
| Prefill | The NPU reads a Venusta-sized prompt 3.6 times faster than the current GPU engine |
| Decode | Without a draft model the NPU writes 30 tok/s. With Gemma 4's MTP draft (`mtp-gemma-4-E2B-it-Q4_0.gguf`, 56 MB) it writes 46 tok/s, level with the current engine |
| Answers | The NPU, GPU and CPU answers were correct summaries of the notes. Quality was not scored |
| Hybrid mode crashes | SIGSEGV in `ggml_cl_add` inside `libggml-opencl.so`, during the first decode. A GenieX or llama.cpp bug |
| AI Hub bundles | Qwen3 models run, but are slower than Gemma 4 E2B on the NPU. The `qairt` plugin refuses `nCtx`; pass 0 |
| Llama 3.2 3B | The AI Hub pull failed (`rc=-100000`); the cause was not found (possibly the Meta licence gate) |
| Download | The AI Hub S3 bucket served 0.2 to 2 MB/s for a long stretch, then 20 MB/s. A pull can be resumed |

### Native tool calls, Gemma 4 E2B Q4_0 on the NPU

Tools passed to `applyChatTemplate`, with the template's lazy grammar · run: `--es action tools`

| Prompt | Reply |
|---|---|
| "I paid 4 euros for coffee from my Bank account." | `add_expense{account:"Bank account",amount:4,category:"Coffee",note:"Coffee"}` |
| "How much did I spend this month?" | `spending_summary{period:"this_month"}` |
| "What is compound interest? One sentence." | Plain text, no tool call |
| The `spending_summary` result returned as a `tool` message | "The total amount you spent this month is 312.40 EUR across 17 entries." |

**Decision:** native tool calls on the NPU, parsed by the runtime. **Reason:** GenieX renders the tools in Gemma 4's own format, but does not parse tool calls in the output.

## Not measured

Energy per answer, behaviour when hot, Gemma 4 vision and audio through GenieX (needs `mmproj`; audio is untested), long chats with KV cache reuse, and memory use.

## Run it

```bash
../../gradlew -p . :app:assembleDebug
```

```bash
adb shell am start -S -n com.nimbus.ai.spike.genie/.GenieActivity --es action list
```

Other actions and options are listed in the comment at the top of `GenieActivity.kt`. Results go to `files/results/<label>.json` in the app.
