# binder-alive

**Status: stopped** · Time box: 2 hours

| Field | Value |
|---|---|
| Question | Does the phone start a stopped server for a bound client, and keep it running with the client visible, then hidden? |
| Pass test | 20 of 20 starts with autostart off. No pause over 2 s in a 30-minute stream with the client visible. The same for 5 minutes after the client is hidden |
| Setup | A small server app and a small client app without a model; the server sends one number each 100 ms. Runs with and without a foreground notification, started from the bound service. Xiaomi 15 Ultra, Android 17, HyperOS |
| If it fails | Keep a notification for each request, or ask the person to allow autostart |

## Result

The start is proven. Staying alive for 30 minutes with a separate client app is not tested; the sample client app of the 2.0 beta tests it.

| Case | Result |
|---|---|
| Server force-stopped, then bound, autostart off | 20 of 20 started. First event after 83 to 118 ms |
| Server killed, then bound, autostart off | 20 of 20 started. First event after 91 to 118 ms |
| Client hidden for 25 s, server with a notification, one run | The phone paused the **client** for 19 s. The server kept sending, and all 370 events arrived later |
| Service crashed while bound | HyperOS refused the automatic restart (`Reject RestartService`). A new bind started it at once |

**Decision:** no wake service. The SDK unbinds and binds again when the server dies; it does not wait for Android to restart it. A client that waits for an answer while hidden needs its own foreground service.
