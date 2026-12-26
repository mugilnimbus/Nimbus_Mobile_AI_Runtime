# Nimbus AI benchmark

Measures the Nimbus AI on a real phone through its public Binder contract. The `bench` app is a client like Finance. `run.py` drives it over adb and writes the tables.

## Run

| Step | Command |
|---|---|
| Build and install the runtime (debug) and the bench app | `./gradlew :ai-runtime:assembleDebug :bench:assembleDebug` then `adb install -r` each APK |
| Full baseline | `uv run python bench/run.py --label base --cold 5` |
| One backend | `uv run python bench/run.py --label gpu --backend GPU --workloads finance,chat,followup` |
| Battery drain | `uv run python bench/run.py --label drain --workloads sustained --runs 1 --warmup 0 --seconds 600` |

Raw results go to `var/bench/<label>/`. Kept results go to `bench/results/`.

Check the Responses API on the phone, with native tool calls, `previous_response_id`, streaming and delete:

```bash
uv run python bench/responses_check.py
```

Check the other endpoints, with short, cut-off and streamed answers, pictures, speech and embeddings. Give it two short WAV files with different spoken words:

```bash
uv run python bench/http_check.py --speech first.wav "first words" --speech second.wav "second words"
```

Add `--dev` to either command to check Nimbus AI Dev.

Acceptance checks for unload, endings and memory: [results and steps](results/1.3.0-beta.1-checks.md).

## Method

| Item | Value |
|---|---|
| Runs | 1 warm-up, then 5 measured runs per workload; tables show the median and p95 |
| Start state | The runtime is stopped before each benchmark, so no other app's session changes the engine |
| Sampling | Temperature 0, seed 7 |
| Inputs | Synthetic and fixed: a Finance-shaped tool result, a drawn bar chart, a 10 s tone clip |
| Energy | Battery current sampled every 250 ms; valid only with the cable removed (wireless adb) |
| Memory | Nimbus AI process PSS (proportional set size), sampled every 2 s |

## Workloads

| Workload | Input | Output cap |
|---|---|---|
| finance | About 1,000 tokens of tool-result JSON | 128 |
| chat | 60 tokens | 400 |
| followup | Third turn of one session | 160 |
| image | One 1,024 × 768 PNG | 128 |
| audio | 10 s, 16 kHz WAV | 128 |
| cold start | Finance workload right after the runtime starts | 128 |
| idle | No requests for `--seconds`, model not loaded | — |
| idleloaded | One short answer to load the model, then no requests for `--seconds` | — |
| sustained | Chat answers back to back for `--seconds`; records each answer's speed | 400 each |

## Limits

- Results come from one phone. Other chips give other numbers.
- Answers are not scored for quality; this benchmark measures speed, energy and memory.
