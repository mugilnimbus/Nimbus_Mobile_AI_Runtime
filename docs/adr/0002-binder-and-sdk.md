# ADR 0002: Apps connect through Binder with an SDK

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | US-005, US-006, US-017, NFR-004, NFR-012 |

## Context

| Force | Detail |
|---|---|
| Problem | The 1.x HTTP access needs a port, a token that ends after 24 hours, and a wake service |
| Constraint | Any app that the person allows can connect, also apps of other developers |

## Decision

Binder, Android's built-in channel between apps, is the only access. A Kotlin SDK hides it. Large inputs go through pipes.

## Alternatives

| Option | Rejected because |
|---|---|
| Keep HTTP on 127.0.0.1 | Android cannot tell the server which app is calling, so each app needs a secret |
| Binder without an SDK | Each app must write the key check, the event order and the new connection itself |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | Android gives the identity of the caller. Binding started a stopped server 40 of 40 times: [binder-alive](../../.spikes/binder-alive/README.md) |
| ⚠️ Cost | Scripts, Termux and OpenAI libraries cannot connect. Each client must move. The 2.0 beta serves both ways |
