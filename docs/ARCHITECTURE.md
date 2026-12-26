# Architecture

Nimbus AI · 2.0 · **Status: draft, shape approved, not implemented.** The design of 1.x is in [HIGH_LEVEL_ARCHITECTURE.md](project/HIGH_LEVEL_ARCHITECTURE.md).

It answers the [requirements](REQUIREMENTS.md) and serves the [client contract](API.md).

## Shape

| Option | Gives | Costs | Result |
|---|---|---|---|
| One app, one process (as 1.x) | The least code | An engine crash closes the screen and the server together. Fails NFR-010 | Rejected |
| **One app, two processes: screen and server** | The screen survives an engine crash. Ending the server process returns all its memory | The two processes cannot share objects or settings files | **Chosen** |
| One app, three processes: screen, server, engine | Clients keep their connection when the engine crashes | One more process to keep alive, one more copy of each streamed text | Rejected: the SDK already reconnects after a crash |

## Parts

```text
Client app ── SDK ──┐                    ┌── Screen process: Home, Models, Apps, Settings, Try it
                    │ client contract    │ client contract (Try it) + private control interface
                    ▼                    ▼
Server process:  gate ──▶ queue ──▶ conversation ──▶ engine ──▶ LiteRT-LM (GPU, CPU)
                            │                          │
                            └──── lifecycle ───────────┘      models · settings
```

| Part | Layer | Owns | Must not |
|---|---|---|---|
| `gate` | Core | Caller identity, access grants, input limits, one ending for each request | Know the engine |
| `queue` | Core | Order, fairness, time limits, cancel | Read content |
| `conversation` | Core | Request to engine turns, cache lookup by app and key, token budget | Store text on disk |
| `engine` | Platform | The adapter for LiteRT-LM, GPU and CPU choice, crash record | Know apps or access |
| `lifecycle` | Platform | Load, idle timer, memory watch, heat, foreground notification | Be changed by a client |
| `models` | Platform | Catalog, download, checksum, deletion | Load a model |
| `settings` | Platform | One settings record, written only by the server process | Be read from a file by the screen |
| `sdk` | Public | Connect, signature check, events, one retry | Depend on the app's code |

## Rules

- The screen has no short cut to the engine. Try it uses the client contract.
- One state holder owns "which model is loaded". The metrics only show it.
- The engine keeps one live chat. Another chat is rebuilt from its request, because a switch between two live chats takes 4.7 s and a rebuild of 1,443 tokens takes 1.6 s.
- After a crash, each side makes a new connection. HyperOS refuses the automatic restart.
- `conversation` breaks up the model's control marks in every client string.
- `engine` compares the output count with the limit, because LiteRT-LM reports `stop` for a cut answer.
- A cancelled chat leaves the cache.
- One function ends a request. It sends the final event and starts the idle timer again.
- The client interface and the control interface are two services. Only Nimbus AI's own user ID can call the control interface.

## Evidence

| Spike | Result | Open |
|---|---|---|
| [binder-alive](../.spikes/binder-alive/README.md) | A stopped server started 40 of 40 times with autostart off | 30 minutes with a separate client app |
| [chat-rebuild](../.spikes/chat-rebuild/README.md) | Passed | — |
| [server-process](../.spikes/server-process/README.md) | Passed, 10 of 10 crashes | — |
| [control-marks](../.spikes/control-marks/README.md) | Failed: marks in client text become control tokens. Breaking them up works, 11 of 11 | — |
| [gpu-budget](../.spikes/gpu-budget/README.md) | E2B passed for idle current, memory and first text. It failed for tokens per mAh: 56 against 90. E4B, the default on phones with 12 GB or more, failed these first targets and has its own in NFR-003, NFR-006 and NFR-007 | E4B: a 10-minute run, the idle current, and more than one cold start |
