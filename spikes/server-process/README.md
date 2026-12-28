# server-process

**Status: passed** · Time box: 2 hours

| Field | Value |
|---|---|
| Question | Does an engine in its own process leave the screen alive after a crash, and return its GPU memory when it ends? |
| Pass test | 10 of 10 forced crashes leave the screen open. GPU memory returns to within 100 MB of the value before the load |
| Setup | Xiaomi 15 Ultra, Android 17, HyperOS, LiteRT-LM 0.21.0, Gemma 4 E2B. A small app with an engine service in a second process |
| If it fails | Stay with one process and a crash record |

## Result

Setup: Xiaomi 15 Ultra, Android 17, HyperOS, autostart off, LiteRT-LM 0.21.0, Gemma 4 E2B on the GPU with 32-bit numbers and MTP, temperature 0. The steps ran in the debug build of Nimbus AI Dev, in a second process.

| Case | Result |
|---|---|
| The engine process gets a segmentation fault during an answer | The screen process stayed alive, 10 of 10 |
| GPU memory of the phone after each crash | Within 48 MB of the value before the runs |
| Automatic restart of the crashed service | Refused by HyperOS. A new connection starts it, 9 of 9 |

**Decision:** two processes. The screen and the SDK make a new connection after a crash.
