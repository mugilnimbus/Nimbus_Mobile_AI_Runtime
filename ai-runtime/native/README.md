# Nimbus NPU engine

llama.cpp for the Hexagon NPU, as one library with four functions. `NpuTextEngine.kt` uses it.

```bash
ai-runtime/native/build.sh
```

The script needs git and Docker. It writes to `out/`, which git ignores. Without `out/` the app still builds, and the NPU runs through GenieX.

| File | Content |
|---|---|
| `engine.cpp` | Chat template, reading, writing with guesses (MTP), stop, reply rules, reuse of the last chat |
| `patches/0001-…` | Faster passes of a few tokens on the NPU: [npu-first](../../.spikes/npu-first/README.md) |
| `patches/0002-…` | Own name for the NPU part, so it can live beside GenieX's copy |
| `exports.map` | Hides everything but the four functions |

| Output | Size |
|---|---|
| `libnimbus_npu.so` | 8.9 MB |
| `libnimbus-htp-v79.so`, the part that runs on the NPU | 2.1 MB |

llama.cpp is pinned at `0e0a8c2` (MIT license).
