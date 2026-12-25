# NPU without the QNN libraries

**Question:** does Gemma 4 E2B still run on the NPU when the APK leaves out Qualcomm's QNN libraries?

**Pass test:** the model loads on the NPU, answers, and writes as fast as with the libraries.

**Setup:** Xiaomi 15 Ultra (SM8750), GenieX 0.13.0, debug APK, Gemma 4 E2B NPU pack, one chat question asked twice on each build.

**Run:** `./gradlew -I .spikes/no-qnn/noqnn.gradle :ai-runtime:assembleDebug`

| | With QNN | Without QNN |
|---|---|---|
| Compressed APK content | 145 MB | 66 MB |
| Loads on | NPU | NPU |
| Decode | 28 and 27 tok/s | 28 and 29 tok/s |

**Result:** passed. The NPU path uses llama.cpp's own `libggml-hexagon` and `libggml-htp-*` libraries. QNN serves GenieX's QAIRT plugin, which Nimbus AI does not use.

**Not tested:** a release build, other Snapdragon chips, and a reply schema on the NPU.
