# Development

## Repository layout

| Folder | Holds |
|---|---|
| `ai-runtime/` | The Android app: screens, and the server in `server/` |
| `ai-contract/` | The AIDL files and constants of the client contract, and [example requests and events](../ai-contract/fixtures/README.md) |
| `sdk/` | The Kotlin SDK for client apps |
| `sdk-testing/` | `FakeNimbusClient`, for the unit tests of client apps |
| `sample/` | A small client app. The phone tests drive it |
| `bench/` | The quality test and the results |
| `docs/` | Requirements, contract, architecture, decisions, security |
| `spikes/` | [Experiments](../spikes/README.md) that decided a design question |
| `scripts/` | Setup and checks |

## Build

You need JDK 17, Android SDK Platform 35, Node.js, Bash and [uv](https://docs.astral.sh/uv/). Run every command from the repository root. On Windows, write `gradlew.bat` for `./gradlew`.

1. Get the code.

   ```bash
   git clone https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime.git
   ```

2. Check the tools, and build the dev app and the sample.

   ```bash
   uv run --no-project python scripts/setup.py
   ```

3. Install both on the phone.

   ```bash
   adb install -r ai-runtime/build/outputs/apk/debug/ai-runtime-debug.apk
   ```

   ```bash
   adb install -r sample/build/outputs/apk/debug/sample-debug.apk
   ```

Nimbus AI Dev (`com.nimbus.ai.runtime.dev`) installs beside the released app and has its own models. `assembleRelease -Pdev` builds it with the shrunk code of a release.

## Tasks

| Task | Command |
|---|---|
| Every check that needs no phone. CI runs the same | `uv run --no-project python scripts/check.py` |
| Check the code against the [component map](architecture/components.toml) | `uv run --no-project python scripts/structure.py` |
| Unit tests | `./gradlew :sdk:testDebugUnitTest :sdk-testing:testDebugUnitTest :ai-runtime:testDebugUnitTest --dependency-verification=strict` |
| SDK archive for client apps, in `build/sdk/` | `./gradlew sdkZip` |
| Build a client app from the [integration guide](INTEGRATION.md) | `uv run --no-project python scripts/check_guide.py`, then `./gradlew -p var/guide :app:testDebugUnitTest :app:assembleDebug` |
| Quality test on the phone | `uv run bench/quality.py` |
| Check the architecture model | `node docs/architecture/check.mjs` |
| Check a release APK | `scripts/check-apk.sh <file.apk>` |
| Change a dependency | Add `--write-locks --write-verification-metadata sha256` to the build, then read the diff of the lock files and `gradle/verification-metadata.xml` |
| Launcher icon from `branding/` | `uv run branding/make_icons.py` |

The app needs a real phone: the model runs on the GPU of a 64-bit ARM phone, not in the emulator.

## Test a client app against the dev app

1. Install Nimbus AI Dev, and download a model in it.
2. Read the SHA-256 of the key that signed it. For a build from this computer:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -storepass android | grep SHA256
   ```

3. In the debug build of the client, add `<package android:name="com.nimbus.ai.runtime.dev" />` to `queries`, and create the client with `NimbusClient(context, NimbusTarget.dev("<SHA-256>"))`.

## Troubleshooting

| Problem | Cause and fix |
|---|---|
| `Dependency verification failed` | A dependency is new or changed. See **Change a dependency** |
| `Unsupported class file major version 69` | LiteRT-LM ships Java 25 class files. The root `build.gradle.kts` sets an R8 version that reads them; do not remove it |
| Tests pass, but the phone throws `PatternSyntaxException` | Android refuses a `}` that is not escaped in a regular expression. `AndroidRegexTest` finds it |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | The installed app has another key |
| The dev app uses the CPU after a crash test | Select **Try again** on Home |
