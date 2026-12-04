# Spikes

Short experiments that decide whether a design choice works, before it is built.

## NPU backend on Snapdragon 8 Elite (SM8750)

Status: **Researched, not run.** Needs an owner decision.

| Question | Finding |
|---|---|
| Does LiteRT-LM 0.16.1 support an NPU backend? | Yes: `Backend.NPU(nativeLibraryDir)` |
| Is there a Gemma 4 E2B build for this NPU? | Yes: `gemma-4-E2B-it_qualcomm_sm8750.litertlm` (3.02 GB) in `litert-community/gemma-4-E2B-it-litert-lm` |
| What else does it need? | Qualcomm QNN runtime libraries on the device, under Qualcomm's license |
| Known problems | An open LiteRT-LM issue reports a QNN library version mismatch with this file on an SM8750 phone |
| Expected gain | Not measured. GPU already gives 715 ms first token for the Finance workload |

**Next step if approved:** download the SM8750 build, add the QNN libraries, run `bench/run.py --backend NPU`, compare energy and speed with GPU.

Sources: [model files](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main), [QNN version issue](https://github.com/google-ai-edge/LiteRT-LM/issues/2226), [LiteRT-LM NPU guide](https://developers.google.com/edge/litert/next/litert_lm_npu)

## On-device embeddings for personal RAG

Status: **Researched, not run.** Needs an owner decision.

| Question | Finding |
|---|---|
| Can LiteRT-LM 0.16.1 make embeddings? | No embedding API in this version |
| Which route is current? | LiteRT-LM embedding models, for example `embedding-gemma-v2.litertlm` from LiteRT Community |
| Older route | AI Edge RAG SDK (`localagents-rag`); Google's newer pages point to LiteRT-LM and MediaPipe instead |
| Model size | EmbeddingGemma: 308 million parameters |

**Next step if approved:** upgrade LiteRT-LM, add the embedding model to the model library, serve `POST /v1/embeddings`, and add an embedding workload to the benchmark. The vector store (collections API) follows.

Sources: [LiteRT-LM embedding models](https://developers.google.com/edge/litert-lm/embedding_models), [EmbeddingGemma](https://developers.googleblog.com/en/introducing-embeddinggemma/), [EmbeddingGemma 2](https://developers.googleblog.com/en/google-ai-edge-with-embeddinggemma-2/)
