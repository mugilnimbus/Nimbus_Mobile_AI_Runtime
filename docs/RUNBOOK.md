# Runbook

For the person who looks after Nimbus AI: how to see what it does, what a problem means, and what to check before a release.

## See what it does

| Question | Where |
|---|---|
| Is a model loaded, on which chip, how fast | **Home**. Tap the first card for all speeds |
| Who asks now, and how did the last 50 requests end | **Apps** |
| What the server did | `adb logcat -s NimbusServer`. It shows loads, unloads, reasons and errors, never content |
| Is the server running | `adb shell ps -A \| grep com.nimbus.ai.runtime` |
| Graphics memory of the phone | `adb shell dumpsys gpu --gpumem` |

## Processes

| Process | Runs while |
|---|---|
| `com.nimbus.ai.runtime` | The screen is open, or a client wakes a frozen Nimbus AI |
| `com.nimbus.ai.runtime:server` | An app is connected, a model is in memory, or a download runs |
| `com.nimbus.ai.runtime:pictures` | A request has a picture, about 0.2 s |

## Problems

| Sign | Cause | Action |
|---|---|---|
| `NOT_ENOUGH_MEMORY` | Less memory is available than the model needs with this context | Close apps, or choose a smaller context |
| `NO_MODEL` with a model installed | Its file changed, or the default is an embedding model | Models shows **File changed**. Remove and download it |
| `MODEL_LOAD_FAILED` | The engine refused the model on the GPU and on the CPU | Read the log. An imported file can need a newer LiteRT-LM |
| `ENGINE_FAILED` again and again | The engine stops during an answer, or an answer does not fit its schema | Try without the schema. If a crash is in the log, report it with the request ID |
| `BUSY` for 10 minutes for one app | Two requests of the app crashed the engine within 10 minutes | Find the request in the log of the client. The pause ends on its own |
| `BUSY` with a short wait | The queue is full, or the app started 60 requests in a minute | The client waits `retryAfterMs` |
| `CANNOT_START` | The phone did not start the server in 10 s | Open Nimbus AI, and allow autostart |
| Home shows **The GPU is off after a crash** | The server stopped inside the engine, so `Auto` uses the CPU | Select **Try again**. An update of the app, the model or the phone does this too |
| The model stays in memory | An answer runs, the idle time is **Never**, or you loaded it by hand | Home shows it. The power button beside the model frees it |
| A next answer waits up to 8 s after a stop | The engine cannot stop while it reads a long chat | No action |
| A download is complete but not installed | The phone did not start the closed app | Open Nimbus AI |

## Checks before a release

Use Nimbus AI Dev with the shrunk code and the sample app.

| Area | Check |
|---|---|
| Answers | Text, a tool call and its result, a schema, a picture, a sound, reasoning, a cut-off answer |
| Chats | A follow-up uses the cache. Two apps with the same key get their own answers |
| Queue | Two apps at the same time, a background request, a stop, a time limit, a full queue |
| Access | Refuse, allow, remove during an answer, another signing key |
| Failures | A killed server, a server that ended while the screen is hidden for 12 s, a crash during an answer, a changed model file, a broken picture |
| Memory | A load, an idle unload, an unload after the last app leaves, too little memory |
| Screens | Each tab, a download with the app in the background, an import, light and dark |
| Time | 30 minutes with a visible client: every request is answered |
| Privacy | A marked text is not in the log and not in a file after the request |
