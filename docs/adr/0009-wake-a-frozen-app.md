# ADR 0009: The SDK wakes a frozen Nimbus AI

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | US-005, AC-005.3, NFR-002 |

## Context

| Force | Detail |
|---|---|
| Problem | HyperOS freezes all processes of an app together, about 3 s after its screen is hidden. If the server process then ends, a new one is frozen from its first moment and never answers. The request fails with `CANNOT_START` until the person opens Nimbus AI |
| Evidence | Measured on the reference phone with autostart off. The earlier 40 of 40 starts were made without a frozen screen process |
| Constraint | The server ends without use (NFR-002), and Android can end it at any time to free memory |

## Decision

Nimbus AI has an exported service without an interface, `com.nimbus.ai.action.WAKE`, in the process of the screen. The SDK binds it only when the server did not connect in 0.5 s, and unbinds it after the connection.

## Alternatives

| Option | Rejected because |
|---|---|
| Keep the server process while the screen process exists | Android ends the server first when memory is short, so the failure stays |
| End the screen process with the server | The person loses the chat, and a choice in the photo picker |
| Ask the person to open Nimbus AI | Each app would stop working after a normal look at Nimbus AI |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | A request wakes Nimbus AI in about 3 s, 5 of 5 times in the release check. The normal start stays as fast as before |
| ⚠️ Cost | One more exported component. It reads nothing from the caller and returns nothing |
| ⚠️ Cost | An app without the SDK must do this step itself |
