# Nimbus AI Runtime — low-level architecture

`ai-contract` defines the AIDL service/callback and JSON protocol envelopes under `com.nimbus.ai.contract`. Its Maven coordinate is `com.nimbus.mobile:nimbus-ai-contract:1.0.0`.

`InferenceService` is exported only behind `com.nimbus.ai.permission.USE_INFERENCE`, a signature-level permission. Clients bind with `com.nimbus.ai.action.INFERENCE`. Each open request creates a UUID session scoped to the verified Binder caller. Requests and stream events carry protocol, session, request, and sequence identity. Cancellation and explicit close are first-class operations.

`RuntimeEngine` and `RuntimeModelStore` own backend selection, model load/unload, context limits, sampling, concurrency, memory controls, and telemetry. The UI persists runtime preferences locally. Attachments are one-time content URI grants; Runtime does not retain client files after the request lifecycle unless the user explicitly imports a model.
