# ADR 0005: The GPU runs every model, and E4B is the default

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v1.3.0 |
| Requirements | US-001, NFR-001, NFR-003, NFR-011 |

## Context

| Force | Detail |
|---|---|
| Problem | Two engines cannot share a chat, and E2B misses facts in long chats |
| Constraint | Battery comes before speed |

## Decision

LiteRT-LM on the GPU, with the CPU as the fallback. Gemma 4 E4B is the default on every phone. E2B stays as an optional download, without tests or targets. The measurements are in the [decision log](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/v1.3.0-beta.1/docs/project/DECISION_LOG.md).

## Alternatives

| Option | Rejected because |
|---|---|
| NPU | It runs only text, and a loaded model that waits draws about five times the current |
| E2B on every phone | It found 4 of 6 facts in a chat of 7,024 tokens. In use, its tool calls were also too weak; this was not measured. E4B found 6 of 6 |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | One engine for text, pictures and audio |
| ⚠️ Cost | E4B takes 5.4 GB and gives 50 tokens for each mAh, in a run of 70 to 90 s with an explanation as the answer |
| ⚠️ Cost | A phone without about 5.4 GB of free memory cannot answer: [ADR 0006](0006-refuse-when-memory-is-short.md) |
