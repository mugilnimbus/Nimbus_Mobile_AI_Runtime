# ADR 0008: Pictures are decoded in an isolated process

| Field | Value |
|---|---|
| Status | Accepted |
| Version | v2.0.0 |
| Requirements | US-008, NFR-014, AC-008.6 |

## Context

| Force | Detail |
|---|---|
| Problem | Pictures come from other apps, and often from the web. Native code decodes them in the process that holds the prompts and grants of every app |
| Constraint | Android 8.1 to 10 phones often have no new security fixes |

## Decision

A small service with `isolatedProcess` decodes each picture, makes it smaller, and returns raw pixels. The server checks the size and gives the engine a clean picture. The process runs only for requests with pictures.

## Alternatives

| Option | Rejected because |
|---|---|
| Decode in the server process | A fault in the decoder reaches the private data of every app |
| Accept only pictures from the camera | Clients send receipts and pictures from the web |

## Consequences

| Effect | Detail |
|---|---|
| ✅ Benefit | A decoder fault ends one small process, and the request fails |
| ⚠️ Cost | A third short process, and a small delay for each picture. The delay is not measured |
