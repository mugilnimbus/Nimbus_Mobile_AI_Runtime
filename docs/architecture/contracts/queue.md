# Queue

**Owns:** Order, fairness, time limits, held data and cancelling of requests.
**Does not own:** The content of a request, the engine.

## Public interface

| Function | Input | Output | Errors |
|---|---|---|---|
| `reserve(ticket)` | `Ticket` | A place | `BUSY`, `INVALID_REQUEST` |
| `submit(ticket, work, elapsedMs)` | A request that has a place, and its `Work` | Runs the work when its turn comes | — |
| `stop(ticket, end)`, `stopAll(package, end)` | The request or the app, and its ending | One ending for each request | — |
| `acknowledge(caller, requestId, sequence)`, `delivered(ticket)` | Progress of the client | Frees the place | — |
| `open()`, `Ticket.record()` | — | What the screen shows | — |
| `Work` (other components implement it) | `EventStream` | The work gives the ending | `ServerFailure` |

## Rules

| # | Always true |
|---|---|
| 1 | Each lane runs one request at a time. |
| 2 | Each request gets exactly one ending. |
| 3 | The queue knows no engine. `engine` and `embed` give it their `Work`. |
| 4 | A running request keeps its place until the engine has returned. |

## Uses

| Component | For |
|---|---|
| `wire` | The events of a request |
| `protocol` | The record for the screen |

## Limits

| Limit | Value |
|---|---|
| Places for each app | 3 |
| Places in each lane | 9 |
| Starts for each app | 60 in a minute |
