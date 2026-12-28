# context-limit

**Status: passed** · Time box: 1 hour

| Field | Value |
|---|---|
| Question | What does LiteRT-LM do with a chat that is longer than the context, and when can the server read the token count? |
| Pass test | A clean error, and the next chat works in the same process |
| Setup | Xiaomi 15 Ultra, Android 17, HyperOS, LiteRT-LM 0.21.0, Gemma 4 E4B on the GPU, MTP on, temperature 0, a context of 1,024 tokens, one run of each case. The steps ran in the debug build of Nimbus AI Dev, in a second process |
| If it fails | The server counts tokens itself before the engine reads |

## Result

| Case | Result |
|---|---|
| New message of 3,915 tokens | Refused after 11 ms, before reading: `Input token ids are too long. Exceeding the maximum number of tokens allowed: 3915 >= 1024` |
| Rebuilt chat with a history of 3,928 tokens | The same error after 8 ms, with the exact count |
| The context fills during the answer | The answer stops at 1,024 tokens in total, with the finish reason `max_tokens` |
| The next chat after each case | Correct answer, same process |

| When the count is read | Result |
|---|---|
| At the first text of a short answer | Correct input count: 196 tokens |
| At the first text of a 370-token answer | The call waited 12.5 s, until the answer was complete. The client would see a frozen stream |
| After the answer | Correct |

**Decision:** the engine checks the length. Its error becomes `CONTEXT_EXCEEDED`, with the exact count. The server reads the count only after the answer.

**Not tested:** a chat with pictures that is too long, a new turn that is too long in a live chat, 8K of context, and E2B.
