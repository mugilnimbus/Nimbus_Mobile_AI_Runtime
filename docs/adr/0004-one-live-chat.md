# ADR 0004: The engine holds one live chat

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | NFR-005, NFR-007, NFR-014 |

## Context

| Force | Detail |
|---|---|
| Problem | Several apps and chats use one model |
| Constraint | LiteRT-LM exchanges the whole cache when two open chats take turns |

Xiaomi 15 Ultra · Android 17 · Gemma 4 E4B · GPU · 8K context · [checks of 1.3.0-beta.1](../../bench/results/1.3.0-beta.1-checks.md)

| Case | First text |
|---|---|
| Change between two open chats | 10 to 17 s |
| Close the old chat, and read a chat with a picture again | 1.5 s |

## Decision

One live chat. A request that continues it reads only the new turns. Every other request closes it and is read from the start.

## Alternatives

| Option | Rejected because |
|---|---|
| Several open chats | 10 to 17 s for each change |
| A copy of the chat with `clone()` | 2.2 to 4.5 s for the copy with E2B: [chat-rebuild](../../.spikes/chat-rebuild/README.md) |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | Low memory, and no cache is shared between apps |
| ⚠️ Cost | A long chat is slow to read again: 11.5 s for 7,007 tokens with E2B |
