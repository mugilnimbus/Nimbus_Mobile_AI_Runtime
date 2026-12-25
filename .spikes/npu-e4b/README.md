# Gemma 4 E4B on the NPU

| Field | Value |
|---|---|
| Question | Does the NPU engine run Gemma 4 E4B inside an Android app on the reference phone? |
| Pass test | Correct answers, no crash, and HyperOS lets the app live for 80 s of writing at 8K |
| Status | Failed. Correct answers, but Android stops the app when the phone is busy |

**Setup:** Xiaomi 15 Ultra · llama.cpp `0e0a8c2` with the engine's patches · no draft model · E4B Q4_0 made from a Q4_K_M file, so its answers say nothing about the quality of the published Q4_0 file. Its parts have the published layout (4.62 GB against 4.59 GB).

| Result | E2B | E4B |
|---|---|---|
| Read, 1,024 tokens | 8,421 tok/s | 3,652 tok/s |
| Write, no guesses | 36.7 tok/s | 18.8 tok/s |
| Weights in NPU memory | 1,435 MiB | 2,881 MiB |
| Chat memory at 4K | 72 MiB | 224 MiB |
| Tables that stay in the mapped file | 1,668 MiB | 2,192 MiB |

- No engine change was needed. The model file holds the shapes, and llama.cpp has the Gemma 4 steps.
- The 964-token summary was fluent, and it named kinds of items and shops from the list.

## Inside the app

Same file, no draft model. The phone was charging over USB in every run.

| Run | NPU buffers | Result |
|---|---|---|
| E4B, chat cases at 4K | 3,645 MB | All cases passed, also JSON, tool calls and a fact in 3,563 tokens |
| E4B, 125 s of writing at 8K, on screen | 3,735 MB | No crash, 18 tok/s, 2.6 GB of phone memory free |
| Control: GenieX E2B at 16K, 90 s on screen | 3,460 MB | Not stopped |
| Control: GenieX E2B at 16K, 200 s in the background | 3,460 MB | Not stopped |

HyperOS stopped the control setup before, with this message: `used too many dmabuf resource, dmabuf used rss:3595344kb, dmabuf threshold:1572864kb`. The control now survives, so these runs do not show that HyperOS accepts E4B.

E2B for comparison:

| Engine | Context | NPU buffers |
|---|---|---|
| GenieX | 4K | 3,364 MB |
| Nimbus | 4K | 1,635 MB |
| Nimbus | 8K | 1,663 MB |

`probe/` holds the debug screen for these runs. Copy it to `ai-runtime/src/debug` to use it.

## On a busy phone

On battery power, at 8K. Nimbus AI loads the model. Then the camera, Chrome, Play Store, Venusta, Settings and the camera again open for 6 seconds each.

| Setup | Runs | Result | Lowest free memory | Write |
|---|---|---|---|---|
| E4B on the NPU | 2 | Android stopped Nimbus AI in both, with the camera open | 1.5 and 1.9 GB | 18 tok/s |
| E4B on the GPU (LiteRT-LM) | 2 | Alive in both | 2.1 and 2.2 GB | 27 tok/s |
| E2B on the NPU | 1 | Alive | 3.3 GB | 44 tok/s |
| Control: GenieX E2B at 16K | 1 | Alive | 3.0 GB | 29 tok/s |

Android's low-memory killer stopped E4B, not the 1.5 GB rule of HyperOS. That rule did not apply in any run, also not in 200 s in the background on battery power.

**Decision:** E4B stays on the GPU. **Reason:** on the NPU it does not survive normal phone use, and it writes more slowly.

A draft model could make E4B faster on the NPU. It would not lower the memory, so it was not tested.
