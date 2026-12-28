# Why does E2B misread long text on the GPU?

| Item | Value |
|---|---|
| Question | Does 16-bit calculation cause the wrong answers? |
| Pass test | With 32-bit numbers, at least 10 of 12 facts are right in 3,549 tokens |
| Status | Passed |
| Setup | Xiaomi 15 Ultra (SM8750), LiteRT-LM 0.21.0, GPU, temperature 0 |

The test lists numbered payments and asks for one amount at a time.

## Correct answers

| Model | Tokens | 16-bit (the default) | 32-bit |
|---|---|---|---|
| E2B | 444 | 12 of 12 | Not run |
| E2B | 1,811 | 11 of 12 | 11 of 12 |
| E2B | 3,549 | **3 of 12** | **11 of 12** |
| E2B | 7,024 | **0 of 6** | **4 of 6** |
| E4B | 1,811 | 12 of 12 | Not run |
| E4B | 3,549 | 12 of 12 | 12 of 12 |
| E4B | 7,024 | 6 of 6 | 6 of 6 |

E2B gave the same 3 of 12 score without guess-ahead (MTP), so guess-ahead is not the cause.

## Cost

One run each. The phone was between 36 and 46 °C, so the speeds are approximate. GPU memory is the total for the phone.

| Model | Tokens | Numbers | Read | Write | GPU memory |
|---|---|---|---|---|---|
| E2B | 3,549 | 16-bit | 2,301 tok/s | 57 tok/s | Not measured |
| E2B | 3,549 | 32-bit | 992 tok/s | 44 tok/s | Not measured |
| E2B | 7,024 | 16-bit | 1,465 tok/s | 23 tok/s | 2,656 MB |
| E2B | 7,024 | 32-bit | 589 tok/s | 32 tok/s | 3,257 MB |
| E4B | 7,024 | 16-bit | 627 tok/s | 30 tok/s | 5,280 MB |
| E4B | 7,024 | 32-bit | 353 tok/s | 24 tok/s | 7,512 MB |

## Decision

E2B gets 32-bit numbers on the GPU. E4B keeps 16-bit numbers. After the change, the app's own engine gave 11 of 12 for E2B and read an amount from a picture. An older GPU cache did not cause a problem: LiteRT-LM built it again once.

`probe/` holds the debug screen. Copy it to `ai-runtime/src/debug` to use it.
