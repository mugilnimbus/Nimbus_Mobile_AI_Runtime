# Front end

What each screen shows, and which component gives it. The screens run in their own process. They reach the server in two ways only.

| Way | Used for | Component |
|---|---|---|
| `ServerLink`: one state from the server, and commands to it | Everything except the chat | `protocol`. `control` carries out each command |
| `NimbusClient`, like any client app | Answers in Try it | `sdk` |

## Screens

| Screen | The question it answers | Shows | Actions |
|---|---|---|---|
| Home | Does the server work, and does it need me? | State, free memory, temperature, speed, needs, models, quick controls, last request | Load, unload, sleep after, chat length, solve a need, open Try it |
| Apps | Who uses the model? | Apps that work or wait, allowed apps with their permissions, last requests | Remove access |
| Models | What is on this phone, and what can I add? | Used and free storage, installed models, download progress, models to add | Download, stop, import, load, unload, use for all apps, remove |
| Settings | How does it behave? | Each setting with its value | Change a setting, restore, theme, colour |
| Try it | Does the model answer well? | The chat, used context, what the model no longer reads | Send, stop, add pictures, think first, instruction, new chat |
| Allow | May this app use the model? | App name, package, icon, permissions, the reason that the app gives | Allow, do not allow |

## Connections

A command has no answer of its own. A refused command changes `problem` in the state, and the screen shows its text. If the server is not connected yet, the screen shows "Nimbus AI is starting. Try again in a moment".

| Screen | Needs | Component | Operation |
|---|---|---|---|
| All | The state of the server | `protocol` | `ServerState`, at once and after each change |
| Home, Models | Load, unload | `engine` | `load_model`, `unload_model` |
| Home, Models | Unload the search model | `embed` | `unload_search` |
| Home, Settings, Try it | Read and change a setting | `settings` | `ServerState.settings`, `set_setting` |
| Settings | The memory for each chat length | `lifecycle` | `ServerState.contextMemory` |
| Home | Try the GPU again | `gpu` | `retry_gpu` |
| Home, Models | Download, stop | `models` | `download_model`, `cancel_download` |
| Models | Import, remove, use for all apps | `models` | `import_model`, `delete_model`, `set_default_model` |
| Models | The catalog, and the model that answers next | `models` | `publicModels`, `ServerState.serving` |
| Home, Apps | Running, waiting and last requests | `queue`, `control` | `ServerState.running`, `waiting`, `recent` |
| Apps | Allowed apps, remove access | `access` | `ServerState.apps`, `revoke` |
| Allow | Identity of the app, allow it | `access` | `appIdentity`, `grant` |
| Try it | An answer | `sdk` | `NimbusClient.respond` |
| Home | Free memory, temperature | Android | `ActivityManager.MemoryInfo`, `PowerManager`, battery state |
| Home, Settings | Theme, colour | `screens` | Its own preferences file |

## Live updates

| Screen | What changes by itself | How the screen learns about it |
|---|---|---|
| All | Models, downloads, requests, apps, settings | `ServerState`, at most 4 times in a second |
| Home | Memory and temperature | It reads Android every 3 s, and every second while an answer runs |
| Try it | The answer | The events of the request |
