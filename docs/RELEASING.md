# Releasing

A pushed version tag starts `.github/workflows/release.yml`. It tests, builds, signs, checks and publishes.

## Before the tag

1. Run the unit tests and the model check in [Development](DEVELOPMENT.md#tasks).
2. Build the shrunk dev app with `./gradlew :ai-runtime:assembleRelease -Pdev`, and install it on the phone.
3. Run the phone checks in [Runbook](RUNBOOK.md#checks-before-a-release), and the quality test with `--label <version>`.
4. In `ai-runtime/build.gradle.kts`, set `versionName` and raise `versionCode`. The SDK gets the same version.
5. In `CHANGELOG.md`, give the version its own section.
6. Commit as `chore(release): v<version>`.

## Publish

| Kind | Version | Result |
|---|---|---|
| Beta | `2.1.0-beta.1` | A pre-release. GitHub does not offer it as the latest version |
| Release | `2.1.0` | The latest version |

```bash
git tag -a v2.1.0-beta.1 -m "v2.1.0-beta.1"
```

```bash
git push origin main v2.1.0-beta.1
```

A beta comes before each release. The release has the code of the last beta that passed its checks.

| File | For |
|---|---|
| `nimbus-ai-<version>.apk` and `.sha256` | Phone owners |
| `nimbus-ai-sdk-<version>.zip` and `.sha256` | Developers of client apps: Maven folder, AIDL files, contract and guide |

## After the release

1. Compare the checksum of the published APK, and install it over the previous version.
2. Check that the models, the allowed apps and the settings are still there.
3. Ask one question in Try it, and one through a client app.

## The signing key

The workflow reads the key from four repository secrets, named at the top of the workflow file. Client apps trust only this key, so the workflow stops if the certificate is not the one in the [contract](API.md#without-the-sdk).

## Go back

Android does not install an older version over a newer one. Publish the old code again with a higher `versionCode`.
