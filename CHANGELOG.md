# Changelog

Each version lists what was added, changed, fixed and removed.

## 2.0.0

The same code as 2.0.0-beta.3. This part compares it with 1.2.0. The parts of the betas below have every detail.

**Before you update from 1.x:** an app that uses the local HTTP endpoint or Binder protocol 3 stops working. It needs a version built with the new SDK. Nimbus AI now needs Android 15 or later. The update keeps your models and allowed apps.

### Added

- One contract for client apps, over Binder, with an SDK, a test double and an [integration guide](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/v2.0.0/docs/INTEGRATION.md).
- The Allow screen: an app asks once, and you see its name, its permissions and its reason.
- Long chats go on. When the context is full, the model stops reading the oldest messages. The instructions of the app always stay.
- Search in texts, pictures, sounds and videos with EmbeddingGemma 2, without waiting for a running answer.
- Exact token counts from the engine, one ending for each request, and stable error codes.

### Changed

- Gemma 4 E4B is the recommended model. Your current default stays.
- New screens: Home shows the state, memory, temperature and speed. Apps, Models and Settings show who uses the model and what each choice costs.
- The model runs in its own process. If it crashes, the screen stays open and the next request starts it again.
- An idle model leaves memory after 5 minutes instead of 10. Nimbus AI refuses to load a model that the free memory cannot hold.
- The APK is 15 MB instead of 142 MB.

### Removed

- The NPU engines. A loaded NPU model drew five times the idle current of the GPU.
- The local HTTP endpoint, its tokens and Binder protocol 3.
- Android 8.1 to 14.

### Known limits

- All tests ran on one phone, a Xiaomi 15 Ultra with 16 GB.
- Long answers without a pause warm the phone. In the battery test, the battery reached 45 °C after 7 minutes, so the target of 10 minutes is not proven.
- After a tool result, the model sometimes gives an empty answer.

## 2.0.0-beta.3

Client apps need no change. `apiVersion` stays 2.

### Changed

- The code has one owner for each rule, and one package for each component. This prevents errors from two copies of a rule.
- The search model checks the free memory for 1.5 seconds before it refuses with `NOT_ENOUGH_MEMORY`. The chat model already did this.
- **Chat length** shows 4.3 GB for 4K, not 4.4 GB. The measured value is 4.35 GB.

## 2.0.0-beta.2

### Changed

- **Rolling context.** A long chat goes on, in every app. When the context has no room for the next answer, the model stops reading the oldest messages. The instructions and tools of the app always stay. `leftOutTurns` in `completed` says how many turns the model did not read. Before, the app got `CONTEXT_EXCEEDED`.
- **Settings › Long chats go on** turns it off for all apps. A client app cannot change it.
- In Try it, a line marks the messages that the model no longer reads.

**Breaking for apps that use `embed`:** build with the SDK of this version. `apiVersion` is 2. The new SDK needs this version of Nimbus AI.

- **Search in pictures, sounds and videos.** `embed` takes a list of `EmbeddingInput`: text, pictures, sound, or a mix. `EmbeddingInput.video` in the SDK makes one from a video. Before, it took only texts.
- EmbeddingGemma 2 · Search (485 MB) replaces EmbeddingGemma 2 · Text search (165 MB). Download it in Models, then remove the old one. Vectors of texts stay the same.

**A new layout for the app.** Nimbus AI serves other apps first, so the screens now follow that work. The colours stay.

| Screen | What changed |
|---|---|
| Home | The state, free memory, temperature and speed at a glance. Problems come first, each with its button. Models load and unload with one tap. **Sleep after** and **Chat length** are here too |
| Apps | Which app works or waits now, with its icon. Tap an app for its permissions, its requests and **Remove access** |
| Models | The used storage as a bar, and icons for what each model reads. Tap a model for all actions and details |
| Settings | Each row shows its value. A tap explains it, and shows how much memory a longer chat takes |
| Try it | Was the Chat tab. It opens from Home or from a model, and holds its own instruction |

### Removed

- The presets Battery saver, Balanced and Fast. They only changed the idle time, which **Sleep after** sets.
- `embed` for a list of strings.

## 2.0.0-beta.1

**Breaking:** version 2.0 has one contract, over Binder, with an SDK. Apps that use HTTP or Binder protocol 3 must change first. See [docs/API.md](docs/API.md).

### Added

- A new Binder contract, `com.nimbus.ai.api`, and an SDK for client apps. Each request has the whole conversation and gets one ending.
- Exact token counts from the engine at the end of each answer.
- The model runs in its own process. If the engine crashes, the screen stays open and connects again.
- The Allow screen: an app asks once, and you see its name, its permissions and its reason. Apps lists every allowed app, and **Remove** also stops its requests.
- An app that you allowed in 1.x stays allowed. Images replace vision, and the permission for stored conversations is gone.
- An app whose requests stop the engine twice in 10 minutes waits 10 minutes. The other apps go on.
- An app can start at most 60 requests in a minute.
- Fair turns: a waiting app goes before the next request of the app that was just answered. Requests with a person waiting go before background requests, and a background request that waited 60 seconds is next.
- Pictures and audio through the SDK. A process without permissions, files or network opens each picture, so a harmful one reaches no other data.
- Fast follow-ups: with a conversation key, the first word of the next answer comes in about 0.3 s, also in a long chat.
- Reasoning before the answer, with a limit that the client sets.
- A reply schema can use `minItems`, `maxItems` and lists of types. An unknown keyword is refused by name, and each complete answer is checked against the schema.
- Embeddings through the SDK, in a lane of their own on the CPU, so a search does not wait for an answer.
- Apps shows the running request and the last 50 requests, without their content.
- A model file that changed after its download is not used. Models says so.
- Nimbus AI checks the free memory for the context size that you chose, also for an imported model.
- Nimbus AI's server ends when no app, no screen, no model and no download needs it.
- A finished download is checked and installed when you leave Nimbus AI. If the phone closed Nimbus AI and does not start it again, the next start installs it.
- Chat takes up to 4 pictures, can think before it answers, and shows how much of the context is used. Its next answer starts fast.
- For developers: an SDK archive in each release, `FakeNimbusClient` for tests without a phone, an integration guide, and a quality test with fixed limits.

### Changed

- The APK is 15 MB instead of 41 MB. It holds only the code that is used, and only the 64-bit ARM libraries.
- Import accepts a file only if it has the signature of a LiteRT-LM model. Before, another file stopped the engine when it loaded.
- Chat shows formulas as plain text, keeps the numbers of a list and the lines of an address, and lets you copy your own message. **New chat** is in Chat instead of Settings.
- Home shows a speed only for an answer of 30 tokens or more, because the speed of a few words says nothing.
- Back goes to Home before it leaves the app.
- Chat says when it waits for the answer of another app. Before, it always said that the model loads.

### Fixed

- After you opened Nimbus AI and left it, some phones froze it as a whole. A request that had to start the server then failed with `CANNOT_START`. The SDK now wakes it.
- A stop right before the engine started had no effect, so the unwanted answer ran to its end and the next request waited.
- Removing a model now also removes the engine's prepared data for it: 136 MB for Gemma 4 E4B on the GPU, and 2.4 GB on the CPU.
- An import that ended with the app left up to 4 GB behind. The next start removes it.
- A restart of the phone during a load no longer turns the GPU off.

### Removed

- Android 8.1 to 14. Nimbus AI needs Android 15 or later. The SDK still works in client apps from Android 8.1, and reports `NOT_INSTALLED` there.
- The local HTTP endpoint, its tokens and Binder protocol 3.
- The benchmark app and scripts for 1.x, and the documents about 1.x. They are in the tag `v1.3.0-beta.1`.

## 1.3.0-beta.1

Client apps need no change: the Binder protocol 3 and the local endpoint keep working.

### Changed

- Gemma 4 E4B is the recommended model and the automatic default on phones with 12 GB of memory or more. It finds more facts in long chats, and uses more battery and memory than E2B. Your current default stays. To change it, open Models and select **Set as default**.
- A model that you download does not replace the recommended model as the default.
- Text, images and audio run on one engine, on the GPU with the CPU as the fallback. A text question after an image question now stays in the same chat engine.
- An idle model leaves memory after 5 minutes instead of 10. If you chose another time, it stays. A stored 10 becomes 5, because 10 was the old default.
- A model that an app loaded over Binder leaves memory about 1 minute after the last Binder app disconnects. A model that you loaded by hand waits for the idle time.
- The app is much smaller: the APK is 41 MB instead of 142 MB.

### Added

- The ending `length`: Binder sends the finish reason `length`, Chat Completions sends `finish_reason: "length"`, and Responses sends `status: "incomplete"` with the reason `max_output_tokens`. The final Responses event keeps its name, `response.completed`.
- The error `NOT_ENOUGH_MEMORY`, before a load that the phone's free memory cannot hold.
- The dev app `Nimbus AI Dev`, which installs beside the released app.

### Fixed

- The idle time also starts after a failed or cancelled request, and after you load a model by hand. Before, such a model could stay in memory.
- On Android 14 and later, an idle model leaves memory when Android reports low memory, or when available memory falls by 1 GB. Some phones stop apps before they report low memory.
- Changing between two chats no longer takes 10 to 17 s with Gemma 4 E4B. The engine holds one chat and reads the other again.
- A chat keeps its pictures, audio and text files after an unload or a change of chat. They stay in memory, never on disk, up to 12 MB for each chat.
- Text from an app can no longer act as a Gemma control mark, such as `<|turn>` or `<|think|>`.

### Removed

- The NPU engines and the NPU pack. A loaded NPU model drew five times the idle current of the GPU. Models shows an installed pack with its size, and you can remove it.

## 1.2.0

Venusta 1.4.0 uses the new wake service. Earlier Venusta versions keep working.

### Added

- An app can wake a frozen Nimbus AI by connecting to its wake service (`com.nimbus.ai.action.WAKE`). No screen opens. The service gives no data and no access to the model.

### Changed

- On the Snapdragon 8 Elite, Gemma 4 E2B text runs on Nimbus AI's own NPU engine. It writes about 1.2 to 1.9 times as fast as before. Loading takes 1.5 to 2.5 s longer.
- Apps no longer choose the model. One model is in memory at a time and answers every app: the model you load in the Models tab, or the default model when none is loaded. A `model` field in a request is ignored.
- Each model card has **Load**, **Unload** and **Set as default**, and shows **Loaded** with its engine and **Default**. Home shows which model answers and has a Load or Unload button.
- Status (`GET /v1/nimbus/status` and the Binder status) reports the answering model: id, name, loaded or not, backend, whether it is the default, capabilities and context sizes. `GET /v1/models` lists only that model and the embedding model.
- Open app chats keep their history when you load another model, and continue on it. Home and Apps show each open chat with the model that answers it.
- An NPU pack card says whether it is in use, and why not.
- A Responses chat opened with an earlier conversation pins only its opening user messages, so the carried conversation is compacted like any other history when the context fills.
- Each chat gets 8K tokens of context by default, in every preset (was 4K). You can set up to 16K, but Gemma 4 E4B then takes about 7 GB of memory instead of 4.5 GB. On the NPU a chat gets 8K on the Snapdragon 8 Elite and keeps 4K on other chips: at 16K the NPU's buffers pass the 1.5 GB that HyperOS allows an app. Status reports the context the serving model's engine gives a new chat.
- A chat that has outgrown the NPU's context stays on the GPU or CPU engine instead of moving to the NPU.
- The Activity log shows each new chat's context and reply limit.

### Fixed

- Gemma 4 E2B on the GPU reads long chats correctly. With about 3,500 tokens it used to find 3 of 12 facts, and now finds 11. It reads at about half the speed and uses about 0.6 GB more memory.
- On the Snapdragon 8 Elite, a text answer on the NPU stops when its app leaves. It used to be written to the end, which could block the next answer for half a minute.
- On the Snapdragon 8 Elite, a chat too long for the NPU moves to the GPU. The NPU engine used to drop part of it without an error.
- On the Snapdragon 8 Elite, model control marks inside a person's text stay text. The NPU engine used to obey them.
- The request limit of an app counts only requests that give the model work. Status checks and closing a chat used to count too, so an app reached the limit after a few answers.
- Nimbus AI no longer crashes when it answers an app that has already closed the connection, which happened when Android woke it after a freeze.
- An app over its limit gets the "too many requests" answer. A large request used to end in a reset connection instead.
- Nimbus AI turns the GPU or NPU off only after a real crash. A phone that closed Nimbus AI for memory, or an app update, between loading a model and its first answer used to count as a GPU crash, and Auto stayed on the slower CPU.
- A loaded model stays loaded when you leave Nimbus AI. Closing its screen used to count as a memory warning and unload the model.

## 1.1.3

### Added

- Nimbus AI lists again any catalog model whose file is already in its models folder, once the file's SHA-256 matches the catalog. Models moved back after a reinstall need no new download.
- Remove asks before it deletes a model, and says how much space it frees.
- The benchmark measures battery drain: model not loaded, model loaded and idle, and chat answers back to back.

## 1.1.2

The first release for users. It holds everything listed under 1.1.1 and 1.1.0 below.

### Changed

- A new Nimbus AI release key. Version 1.1.1 was signed with an earlier key and withdrawn; if you installed it, uninstall it before you install this version. Uninstalling deletes the downloaded models.

## 1.1.1

Withdrawn: signed with an earlier key. Version 1.1.0 was tagged, but its release build failed, so it was never published.

### Fixed

- A release build on a clean machine refused the `guava-parent` 33.5.0-android file in dependency verification. Its checksum is now listed, checked against Maven Central.

## 1.1.0

### Added

- A new look shared with Venusta: soft coloured glows behind frosted-glass cards, the Nimbus planet logo, and a frosted tab bar.
- Settings > Appearance: System default, Pearl (light) or Night (dark), and six glow colours: Venus, Aurora, Purple, Emerald, Ocean and Sunset.
- Release APKs signed with the Nimbus AI release key, published by a GitHub workflow when a version tag is pushed.
- OpenAI Responses API at `POST /v1/responses` and `DELETE /v1/responses/{id}`: native tool calls, `previous_response_id`, JSON-schema replies, image parts and streaming. The runtime keeps the chat, so a client sends only new input.
- Native tool calls on both engines. The NPU engine renders tools with the model's chat template and parses Gemma 4 tool calls; LiteRT-LM uses its own tool support.
- Engine adapters behind one `TextEngine` interface. The session layer routes each turn to GenieX (NPU) or LiteRT-LM and falls back when the NPU fails before any text.
- `bench/responses_check.py` checks the Responses API on a phone.
- NPU backend: with the "Gemma 4 E2B · NPU pack" installed (2.9 GB), Auto runs text turns on the Snapdragon NPU through Qualcomm GenieX. On a Snapdragon 8 Elite the Finance prompt's first token falls from 0.7 s to 55 ms. Images and audio stay on the GPU.
- Reply schemas also work on the NPU: the runtime turns the JSON schema into a llama.cpp grammar.
- A `schema` benchmark workload that sends a reply schema.
- Local endpoint: an OpenAI-compatible API at `http://127.0.0.1:8765/v1` and on the local socket `nimbus-runtime`. Apps get a token only after you allow them.
- Chat completions with streaming, image and audio parts, and sessions that keep their context on the phone.
- Home screen: status, speed, open apps and phone temperature at a glance.
- Apps screen: turn the endpoint on or off, see allowed apps and remove their access.
- Battery saver, Balanced and Fast presets in Settings.
- The model unloads after a set number of idle minutes, and when Android needs memory.
- A benchmark app and script in `bench/`.
- A session can turn thinking on or off, and set its thinking budget, with `enableThinking` and `thinkingTokens`.
- A session can send a reply schema with `responseSchema`. LiteRT-LM then decodes only replies that match it.
- `POST /v1/embeddings` with EmbeddingGemma 2 Text 270M, for on-device search and RAG.
- Launcher icon: the Nimbus cloud planet, built by `uv run branding/make_icons.py`.
- Gemma 4 E4B in the download catalog (3.49 GB, pinned revision and SHA-256). It gives better answers than E2B, runs slower and needs a phone with 12 GB of memory or more.

### Changed

- The Allow screen shows the Nimbus logo and follows the light or dark choice.
- A silent token renewal starts the local endpoint again while the user has it on, for example after an update or a restart.
- LiteRT-LM usage reports the whole prompt, with the kept part as cached tokens, like the NPU engine.

- Minimum Android version is 8.1 (API 27), for GenieX. The APK grows from 97 MB to 153 MB with the NPU libraries.
- The app is named Nimbus AI. Its Android ID `com.nimbus.ai.runtime`, the contract package and the Binder permission do not change, so it updates in place and keeps its models.
- Its first client, Nimbus Finance, is now Venusta, in the [mugilnimbus/Venusta](https://github.com/mugilnimbus/Venusta) repository.
- Auto uses the GPU first. If the GPU crashes the runtime once, Auto uses the CPU on that phone until you try the GPU again. First token for the Finance prompt fell from 5.3 s to 0.7 s.
- Apps with different needs share one loaded model. The runtime widens the engine and keeps each conversation's history.
- Sessions close when their app stops.
- Token counts come from the engine, not an estimate.
- The phone pauses new requests when it is too hot.
- LiteRT-LM 0.21.0 (was 0.16.1). The build uses R8 9.5, because LiteRT-LM 0.20 and later ship Java 25 class files.
- Messages such as "Gemma 4 E4B is active" show above the navigation bar, not behind it.

### Security

- The endpoint closes idle connections, limits running requests per app, and checks the caller before reading the body.
- The consent screen hides overlays and shows the package name.

- Nimbus AI is its own public repository under Apache-2.0, separate from Nimbus Finance.
- Release APKs are GitHub Release files, not tracked files.

### Fixed

- A request from an app could stop with no answer and no error until you opened Nimbus AI. Some Android builds (HyperOS, for one) freeze an app that only has a bound service. While an app's request runs, and for one minute after, Nimbus AI now runs a foreground service with an "Answering for an app" notification.
- LiteRT-LM 0.19.1 is older than the 0.20.0 that the Gemma 4 E4B file needs. The runtime now uses 0.21.0.

## 1.0.0

First release for users.

### Added

- Run supported AI models directly on the phone.
- Chat with text, images or audio, depending on the model's capabilities.
- Serve on-device AI to Nimbus Finance through a Binder session API, without a server.
