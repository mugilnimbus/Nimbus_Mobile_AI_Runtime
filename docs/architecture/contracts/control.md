# Control

**Owns:** Carrying out the commands of the screens, and the list of recent requests.
**Does not own:** Any rule of the component that it calls.

## Public interface

| Function | Input | Output | Errors |
|---|---|---|---|
| `command(json, file)` | One `ControlAction` with its fields | A new state. A refusal is in `problem` | — |
| `watch(callback)`, `unwatch(callback)` | A screen | The state at once and after each change | — |
| `changed()` | — | Sends the state soon | — |
| `downloadEnded()` | — | Returns when the model is installed or refused | — |
| `busy` | — | True while a model file is being changed | — |
| `RecentRequests.add(request)`, `list()` | `RecentRequest` | The last requests, newest first | — |

## Rules

| # | Always true |
|---|---|
| 1 | It gets each component that it commands. It does not know the server that connects them. |
| 2 | It holds no rule of those components. |
| 3 | A removed app loses its grant first, and its requests second. |

## Data it owns

| Data | Where | Kept until |
|---|---|---|
| Recent requests, without content | Preferences | 50 newer requests ended |

## Limits

| Limit | Value |
|---|---|
| State to the screens | At most 4 times in a second |
