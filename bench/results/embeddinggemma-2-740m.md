# EmbeddingGemma 2 740M

Planned for Nimbus AI. Measured directly on LiteRT-LM 0.21.0, not through Nimbus AI · one run

## Quality

Linux PC · CPU · 768 numbers · 140 tokens for a picture

| Search | Set | Right one first | In the first five |
|---|---|---|---|
| Photo from its name | 100 photos, ImageNet sample | 83 of 100 | 93 of 100 |
| Photo from its name, 70 tokens | The same | 80 of 100 | 95 of 100 |
| Photo from its name, 256 numbers | The same | 78 of 100 | 93 of 100 |
| Photo from its name, 128 numbers | The same | 63 of 100 | 86 of 100 |
| Photo from a cropped, smaller copy | 40 of them | 40 of 40 | 40 of 40 |
| Speech from its exact words | 73 recordings, LibriSpeech | 73 of 73 | 73 of 73 |
| Speech from five of its words | The same | 63 of 73 | 71 of 73 |
| Function from its description | 136 Python functions | 92 of 136 | 129 of 136 |
| Name of an everyday sound | 100 clips, 50 names, ESC-50 | 19 of 100 | 46 of 100 |
| Action in a video | 75 clips, 10 actions, UCF101 | 69 of 75 | 75 of 75 |

- One frame, four frames and one frame per second gave the same video result. The clips are short and show one action.
- Text vectors are identical to those of the 270M model, for 23 texts.

## Time and memory

25010PN30G · charging · the memory is the PSS of the process

| Input | CPU | Pictures on the GPU |
|---|---|---|
| Short text | 64 ms | — |
| Picture, 140 tokens | 1,570 ms | 400 ms |
| Picture, 70 tokens | 660 ms | 195 ms |
| Speech, 4 s | 360 ms | — |
| Sound, 31 s | 3.5 s | — |
| Sound, 60 s | 9.0 s | — |
| 8 frames in one input | 16.5 s | 7.1 s |
| 32 frames in one input | 121 s, 8.0 GB | Not measured |

Beside Gemma 4 E4B with 4,096 tokens, a picture on the GPU still took 400 ms, and the speed of the answers did not fall. The GPU memory grew by about 0.4 GB.
