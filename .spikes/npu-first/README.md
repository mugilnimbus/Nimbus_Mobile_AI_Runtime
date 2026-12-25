# NPU first

**Question:** can llama.cpp on the Hexagon NPU check guessed tokens faster, with the same output?

**Pass test:** guess-ahead writing (MTP) gets at least 20% faster on the same settings, with the same text.

**Result:** passed. 21–35% faster, same text.

Xiaomi 15 Ultra (SM8750) at about 37 °C · llama.cpp `0e0a8c2` · Gemma 4 E2B Q4_0 with its MTP draft · temperature 0 · one run each

## Cause

| Cause | Fix in `npu-few-rows.patch` |
|---|---|
| With 2 or more tokens, the NPU waited for each block of weights before it computed, and then waited again for the result to be written | Weights stream in and results stream out during the computation. The fast memory for this was already reserved |
| The vector code unpacked the 4-bit weights again for each pair of tokens | New code for 3 and 4 tokens unpacks them once |

## Time to check several tokens in one pass

All outputs on:

| Tokens | Before | After |
|---|---|---|
| 1 | 27.6 ms | 27.5 ms |
| 2 | 32.4 ms | 28.9 ms |
| 3 | 40.8 ms | 31.8 ms |
| 4 | 44.6 ms | 38.9 ms |
| 6, 8 | 57–58 ms | 61–63 ms (code not changed) |

## Writing speed

At most 3 guesses, confidence limit 0.5:

| Answer | No guesses | Before | After | Gain |
|---|---|---|---|---|
| Story | 34 tok/s | 32.5 tok/s | 41.6 tok/s | 28% |
| JSON list | 34 tok/s | 59.9 tok/s | 80.9 tok/s | 35% |
| Explanation | 34 tok/s | 36.9 tok/s | 44.7 tok/s | 21% |

| Setting | Finding |
|---|---|
| At most 2 guesses, limit 0.5 | Better for the explanation (47.2) and the 964-token summary (48.4). Lower for JSON (75.7) |
| No confidence limit | Lower for prose: weak guesses cost more than they save |
| At most 4 guesses | Slower on the 964-token summary: 40 tok/s against 48 |

## Quality

| Check | Result |
|---|---|
| Text, before and after, same settings | The same checksum for all three answers |
| Mean negative log probability, prose, 924 tokens | 3.9885 before and after |
| Mean negative log probability, list, 960 tokens | 0.9359 before and after |
| 20 answers in a row, without guesses | No crash |

**Bug found on the way:** the first 4-token code gave 4.1154. The compiler saved two running sums to the stack in the `qf32` format, which loses precision there. The sums now use normal 32-bit floats.

**Tried and dropped:** the vector code for 5–8 tokens. 8 tokens went from 63 ms to 79 ms.

**Not tested:** E4B, pictures, long chats, a warm phone, battery use, JSON rules enforced by the engine, and the change inside the app.

## Run

1. Get llama.cpp `0e0a8c2`, and apply `npu-few-rows.patch`.
2. Run `setup.sh`, then `lbuild.sh llama-speculative-simple ggml-hexagon htp-v79`. They build in the Snapdragon toolchain image.
3. Copy the libraries, the program and a prompt to the phone.
4. Run `sp.sh label prompt.txt 200 --spec-draft-n-max 3 --spec-draft-p-min 0.5`.

`hexprof.py` ranks the operations in a log made with `GGML_HEXAGON_PROFILE=1`.
