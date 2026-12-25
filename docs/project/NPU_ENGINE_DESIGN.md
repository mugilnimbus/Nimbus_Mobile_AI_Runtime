# NPU-first engine

**Status:** slice 1 is built ([source](../../ai-runtime/native/README.md)) and tested on the reference phone. GenieX stays for other Snapdragon chips until slice 4. Spikes: [speed](../../.spikes/npu-first/README.md), [use inside an Android app](../../.spikes/npu-app/README.md).

**Decision:** one engine, built from llama.cpp, for Snapdragon phones. The NPU reads and writes. **Reason:** the NPU is faster than the GPU at both on the reference phone.

## Work for each chip

| Chip | Work | Why |
|---|---|---|
| NPU | Reads the prompt, makes the guesses, checks them, writes the answer | 8,324 tok/s to read; 28 ms for each token against 41 ms on the GPU |
| CPU | Text to tokens, choice of the next token, JSON rules, embedding tables | Small, branching work |
| GPU | Fallback when the NPU fails. Later: pictures | Reads the NPU's weights in place, so the fallback needs 27 MB and no second load |

## Two kinds of optimization

| Kind | Done in spikes | Next |
|---|---|---|
| Engine, for every model | Weights stream during multi-token passes; 3- and 4-token kernels; one copy of the weights for NPU and GPU | Less time between NPU passes |
| Gemma 4 | At most 3 guesses with a 0.5 confidence limit | Choose the number of guesses from the recent hit rate; a 4-bit output head, with a quality check |

## What it replaces

| Today | With the new engine |
|---|---|
| GenieX SDK on the NPU | Own llama.cpp build with the patches, 11 MB of libraries before compression |
| LiteRT-LM for GPU and CPU models | Stays until E4B, pictures and speech pass on the new engine |

## Build order

| Slice | Done when |
|---|---|
| 1. Text on the NPU (built) | E2B answers through the existing endpoint, with cancel, chat reuse and MTP. Output matches the spike |
| 2. Tools and JSON (both work in the phone test; the Venusta evaluation is not run) | A reply schema is enforced in the engine. The Venusta evaluation is not worse than today's NPU engine |
| 3. Safe failure | An NPU crash or a lost session moves the chat to the GPU, without a second model load |
| 4. Removal | GenieX is out of the app. App size and speed are measured on the phone |
| 5. Pictures | Starts with a spike. E4B on the NPU [failed its spike](../../.spikes/npu-e4b/README.md) and stays on the GPU |

## Slice 1 results

Xiaomi 15 Ultra · Gemma 4 E2B Q4_0 with MTP · temperature 0 · `NpuEngineDeviceTest`. GenieX has a 4K context, the Nimbus engine 8K, except the cases marked 4K.

| Case | GenieX | Nimbus engine |
|---|---|---|
| Short answer, 4K | 30 to 35 tok/s | 41 to 56 tok/s |
| JSON reply with a schema, 4K | 55 tok/s | 69 tok/s |
| Long chat, first 4 turns | 23 to 26 tok/s | 40 to 45 tok/s |
| Load | 2.9 to 3.7 s | 4.6 to 6.1 s |
| Stop | 38 ms | 13 to 30 ms |
| The app leaves during an answer | Writes on for 36 s | Stops after 9 to 22 ms |
| Control marks inside a person's text | Obeyed | Plain text |
| Prompt longer than the context | Drops a part without an error | Refused; the GPU answers |
| 80 s of writing without a pause | Not run | No crash |

The long-chat runs were one after the other, the Nimbus engine first; the phone was 2 °C warmer for GenieX.

Recall: 12 questions, each about one line of a long list.

| Prompt | Nimbus engine | LiteRT-LM on the GPU |
|---|---|---|
| 3,559 tokens | 10 right | 2 right |
| 7,359 tokens | 8 right | 0 right |

## Risks

| Risk | Answer |
|---|---|
| The library targets Android 12 and one chip; Nimbus AI supports Android 8.1 | Used only on the Snapdragon 8 Elite (SM8750). Other phones keep GenieX or LiteRT-LM |
| The release workflow builds the library from a 10 GB toolchain image | The step has not run on GitHub yet. Check it before the next version tag |
| The app must carry the llama.cpp MIT notice | Open: add a licenses screen or file before the release |
| llama.cpp changes quickly | Keep the patches small, pin one version, and offer the NPU patch upstream |
| Heat lowers the speed in long use | 6.5 minutes without a pause: JSON 82 → 65 tok/s, no crash. Normal chats have pauses |
