// The architecture model of Nimbus AI 2.0. index.html draws it. After every edit run: node docs/architecture/check.mjs
window.ARCH_MODEL = {
  name: 'Nimbus AI 2.0',
  tier: 3,
  palette: 'violet',
  note: 'Parts with a code path are built. One app, two processes: the screen and the server. Apps connect through Binder with the SDK.',

  data: [
    { id: 'request', name: 'Request', fields: { request_id: 'uuid', instructions: 'text', input: 'json', tools: 'json', response_schema: 'json', max_output_tokens: 'integer', conversation_key: 'string', priority: 'enum', timeout_ms: 'integer', files: 'json' } },
    { id: 'caller', name: 'Caller', fields: { uid: 'integer', package: 'string', signing_key: 'string' }, note: 'Comes from Android, never from the request.' },
    { id: 'grant', name: 'Access grant', fields: { package: 'string', signing_key: 'string', permissions: 'enum[]' } },
    { id: 'accepted_request', name: 'Accepted request', fields: { request: 'request', caller: 'caller', deadline: 'timestamp' } },
    { id: 'chat_turns', name: 'Chat turns', fields: { turns: 'json', attachments: 'bytes[]', fingerprint: 'string' }, note: 'In memory only. The fingerprint covers all turns, tools and attachments.' },
    { id: 'live_chat', name: 'Live chat', fields: { package: 'string', conversation_key: 'string', fingerprint: 'string', tokens: 'integer' } },
    { id: 'raw_picture', name: 'Raw picture', fields: { width: 'integer', height: 'integer', pixels: 'bytes' } },
    { id: 'reply', name: 'Reply', fields: { text: 'text', tool_calls: 'json', input_tokens: 'integer', output_tokens: 'integer', context_used_tokens: 'integer' } },
    { id: 'event', name: 'Event', fields: { request_id: 'uuid', sequence: 'integer', type: 'enum', body: 'json' } },
    { id: 'failure', name: 'Failure', fields: { code: 'enum', message: 'text', retryable: 'boolean', retry_after_ms: 'integer' } },
    { id: 'access_request', name: 'Access request', fields: { permissions: 'enum[]', reason: 'text' } },
    { id: 'crash_mark', name: 'Crash mark', fields: { package: 'string', lane: 'enum', started_at: 'timestamp', crashes: 'integer' } },
    { id: 'settings', name: 'Settings', fields: { default_model: 'string', context_tokens: 'integer', idle_minutes: 'integer' } },
    { id: 'owner_command', name: 'Owner command', fields: { action: 'enum', value: 'json' } },
    { id: 'model_file', name: 'Model file', fields: { model_id: 'string', sha256: 'string', bytes: 'integer' } },
    { id: 'server_state', name: 'Server state', fields: { model: 'string', loaded: 'boolean', running_for: 'string', waiting: 'integer', message: 'text' } }
  ],

  parts: [
    { id: 'app', kind: 'external', lane: 'left', name: 'Client app', headline: 'Owns its chat, tools and data',
      does: 'Sends the whole conversation with each request and shows the answer.' },

    { id: 'sdk', kind: 'group', layer: 'plugin', public: true, name: 'Nimbus AI SDK', headline: 'Runs inside the client app',
      does: 'Connects to the server, checks that it is genuine, and gives the client exactly one ending for each request.', code: 'sdk/src/main/java/com/nimbus/ai/sdk',
      children: [
        { id: 'requests', kind: 'group', name: 'Requests', does: 'Gives the client an ordered answer with one ending.', children: [
            { id: 'accept', kind: 'step', name: 'Take request', in: 'request', out: 'request', does: 'Gives the request an id and opens its pipe.' },
            { id: 'order', kind: 'decision', name: 'In order?', test: 'the event is the next in sequence',
              branches: { 'next in sequence': 'sdk.requests.deliver (result)', otherwise: 'sdk.requests.report (error)' } },
            { id: 'deliver', kind: 'step', name: 'Give event', in: 'event', out: 'event', does: 'Gives each event to the client. Nothing follows the final event.' },
            { id: 'cancel', kind: 'step', name: 'Cancel', in: 'none', out: 'none', does: 'Tells the server that the client no longer wants the answer.' },
            { id: 'report', kind: 'step', name: 'Report failure', in: 'failure', out: 'event', does: 'Makes the one failed event for a problem that the server cannot report.' }
          ] },
        { id: 'link', kind: 'group', name: 'Connection', does: 'Finds, checks and starts the server, and connects again after a crash.', children: [
            { id: 'genuine', kind: 'decision', name: 'Genuine server?', test: 'the installed Nimbus AI has the Nimbus AI signing key',
              rules: ['Checked before each bind, and again after the connection, before any content is sent'],
              branches: { 'key matches': 'sdk.link.connect', otherwise: 'sdk.requests.report (error)' } },
            { id: 'connect', kind: 'decision', name: 'Connected?', test: 'the server connects within 10 s',
              does: 'Binds to the server. Android starts the server process if it is not running.',
              choice: 'The SDK binds again itself', why: 'HyperOS refuses the automatic restart of a crashed service.',
              rejected: ['Only one bind: a server that starts while the phone has the screen of Nimbus AI frozen never answers'],
              branches: { 'server connects': 'sdk.link.send', otherwise: 'sdk.requests.report (error)' } },
            { id: 'send', kind: 'step', name: 'Send request', in: 'request', out: 'request', does: 'Calls the server, then writes the JSON into the pipe.' },
            { id: 'deadline', kind: 'event', name: 'No ending came', trigger: 'The time limit plus 10 s passed without a final event' },
            { id: 'died', kind: 'event', name: 'Server died', trigger: 'Android reports that the server process ended' },
            { id: 'retry', kind: 'decision', name: 'Safe to repeat?', test: 'no text, reasoning or tool call has arrived, and this is the first try',
              branches: { 'safe to repeat': 'sdk.link.genuine', otherwise: 'sdk.requests.report (error)' } }
          ] }
      ] },

    { id: 'screen', kind: 'ui', lane: 'top', name: 'Nimbus AI screen', headline: 'Its own process',
      does: 'Shows what runs and for which app. The person allows apps, chooses models and changes settings here.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/MainActivity.kt',
      children: [
        { id: 'access', kind: 'group', name: 'Access', does: 'Asks the person before an app may use the model, and shows the allowed apps.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/AllowActivity.kt', children: [
            { id: 'ask', kind: 'event', name: 'App asks for access', trigger: 'A client app opens the Allow screen' },
            { id: 'covered', kind: 'decision', name: 'Allow is safe?', test: 'no other window covers the Allow button, and the app does not share its user id',
              branches: { 'safe to allow': 'screen.command', otherwise: 'screen.access.deny (error)' } },
            { id: 'deny', kind: 'step', name: 'Refuse access', in: 'access_request', out: 'failure', does: 'Tells the app that nothing was allowed.' },
            { id: 'remove', kind: 'event', name: 'Remove access', trigger: 'The person removes the access of an app' }
          ] },
        { id: 'try_it', kind: 'event', name: 'Try it message', trigger: 'The person sends a message in Try it' },
        { id: 'change', kind: 'event', name: 'Change a setting', trigger: 'The person changes a setting, the default model, or loads a model' },
        { id: 'get_model', kind: 'event', name: 'Download a model', trigger: 'The person selects Download' },
        { id: 'command', kind: 'step', name: 'Send command', in: 'owner_command', out: 'owner_command', does: 'Sends the action of the person to the server.' },
        { id: 'show', kind: 'step', name: 'Show state', in: ['server_state', 'event'], out: 'none', does: 'Shows the model, the running app, answers and problems.' }
      ] },

    { id: 'server', kind: 'group', name: 'Nimbus AI server', headline: 'Its own process, ends when unused',
      does: 'Answers allowed apps with one model on the GPU.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server',
      choice: 'Two processes: screen and server', why: 'An engine crash leaves the screen open, and ending the process returns all its memory. Proven 10 of 10.',
      rejected: ['One process: an engine crash closes the screen too', 'Three processes: one more to keep alive, and the SDK already reconnects'],
      children: [
        { id: 'gate', kind: 'group', layer: 'core', public: true, name: 'Gate', headline: 'Who may ask, and one ending each',
          does: 'Checks every caller and request, and sends every event back. Its code is in access and wire.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/wire',
          children: [
            { id: 'records', kind: 'group', name: 'Records', does: 'Keeps who is allowed and which app was running at a crash.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/access/GrantStore.kt', children: [
                { id: 'grants', kind: 'store', name: 'Access grants', keeps: 'grant', does: 'Keeps the apps that the person allowed. Grants from 1.x are kept.' },
                { id: 'marks', kind: 'store', name: 'Crash marks', keeps: 'crash_mark', does: 'Holds the running app and its recent crashes, on disk and without content.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/access/CrashMarks.kt', rules: ['Only a native crash counts, not an end by Android or by the person'] },
                { id: 'write_grant', kind: 'step', name: 'Change grant', in: 'owner_command', out: 'grant', does: 'Adds or removes the access of one app.' }
            ] },
            { id: 'identify', kind: 'step', name: 'Identify caller', in: 'request', out: 'caller', does: 'Asks Android for the user id, package and key of the caller, on the thread of the call and before anything else.', rules: ['Nimbus AI itself needs no grant, so Try it works'] },
            { id: 'allowed', kind: 'decision', name: 'Access?', test: 'a grant covers this package, key and kind of input',
              branches: { 'access granted': 'server.queue.room', otherwise: 'server.gate.finish (error)' } },
            { id: 'limits', kind: 'decision', name: 'Valid and in limits?', test: 'every field is known and within its limit',
              rules: ['The limits are in docs/API.md', 'The pipe must close within 10 s', 'Only pipes are accepted', 'All waiting requests together hold at most 64 MB', 'Media size is checked before it is decoded'],
              branches: { 'valid chat request': 'server.queue.waiting', 'valid request with pictures': 'server.pictures.picture', 'valid embedding request': 'server.embed.lane', otherwise: 'server.gate.finish (error)' } },
            { id: 'stream', kind: 'step', name: 'Send events', in: 'reply', out: 'event', does: 'Numbers each piece of the answer and sends it.', rules: ['At most 64 events wait for an ack. After that, text is joined until the client reads again', 'The final event always has a place'] },
            { id: 'finish', kind: 'step', name: 'End request', in: ['reply', 'failure'], out: 'event',
              does: 'Sends the one final event, deletes the content, and starts the idle time again.', rules: ['The first ending wins. A later one is dropped'] },
            { id: 'client_died', kind: 'event', name: 'Client died', trigger: 'Android reports that the client app ended' }
          ] },
        { id: 'queue', kind: 'group', layer: 'core', name: 'Queue', headline: 'One answer at a time, fair turns',
          does: 'Decides which request runs next and stops requests.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/queue',
          children: [
            { id: 'room', kind: 'decision', name: 'Room?', test: 'the app has a free place and is below 60 starts in a minute, the total is below 8, and the app is not paused after crashes',
              does: 'Reserves the place before the first byte is read, so a refused request costs no memory.', rules: ['One running and two waiting for each app, embeddings included'],
              branches: { 'room left': 'server.gate.limits', otherwise: 'server.gate.finish (error)' } },
            { id: 'waiting', kind: 'queue', name: 'Waiting requests', capacity: 8, when_full: 'refuse with BUSY', does: 'Holds accepted requests in memory.' },
            { id: 'pick', kind: 'step', name: 'Pick next', in: 'accepted_request', out: 'accepted_request',
              does: 'Takes interactive requests first, and lets the apps take turns.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/queue/Turns.kt', rules: ['A background request that waited 60 s is next'] },
            { id: 'recheck', kind: 'decision', name: 'Still wanted?', test: 'the access is still granted, and the request has not ended',
              branches: { 'still wanted': 'server.queue.mark', otherwise: 'server.gate.finish (error)' } },
            { id: 'mark', kind: 'step', name: 'Mark the start', in: 'accepted_request', out: 'crash_mark', does: 'Writes which app is running, without content, so that a crash can be counted after a restart.' },
            { id: 'late', kind: 'event', name: 'Time is up', trigger: 'The time limit of a request passes' },
            { id: 'stop', kind: 'step', name: 'Stop request', in: 'none', out: 'failure', does: 'Removes a waiting request, or stops the running work in either lane.', rules: ['The client gets its ending within 2 s', 'A load or a rebuild cannot be stopped inside LiteRT-LM until a test shows it. The next request waits until that call returns'] }
          ] },
        { id: 'lifecycle', kind: 'group', layer: 'platform', name: 'Model lifecycle', headline: 'When the model is in memory',
          does: 'The only part that decides to load or unload the model.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/lifecycle',
          children: [
            { id: 'cool', kind: 'decision', name: 'Cool enough?', test: 'the phone is below its heat limit',
              branches: { 'cool enough': 'server.lifecycle.loaded', otherwise: 'server.gate.finish (error)' } },
            { id: 'loaded', kind: 'decision', name: 'Loaded?', test: 'the chosen model is in memory',
              branches: { 'already loaded': 'server.conversation.clean', otherwise: 'server.lifecycle.clear' } },
            { id: 'clear', kind: 'step', name: 'Free the old model', in: 'none', out: 'none', does: 'Unloads a different model first, so its memory counts as free.', rules: ['Never during an answer'] },
            { id: 'fits', kind: 'decision', name: 'Enough memory?', test: 'available memory is at least the measured need of the model',
              rules: ['E4B needs 5.38 GB with 8K of context'],
              choice: 'Refuse the load', why: 'The person chose the model. A silent change to a smaller model would give worse answers.', rejected: ['Answer with a smaller installed model', 'Load without a check: Android ended the app in a test'],
              branches: { 'it fits': 'server.engine.start.ready', otherwise: 'server.gate.finish (error)' } },
            { id: 'tick', kind: 'event', name: 'Idle check', trigger: 'Every 5 s while the model is loaded and idle' },
            { id: 'leave', kind: 'decision', name: 'Unload now?', test: 'idle for 5 minutes, or 60 s without a connected app, or available memory fell by 1 GB since the last answer, or Android reports low memory',
              rules: ['A model that the person loaded waits for the 5 minutes', 'An app counts as connected only if it has access and sent a request in the last 5 minutes', 'The embedding model follows the same rules'], stops: 'The model stays loaded until the next check',
              branches: { 'time to unload': 'server.engine.start.release', otherwise: 'server.lifecycle.keep' } },
            { id: 'end', kind: 'step', name: 'End process', in: 'none', out: 'none', does: 'Ends the server process.', rules: ['Only with no model, no connected app, and no download'], stops: 'The process has ended. A new connection starts it' },
            { id: 'keep', kind: 'step', name: 'Keep model', in: 'none', out: 'none', does: 'Leaves the model in memory.', stops: 'The next idle check decides again' }
          ] },
        { id: 'conversation', kind: 'group', layer: 'core', name: 'Conversation', headline: 'From a request to model turns',
          does: 'Turns a request into turns for the model, and finds out if the engine already read them.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/conversation/LiveChat.kt',
          children: [
            { id: 'clean', kind: 'step', name: 'Make turns', in: 'accepted_request', out: 'chat_turns',
              does: 'Builds the turns, and breaks up the control marks of the model in every client text.', rules: ['Nothing is written to disk'] },
            { id: 'same', kind: 'decision', name: 'Live chat?', test: 'the live chat belongs to this app and key, and is the start of this conversation',
              branches: { 'same chat': 'server.conversation.room', otherwise: 'server.conversation.shorten' } },
            { id: 'room', kind: 'decision', name: 'Room for the answer?', test: 'the live chat, the new turns and a full answer fit the context, or rolling is off',
              branches: { 'enough room': 'server.engine.size', otherwise: 'server.conversation.shorten' } },
            { id: 'shorten', kind: 'step', name: 'Leave out old turns', in: 'chat_turns', out: 'chat_turns', does: 'Leaves out the oldest questions with their answers, if the chat and a full answer do not fit.',
              code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/conversation/RollingContext.kt',
              rules: ['Instructions, tools and the newest question always stay', 'Half of what can leave goes at once', 'The engine counts, never an estimate', 'The person can turn it off for all apps'],
              choice: 'The server rolls the chat', why: 'Each app would need the same rule, without a way to count.', rejected: ['Refuse the chat', 'One turn with each question: the chat is read again each time'] }
          ] },
        { id: 'engine', kind: 'group', layer: 'platform', name: 'Engine', headline: 'LiteRT-LM on the GPU, CPU as fallback',
          does: 'Runs the model. It knows no app and no access.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/engine',
          children: [
            { id: 'start', kind: 'group', name: 'Start and stop', does: 'Brings the model into memory and removes it.', children: [
                { id: 'ready', kind: 'decision', name: 'Model file good?', test: 'a model is installed, and its file has not changed since its checksum',
                  branches: { 'file is good': 'server.engine.start.load', otherwise: 'server.gate.finish (error)' } },
                { id: 'load', kind: 'step', name: 'Load model', in: 'model_file', out: 'none', does: 'Loads the model on the GPU. If the GPU returns an error, or crashed before, it uses the CPU.', rules: ['After an app update, a model change or a phone update, the GPU gets a new try'] },
                { id: 'started', kind: 'decision', name: 'Model started?', test: 'the GPU or the CPU runs the model',
                  branches: { 'model runs': 'server.engine.start.purpose', otherwise: 'server.gate.finish (error)' } },
                { id: 'purpose', kind: 'decision', name: 'Request waiting?', test: 'a request that has not ended waits for this load',
                  branches: { 'for a request': 'server.conversation.clean', otherwise: 'screen.show (ui)' } },
                { id: 'release', kind: 'step', name: 'Unload model', in: 'none', out: 'none', does: 'Frees the model and the live chat.', stops: 'The memory is free' }
            ] },
            { id: 'rebuild', kind: 'step', name: 'Rebuild chat', in: 'chat_turns', out: 'live_chat', does: 'Closes the old live chat and reads this conversation again.',
              choice: 'One live chat', why: 'With E4B, a switch between two open chats took 10 to 17 s, and a rebuild with a picture 1.5 s.',
              rejected: ['Several open chats: LiteRT-LM exchanges the whole cache at each switch'] },
            { id: 'live', kind: 'store', name: 'Live chat cache', keeps: 'live_chat', does: 'Holds what the model has read, in memory. It is never shared between apps.' },
            { id: 'size', kind: 'decision', name: 'Fits the context?', test: 'the engine accepts the length of the conversation',
              does: 'LiteRT-LM counts the tokens and refuses in about 10 ms, before it reads.',
              choice: 'The engine checks', why: 'Its error holds the exact count.', rejected: ['The count at the first text: the call stops the stream until the answer is complete', 'An estimate from characters: wrong for many languages'],
              branches: { 'it fits the context': 'server.engine.answer', otherwise: 'server.gate.finish (error)' } },
            { id: 'answer', kind: 'step', name: 'Write answer', in: 'chat_turns', out: 'reply', does: 'Reads the new turns and writes the answer.', rules: ['A stopped answer drops the live chat'] },
            { id: 'whole', kind: 'decision', name: 'Schema kept?', test: 'the request has no schema, or a complete reply is valid against it',
              does: 'Also compares the output count with the limit, because LiteRT-LM reports stop for a cut answer.',
              branches: { 'reply usable': 'server.gate.finish', otherwise: 'server.gate.finish (error)' } }
          ] },
        { id: 'control', kind: 'group', layer: 'platform', name: 'Owner control', headline: 'Only for the screen',
          does: 'Carries out what the person does on the screen. Models and settings live here.', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/control',
          children: [
            { id: 'own', kind: 'decision', name: 'Own screen?', test: 'the caller has the user id of Nimbus AI',
              branches: { 'own user id': 'server.control.route', otherwise: 'server.control.refuse (error)' } },
            { id: 'refuse', kind: 'step', name: 'Refuse', in: 'none', out: 'failure', does: 'Throws a security error at any other caller.', stops: 'The other app gets the security error' },
            { id: 'route', kind: 'decision', name: 'Which command?', test: 'the kind of the command',
              branches: { 'access change': 'server.gate.records.write_grant', 'model download': 'server.control.fetch', otherwise: 'server.control.apply' } },
            { id: 'apply', kind: 'step', name: 'Apply change', in: 'owner_command', out: 'settings', does: 'Saves the change. A change that needs a reload starts after the running answer.' },
            { id: 'settings', kind: 'store', name: 'Settings', keeps: 'settings', does: 'One record, written only by the server.' },
            { id: 'fetch', kind: 'step', name: 'Download model', in: 'owner_command', out: 'model_file', does: 'Downloads a catalog model through Android.' },
            { id: 'verify', kind: 'decision', name: 'Checksum right?', test: 'the SHA-256 matches the catalog',
              branches: { 'checksum matches': 'server.control.files (store)', otherwise: 'screen.show (ui)' } },
            { id: 'files', kind: 'store', name: 'Model files', keeps: 'model_file', does: 'Keeps the installed models.' }
          ] },
        { id: 'embed', kind: 'group', layer: 'platform', name: 'Embeddings', headline: 'EmbeddingGemma 2',
          does: 'Turns texts, pictures and sound into vectors.',
          children: [
            { id: 'lane', kind: 'queue', name: 'Embedding lane', capacity: 8, when_full: 'refuse with BUSY', does: 'Holds embedding requests. The apps take turns, one request at a time.',
              choice: 'A lane of its own', why: 'A text takes about 64 ms on the CPU, so a search must not wait for a long answer on the GPU.', rejected: ['The answer queue: a search could wait 30 s'] },
            { id: 'vectors', kind: 'step', name: 'Make vectors', in: 'accepted_request', out: 'reply', does: 'Returns one vector for each input, in order.', rules: ['Text and sound on the CPU, pictures on the GPU', 'At most 8 pictures and 2,048 tokens in one input'], code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/embed/EmbeddingHost.kt' }
          ] },
        { id: 'pictures', kind: 'group', layer: 'platform', name: 'Picture decoder', headline: 'A locked process of its own',
          does: 'Opens pictures from other apps in a process that has no permissions, no files and no network.',
          choice: 'An isolated process', why: 'A picture that attacks the decoder then reaches no prompts, grants or models.', rejected: ['Decode in the server: a fault would reach the data of every app'],
          children: [
            { id: 'picture', kind: 'step', name: 'Decode picture', in: 'accepted_request', out: 'raw_picture', does: 'Checks the size, decodes the picture and makes it smaller.', rules: ['At most 10 s for each picture'], code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/pictures/PictureService.kt' },
            { id: 'usable', kind: 'decision', name: 'Usable?', test: 'the decoder returned pixels of the promised size', code: 'ai-runtime/src/main/java/com/nimbus/ai/runtime/server/pictures/PictureReader.kt',
              branches: { 'picture for a chat': 'server.queue.waiting', 'picture for a search': 'server.embed.lane', otherwise: 'server.gate.finish (error)' } }
          ] }
      ] },

    { id: 'host', kind: 'external', lane: 'right', name: 'Model host', headline: 'Hugging Face', does: 'Holds the model files of the catalog.' }
  ],

  links: [
    'sdk.requests.accept -> sdk.link.genuine : request',
    { from: 'app', to: 'sdk.requests.accept', label: 'request', contract: { mode: 'Kotlin call', timeout: 'timeout_ms of the request', retry: 'none' } },
    { from: 'app', to: 'sdk.requests.cancel', label: 'stop the request', kind: 'control', contract: { mode: 'the collecting coroutine is cancelled', timeout: 'none', retry: 'none' } },
    { from: 'sdk.link.send', to: 'server.gate.identify', label: 'request', contract: { mode: 'Binder call and a pipe', timeout: '10 s to send', retry: 'once, if the server died before any output' } },
    { from: 'sdk.requests.cancel', to: 'server.queue.stop', label: 'stop the request', kind: 'control', contract: { mode: 'Binder call', timeout: 'none', retry: 'none' } },
    { from: 'server.gate.stream', to: 'sdk.requests.order', label: 'event', kind: 'result', async: true, contract: { mode: 'one-way Binder call, at most 32,768 characters', timeout: 'none', retry: 'none; the request ends if the client cannot receive' } },
    { from: 'server.gate.finish', to: 'sdk.requests.order', label: 'event', kind: 'result', async: true, contract: { mode: 'one-way Binder call', timeout: 'none', retry: 'none' } },
    { from: 'sdk.requests.report', to: 'app', label: 'event', kind: 'error', contract: { mode: 'Kotlin flow', timeout: 'none', retry: 'the client decides' } },
    'sdk.link.died -> sdk.link.retry : check for a repeat (control)',
    'sdk.link.deadline -> sdk.requests.report : end the request (control)',
    { from: 'sdk.requests.deliver', to: 'server.gate.stream', label: 'send more events', kind: 'control', async: true, contract: { mode: 'one-way Binder call ack', timeout: 'none', retry: 'none' } },
    'server.gate.identify -> server.gate.allowed : caller',
    'server.gate.records.grants -> server.gate.allowed : grant (store)',
    'server.gate.records.write_grant -> server.gate.records.grants : grant (store)',
    'server.gate.records.write_grant -> server.queue.stop : stop the requests of a removed app (control)',
    'server.gate.client_died -> server.queue.stop : stop the requests of the dead app (control)',
    'server.queue.waiting -> server.queue.pick : accepted_request',
    'server.queue.pick -> server.queue.recheck : accepted_request',
    'server.queue.mark -> server.lifecycle.cool : accepted_request',
    'server.queue.mark -> server.gate.records.marks : crash_mark (store)',
    'server.gate.finish -> server.gate.records.marks : delete the mark (store)',
    'server.gate.records.marks -> server.queue.room : crash_mark (store)',
    'server.queue.late -> server.queue.stop : stop the late request (control)',
    'server.queue.stop -> server.engine.answer : stop writing (control)',
    'server.queue.stop -> server.embed.vectors : stop the texts that are left (control)',
    'server.gate.records.write_grant -> server.engine.live : delete the live chat of a removed app (store)',
    'server.queue.stop -> server.gate.finish : failure (error)',
    'server.engine.start.load -> server.engine.start.started : continue after the load (control)',
    'server.engine.start.release -> server.lifecycle.end : end if unused (control)',
    'server.conversation.clean -> server.conversation.same : chat_turns',
    'server.conversation.shorten -> server.engine.rebuild : chat_turns',
    'server.engine.rebuild -> server.engine.live : live_chat (store)',
    'server.engine.rebuild -> server.engine.size : chat_turns',
    'server.engine.answer -> server.engine.live : live_chat (store)',
    'server.engine.answer -> server.gate.stream : reply (result, async)',
    'server.engine.answer -> server.engine.whole : reply',
    'server.lifecycle.tick -> server.lifecycle.leave : check the idle model (control)',
    'server.engine.start.release -> server.engine.live : delete the live chat (store)',
    'screen.access.ask -> screen.access.covered : access_request',
    { from: 'app', to: 'screen.access.ask', label: 'access_request', contract: { mode: 'startActivityForResult', timeout: 'none, the person decides', retry: 'only when the person starts the feature again' } },
    { from: 'screen.try_it', to: 'sdk.requests.accept', label: 'request', contract: { mode: 'the same SDK as a client app', timeout: '240 s', retry: 'as for a client app' } },
    'sdk.requests.deliver -> screen.show : event (ui)',
    { from: 'sdk.requests.deliver', to: 'app', label: 'event', kind: 'result', contract: { mode: 'Kotlin flow', timeout: 'none', retry: 'none' } },
    { from: 'screen.access.deny', to: 'app', label: 'failure', kind: 'error', contract: { mode: 'activity result', timeout: 'none', retry: 'only when the person starts the feature again' } },
    'server.gate.finish -> screen.show : server_state (ui)',
    'screen.access.remove -> screen.command : owner_command',
    'screen.change -> screen.command : owner_command',
    'screen.get_model -> screen.command : owner_command',
    { from: 'screen.command', to: 'server.control.own', label: 'owner_command', kind: 'config', contract: { mode: 'private Binder service', timeout: '10 s', retry: 'connect again once' } },
    'server.gate.records.write_grant -> screen.show : server_state (ui)',
    'server.control.apply -> server.control.settings : settings (store)',
    'server.control.apply -> server.lifecycle.clear : load the chosen model (control)',
    'server.lifecycle.clear -> server.lifecycle.fits : check the memory (control)',
    'server.lifecycle.clear -> server.engine.start.release : unload the other model (control)',
    'server.control.apply -> screen.show : server_state (ui)',
    { from: 'server.control.fetch', to: 'host', label: 'model_file', contract: { mode: 'HTTPS, Android download manager', timeout: 'set by Android', retry: 'Android continues the download' } },
    { from: 'host', to: 'server.control.verify', label: 'model_file', kind: 'result', contract: { mode: 'HTTPS', timeout: 'set by Android', retry: 'the person starts it again' } },
    'server.control.files -> server.engine.start.load : model_file (store)',
    'server.embed.lane -> server.embed.vectors : accepted_request',
    'server.embed.vectors -> server.gate.finish : reply (result)',
    'server.pictures.picture -> server.pictures.usable : raw_picture'
  ],

  journeys: [
    { id: 'follow_up', name: 'An app sends the next message of a chat', type: 'call', critical: true, requirements: ['US-004', 'US-005', 'US-007', 'US-008', 'US-009', 'NFR-004', 'NFR-005', 'NFR-012', 'NFR-013', 'NFR-014', 'AI-01', 'AI-07'], paths: [
      'app -> sdk.requests.accept -> sdk.link.genuine -> sdk.link.connect -> sdk.link.send -> server.gate.identify -> server.gate.allowed -> server.queue.room -> server.gate.limits -> server.queue.waiting -> server.queue.pick -> server.queue.recheck -> server.queue.mark -> server.lifecycle.cool -> server.lifecycle.loaded -> server.conversation.clean -> server.conversation.same -> server.conversation.room -> server.engine.size -> server.engine.answer -> server.gate.stream -> sdk.requests.order -> sdk.requests.deliver -> app',
      'server.gate.records.grants -> server.gate.allowed', 'server.queue.mark -> server.gate.records.marks', 'server.gate.finish -> server.gate.records.marks', 'sdk.requests.deliver -> server.gate.stream',
      'server.engine.answer -> server.engine.live',
      'server.engine.answer -> server.engine.whole -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app' ],
      notes: { 'server.conversation.same': 'Only the new turns are read, so the first text comes in about 0.3 s.' } },
    { id: 'cold_chat', name: 'The first message, or a chat after an unload or a restart', type: 'call', critical: true, requirements: ['US-001', 'US-007', 'NFR-006', 'NFR-008', 'NFR-011'], paths: [
      'server.lifecycle.loaded -> server.lifecycle.clear -> server.lifecycle.fits -> server.engine.start.ready -> server.engine.start.load -> server.engine.start.started -> server.engine.start.purpose -> server.conversation.clean -> server.conversation.same -> server.conversation.shorten -> server.engine.rebuild -> server.engine.size -> server.engine.answer -> server.engine.whole -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app',
      'server.control.files -> server.engine.start.load', 'server.engine.rebuild -> server.engine.live' ],
      notes: { 'server.engine.rebuild': 'Pictures come back because the client sends them again.' } },
    { id: 'rolling', name: 'A chat becomes too long', type: 'call', requirements: ['US-007'], paths: [
      'app -> sdk.requests.accept -> sdk.link.genuine -> sdk.link.connect -> sdk.link.send -> server.gate.identify -> server.gate.allowed -> server.queue.room -> server.gate.limits -> server.queue.waiting -> server.queue.pick -> server.queue.recheck -> server.queue.mark -> server.lifecycle.cool -> server.lifecycle.loaded -> server.conversation.clean -> server.conversation.same -> server.conversation.room -> server.conversation.shorten -> server.engine.rebuild -> server.engine.size -> server.engine.answer -> server.engine.whole -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app' ],
      notes: { 'server.conversation.shorten': 'The final event says how many turns the model did not read.' } },
    { id: 'refused', name: 'A request is refused', type: 'call', critical: true, requirements: ['US-003', 'US-006', 'US-009', 'US-010', 'BASE-06'], paths: [
      'server.queue.recheck -> server.gate.finish', 'server.engine.start.ready -> server.gate.finish', 'server.engine.start.started -> server.gate.finish', 'server.gate.records.marks -> server.queue.room', 'server.pictures.usable -> server.gate.finish', 'server.gate.allowed -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app', 'server.gate.limits -> server.gate.finish', 'server.queue.room -> server.gate.finish',
      'server.lifecycle.cool -> server.gate.finish', 'server.lifecycle.fits -> server.gate.finish', 'server.engine.size -> server.gate.finish', 'server.engine.whole -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app' ] },
    { id: 'no_server', name: 'The server is false or cannot start', type: 'call', critical: true, requirements: ['US-005', 'US-009'], paths: [
      'sdk.link.genuine -> sdk.requests.report -> app', 'sdk.link.connect -> sdk.requests.report -> app', 'sdk.requests.order -> sdk.requests.report -> app' ] },
    { id: 'picture', name: 'An app sends a picture', type: 'call', critical: true, requirements: ['US-008'], paths: ['server.gate.limits -> server.pictures.picture -> server.pictures.usable -> server.queue.waiting -> server.queue.pick -> server.queue.recheck -> server.queue.mark -> server.lifecycle.cool -> server.lifecycle.loaded -> server.conversation.clean -> server.conversation.same -> server.conversation.room -> server.engine.size -> server.engine.answer -> server.engine.whole -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app'] },
    { id: 'picture_search', name: 'An app adds a picture to its search', type: 'call', requirements: ['US-013'], paths: ['server.gate.limits -> server.pictures.picture -> server.pictures.usable -> server.embed.lane -> server.embed.vectors -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app'] },
    { id: 'silent', name: 'No ending arrives', type: 'timer', critical: true, requirements: ['US-009'], paths: ['sdk.link.deadline -> sdk.requests.report -> app'] },
    { id: 'server_dies', name: 'The server dies during a request', type: 'signal', critical: true, requirements: ['US-007', 'US-009', 'NFR-008', 'NFR-010'], paths: [
      'sdk.link.died -> sdk.link.retry -> sdk.link.genuine -> sdk.link.connect -> sdk.link.send -> server.gate.identify', 'sdk.link.retry -> sdk.requests.report -> app' ].map((p) => p.endsWith('identify') ? p + ' -> server.gate.allowed -> server.queue.room -> server.gate.limits -> server.queue.waiting -> server.queue.pick -> server.queue.recheck -> server.queue.mark -> server.lifecycle.cool -> server.lifecycle.loaded -> server.lifecycle.clear -> server.lifecycle.fits -> server.engine.start.ready -> server.engine.start.load -> server.engine.start.started -> server.engine.start.purpose -> server.conversation.clean -> server.conversation.same -> server.conversation.shorten -> server.engine.rebuild -> server.engine.size -> server.engine.answer -> server.engine.whole -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app' : p) },
    { id: 'cancelled', name: 'An app cancels a request', type: 'call', critical: true, requirements: ['US-009'], paths: ['app -> sdk.requests.cancel -> server.queue.stop -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app', 'server.queue.stop -> server.engine.answer -> server.engine.live'] },
    { id: 'too_late', name: 'A request reaches its time limit', type: 'timer', critical: true, requirements: ['US-010', 'BASE-03'], paths: ['server.queue.late -> server.queue.stop -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app', 'server.queue.stop -> server.engine.answer -> server.engine.live', 'server.queue.stop -> server.embed.vectors -> server.gate.finish'] },
    { id: 'client_gone', name: 'The client app dies', type: 'signal', critical: true, requirements: ['US-010'], paths: ['server.gate.client_died -> server.queue.stop -> server.engine.answer -> server.engine.live'],
      notes: { 'server.queue.stop': 'Nobody is left to receive an ending, so the work only stops.' } },
    { id: 'allow', name: 'The person allows an app', type: 'user', critical: true, requirements: ['US-006', 'US-015'], paths: [
      'screen.access.ask -> screen.access.covered -> screen.command -> server.control.own -> server.control.route -> server.gate.records.write_grant -> server.gate.records.grants', 'server.gate.records.write_grant -> screen.show', 'screen.access.covered -> screen.access.deny -> app', 'app -> screen.access.ask', 'server.control.own -> server.control.refuse' ] },
    { id: 'take_away', name: 'The person removes an app', type: 'user', critical: true, requirements: ['US-006'], paths: [
      'screen.access.remove -> screen.command -> server.control.own -> server.control.route -> server.gate.records.write_grant -> server.gate.records.grants', 'server.gate.records.write_grant -> server.engine.live', 'server.gate.records.write_grant -> server.queue.stop -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app' ] },
    { id: 'unload', name: 'An idle model leaves memory', type: 'timer', critical: true, requirements: ['US-002', 'US-003', 'NFR-001', 'NFR-002', 'NFR-007'], paths: [
      'server.lifecycle.tick -> server.lifecycle.leave -> server.engine.start.release -> server.engine.live', 'server.engine.start.release -> server.lifecycle.end', 'server.lifecycle.clear -> server.engine.start.release', 'server.lifecycle.leave -> server.lifecycle.keep' ] },
    { id: 'settings', name: 'The person changes a setting or the model', type: 'user', requirements: ['US-011'], paths: [
      'screen.change -> screen.command -> server.control.own -> server.control.route -> server.control.apply -> server.control.settings', 'server.control.apply -> server.lifecycle.clear -> server.lifecycle.fits -> server.engine.start.ready -> server.engine.start.load -> server.engine.start.started -> server.engine.start.purpose -> screen.show', 'server.lifecycle.fits -> server.gate.finish -> screen.show', 'server.control.apply -> screen.show' ] },
    { id: 'download', name: 'The person downloads a model', type: 'user', requirements: ['US-011'], paths: [
      'screen.get_model -> screen.command -> server.control.own -> server.control.route -> server.control.fetch -> host -> server.control.verify -> server.control.files', 'server.control.verify -> screen.show' ] },
    { id: 'try', name: 'The person tries the model', type: 'user', requirements: ['US-014'], paths: [
      'screen.try_it -> sdk.requests.accept -> sdk.link.genuine -> sdk.link.connect -> sdk.link.send -> server.gate.identify -> server.gate.allowed -> server.queue.room -> server.gate.limits -> server.queue.waiting -> server.queue.pick -> server.queue.recheck -> server.queue.mark -> server.lifecycle.cool -> server.lifecycle.loaded -> server.conversation.clean -> server.conversation.same -> server.conversation.room -> server.engine.size -> server.engine.answer -> server.gate.stream -> sdk.requests.order -> sdk.requests.deliver -> screen.show' ] },
    { id: 'embeddings', name: 'An app asks for vectors', type: 'call', requirements: ['US-013'], paths: [
      'app -> sdk.requests.accept -> sdk.link.genuine -> sdk.link.connect -> sdk.link.send -> server.gate.identify -> server.gate.allowed -> server.queue.room -> server.gate.limits -> server.embed.lane -> server.embed.vectors -> server.gate.finish -> sdk.requests.order -> sdk.requests.deliver -> app' ] }
  ]
};
