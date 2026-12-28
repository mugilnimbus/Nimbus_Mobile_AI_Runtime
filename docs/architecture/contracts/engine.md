# Engine

**Owns:** The chat model in memory, the one live chat, and every call to LiteRT-LM for an answer.
**Does not own:** Apps, access and the order of requests.

## Public interface

| Function | Input | Output | Errors |
|---|---|---|---|
| `AnswerWork(engine, request)` | `ServerRequest` | The `Work` that `queue` runs | — |
| `answer(request, output)` | `ServerRequest` | `Answer` with the exact token counts of the engine | `NO_MODEL`, `TOO_HOT`, `NOT_ENOUGH_MEMORY`, `CONTEXT_EXCEEDED`, `UNSUPPORTED_INPUT`, `MODEL_LOAD_FAILED`, `ENGINE_FAILED` |
| `load(id)`, `unload(reason)`, `withoutModel(id, action)` | Model id | False if an answer runs | `NO_MODEL` |
| `stop(request)`, `forgetChats()` | — | The answer stops soon, the live chat leaves memory | — |
| `state`, `chosenModel()`, `contextTokens(model)` | — | What is loaded, and what answers next | — |
| `watch(loaded, byHand, unload)` | How to unload | A job that applies the rules of `lifecycle` | — |

## Rules

| # | Always true |
|---|---|
| 1 | One chat model is in memory at most. |
| 2 | One answer runs at a time. |
| 3 | A token count is the engine's exact number, never an estimate. |
| 4 | The live chat only saves time. Each request brings its whole conversation. |

## Uses

| Component | For |
|---|---|
| `lifecycle` | Memory, heat and idle rules |
| `conversation` | Which turns the model reads |
| `gpu` | Whether the GPU may be used |
| `models`, `settings` | The file and how to load it |
| `queue`, `wire` | `Work`, events and the reply schema |
