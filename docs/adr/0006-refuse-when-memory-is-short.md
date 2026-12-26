# ADR 0006: A load that does not fit is refused

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | US-003, AC-003.1 |

## Context

| Force | Detail |
|---|---|
| Problem | Android ends apps when a load takes more memory than is free |
| Constraint | E4B needs 5.38 GB with 8K of context. The reference phone had 6.9 GB available with no model loaded |

## Decision

If the free memory is below the measured need, the request fails with `NOT_ENOUGH_MEMORY`. Nimbus AI never changes to a smaller model on its own.

## Alternatives

| Option | Rejected because |
|---|---|
| Answer with an installed E2B | The person chose the model. Worse answers would come without a notice |
| Load without a check | Android ended Nimbus AI and other apps in a test |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | The server stays alive, and the client can try again |
| ⚠️ Cost | A person with many open apps can get no answer. The screen says why, and how much memory is missing |
