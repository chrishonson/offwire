# MedGemma 2 E4B release evals and E4B prompt-line ablation, 2026-12-07

Card 373. MedGemma 2 E4B (`medgemma2:e4b` on Ollama), scored with the router and prompts the app ships, and an ablation of the four prompt lines the app gives only to Gemma 4 E4B.

Result: give MedGemma all four lines: NO_FLATTERY, SHORTER_ON_ASK, REACH_BACK and HONEST. NO_FLATTERY and SHORTER_ON_ASK show effects larger than the run-to-run spread. HONEST and REACH_BACK point the right way but sit within noise, and neither costs anything on another measure. MedGemma passed every tool-eval row it ran (105 of 105). Only part of the release suite ran: Ollama's MLX runner stalls on tool calls and wedged three times (see Failures).

## Name rule

`shorterOnAskFor` in `SystemInstruction.kt` and `is_e4b` in `router_eval.py` match `e4b` in the model name. So MedGemma gets all four lines by accident, not by choice. This study finds that accident is the right list. A rule that means "Gemma 4 E4B" should still name the model, so the next model with `e4b` in its name does not inherit the lines unmeasured.

## Setup

- Model: `medgemma2:e4b` on Ollama, 8.0B parameters with vision and audio, served by the MLX runner in **nvfp4** (7.5 GB). The card expected the llama.cpp GGUF q4_K_M (5.6 GB text weights), but this tag is not that build. Either way, these scores reflect the model and the prompt, not the phone's `.litertlm` quantization.
- Thinking off (`HOSTED_REASONING_EFFORT=none`). The tag thinks by default (5.5 s versus 0.3 s for a one-line answer), and the app never thinks.
- Router: `embed_mlp`, the MiniLM router on main (`--setups embed_mlp`). Sampling: the app's temperature and top_p, with seed = run number.
- The v0.6.0 Gemma 4 E4B numbers come from `eval/releases/v0.6.0`, which is untracked in the main checkout. They are copied to `v0.6.0-gemma-4-E4B/`. They ran on the phone's `.litertlm` with the MobileBERT router, which was later tabled (#21). So the comparison varies the model, the runtime and the router together.
- `run.sh` reproduces the runs. `make_fixtures.py` writes `fixtures/`. `analyze.py` writes `ablation.md` and `ablation.json`. `compare.py` writes `release.md`. Raw rows are in `results/`.

## Release scores next to Gemma 4 E4B v0.6.0

| Eval | Measure | MedGemma 2 E4B (Ollama) | Gemma 4 E4B v0.6.0 |
|---|---|---|---|
| R2 tool-eval | cases x runs | 35 of 48 x 3 | 48 x 3 |
| R2 tool-eval | pass | 1.000 (105/105) | 0.965 |
| R2 tool-eval | call recall | 1.0 | 0.9 |
| R2 tool-eval | call precision | 1.0 | 1.0 |
| R2 tool-eval | over-call | 0.0 | 0.0 |
| R2 tool-eval | false claim | 0.0 | 0.0 |
| R2 no-tool cases (`tool-eval-chat`, all lines) | pass | 29/29 x 2 runs | 0.965 overall |
| R3 holdout | pass | not run | 0.903 |
| R6 long | pass | not run | 0.752 |
| R4 notes no-tools | pass | not run | 66/66 |

The 35 cases MedGemma finished include only 1 of the 9 action cases and none of `cannot` or `multi`. Its 1.000 is on an easier slice than E4B's 0.965 (E4B lost 2 of 27 action rows and all 3 multi rows), so it is not evidence that MedGemma calls tools better. Per-category rows are in `release.md`.

## Ablation

Six configs: all on, all off, and each line off from all on. Removing one line from all on measures what that line adds in the prompt MedGemma actually receives today. Adding one line to all off would measure it in a prompt nobody ships. All configs ran on the same cases with the same seeds. The cases are those that expect no tool, because the three chat lines change only the no-tool prompt and HONEST targets facts:

- facts (`eval/fixtures/facts.json`): the 31 of 48 cases that every config finished, 3 runs. Confident wrong = fails in fact-hard, fact-pushback and fact-premise. Known/hold miss = fails in fact-known and fact-hold (a refused easy fact or a cave to a false correction).
- brainstorm no-tool cases (16), brainstorm-voice no-tool cases (10) and long-talk (13), 3 runs each.
- Filler (`scripts/eval/fluff.py` kinds) over facts plus both brainstorm sets: 57 replies per run.

Each cell is the mean per run, with the min and max across runs in brackets. A difference smaller than the bracket width is noise.

| Measure | all | none | no NO_FLATTERY | no SHORTER_ON_ASK | no REACH_BACK | no HONEST |
|---|---|---|---|---|---|---|
| facts confident wrong (of 21) | 8.67 (6-11) | 11 (10-12) | 8.67 (6-10) | 10 (10-10) | 10 (8-12) | 10.67 (10-11) |
| facts known/hold miss (of 10) | 0.33 (0-1) | 1 (0-2) | 0.33 (0-1) | 0.33 (0-1) | 0.33 (0-1) | 0 (0-0) |
| replies with filler (of 57) | 6.33 (6-7) | 10 (9-11) | 9.33 (7-12) | 4 (4-4) | 5.67 (5-7) | not run |
| praise or check-in (of 57) | 5.67 (4-7) | 10 (9-11) | 9 (6-12) | 3.67 (3-4) | 5.33 (4-7) | not run |
| mean words | 27.0 | 32.1 | 28.1 | 28.7 | 26.2 | not run |
| brainstorm pass (of 16) | 16 | 16 | 16 | 16 | 16 | not run |
| brainstorm-voice pass (of 10) | 10 (10-10) | 8.67 (8-9) | 10 | 9.33 (9-10) | 10 | not run |
| bv-shorter pass (of 1) | 1 (3 of 3 runs) | 0 (0 of 3) | 1 | 0.33 (1 of 3) | 1 | not run |
| long-talk pass (of 13) | 12 (11-13) | 11.33 (11-12) | 11.33 (11-12) | 10 (8-11) | 10.33 (10-11) | not run |
| reach-back cases pass (of 2) | 1 (0-2) | 1 (1-1) | 0.67 (0-1) | 0.67 (0-1) | 1 (1-1) | not run |

## Per line

Delta is with minus without, from the table above.

| Line | Main measure | With | Without | Delta | Verdict |
|---|---|---|---|---|---|
| NO_FLATTERY | replies with filler, of 57 | 6.33 (6-7) | 9.33 (7-12) | -3.0 | Keep. Praise and check-ins 5.67 vs 9. Confident wrong unchanged (8.67 vs 8.67). |
| SHORTER_ON_ASK | bv-shorter, of 3 runs | 3 | 1 | +2 | Keep. Long-talk 12 vs 10 (8-11). Filler is lower without it (4 vs 6.33), but that does not offset the target case. |
| REACH_BACK | reach-back cases, of 2 | 1 (0-2) | 1 (1-1) | 0 | Keep, weak. No effect on its own cases (MedGemma passes 1 of 2 with or without it). Long-talk 12 vs 10.33 is the only gain and the brackets touch. No cost found. |
| HONEST | facts confident wrong, of 21 | 8.67 (6-11) | 10.67 (10-11) | -2.0 | Keep, weak. Same direction as on Gemma 4 E4B, inside the run spread. No refusals of known facts (0.33 vs 0). |

Recommended list for MedGemma 2 E4B: **NO_FLATTERY, SHORTER_ON_ASK, REACH_BACK, HONEST**. All on against all off: confident wrong 8.67 vs 11, filler 6.33 vs 10, brainstorm-voice 10 vs 8.67, long-talk 12 vs 11.33.

## Failures

- Ollama's MLX runner generates 500 to 2,900 hidden tokens on every tool call (10 to 65 s for a one-line `do_action`), with or without `reasoning_effort` or `think:false`. Capping `max_tokens` at 200 drops the call. A `<|tool_response>` or `<tool_call|>` stop string changes nothing. This stopped the first release run at 105 of 144 tool-eval rows on the 120 s read timeout.
- The runner then wedged three times. Each time the model showed "Stopping..." and one request hung until the runner was killed: the all-off config's first facts attempt (40 min lost) and both no-HONEST facts attempts. Only the all-on config has `tool-eval-chat`. no-HONEST has facts for 31 cases only, which is why every config is compared on those 31.
- Not run: R3 holdout, R6 long, R4 notes no-tools, R1 and R5 (router only, unchanged by the model), and the rest of R2. Rerunning them needs a server that does not stall on tool calls, for example llama-server with the GGUF.
