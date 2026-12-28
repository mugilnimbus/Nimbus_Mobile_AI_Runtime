# ADR 0011: One search model for text, pictures, sound and video

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | US-013, AC-013.1 to AC-013.6 |

## Context

| Force | Detail |
|---|---|
| Need | An app wants to find a photo, a recording or a video with a question in words |
| Constraint | LiteRT-LM reads text, pictures and WAV sound. It has no input for a video |
| Constraint | On the CPU a picture takes 1.6 s. On the GPU it takes 0.4 s |
| Constraint | The time and the memory grow much faster than the number of pictures. 32 in one input took 121 s and 8 GB |

## Decision

EmbeddingGemma 2 740M replaces the text-only 270M. One `embed` call takes text, pictures, sound or a mix. Text and sound run on the CPU, pictures on the GPU. The parts for pictures and sound load with the first request that needs them.

The SDK turns a video into at most 8 pictures and 30 seconds of sound, inside the client app.

## Alternatives

| Option | Rejected because |
|---|---|
| Keep both models | They give the same text vectors, and the person must choose between them |
| A call for each kind of input | One vector can need text and a picture together |
| Decode videos in the server | A video decoder is a large target for a harmful file. The client can read its own video |
| Load all parts at once | Text search would need the memory of parts that it does not use |
| More pictures of a video | One, four and eight pictures found the same videos in the test |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | One index for notes, photos, recordings and videos |
| ✅ Benefit | Text vectors of the old model stay right: both models gave equal vectors for 23 texts |
| ⚠️ Cost | The download grows from 165 MB to 485 MB |
| ⚠️ Cost | Everyday sounds are often not found: 46 of 100 in the first five |
| ⚠️ Cost | Pictures share the GPU with an answer that runs |
