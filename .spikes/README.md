# Spike list

| ID | Question | Status | Result | Decision |
|---|---|---|---|---|
| [npu-qualcomm](npu-qualcomm/), [genie](genie/) | Can the Snapdragon NPU run Gemma 4? | passed | See [SPIKES.md](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/v1.3.0-beta.1/docs/project/SPIKES.md) | GenieX with llama.cpp |
| [no-qnn](no-qnn/README.md) | Does the NPU work without Qualcomm's QNN libraries? | passed | Same speed; APK content 145 MB → 66 MB | Built: the APK leaves them out |
| [one-engine](one-engine/README.md) | Can one llama.cpp engine read on the NPU and write on the GPU with one copy of the model? | failed | The hand-over takes 3 ms, but the GPU writes at 26 tok/s against the NPU's 35, and the weights are held twice | Keep separate engines; look again when llama.cpp's GPU decode is faster |
| [shared-memory](shared-memory/README.md) | Can the NPU and the GPU run E2B from one copy of the weights? | passed | GPU model memory 1,435 MB → 27 MB, same speed and quality | Works. The NPU alone still writes faster |
| [gpu-decode](gpu-decode/README.md) | Can llama.cpp's GPU decode pass 46 tok/s? | stopped | 24.7 → 29 tok/s with MTP | The NPU writes the answers |
| [npu-first](npu-first/README.md) | Can the NPU check guessed tokens faster, with the same output? | passed | 21–35% faster writing with MTP, same text | [NPU_ENGINE_DESIGN.md](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/v1.3.0-beta.1/docs/project/NPU_ENGINE_DESIGN.md), proposed |
| [npu-app](npu-app/README.md) | Can a normal app use the NPU through our own llama.cpp build? | passed | Full speed inside an app; 96 answers without a crash | Slice 1 can start |
| [npu-e4b](npu-e4b/README.md) | Does the NPU engine run E4B inside an app? | failed | Correct answers at 18 tok/s, but Android stopped the app in 2 of 2 busy-phone runs. The GPU: 27 tok/s, alive in 2 of 2 | E4B stays on the GPU |
| [gpu-recall](gpu-recall/README.md) | Do 16-bit numbers make E2B misread long text on the GPU? | passed | 3 of 12 facts with 16 bits, 11 of 12 with 32 bits. E4B is right with both | 32 bits for E2B only |
