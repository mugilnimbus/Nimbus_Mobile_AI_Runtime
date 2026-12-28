# Protocol

**Owns:** The private commands and the state between the screens and the server.
**Does not own:** Carrying out a command, drawing the state.

## Public interface

| Function | Input | Output | Errors |
|---|---|---|---|
| `CONTROL_SERVICE` | — | The action that the screens bind to | — |
| `ControlAction` | — | The names of the commands | — |
| `ServerState.toJson()`, `ServerState.of(json)` | The state | The same state in the other process | `JSONException` |
| `ServerSettings.with(key, value)` | One setting | The changed settings | `IllegalArgumentException` |
| `AppGrant`, `RecentRequest`, `OpenRequest`, `EngineState`, `Problem` | — | The parts of the state | — |

## Rules

| # | Always true |
|---|---|
| 1 | `ServerState.of(state.toJson())` equals the state. |
| 2 | The state holds no text of a request or an answer. |
| 3 | Both sides are the same app version, so the format can change with each release. |
| 4 | `contextMemory` comes from `lifecycle`. A screen does not calculate it. |

## Uses

| Component | For |
|---|---|
| `models` | Models and downloads in the state |
