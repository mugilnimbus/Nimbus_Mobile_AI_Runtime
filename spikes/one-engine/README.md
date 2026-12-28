# One engine for the NPU and the GPU

**Question:** can one llama.cpp engine read the prompt on the Hexagon NPU and write the answer on the Adreno GPU, with one copy of Gemma 4 E2B in memory?

**Status:** failed. The hand-over works. The GPU writes too slowly, and the weights are held twice.

| Check | Pass | Result |
|---|---|---|
| Decode on the GPU | Faster than 46 tok/s, the best NPU result | Failed: 26–27 tok/s |
| Shared model and KV cache | One model buffer, no crash in 20 answers | Half: 20 answers without a crash, but each chip has its own 1.4 GB copy of the layer weights |
| Answers | The same text as a single-chip run at temperature 0 | Passed: the first 120 tokens match the NPU-only answer |

## Setup

Xiaomi 15 Ultra (SM8750) at 34–37 °C · llama.cpp `0e0a8c2` with its Snapdragon toolchain image v0.8 · Gemma 4 E2B Q4_0 GGUF of the NPU pack · no MTP draft · 4 CPU threads · flash attention on. Qualcomm's optional binary GPU kernels were left out; the llama.cpp docs say they mainly speed up reading.

## Speed on each chip

`llama-bench`, 3 runs:

| Device | Read 1,024 tokens | Write 128 tokens |
|---|---|---|
| NPU | 8,324 tok/s | 35.4 tok/s |
| GPU | 1,269 tok/s | 25.8 tok/s |

GPU tuning (2 or 6 threads, flash attention off, large buffers) gave 26–27 tok/s. LiteRT-LM writes at 63–65 tok/s on the same GPU with MTP on and its own model file, so the numbers do not compare directly.

## Hand-over

`handoff.cpp`, 964-token prompt, second of 2 runs:

| Read on → write on | Read | Hand-over | Write |
|---|---|---|---|
| NPU → NPU | 128 ms | – | 33.2 tok/s |
| GPU → GPU | 794 ms | – | 22.9 tok/s |
| NPU → GPU | 156 ms | 2.3 ms for 11.7 MB | 24.0 tok/s |

In 20 answers in a row the hand-over took 3 ms on average and 10 ms at most.

## Findings

| Finding | Effect |
|---|---|
| The chat state moves between the chips in milliseconds | Splitting reading and writing costs almost nothing |
| llama.cpp's OpenCL code writes slower than the NPU | The split gains nothing until its GPU decode is faster than the NPU's 46 tok/s with MTP |
| `buffer_from_host_ptr` in the OpenCL backend is a stub, and each chip rearranges the weights | One shared copy needs new engine code. [shared-memory](../shared-memory/README.md) has it |

## Run

Copy `handoff.cpp` to `examples/handoff/` in llama.cpp, add it to `examples/CMakeLists.txt`, and build the `llama-bench`, `llama-handoff` and `htp-v79` targets with the `arm64-android-snapdragon-release` preset. On the phone, with `LD_LIBRARY_PATH` and `ADSP_LIBRARY_PATH` set to the folder:

`./llama-handoff model.gguf prompt.txt 120 HTP0 GPUOpenCL 2`
