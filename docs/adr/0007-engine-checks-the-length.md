# ADR 0007: The engine checks the length of a conversation

| Field | Value |
|---|---|
| Status | Accepted. [ADR 0010](0010-rolling-context.md) replaces the refusal of a long chat |
| Version | v2.0.0 |
| Requirements | US-007, AC-007.2, AC-004.1 |

## Context

| Force | Detail |
|---|---|
| Problem | A client must know that a conversation is too long, and how long it is |
| Constraint | LiteRT-LM has no function that counts tokens without a chat |

## Decision

The server sends the conversation to the engine. LiteRT-LM refuses one that is too long in about 10 ms, before it reads it. The server sends `CONTEXT_EXCEEDED` with the count from that error. For an accepted conversation, the engine's own counts come with the `completed` event. The server never sends an estimate.

## Alternatives

| Option | Rejected because |
|---|---|
| Read the count at the first text | The call waits until the answer is complete, 12.5 s in the test, so the stream freezes |
| Estimate the tokens from the characters | Wrong for many languages, and not needed |
| Add a tokenizer to the server | A second copy of the model's rules, which can differ from the engine |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | An exact answer at no cost: [context-limit](../../.spikes/context-limit/README.md) |
| ⚠️ Cost | The count is read from the text of an error. A test must fail if a new version of LiteRT-LM changes that text. Without the count, the event has no `requiredTokens` |
| ⚠️ Cost | The model must be loaded before the length is known |
