# Nimbus AI

**How can an Android app use a language model when its data must never leave the phone?**

Nimbus AI runs one language model on the phone and answers the apps that you allow. A follow-up question gets its first word in about 0.3 seconds, and no question, picture or answer leaves the phone.

It keeps one model on the graphics chip (GPU), gives each app its turn, and talks to the apps through Binder, Android's own channel between apps.

**[Download the app](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases)**

<p>
  <img src="docs/images/home.png" width="240" alt="Home: the server is ready, with free memory, temperature, speed and the models">
  <img src="docs/images/models.png" width="240" alt="Models: what is on the phone, and what each model reads">
</p>

## What it does

- Answers text, pictures and sound with Gemma 4, on the phone.
- Lets you decide which apps can use the model, and what each one can send.
- Serves several apps: they take turns, and an app where you wait goes before background work.
- Calls the tools of an app, and answers in a fixed JSON shape when the app needs it.
- Makes vectors of texts, pictures, sounds and videos for search, without waiting for a running answer.
- Frees the memory after 5 idle minutes, or sooner when the phone needs it.
- Has a chat of its own, so you can try the model first.

## What you need

| Item | Need |
|---|---|
| Phone | Android 15 or later, 64-bit ARM |
| Memory | 12 GB or more for Gemma 4 E4B, the recommended model |
| Storage | 3.5 GB for the model |

## Install

1. On the phone, open the [releases](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/releases) and download `nimbus-ai-<version>.apk`.
2. Open the file. If Android asks, allow the install.
3. Open Nimbus AI, go to **Models**, and download the model marked **Recommended**.
4. Tap **Try it** on Home and ask something.

An update installs over the old version and keeps your models and your allowed apps.

**From 1.x to 2.0:** first ask the makers of your other apps if they support Nimbus AI 2.0. An app that uses the old connection stops working after this update.

## Use it from another app

1. In the other app, choose the feature that needs the model.
2. Read who asks and why on the Allow screen, then select **Allow**.
3. To stop an app, open **Apps** in Nimbus AI and select **Remove**.

## Results

2.0.0-beta.1 · Gemma 4 E4B on the GPU · 8,192 tokens of context · Xiaomi 15 Ultra (Snapdragon 8 Elite, 16 GB), Android 17 · one phone

| Case | Measured |
|---|---|
| First word of a follow-up in a chat | 0.32 s or less in 19 of 20 |
| First word when the model must load first | 9.1 to 9.4 s |
| First answer about a picture | 1.5 s, then 0.6 s for the next question |
| Facts found in a list of 150 payments | 12 of 12 |
| Right tool with the right values | 10 of 10 |
| Receipts read into JSON without a mistake | 7 of 8 |

The method is in [bench/README.md](bench/README.md).

## Need to know

- Answers can be wrong. Check important facts.
- One model answers at a time. With several apps, some wait.
- A model in memory uses about 5.4 GB. If the phone does not have it free, Nimbus AI says so and does not load.
- Long answers use battery and warm the phone. When Android reports that the phone is too hot, Nimbus AI pauses.
- Nimbus AI keeps no chats of other apps, and lists only the time, length and ending of their requests.
- It uses the internet only when you download a model.
- Other models can be imported as `.litertlm` files, but they are not tested.

## Troubleshooting

| You see | Do this |
|---|---|
| "Not enough free memory" | Close large apps, or choose 4K under **Chat length** on Home, then try again |
| The first answer takes 10 seconds | The model loads. The next answers are faster. **Sleep after › Never** on Home keeps it loaded |
| "The GPU is off after a crash" | On **Home**, select **Try again** |
| **File changed** on a model | Remove it in **Models**, and download it again |
| A download does not finish with the app closed | Open Nimbus AI. It checks and installs the model |
| Another app says that Nimbus AI did not start | Open Nimbus AI once. On Xiaomi phones, also allow **Autostart** in the phone's app settings |
| Another app says that it has no access | Start its feature again, and select **Allow** |
| "The phone is too hot" | Wait a few minutes |
| Android refuses the update | The installed app is a build with another key. An uninstall also deletes its models |

More causes are in the [runbook](docs/RUNBOOK.md).

## Docs

| Reader | Page |
|---|---|
| Developer of a client app | [Integration guide](docs/INTEGRATION.md): from an empty project to a first answer |
| | [Client contract](docs/API.md): every field, limit, event and error |
| Developer of Nimbus AI | [Development](docs/DEVELOPMENT.md), [requirements](docs/REQUIREMENTS.md), [architecture](docs/ARCHITECTURE.md), [decisions](docs/adr/), [security](docs/SECURITY.md) |
| Maintainer | [Releasing](docs/RELEASING.md), [runbook](docs/RUNBOOK.md) |
| Everyone | [Changelog](CHANGELOG.md) |

## Credits and license

| Part | From | License |
|---|---|---|
| Engine | [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) | Apache-2.0 |
| Models | [Gemma 4 and EmbeddingGemma 2](https://huggingface.co/litert-community) | Apache-2.0 |

Nimbus AI has the [Apache-2.0](LICENSE) license.
