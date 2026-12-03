# Nimbus AI Runtime — user intent

Nimbus AI Runtime is a normal, reusable on-device inference app rather than a Finance-specific model wrapper. It loads only user-selected supported local models, keeps sessions until the client explicitly closes them, retains each session's own immutable system prompt and message history, and streams responses with measurable runtime telemetry.

Non-negotiable boundaries:

- Each caller and session is isolated.
- Binder access requires a trusted app signed with the same certificate.
- Runtime never receives direct database, ledger, settings, credential, or Finance write access.
- Input capabilities are explicit and limited to what the selected model supports.
- Gemma 4 E2B is the supported Finance path; unsupported Qwen paths are not presented as Finance-compatible.
- Model weights, prompts, attachments, and session content remain on the device.
- Every distributable build has a new version.

Nimbus 1.0.0 is the first public release. Public version numbers and internal compatibility identifiers are maintained separately.

Runtime and Finance source are public under Apache-2.0. Each repository publishes its APKs as GitHub Release files. Nimbus_Finance holds the Finance app, its optional server and their user instructions. Runtime requires neither server nor Tailscale for local inference. No publishing tokens or automated release machinery are required. Public architecture/setup/security lives in README with a diagram; personal documents stay local.
