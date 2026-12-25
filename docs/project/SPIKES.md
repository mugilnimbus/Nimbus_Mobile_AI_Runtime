# Spikes

Short experiments that decide whether a design choice works, before it is built.

## NPU backend on Snapdragon 8 Elite (SM8750)

Status: **Built.** Gemma 4 E2B text runs on the Hexagon NPU through Qualcomm GenieX 0.13.0 (llama.cpp with Hexagon kernels). The spike apps are in `.spikes/npu-qualcomm/` and `.spikes/genie/`.

| Route | Result on SM8750 |
|---|---|
| LiteRT-LM NPU, Gemma 3 1B file compiled for SM8750 | Works: first token 162 ms, prefill 4,300 tok/s, decode 51 tok/s |
| LiteRT-LM NPU, Gemma 4 E2B uncompiled file | Falls back to the CPU: the Android API cannot point LiteRT at a compiler library |
| GenieX llama.cpp NPU, Gemma 4 E2B Q4_0 GGUF | Works: 533-token prompt, first token 94 ms, prefill 5,661 tok/s, decode 30 tok/s |
| Same, with the MTP draft model | Decode 46 tok/s (draft length 3); length 2 gives 46, length 4 gives 38 |
| GenieX GPU (OpenCL) | First token 532 ms, decode 25 tok/s: slower than LiteRT-LM on the GPU |
| GenieX hybrid | Crashes in the OpenCL backend |
| llama.cpp `0e0a8c2`, read on the NPU, write on the GPU | Works: hand-over 3 ms, 20 answers without a crash. Decode 24 tok/s, and each chip holds its own weights: [one-engine](../../.spikes/one-engine/README.md) |
| GenieX NPU without the QNN libraries | Works at the same speed; APK content 145 MB → 66 MB: [no-qnn](../../.spikes/no-qnn/README.md) |
| GenieX QAIRT, Qwen3 1.7B and 4B | Works, slower decode than Gemma 4 E2B on llama.cpp |

| Finding | Effect on the design |
|---|---|
| GenieX keeps its KV cache between calls | The runtime sends the whole chat each turn; a follow-up reads only the new tokens (21 of 1,734 in the spike, first token 46 ms) |
| llama.cpp takes a GBNF grammar | `JsonSchemaGrammar` turns a reply schema into GBNF, so schema-bound apps can use the NPU |
| GenieX runs text only for Gemma 4 | Images and audio stay on LiteRT-LM |
| The QNN and Hexagon libraries add 56 MB to the APK | APK 97 MB → 153 MB; native libraries stay extracted so the DSP can load them |

Sources: [GenieX on Maven Central](https://central.sonatype.com/artifact/com.qualcomm.qti/geniex-android), [Gemma 4 E2B GGUF](https://huggingface.co/ggml-org/gemma-4-E2B-it-GGUF)

## On-device embeddings for personal RAG

Status: **Built.** LiteRT-LM 0.19.1 and EmbeddingGemma 2 Text 270M serve `POST /v1/embeddings`.

| Choice | Reason |
|---|---|
| LiteRT-LM 0.19.1, not 0.20.1 | 0.20.1 is compiled for Java 25 (class version 69), which D8 in Android Gradle Plugin 8.7.3 cannot read, and it adds Play AI delivery, Room, WorkManager and Guava. 0.19.1 has the same embedding API with the old dependency set |
| EmbeddingGemma 2 Text 270M, CPU | 165 MB, Apache-2.0, not gated. On the CPU it never competes with the chat model for the GPU |
| Measured on the reference phone | First request with model load 0.84 s; later requests 56 ms; 768 dimensions, normalized |

| Question | Finding |
|---|---|
| Can LiteRT-LM 0.16.1 make embeddings? | No embedding API in this version |
| Which route is current? | LiteRT-LM embedding models, for example `embedding-gemma-v2.litertlm` from LiteRT Community |
| Older route | AI Edge RAG SDK (`localagents-rag`); Google's newer pages point to LiteRT-LM and MediaPipe instead |
| Model size | EmbeddingGemma: 308 million parameters |

**Not built:** a vector store inside the runtime. A RAG app keeps its own vectors and calls `/v1/embeddings`.

Sources: [LiteRT-LM embedding models](https://developers.google.com/edge/litert-lm/embedding_models), [EmbeddingGemma](https://developers.googleblog.com/en/introducing-embeddinggemma/), [EmbeddingGemma 2](https://developers.googleblog.com/en/google-ai-edge-with-embeddinggemma-2/)
