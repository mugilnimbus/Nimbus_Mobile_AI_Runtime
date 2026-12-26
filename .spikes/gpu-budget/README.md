# gpu-budget

**Status: failed on battery use while writing** · Time box: 2 hours

| Field | Value |
|---|---|
| Question | What do an idle loaded model, a sustained answer, a full chat and a first load cost on the GPU? |
| Pass test | Idle at most 40 mA extra, at least 90 tokens for each mAh, at most 3.5 GB GPU memory at 8K, first text in 6 s or less without a loaded model |
| Setup | Xiaomi 15 Ultra, Android 17, HyperOS, LiteRT-LM 0.21.0, GPU, 8K context, MTP on, charger off, screen on. E2B with 32-bit numbers and E4B with 16-bit numbers, unless a row says otherwise |

## Against the targets

| Target | E2B | E4B |
|---|---|---|
| Idle at most 40 mA extra | **Pass:** about 14 mA (118 → 129 and 136 mA, 5 minutes each) | Not proven: 140 mA with the model loaded, in one 40 s run without a valid value for no model |
| At least 90 tokens for each mAh | **Fail:** 56 over 10 minutes | **Fail:** 50 and 35 over 70 s |
| At most 3.5 GB more GPU memory | **Pass:** 2.56 GB, without the image and audio parts | **Fail:** 4.85 GB with 7,011 tokens in the chat. 5.38 GB in the app (1.3.0-beta.1), which also loads the image and audio parts |
| First text in 6 s or less | **Pass:** about 3.9 s | **Fail:** about 12.5 s in one run (load 11.8 s). It is not known if a later load is faster |

## Tokens for each mAh

Answers of 400 tokens, back to back. 70 to 90 s for each run. The current is for the whole phone.

| Model | Numbers | Compound interest | Sea story |
|---|---|---|---|
| E2B | 16-bit | 96 · 61 tok/s | 73 · 47 tok/s |
| E2B | 32-bit | 73 · 54 tok/s | 50 and 49 · 38 tok/s |
| E4B | 16-bit | 50 · 39 tok/s | 35 · 29 tok/s |

- The prompt changes the result by 24 to 32 %, so a target must name its prompt.
- 32-bit numbers cost E2B 24 to 32 %.
- E4B gives about 30 % fewer tokens for each mAh than E2B with 32-bit numbers.
- Only E2B with 32-bit numbers and the story ran twice.

## Heat

| Run | Battery temperature | Result |
|---|---|---|
| E2B, about 14 minutes of almost continuous work, right after the 10-minute run | 38.5 → 49.8 °C | HyperOS (`com.miui.powerkeeper`) stopped the app, although it was on screen |
| E2B, 8 minutes from a cool phone | 25.1 → 35.0 °C | Finished |
| E4B, 5 minutes | 32.6 → 37.2 °C | Finished |

The stop came near 50 °C. The log does not name the reason, so heat is the probable cause, not a proven one.

## Decision

E4B is the default on phones with 12 GB of memory or more, with its own targets. See the [decision log](https://github.com/mugilnimbus/Nimbus_Mobile_AI_Runtime/blob/v1.3.0-beta.1/docs/project/DECISION_LOG.md).

## Open

E4B needs a 10-minute run, a valid idle value and more than one cold start.
