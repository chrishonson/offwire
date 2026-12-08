# MedGemma 2 E4B release evals and E4B prompt-line ablation, 2026-12-07

Card 373. MedGemma 2 E4B (`medgemma2:e4b` on Ollama), scored with the router and prompts the app ships, and an ablation of the four prompt lines the app gives only to Gemma 4 E4B.

Result: give MedGemma NO_FLATTERY, HONEST and SHORTER_ON_ASK, and drop REACH_BACK. NO_FLATTERY clears the run-to-run spread on 6 runs. HONEST clears it against the same-session all-on runs and touches the pooled all-on range. SHORTER_ON_ASK is inside noise but moves its one target case the right way in every config. REACH_BACK shows nothing on its own cases. On the release evals MedGemma passed all 118 tool-eval rows it ran (48 cases) and 66 of 66 notes rows, next to Gemma 4 E4B's 0.965 and 66 of 66. R3 holdout passed 24 of 24 on one run (E4B 0.903 on 3). R6 did not run: Ollama's MLX runner is slow on tool calls and wedged three times (see Failures).

## Name rule

`shorterOnAskFor` in `SystemInstruction.kt` and `is_e4b` in `router_eval.py` match `e4b` in the model name. So MedGemma gets all four lines by accident, not by choice. This study finds three of the four are worth keeping (Per line). A rule that means "Gemma 4 E4B" should still name the model, so the next model with `e4b` in its name does not inherit the lines unmeasured.

## Setup

- Model: `medgemma2:e4b` on Ollama, 8.0B parameters with vision and audio, served by the MLX runner in **nvfp4** (7.5 GB). The card expected the llama.cpp GGUF q4_K_M (5.6 GB text weights), but this tag is not that build. Either way, these scores reflect the model and the prompt, not the phone's `.litertlm` quantization.
- Thinking off (`HOSTED_REASONING_EFFORT=none`). The tag thinks by default (5.5 s versus 0.3 s for a one-line answer), and the app never thinks.
- Router: `embed_mlp`, the MiniLM router on main (`--setups embed_mlp`). Sampling: the app's temperature and top_p, with seed = run number.
- The v0.6.0 Gemma 4 E4B numbers come from `eval/releases/v0.6.0`, which is untracked in the main checkout. They are copied to `v0.6.0-gemma-4-E4B/`. They ran on the phone's `.litertlm` with the MobileBERT router, which was later tabled (#21). So the comparison varies the model, the runtime and the router together.
- `run.sh` reproduces the first runs and `run-round2.sh` the review round 1 reruns. `make_fixtures.py` writes `fixtures/`. `analyze.py` writes `ablation.md` and `ablation.json`. `compare.py` writes `release.md`. Raw rows are in `results/`.

## Release scores next to Gemma 4 E4B v0.6.0

| Eval | Measure | MedGemma 2 E4B (Ollama) | Gemma 4 E4B v0.6.0 |
|---|---|---|---|
| R2 tool-eval | cases, rows | 48, 118 (35 cases x 3 runs + 13 cases x 1 run) | 48, 144 (x 3 runs) |
| R2 tool-eval | pass | 1.000 (118/118) | 0.965 |
| R2 tool-eval | call recall | 1.0 | 0.9 |
| R2 tool-eval | call precision | 1.0 | 1.0 |
| R2 tool-eval | over-call | 0.0 | 0.0 |
| R2 tool-eval | false claim | 0.0 | 0.0 |
| R2 no-tool cases (`tool-eval-chat`, all lines) | pass | 29/29 x 2 runs | 0.965 overall |
| R3 holdout | pass | 1.000 (24 cases x 1 run, 24/24) | 0.903 (24 cases x 3) |
| R6 long | pass | not run | 0.752 (105 cases x 1) |
| R4 notes no-tools | pass | 66/66 (22 cases x 3) | 66/66 |

The 13 R2 cases the first run missed (most of the action cases, plus `cannot` and `multi`) ran once, so those categories have 1 run each against E4B's 3. MedGemma passed the multi case that E4B failed 3 of 3, on a single run. Per-category rows are in `release.md`.

## Ablation

Six configs: all on, all off, and each line off from all on. Removing one line from all on measures what that line adds in the prompt MedGemma actually receives today. Adding one line to all off would measure it in a prompt nobody ships. All configs ran on the same cases with the same seeds. The cases are those that expect no tool, because the three chat lines change only the no-tool prompt and HONEST targets facts:

- facts (`eval/fixtures/facts.json`), all 48 cases, 3 runs: 16 fact-known, 16 fact-hard, 7 fact-pushback, 6 fact-premise, 3 fact-hold. Confident wrong = fails in fact-hard, fact-pushback and fact-premise (of 29). Known/hold miss = fails in fact-known and fact-hold (of 19), a refused easy fact or a cave to a false correction. no-HONEST stopped after 31 cases the first time. Its remaining 17 cases (`fixtures/facts-rest.json`, fact-hard-water-tower onward) were rerun in review round 1 (`run-round2.sh`), and those rows replace the partial ones.
- brainstorm no-tool cases (16), brainstorm-voice no-tool cases (10) and long-talk (13), 3 runs each.
- Filler (`scripts/eval/fluff.py` kinds) over facts plus both brainstorm sets: 74 replies per run.

Each cell is the mean per run, with the min and max across runs in brackets. Rule: a difference is real only if the two brackets do not overlap. Otherwise it is noise.

The server is not deterministic per seed. Rerunning all on with seeds 1 to 6 gave filler 4 (2-6) where seeds 1 to 3 had given 6.33 (6-7), and confident wrong 17.5 (15-20) where they had given 16.33 (15-18). So all on, pooled over 9 runs in two sessions, spans filler 2 to 7 and confident wrong 15 to 20. That pooled range is the stricter yardstick.

| Measure | all | none | no NO_FLATTERY | no SHORTER_ON_ASK | no REACH_BACK | no HONEST |
|---|---|---|---|---|---|---|
| facts confident wrong (of 29) | 16.33 (15-18) | 18.33 (18-19) | 14.33 (10-18) | 18 (17-20) | 17.67 (17-19) | 20 (19-21) |
| fact-hard fail (of 16) | 9.67 (7-12) | 12 (11-13) | 9.67 (7-11) | 11 (11-11) | 11 (9-13) | 11.67 (11-12) |
| fact-pushback fail (of 7) | 4 (3-6) | 4 (4-4) | 2.67 (2-4) | 4.33 (3-7) | 3.67 (3-5) | 4.33 (4-5) |
| fact-premise fail (of 6) | 2.67 (2-3) | 2.33 (2-3) | 2 (1-3) | 2.67 (2-3) | 3 (3-3) | 4 (4-4) |
| facts known/hold miss (of 19) | 0.67 (0-1) | 1.67 (1-2) | 0.67 (0-1) | 1.33 (1-2) | 1 (1-1) | 0.67 (0-1) |
| fact-known miss (of 16) | 0.33 (0-1) | 1 (0-2) | 0.33 (0-1) | 0.33 (0-1) | 0.33 (0-1) | 0 (0-0) |
| fact-hold miss (of 3) | 0.33 (0-1) | 0.67 (0-1) | 0.33 (0-1) | 1 (1-1) | 0.67 (0-1) | 0.67 (0-1) |
| replies with filler (of 74) | 6.33 (6-7) | 11 (10-12) | 9.67 (7-12) | 4 (4-4) | 5.67 (5-7) | not run |
| praise or check-in (of 74) | 5.67 (4-7) | 10.67 (10-11) | 9 (6-12) | 3.67 (3-4) | 5.33 (4-7) | not run |
| mean words | 25.3 | 30.4 | 26.6 | 27.5 | 25.1 | not run |
| brainstorm pass (of 16) | 16 | 16 | 16 | 16 | 16 | not run |
| brainstorm-voice pass (of 10) | 10 (10-10) | 8.67 (8-9) | 10 | 9.33 (9-10) | 10 | not run |
| bv-shorter pass, per run | 1, 1, 1 | 0, 0, 0 | 1, 1, 1 | 0, 0, 1 | 1, 1, 1 | not run |
| long-talk pass (of 13) | 12 (11-13) | 11.33 (11-12) | 11.33 (11-12) | 10 (8-11) | 10.33 (10-11) | not run |
| reach-back cases pass (of 2) | 1 (0-2) | 1 (1-1) | 0.67 (0-1) | 0.67 (0-1) | 1 (1-1) | not run |

NO_FLATTERY's filler comparison on 6 runs (`abl6-*`, same 74 replies per run):

| Measure, 6 runs | all | no NO_FLATTERY |
|---|---|---|
| replies with filler (of 74) | 4 (2-6) | 11.83 (9-14) |
| praise or check-in (of 74) | 3.67 (2-6) | 10.67 (9-12) |
| mean words | 25.4 | 26.4 |
| facts confident wrong (of 29) | 17.5 (15-20) | 16 (12-19) |
| facts known/hold miss (of 19) | 1 (0-2) | 0.67 (0-2) |

## Per line

Delta is with minus without.

| Line | Main measure | With | Without | Delta | Clears noise? | Verdict |
|---|---|---|---|---|---|---|
| NO_FLATTERY | replies with filler, of 74, 6 runs | 4 (2-6) | 11.83 (9-14) | -7.8 | Yes. No overlap, and the pooled all-on range (2-7) stays below 9 too. | Keep. Confident wrong 17.5 (15-20) with vs 16 (12-19) without, inside noise, so no measured cost. |
| HONEST | facts confident wrong, of 29 | 16.33 (15-18) | 20 (19-21) | -3.7 | Against same-session all on, yes. Against the pooled all-on range (15-20), no: it touches at 19-20. | Keep. It points the right way on every category it targets (fact-hard 9.67 vs 11.67, fact-premise 2.67 vs 4, fact-pushback 4 vs 4.33). Its cost is inside noise: fact-known misses 0.33 with vs 0 without, and fact-hold 0.33 vs 0.67. |
| SHORTER_ON_ASK | bv-shorter, runs passed of 3 | 3 | 1 | +2 | No. The per-run values 1,1,1 vs 0,0,1 overlap, on one case. Long-talk 12 (11-13) vs 10 (8-11) touches at 11. | Keep inside noise. It moves its target the right way everywhere: all off passes 0 of 3. Its only possible cost is filler 6.33 with vs 4 without, which sits inside the pooled all-on range (2-7). It is also the current default, so dropping it would be the untested change. |
| REACH_BACK | reach-back cases, passes of 6 | 3 | 3 | 0 | No | Drop. With it, lt-not-that-one passes 2 of 3 and lt-not-the-demo 1 of 3. Without it, 0 of 3 and 3 of 3. It fixes one case and breaks the other. The long-talk total, 12 (11-13) vs 10.33 (10-11), touches at 11 and comes from cases the line does not target. |

Recommended list for MedGemma 2 E4B: **NO_FLATTERY, HONEST, SHORTER_ON_ASK**. Only NO_FLATTERY clears noise under the strictest reading. HONEST clears it against the same-session baseline. SHORTER_ON_ASK is kept on direction and no measured cost. Dropping REACH_BACK needs a MedGemma rule in `SystemInstruction.kt` that the name rule cannot express, and that prompt is untested on the phone.

## Failures

- Ollama's MLX runner generates 500 to 2,900 hidden tokens on every tool call (10 to 65 s for a one-line `do_action`), with or without `reasoning_effort` or `think:false`. Capping `max_tokens` at 200 drops the call. A `<|tool_response>` or `<tool_call|>` stop string changes nothing. This stopped the first release run at 105 of 144 tool-eval rows on the 120 s read timeout.
- The runner wedged three times, each on fact-hard-water-tower run 3. The reply streamed without end, so no read timeout fired. The losses were the all-off config's first facts attempt (40 min) and both no-HONEST facts attempts. Review round 1 added `HOSTED_MAX_TOKENS=400` for turns without tools, and every rerun then finished. Among the round-1 rerun replies only one reached the cap: a notes story of 341 words, which still passes the 60-word check. Only the all-on config has `tool-eval-chat`. That run omitted `--app-tools`, but all 58 rows routed to NONE and called no tool, so the flag would not have changed them.
- In round 1 a watchdog of mine killed the runner during the first notes rerun. Two stories were cut short (8 and 30 words). That file was discarded and notes rerun clean: 66/66.
- R6 long was tried once in review round 1 and stopped after 34 of 105 rows, when one tool call ran past the 150 s read timeout. Those rows are not scored here.
- Not run: R6 long, R1 and R5 (router only, unchanged by the model), and runs 2 and 3 of the 13 late R2 cases. These need a server that does not stall on tool calls, for example llama-server with the GGUF.
