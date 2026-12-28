# One copy of the weights for the NPU and the GPU

**Question:** can the Adreno GPU read memory allocated for the Hexagon NPU in place, at full speed?

**Pass test:** correct data, no copy, and at least 90% of the speed of the GPU's own memory.

**Setup:** Xiaomi 15 Ultra (SM8750), 512 MB from `rpcmem_alloc`, imported into OpenCL with `cl_qcom_dmabuf_host_ptr`, best of 6 reads.

| Memory | GPU read speed | Data |
|---|---|---|
| The GPU's own buffer | 65.6 GB/s | Correct |
| NPU memory, I/O-coherent | 63.5 GB/s | Correct |
| NPU memory, write-back | 65.1 GB/s | Correct |
| NPU memory, uncached | 65.3 GB/s | Correct |

The CPU sees a GPU write to the I/O-coherent import without a copy.

**Result:** passed.

**Note:** the public OpenCL headers do not define `CL_MEM_DMABUF_HOST_PTR_QCOM`. `share.c` uses `0x411D`, which this driver accepts.

## Real weights

**Question:** can Gemma 4 E2B run on both chips from one copy of its weights, with the same quality and speed?

**Result:** passed. `one-copy.patch` for llama.cpp `0e0a8c2` also holds the change of [gpu-decode](../gpu-decode/README.md).

| Part | How it works |
|---|---|
| Layer and output weights | The NPU loads and tiles them. The GPU opens the same memory, and `mul_mat_htp_tiled.cl` reads the NPU's 32×32 tiles |
| Embedding tables | Both chips read the mapped model file |
| Chat memory | Copied from the NPU to the GPU: 11.7 MB in 2–8 ms for 964 tokens |

| | Two copies | One copy |
|---|---|---|
| Model memory on the GPU | 1,435 MB | 27 MB |
| Embedding tables | 1,668 MB for each chip | One mapped file |
| Time to load both | 11.8 s | 3.0 s |
| Decode on the GPU | 23.7 tok/s | 23.0 tok/s |
| 20 answers in a row | No crash | No crash |

Quality, as mean negative log probability (lower is better) with the correct first guesses in brackets:

| Text | GPU, own copy | GPU, shared copy | NPU |
|---|---|---|---|
| Prose, 924 tokens | 3.9910 (325) | 3.9907 (327) | 3.9885 (328) |
| List, 960 tokens | 0.9389 (738) | 0.9384 (739) | 0.9359 (739) |

Time to check several tokens in one pass, all outputs on:

| Tokens | GPU, own copy | GPU, shared copy | NPU |
|---|---|---|---|
| 1 | 39 ms | 41 ms | 28 ms |
| 4 | 53 ms | 56 ms | 52 ms |
| 8 | 178 ms | 99 ms | 66 ms |

**Finding:** one copy works, but the NPU is faster than the GPU at every size, so a split does not speed up E2B.

**Not tested:** both chips computing at the same time, E4B, pictures, battery use, long chats, and MTP on the shared copy.

## Run

- `share.c`: build with the NDK's `aarch64-linux-android34-clang` against `libOpenCL.so` and `-ldl`, copy it to the phone and start it.
- `engine.cpp`: apply the patch, build it as an llama.cpp example with the `arm64-android-snapdragon-release` preset, then run `./llama-handoff model.gguf prompt.txt 120 HTP0 GPUOpenCL 2 shared`. `SCORE=1` and `CHECK=1` print the two tables above.
