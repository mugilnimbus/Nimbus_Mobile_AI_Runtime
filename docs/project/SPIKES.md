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

Status: **Researched, deferred.** **Decision:** the endpoint answers `POST /v1/embeddings` with 501 until LiteRT-LM is upgraded in its own change.

| Question | Finding |
|---|---|
| Can LiteRT-LM 0.16.1 make embeddings? | No embedding API in this version |
| Which route is current? | LiteRT-LM embedding models, for example `embedding-gemma-v2.litertlm` from LiteRT Community |
| Older route | AI Edge RAG SDK (`localagents-rag`); Google's newer pages point to LiteRT-LM and MediaPipe instead |
| Model size | EmbeddingGemma: 308 million parameters |

**Next step if approved:** upgrade LiteRT-LM, add the embedding model to the model library, serve `POST /v1/embeddings`, and add an embedding workload to the benchmark. The vector store (collections API) follows.

Sources: [LiteRT-LM embedding models](https://developers.google.com/edge/litert-lm/embedding_models), [EmbeddingGemma](https://developers.googleblog.com/en/introducing-embeddinggemma/), [EmbeddingGemma 2](https://developers.googleblog.com/en/google-ai-edge-with-embeddinggemma-2/)
