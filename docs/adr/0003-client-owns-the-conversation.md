# ADR 0003: The client sends the whole conversation

| Field | Value |
|---|---|
| Status | Accepted. With [ADR 0010](0010-rolling-context.md), the server chooses what the model reads of a long chat |
| Version | v2.0.0 |
| Requirements | US-007, NFR-008, NFR-013, NFR-014 |

## Context

| Force | Detail |
|---|---|
| Problem | In 1.x the server holds each chat. A restart loses it, and the server shortens long chats itself |
| Constraint | No content on disk |

## Decision

Each request holds the whole conversation, with its pictures and audio. The server keeps only a cache.

## Alternatives

| Option | Rejected because |
|---|---|
| Sessions in the memory of the server | Lost when Android ends the process |
| Sessions on disk | The private content of other apps would stay on the phone |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | A killed server loses nothing, and the client decides what to shorten |
| ⚠️ Cost | The client stores and sends pictures again, at most 4 in a request |
