# Spike: Qualcomm NPU through LiteRT-LM

Can an Android app run a language model on the Hexagon NPU of the Snapdragon 8 Elite (SM8750) with published packages only, and how fast is it against the GPU?

**Result: yes.** No source build and no QAIRT SDK download are needed.

## What it takes

| Package | Source | Holds |
|---|---|---|
| `com.google.ai.edge.litertlm:litertlm-android:0.21.0` | Google Maven | The engine, with `Backend.NPU(nativeLibraryDir)` |
| `com.google.ai.edge.litert:litert-npu-runtime-qualcomm:2.5.0` | Google Maven | Qualcomm dispatch library and compiler plugin (1.5 MB) |
| `com.qualcomm.qti:qnn-runtime:2.53.0` | Maven Central | QNN and Hexagon libraries, V68 to V81 |

| Requirement | Why |
|---|---|
| `useLegacyPackaging = true` | The Hexagon DSP loads `*Skel.so` from a real folder |
| `<uses-native-library android:name="libcdsprpc.so">` | The app's link to the DSP |
| QNN 2.53, not 2.42 | With 2.42 the dispatch library refuses to start: "Qnn System library version 1.7.0 is mismatched. The minimum supported version is 1.16.0" |
| A model compiled for the chip | `Gemma3-1B-IT_q4_ekv1280_sm8750.litertlm`, gated: accept the Gemma licence on Hugging Face |

## Results

Gemma 3 1B IT · Snapdragon 8 Elite (SM8750) · HyperOS · LiteRT-LM 0.21.0 · 529-token prompt, greedy sampling, up to 128 output tokens · median of 5 runs after 1 warm-up · phone on USB charge

| Backend | Model file | Load | First token | Prefill tok/s | Decode tok/s | Total |
|---|---|---|---|---|---|---|
| **NPU** | `..._q4_ekv1280_sm8750` | **0.56 s** | **162 ms** | **4,300** | 51 | 1.4 s (64 tokens) |
| GPU | `gemma3-1b-it-int4` | 6.0 s first, 3.0 s cached | 480 ms | 1,230 | 47 | 2.1 s (78 tokens) |
| CPU | `gemma3-1b-it-int4` | 1.9 s | 1,830 ms | 296 | 48 | 3.4 s (79 tokens) |

## What it means

| Finding | Detail |
|---|---|
| Prefill | The NPU reads the prompt 3.5 times faster than the GPU. For the 1,459-token Venusta prompt this is the difference between about 0.3 s and 0.7 s or more |
| Decode | About the same on all three. Decode speed is limited by memory bandwidth, not by compute |
| Load | The NPU file is compiled ahead of time, so it loads in 0.56 s against 3 to 6 s on the GPU |
| Limit | The SM8750 file has a 1,280-token context (`ekv1280`). Too small for the Venusta prompt with history |
| Limit | Google publishes no Gemma 4 file for SM8750. See the Gemma 4 section |
| Not measured | Energy, answer quality on NPU against GPU, and output under heat |

## Gemma 4 E2B with the uncompiled NPU file

**Result: does not reach the NPU.** `gemma-4-E2B-it_NPU_Uncompiled.litertlm` (2.61 GB) loads and answers, but runs on the CPU.

| Backend | Load | First token | Prefill tok/s | Decode tok/s |
|---|---|---|---|---|
| "NPU", uncompiled file | 2.7 s | 3,574 ms | 159 | 9.7 |
| GPU, current Nimbus AI build (from `bench/results/1.0.0-final-energy.md`) | 4.4 s cold | 725 ms on a 1,459-token prompt | about 2,000 (1,459 tokens in 725 ms) | 48 |

533-token prompt, 3 runs after 1 warm-up, context 4,096.

| Evidence | Meaning |
|---|---|
| No `qnn_manager` lines in the log, unlike the Gemma 3 run | The Qualcomm runtime was never loaded |
| The NPU compile cache folder stays empty | Nothing was compiled for the NPU |
| `litert_compiler_lib_dir: Not set` in the engine library | The engine has a setting for the NPU compiler, and the Android library never sets it |
| The Kotlin API passes only `mainNpuNativeLibraryDir` (the dispatch library) | An app cannot turn on-device compilation on through `litertlm-android` 0.21.0 |

**Ways forward, not tried:**

| Route | Cost |
|---|---|
| Compile Gemma 4 for SM8750 on a computer, ahead of time, with LiteRT's compiler and the Qualcomm QAIRT SDK, then repack the `.litertlm` file | Days; the QAIRT SDK is a separate Qualcomm download; unproven for Gemma 4 |
| Wait for Google to publish an SM8750 Gemma 4 file, or an Android API for the compiler path | None; no date |

**Side finding:** the engine library has `nativeCloneSession`. Cloning a session after the fixed system prompt is the building block for prompt caching on the GPU.

## Run it

The build uses the runtime repo's Gradle wrapper:

```bash
../../gradlew -p . :app:assembleDebug
```

Copy the model into the app with `adb shell run-as com.nimbus.ai.spike.npu`, then:

```bash
adb shell am start -S -n com.nimbus.ai.spike.npu/.SpikeActivity --es model /data/user/0/com.nimbus.ai.spike.npu/files/models/Gemma3-1B-IT_q4_ekv1280_sm8750.litertlm --es backend npu --ei runs 5 --es label npu
```

The result is in `files/results/<label>.json`.
