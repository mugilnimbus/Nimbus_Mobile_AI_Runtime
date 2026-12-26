# ADR 0001: The screen and the server run in two processes

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | NFR-002, NFR-008, NFR-010 |

## Context

| Force | Detail |
|---|---|
| Problem | A crash in the engine library ends the whole process |
| Constraint | A loaded model takes about 5.4 GB, which must return to the phone |

## Decision

One app with two processes. The server process holds the gate, the queue and the engine. The screen process connects to it like a client.

## Alternatives

| Option | Rejected because |
|---|---|
| One process | An engine crash closes the screen and the server together |
| Three processes: screen, server, engine | One more process to keep alive, and one more copy of each streamed text. The SDK already connects again after a crash |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | The screen stayed open in 10 of 10 forced crashes: [server-process](../../.spikes/server-process/README.md) |
| ⚠️ Cost | The processes share no objects and no settings files. Only the server writes settings and grants |
