# chat-rebuild

**Status: passed** · Time box: 2 hours

| Field | Value |
|---|---|
| Question | Can LiteRT-LM rebuild a chat with images and tool calls from a request, and continue an earlier chat without reading it again? |
| Pass test | A rebuilt 6-turn chat with one image answers 5 of 5 questions about earlier turns. With 1,500 cached tokens, the first text of a follow-up comes in 400 ms or less |
| Setup | Xiaomi 15 Ultra, Android 17, HyperOS, LiteRT-LM 0.21.0, Gemma 4 E2B, GPU, 8K context. Compares a new conversation with initial messages, a kept conversation, and `clone()` |
| If it fails | Keep one live conversation for the last chat only, and rebuild all others |

## Result

Setup: Xiaomi 15 Ultra, Android 17, HyperOS, autostart off, LiteRT-LM 0.21.0, Gemma 4 E2B on the GPU with 32-bit numbers and MTP, temperature 0. The steps ran in the debug build of Nimbus AI Dev, in a second process.

| Case | First text | Result |
|---|---|---|
| Rebuilt chat: 5 turns, one image, one tool call, 476 to 483 tokens | 2.2 to 2.8 s | 5 of 5 answers right |
| Next turn in the live chat, 1,436 to 1,534 tokens cached | 223 to 225 ms | 5 of 5 right |
| The same chat rebuilt, 1,443 tokens | 1.6 s | 5 of 5 right |
| Chat of 7,007 tokens rebuilt | 11.5 s | 1 of 1 right |
| Two live chats, taking turns | **4.7 s** | Right, but slower than a rebuild |
| Clone, then send | 2.2 to 4.5 s for the clone, then 2.5 s | Right, but slower than a rebuild |

| Other finding | Effect on the design |
|---|---|
| An answer cut at the output limit reports `stop` | Nimbus AI compares the output count with the limit and reports `length` itself |
| After a cancel, the next message in the same chat fails | A cancelled chat leaves the cache and is rebuilt |

**Decision:** keep one live chat only. Rebuild every other chat from the request. The queue runs waiting requests of the live chat first when fairness allows it.
