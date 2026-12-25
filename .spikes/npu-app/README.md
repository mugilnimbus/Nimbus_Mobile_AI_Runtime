# The NPU engine inside an app

**Question:** can a normal Android app use the Hexagon NPU through the project's own llama.cpp build?

**Pass test:** E2B answers on the NPU inside an app, at the speed of the command-line test, with 20 answers and no crash.

**Result:** passed.

Xiaomi 15 Ultra (SM8750), charging over USB · llama.cpp `0e0a8c2` with [npu-few-rows.patch](../npu-first/README.md) and [one-copy.patch](../shared-memory/README.md) · Gemma 4 E2B Q4_0 with its MTP draft · at most 3 guesses, limit 0.5 · temperature 0 · 200 tokens at most

| Answer | Command line | Inside the app |
|---|---|---|
| Story | 41.6 tok/s | 41.0 tok/s |
| JSON list | 80.9 tok/s | 82.2 tok/s |
| Explanation | 44.7 tok/s | 52.4 tok/s |

The two programs differ in how they start an answer, so the explanation's text is not the same.

| Check | Result |
|---|---|
| Open the model | 4.3–4.6 s |
| Open and close 5 times | No crash, the same answer each time |
| Read 2,023 tokens, 8K context | 230 ms |
| Write without a pause for 6.5 minutes | 96 answers, no crash. Each question gave the same text all 32 times |
| Heat | Battery 37.0 → 42.8 °C. Android reported no heat limit |
| Speed when warm | JSON 82 → 73 tok/s after about 40 s, and 65 tok/s after 6 minutes |
| Free memory | About 3.5 GB less while loaded. This includes the cached model file |

## What an app needs

| Need | Why |
|---|---|
| `<uses-native-library android:name="libcdsprpc.so">` | The app's channel to the NPU |
| `useLegacyPackaging = true` | The NPU loads `libggml-htp-v79.so` from a real folder |
| Android 14 in this build | The toolchain preset targets API 34. An older target is not tested |

**Not tested:** stopping an answer, keeping a chat between questions, a prompt above 2,048 tokens, an NPU crash, the app in the background, two apps on the NPU at once, and other phones.

## Run

1. Prepare llama.cpp as in [npu-first](../npu-first/README.md), then run `native/build.sh`.
2. From the project root, run `./gradlew -p .spikes/npu-app :app:assembleDebug`, and install the APK.
3. Copy the two E2B files and prompts named `p_<name>.txt` to the app's external files folder.
4. Start `MainActivity` with `--es prompts story,json --ei rounds 1`. The results are in `result.txt`.
