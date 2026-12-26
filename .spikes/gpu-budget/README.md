# gpu-budget

**Status: planned** · Time box: 2 hours

| Field | Value |
|---|---|
| Question | What do an idle loaded model, a sustained answer, a full chat and a first load cost on the GPU? |
| Pass test | Idle at most 40 mA extra, at least 90 tokens for each mAh, at most 3.5 GB GPU memory at 8K, first text in 6 s or less without a loaded model |
| Setup | Xiaomi 15 Ultra, Android 17, HyperOS, LiteRT-LM 0.21.0, Gemma 4 E2B. `bench/run.py` on version 1.2.0 or later with the GPU chosen, charger off, 3 runs |
| If it fails | Change the targets in the requirements, or the default context size |

## Result

Not run.
