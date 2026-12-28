# Lifecycle

**Owns:** When a model must leave or may enter memory, the heat limit, and the foreground notification.
**Does not own:** Loading and unloading itself.

## Public interface

| Function | Input | Output | Errors |
|---|---|---|---|
| `PhoneMemory.requireRoom(model, contextTokens)` | The model that will load | Nothing, if it fits | `NOT_ENOUGH_MEMORY` |
| `PhoneMemory.read()` | — | Android's memory values, or null | — |
| `e4bMemory(contextTokens)` | Context length | Bytes that Gemma 4 E4B takes | — |
| `idleUnloadReason(…)`, `phoneNeedsMemory(…)`, `trimReleasesEngine(level)` | Idle time, free memory, Android's trim level | Whether a model must leave | — |
| `thermalRefusal(status)` | Android's heat status | A refusal, or null | `TOO_HOT` as a value |
| `Foreground.workStarted()`, `workEnded()`, `modelLeft()`, `show(service)`, `gone(service)` | Service events | Keeps the process unfrozen while work runs or a model is loaded | — |

## Rules

| # | Always true |
|---|---|
| 1 | Every load calls `requireRoom` first, for the chat model and the search model. |
| 2 | The need of a model stands only here. The settings screen gets it through the state of the server. |
| 3 | The search model has no measured need. Only Android's low-memory flag refuses it. |
| 4 | `Foreground` gets the service and the screen that it opens. It knows neither. |

## Uses

| Component | For |
|---|---|
| `models` | The model that will load |
| `requests` | `ServerFailure` |

## Limits

| Limit | Value |
|---|---|
| E4B, 4K / 8K / 16K context | 4.35 / 5.38 / 7.95 GB, measured on the reference phone |
| Checks before a refusal | 4, each 0.5 s apart |
