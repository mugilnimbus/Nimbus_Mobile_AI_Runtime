# Faster writing on the GPU

**Question:** can llama.cpp write Gemma 4 E2B on the Adreno 830 faster than 46 tok/s, the best NPU result?

**Status:** stopped. MTP writing went from 24.7 to 29 tok/s with the same text.

## The limit

| Fact | Value | Source |
|---|---|---|
| Top memory clock on the reference phone | 4,761 MHz, about 76 GB/s on a 64-bit bus | `/sys/devices/system/cpu/bus_dcvs/DDR` |
| Fastest GPU read measured | 65.6 GB/s | [shared-memory](../shared-memory/README.md) |
| Weights read for one token | 1.50 GB: 1.08 GB layers and 0.43 GB output layer | GGUF tensor list |
| Most tokens one at a time | about 43 tok/s | 65.6 ÷ 1.50 |

Above 43 tok/s this file needs MTP, which checks several guessed tokens for one read of the weights.

## Where the time goes

| One token at a time | Time |
|---|---|
| Layer weights, Q4_0 | 20.1 ms |
| Output layer, Q8_0 | 6.9 ms |
| Other GPU work | 5.9 ms |
| Pauses between about 840 operations | 6.6 ms |

| One MTP round, 3 guesses | Before | After the patch |
|---|---|---|
| Output layer | 26.5 ms | 13.5 ms |
| GPU work | 67 ms | 54 ms |
| Whole round | 91 ms | 78 ms |

About 24 ms of each round is not GPU work. The largest pause, 7.5 ms, comes between the check and the next guess.

## Change

`q8-output-multi-column.patch` for llama.cpp `0e0a8c2`: the Q8_0 output layer reads its weights once for 2 to 4 tokens, not once for each token. A 120-token answer is identical before and after.

## MTP by chip

3 guesses, 963-token prompt, temperature 0. The GPU rows use `-fa off`:

| Checks | Guesses | Decode |
|---|---|---|
| GPU, before | GPU | 24.7 tok/s |
| GPU, after | GPU | 29 tok/s |
| NPU | NPU | 36.5 tok/s |
| NPU | GPU | 33.2 tok/s |
| NPU | CPU | 32.0 tok/s |

## Next

| Kind | Work |
|---|---|
| Engine | Integer dot products in the output layer; the pause after the check; batches of 5 to 8 tokens, which take 68 ms against 40 ms for 4 |
| Engine | GPU programs that read the NPU's tiled weights, for one shared copy |
| Gemma 4 | A Q4_0 output layer, which cuts about 0.2 GB per token but can change answers |
| Gemma 4 | Better guesses: 36–42% are accepted |
