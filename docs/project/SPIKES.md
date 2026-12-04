# Spikes

Short experiments that decide whether a design choice works, before it is built.

## NPU backend on Snapdragon 8 Elite (SM8750)

Status: **Run, blocked.** Not possible with published files.

| Question | Finding |
|---|---|
| Does LiteRT-LM 0.16.1 have an NPU backend? | Yes: `Backend.NPU(nativeLibraryDir)` |
| Is there a prebuilt Gemma 4 E2B file for SM8750? | No. The repo has NPU files for Tensor G5 and G6, Qualcomm QCS8275, Intel LNL and PTL, and `gemma-4-E2B-it_NPU_Uncompiled.litertlm` |
| Can the uncompiled file run on SM8750? | Only with on-device compilation through the Qualcomm QAIRT SDK (2.42), a separate Qualcomm download under its license |
| Does the Android library include the Qualcomm dispatch library? | No. The AAR holds only `liblitertlm_jni.so`; the guide builds the dispatch library from source with Bazel and the NDK, and documents only a command-line binary |
| Known problems | An open issue reports a QNN version mismatch on an SM8750 phone |

**Decision:** stay on GPU. **Reason:** GPU gives a 715 ms first token; the NPU path needs a from-source native build with an unproven gain. Revisit when a prebuilt SM8750 file and an Android dispatch package are published.

**Side finding:** the repo also has `gemma-4-E2B-it-gpu.litertlm` (2.34 GB), a GPU-specific build. Benchmark it against the current file.

Sources: [model files](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main), [QNN version issue](https://github.com/google-ai-edge/LiteRT-LM/issues/2226), [LiteRT-LM NPU guide](https://developers.google.com/edge/litert/next/litert_lm_npu)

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
