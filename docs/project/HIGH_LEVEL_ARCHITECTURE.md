# Nimbus AI Runtime — high-level architecture

1. The Runtime UI manages Chat, Models, Runtime telemetry, and Settings.
2. The model store validates imports/downloads and records capabilities without placing model bytes in app backup.
3. The session manager owns caller-isolated, explicitly closed conversations.
4. The inference engine loads Gemma 4 E2B, applies per-session generation settings, and emits ordered streaming events.
5. The Binder service authenticates same-signature clients and exposes protocol 3 through the separately versioned contract library.
6. Client applications own domain tools, tool validation, database access, and final side effects.

```mermaid
flowchart LR
  Client[Trusted client app] -->|signed Binder request| Service[Inference service]
  Service --> Session[Isolated session manager]
  Session --> Engine[LiteRT-LM engine]
  Engine --> Model[(Local model files)]
  Engine -->|ordered stream events| Service
  Service --> Client
  UI[Runtime UI] --> Session
  UI --> Store[Model store]
  Store --> Model
```
