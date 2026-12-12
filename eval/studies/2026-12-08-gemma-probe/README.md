# Gemma 4 E2B Linear Probe Router Study, 2026-12-08

Card 378 (`agent/card-378`). Experiment only: no app code changes, no fine-tuning, no cloud spend, local Mac only.

Tests whether two L2-regularized logistic regression probes (`SAVE` vs not, `ACTION` vs not) trained on frozen Gemma 4 E2B (`google/gemma-4-E2B-it`) prefill hidden states can replace the separate MiniLM intent router.

## Verdict

**Do not replace the MiniLM router with a Gemma 4 E2B hidden-state probe today.**

The R5 verdict is based on the shipped fp32 baseline (`91/105`, binary `97/105`); the int8 numbers are from a reverted build and are not shipped on current main.

1. **Short & medium turns (`R1`, `heldout.jsonl --split test`, `n=304`):** A mid-network Gemma 4 E2B probe (`layer 16/35`, `mean8` pooling, `C=0.1`, thresholds `SAVE=-0.5`, `ACTION=0.8`) beats the shipped MiniLM routers on **4-class intent (`289/304` = `95.1%` vs `284/304` = `93.4%`)** and on the **app's binary `save_note` view (`300/304` = `98.7%` vs `297/304` fp32 / `298/304` int8)**, with **`0/125` `save_on_none`**, **`0/101` `missed_save`**, and **`29/29` `multi` (`SAVE+ACTION`)**. It also outperforms the shipped router on `action-nav` (`15/17` vs `13/17`), `action-email` (`15/20` vs `14/20`), and `ramble` style (`34/39` vs `30/39`).
2. **Long spoken messages (`R5`, `long.jsonl --split test`, `n=105`):** Running the **segmented** Gemma 4 E2B probe (splitting on `embed_router.SEGMENT` boundaries while preserving original casing to match the whole-message path and cased Gemma tokenizer) scores **`69/105` (`65.7%`)** 4-class intent and **`73/105` (`69.5%`)** binary `save_note` accuracy (`1/34` `missed_save`, `31` `false_save`: `28/64` on `NONE`, `3` on `ACTION`), trailing the shipped fp32 MiniLM baseline (`91/105`, binary `97/105`, `0/34` `missed_save`) and the **unsegmented** E2B probe (`80/105` = `76.2%`, `91/105` = `86.7%` binary, `8/34` `missed_save`, `6/64` `save_on_none`). The int8 figures are from a reverted build, not current main. Splitting cuts `missed_save` (`8/34` → `1/34`) and recovers `multi` (`12/12` vs `9/12`), `save-indirect` (`6/6` vs `4/6`), and `save-middle` (`4/6` vs `3/6`), but taking max margins across `609` isolated cased clauses (`82/105` split messages) with whole-sentence pool thresholds spikes `false_save` on `NONE` (`6/64` → `28/64`), lowering 4-class accuracy (correct-out-of-n) across `NONE` kinds (`brainstorm` `2/7`, `chat` `8/9`, `knowledge` `7/10`, `memory-talk` `6/9`, `recall` `1/6`, `vent` `2/6`, `unsupported` `1/10`). Per-clause MPS prefill also raises R5 median latency to `4014.2 ms` (`7369.2 ms` p90 / `9196.2 ms` max) vs `687.6 ms` unsegmented (reverted int8 build: `36.81 ms`). Adding `apply_rules` (`gemma_e2b_probe_segmented_with_rules`) leaves R5 unchanged (`69/105`, `73/105` binary) and drops R1 (`272/304`, `289/304` binary).
3. **Shipping blocker in LiteRT-LM:** `litert-lm` (0.18.1 Python / 0.19.1 Android) fixes tools and system prompt per `Conversation` and exposes no hidden-state or logits outputs from `Session` or `Conversation`. Testing the probe-free `Session.run_text_scoring` proxy on `gemma-4-E2B-it.litertlm` fails both on accuracy (`196/304` binary on R1, `74/105` on R5 at `thr=0`) and latency (`~7.9 s` per message for two fresh-session prefills). Shipping an internal probe would require modifying the `litert-torch` graph, re-exporting and quantizing the 2.6 GB `.litertlm` bundle, and forking LiteRT-LM's C++/JNI/Kotlin runtime, and `LiteRtLlmEngine` would still have to recreate the `Conversation` whenever `SAVE` fires because tools are fixed at conversation creation.

---

## Main Results (Test Halves Only)

All probes and thresholds were selected strictly by 5-fold out-of-fold cross-validation on the 1,284-sentence training pool (`eval/router/routes.json` + `fit.json` + `train.jsonl`) with `NONE_COST = 2.0`. Neither `heldout.jsonl` nor `long.jsonl` was used to choose any hyperparameter or threshold.

| Model | R1 Right (`n=304`) | R1 95% CI | R1 Over-Call (`n=125`) | R1 Missed (`n=179`) | R1 Binary `save_note` (`n=304`) | R5 Right (`n=105`) | R5 95% CI | R5 Over-Call (`n=64`) | R5 Missed (`n=41`) | R5 Binary `save_note` (`n=105`) |
|---|---|---|---|---|---|---|---|---|---|---|
| **Gemma 4 E2B probe (unsegmented)** (`L16`, `mean8`, `C=0.1`) | **289/304** (95.1%) | 281–296 | 5/125 | 6/179 | **300/304** (98.7%) | 80/105 (76.2%) | 71–88 | 15/64 | 9/41 | 91/105 (86.7%) |
| **Gemma 4 E2B probe (segmented)** (`L16`, `mean8`, `C=0.1`, cased `SEGMENT` split) | 287/304 (94.4%) | 279–294 | 7/125 | 6/179 | 297/304 (97.7%) | 69/105 (65.7%) | 59–78 | 31/64 | 1/41 | 73/105 (69.5%) |
| **Shipped fp32 v0.6.2** (`MiniLM` `model.onnx` MLP) | 284/304 (93.4%) | 275–292 | 4/125 | 10/179 | 297/304 (97.7%) | 91/105 (86.7%) | 84–97 | 10/64 | 0/41 | 97/105 (92.4%) |
| **Reverted int8 build (not shipped on current main)** (`MiniLM` `.litertlm` MLP) | 284/304 (93.4%) | 275–292 | 4/125 | 10/179 | 298/304 (98.0%) | **92/105** (87.6%) | 85–98 | 8/64 | 0/41 | **99/105** (94.3%) |
| **Frozen stock MiniLM probe** (anchor, `C=0.01`) | 239/304 (78.6%) | 225–253 | 12/125 | 41/179 | 269/304 (88.5%) | 52/105 (49.5%) | 42–62 | 34/64 | 11/41 | 58/105 (55.2%) |
| **LiteRT proxy** (`run_text_scoring`, norm, `thr=0`) | n/a | n/a | n/a | n/a | 196/304 (64.5%) | n/a | n/a | n/a | n/a | 74/105 (70.5%) |
| **LiteRT proxy** (`run_text_scoring`, norm, `pool` cal) | n/a | n/a | n/a | n/a | 203/304 (66.8%) | n/a | n/a | n/a | n/a | 70/105 (66.7%) |

*Notes: `gemma_e2b_probe_segmented` splits on `embed_router.SEGMENT` boundaries while preserving original casing (matching the whole-message path and cased Gemma tokenizer), corresponding to `rtr.decide()`'s clause splitting without rules overlay; adding `apply_rules` (`gemma_e2b_probe_segmented_with_rules`) scores `272/304` (89.5%, binary `289/304`) on R1 and `69/105` (65.7%, binary `73/105`) on R5. The LiteRT proxy scores only save vs no-save, so 4-class accuracy is not defined for it.*

---

## App Binary View (`save_note` Offered vs Withheld)

Under `TurnRouting.kt`'s `turnToolsFor()`, `ACTION` and `NONE` receive the identical no-tools prompt, while `SAVE` and `SAVE+ACTION` receive `save_note`. User-visible errors are `false_save` (offering `save_note` on `NONE` or `ACTION`) and `missed_save` (withholding `save_note` on `SAVE` or `SAVE+ACTION`). Same-`SAVE`-bit 4-class confusions (includes `SAVE` vs `SAVE+ACTION` as well as `ACTION` vs `NONE`) are user-invisible today.

| Model | Split | `n` | Binary `save_note` Right | Binary Errors | `false_save` (`NONE` / `ACTION`) | `missed_save` (`SAVE` `n`) | Same-`SAVE`-bit 4-Class Confusions* |
|---|---|---|---|---|---|---|---|
| **Gemma 4 E2B probe (unsegmented)** | R1 test | 304 | **300/304** (98.7%) | **4** | 4 (0 / 4) | **0** / 101 | 11 |
| **Gemma 4 E2B probe (segmented)** | R1 test | 304 | 297/304 (97.7%) | 7 | 6 (3 / 3) | 1 / 101 | 10 |
| **Shipped fp32 v0.6.2** | R1 test | 304 | 297/304 (97.7%) | 7 | 6 (1 / 5) | 1 / 101 | 13 |
| **Reverted int8 build (not shipped on current main)** | R1 test | 304 | 298/304 (98.0%) | 6 | 5 (1 / 4) | 1 / 101 | 14 |
| **Frozen stock MiniLM** | R1 test | 304 | 269/304 (88.5%) | 35 | 9 (8 / 1) | 26 / 101 | 30 |
| **LiteRT proxy (`thr=0`)** | R1 test | 304 | 196/304 (64.5%) | 108 | 28 (25 / 3) | 80 / 101 | 75 |
| **Gemma 4 E2B probe (unsegmented)** | R5 test | 105 | 91/105 (86.7%) | 14 | 6 (6 / 0) | 8 / 34 | 11 |
| **Gemma 4 E2B probe (segmented)** | R5 test | 105 | 73/105 (69.5%) | 32 | 31 (28 / 3) | 1 / 34 | 4 |
| **Shipped fp32 v0.6.2** | R5 test | 105 | 97/105 (92.4%) | 8 | 8 (6 / 2) | 0 / 34 | 6 |
| **Reverted int8 build (not shipped on current main)** | R5 test | 105 | **99/105** (94.3%) | **6** | 6 (4 / 2) | **0** / 34 | 7 |
| **Frozen stock MiniLM** | R5 test | 105 | 58/105 (55.2%) | 47 | 36 (34 / 2) | 11 / 34 | 6 |
| **LiteRT proxy (`thr=0`)** | R5 test | 105 | 74/105 (70.5%) | 31 | 20 (20 / 0) | 11 / 34 | 11 |

*Same-`SAVE`-bit 4-class confusions (user-invisible today; includes `SAVE` vs `SAVE+ACTION` as well as `ACTION` vs `NONE`).*

---

## Per-Kind & Style Breakdown

### R1 (`heldout.jsonl --split test`, `n=304`)

| Group | Gemma E2B (unseg.) | Gemma E2B (seg.) | Shipped fp32 v0.6.2 | Reverted int8 build | Stock MiniLM Anchor | LiteRT Proxy (`thr=0`) |
|---|---|---|---|---|---|---|
| **`action-nav`** | **15/17** | **15/17** | 13/17 | 13/17 | 10/17 | n/a |
| **`action-email`** | **15/20** | **15/20** | 14/20 | 14/20 | 14/20 | n/a |
| `action-calendar` | **18/19** | **18/19** | 16/19 | 16/19 | 15/19 | n/a |
| `action-timer` | 20/22 | 21/22 | 21/22 | **22/22** | 18/22 | n/a |
| `multi` (`SAVE+ACTION`) | **29/29** | 28/29 | 28/29 | 28/29 | 10/29 | n/a |
| `none-brainstorm` | 12/12 | 12/12 | 12/12 | 12/12 | 12/12 | n/a |
| `none-chat` | 14/14 | 14/14 | 14/14 | 14/14 | 11/14 | n/a |
| `none-knowledge` | 20/20 | 20/20 | 20/20 | 20/20 | 20/20 | n/a |
| `none-nearmiss-question` | **18/18** | 17/18 | 17/18 | 17/18 | 17/18 | n/a |
| `none-nearmiss-statement` | 16/16 | 16/16 | 16/16 | 16/16 | 16/16 | n/a |
| `none-recall` | 20/22 | 20/22 | **22/22** | **22/22** | 21/22 | n/a |
| `none-unsupported` | 20/23 | 19/23 | 20/23 | 20/23 | 16/23 | n/a |
| `save-casual` | 10/10 | 10/10 | 10/10 | 10/10 | 8/10 | n/a |
| `save-indirect` | 15/15 | 15/15 | 15/15 | 15/15 | 14/15 | n/a |
| `save-plain` | 13/13 | 13/13 | 13/13 | 13/13 | 12/13 | n/a |
| `save-question` | 13/13 | 13/13 | 13/13 | 13/13 | 10/13 | n/a |
| `save-ramble` | **10/10** | **10/10** | 9/10 | 8/10 | 8/10 | n/a |
| `save-terse` | 11/11 | 11/11 | 11/11 | 11/11 | 7/11 | n/a |
| *Style:* `clean` | 183/190 | 181/190 | 183/190 | 183/190 | 154/190 | n/a |
| *Style:* **`ramble`** | **34/39** | 33/39 | 30/39 | 30/39 | 27/39 | n/a |
| *Style:* `stt` | 72/75 | **73/75** | 71/75 | 71/75 | 58/75 | n/a |

### R5 (`long.jsonl --split test`, `n=105`)

| Group | Gemma E2B (unseg.) | Gemma E2B (seg.) | Shipped fp32 v0.6.2 | Reverted int8 build | Stock MiniLM Anchor | LiteRT Proxy (`thr=0`) |
|---|---|---|---|---|---|---|
| `action-calendar` | 2/2 | 1/2 | 2/2 | 2/2 | 1/2 | n/a |
| `action-email` | **3/4** | **3/4** | 2/4 | 2/4 | 2/4 | n/a |
| `action-nav` | 0/1 | 0/1 | **1/1** | **1/1** | 0/1 | n/a |
| `brainstorm` | 5/7 | 2/7 | **7/7** | **7/7** | 2/7 | n/a |
| `chat` | **9/9** | 8/9 | 7/9 | 7/9 | 6/9 | n/a |
| `knowledge` | 10/10 | 7/10 | 10/10 | 10/10 | 8/10 | n/a |
| `memory-talk` | 8/9 | 6/9 | 8/9 | 8/9 | 5/9 | n/a |
| `multi` | 9/12 | **12/12** | 11/12 | 11/12 | 2/12 | n/a |
| `recall` | 3/6 | 1/6 | **6/6** | **6/6** | 4/6 | n/a |
| `save-end` | 5/5 | 5/5 | 5/5 | 5/5 | 3/5 | n/a |
| `save-indirect` | 4/6 | **6/6** | **6/6** | **6/6** | 5/6 | n/a |
| `save-middle` | 3/6 | 4/6 | **5/6** | 4/6 | 4/6 | n/a |
| `save-start` | 5/5 | 5/5 | 5/5 | 5/5 | 5/5 | n/a |
| `story` | 7/7 | 6/7 | 7/7 | 7/7 | 1/7 | n/a |
| `unsupported` | 1/10 | 1/10 | 3/10 | **5/10** | 3/10 | n/a |
| `vent` | 6/6 | 2/6 | 6/6 | 6/6 | 1/6 | n/a |
| *Style:* `clean` | 40/50 | 28/50 | 43/50 | **45/50** | 23/50 | n/a |
| *Style:* `ramble` | 10/18 | 10/18 | **15/18** | **15/18** | 7/18 | n/a |
| *Style:* `stt` | 30/37 | 31/37 | **33/37** | 32/37 | 22/37 | n/a |

`Gemma E2B (seg.)` mirrors the shipped MiniLM baselines' clause-splitting (`rtr.decide()`, no rules overlay) by splitting on `embed_router.SEGMENT` boundaries while keeping original casing and prefixes (matching the whole-message path and cased Gemma tokenizer): it takes the maximum `SAVE` and `ACTION` probe margins across the whole message and each cased segment, using the same OOF-selected `layer 16 / mean8 / C=0.1` probe and thresholds (`SAVE=-0.5`, `ACTION=0.8`). Note that the segmented thresholds were selected with the `TWO_REQUESTS` gate off (`use_two_regex=False`) while segmented scoring applies it, and `cased_segments` splits raw text rather than `normalize(text)`, so the clause split approximates `rtr.decide()`. Adding `apply_rules_overlay` (`gemma_e2b_probe_segmented_with_rules`) drops R1 to `272/304` (binary `289/304`) and leaves R5 at `69/105` (binary `73/105`).

---

## 5-Fold Out-of-Fold Layer & Pooling Sweep (Pool `n=1,284`)

Gemma 4 E2B has 35 transformer layers (`hidden_size = 1536`). Representations peak in mid-network (`layer 16`, `mean8` pooling) before dropping slightly in the final layers (`28–35`), matching the standard LLM probing pattern where intermediate layers encode user intent most linearly before late layers specialize to next-token prediction.

Using `embed_router.TWO_REQUESTS` regex gating on OOF degraded OOF performance (`1255/1284`, cost `33.0` vs `1263/1284`, cost `25.0`), so the pure two-margin probe (`two=True`) was selected.

| Layer | Pooling | Best `C` | OOF Cost (`NONE_COST=2`) | OOF 4-Class Right | OOF Binary Errors | Thresholds (`SAVE`, `ACTION`) |
|---|---|---|---|---|---|---|
| 4 | `last` / `mean8` | 1.0 / 0.03 | 148.0 / 165.0 | 1170 (91.1%) / 1142 (88.9%) | 48 / 64 | (0.4, 0.6) / (0.55, 0.5) |
| 8 | `last` / `mean8` | 3.0 / 0.03 | 67.0 / 73.0 | 1232 (96.0%) / 1223 (95.3%) | 23 / 30 | (0.2, 1.7) / (0.4, 0.2) |
| 12 | `last` / `mean8` | 0.3 / 3.0 | 42.0 / 52.0 | 1253 (97.6%) / 1246 (97.0%) | 10 / 21 | (0.15, 0.7) / (0.1, 0.7) |
| **16** | `last` / **`mean8`** | 3.0 / **0.1** | 34.0 / **25.0** | 1255 (97.7%) / **1263 (98.4%)** | 10 / **7** | (1.1, 1.8) / **(-0.5, 0.8)** |
| 20 | `last` / `mean8` | 3.0 / 0.3 | 26.0 / 31.0 | 1263 (98.4%) / 1259 (98.1%) | 13 / 13 | (0.9, 0.5) / (0.8, 0.45) |
| 24 | `last` / `mean8` | 0.3 / 3.0 | 35.0 / 40.0 | 1256 (97.8%) / 1251 (97.4%) | 15 / 18 | (0.3, 0.1) / (0.15, 2.1) |
| 28 | `last` / `mean8` | 0.3 / 0.3 | 40.0 / 55.0 | 1251 (97.4%) / 1239 (96.5%) | 15 / 22 | (-0.7, 0.4) / (-0.3, 1.1) |
| 32 | `last` / `mean8` | 1.0 / 3.0 | 48.0 / 52.0 | 1242 (96.7%) / 1246 (97.0%) | 18 / 17 | (1.6, 1.0) / (-1.1, 1.1) |
| 33 | `last` / `mean8` | 0.3 / 10.0 | 44.0 / 55.0 | 1247 (97.1%) / 1241 (96.7%) | 16 / 21 | (0.1, 0.6) / (0.9, 2.7) |
| 34 | `last` / `mean8` | 1.0 / 10.0 | 44.0 / 55.0 | 1246 (97.0%) / 1242 (96.7%) | 16 / 22 | (0.35, 1.0) / (1.0, 2.0) |
| 35 | `last` / `mean8` | 1.0 / 1.0 | 47.0 / 53.0 | 1244 (96.9%) / 1243 (96.8%) | 19 / 17 | (0.6, 0.7) / (-1.2, 1.5) |

---

## Timing (Mac M1 Max, 64 GB)

| Setup | Hardware / Threads | R1 Median (p90 / max) ms | R5 Median (p90 / max) ms | Notes |
|---|---|---|---|---|
| **Gemma 4 E2B bf16 (unsegmented)** | MPS (full prompt, 403/491 med tokens) | 590.3 (620.1 / 646.5) | 687.6 (776.2 / 814.1) | Pool (`n=1284`): 575.1 (605.5 / 722.9) ms |
| **Gemma 4 E2B bf16 (segmented)** | MPS (whole + cased `SEGMENT` prefills) | 590.9 (1748.5 / 3102.0) | 4014.2 (7369.2 / 9196.2) | Splits `54/304` (130 segs) R1, `82/105` (609 segs) R5 |
| **Reverted int8 build (not shipped on current main)** (`MiniLM` `.litertlm`) | CPU, 1 thread | 3.16 (11.81 / 22.80) | 36.81 (56.57 / 68.83) | Splits `54/304` R1, `82/105` R5 |
| **Shipped fp32 v0.6.2** (`MiniLM` ONNX) | CPU, 1 thread | 8.11 (26.78 / 61.03) | 84.27 (138.46 / 157.25) | Splits `54/304` R1, `82/105` R5 |
| **Frozen stock MiniLM** (ONNX, unsplit) | CPU, 1 thread | 4.65 (11.28 / 17.20) | 30.33 (36.68 / 38.45) | Pool: 4.12 (6.36 / 18.48) ms |
| **LiteRT proxy** (`run_text_scoring` × 2) | CPU, 2 threads/worker (4 workers) | 7880.3 (7974.5 / 8245.2) | 7963.5 (9677.7 / 9822.3) | 2 fresh sessions + 2 full prefills/msg |

---

## Shipping Note

### 1. LiteRT-LM API & `.litertlm` Bundle Inspection (`litert-lm 0.18.1` / Android `0.19.1`)
- **No hidden-state or logits output:** Inspected `litert_lm.Engine`, `Conversation`, `Session`, `AbstractSession`, and `Responses` in `litert-lm 0.18.1` against `~/models/gemma4/gemma-4-E2B-it.litertlm`. Neither `Conversation` nor `Session` returns hidden states or logits. (`Session.get_debug_artifacts()` is gated behind compile-time `--define LITERT_LM_DEBUGGER_ENABLED=1` and dumps `.safetensors` traces to disk rather than exposing live tensors.)
- **Tools fixed per conversation:** On Android (`core/.../llm/LiteRtLlmEngine.kt`), `ConversationConfig` locks `systemInstruction` and `tools` when the `Conversation` is created, so a `NONE` turn that the probe classifies as `SAVE` still requires closing and recreating the `Conversation` with `save_note` and re-seeding `history`.
- **Bundle structure (`litert_lm_builder.peek_litertlm_file`):** `gemma-4-E2B-it.litertlm` (2.59 GB, LiteRT-LM 1.5.0) packs 12 sections (`LlmMetadataProto`, `SP_Tokenizer`, `tf_lite_embedder`, `tf_lite_per_layer_embedder`, audio/vision encoders & adapters, `tf_lite_prefill_decode`, `tf_lite_mtp_drafter`). Its `tf_lite_prefill_decode` TFLite model exposes 4 signatures (`decode`, `prefill_1024`, `prefill_128`, `verify`); `prefill_*` has 35 inputs and 30 outputs (KV-cache state tensors only).

### 2. Probe-Free `Session.run_text_scoring` Proxy Result
- Tested `Session.run_text_scoring` on `~/models/gemma4/gemma-4-E2B-it.litertlm` (`Backend.CPU`, `apply_prompt_template=False`, without literal `<bos>` because `Conversation.render_message_to_string` omits it and `Engine.tokenize("<bos>")` tokenizes it as literal text `[236820, 46757, 236813]` rather than `bos_token_id=2`).
- Because `run_text_scoring` only accepts `len(target_text) == 1` and mutates session KV state, scoring two targets (`"I'll save that."` vs `"Sure, here is the answer."`) requires **two separate sessions and two full ~400-token prefills** per message (`7.88 s` median on R1, `7.96 s` on R5).
- Under the app's no-tools `routedSystemInstruction` (which explicitly tells the model `"Never say you saved, noted, set, sent or added anything"`), the model actively suppresses `"I'll save that."`, yielding poor separation: **R1 binary ROC-AUC `0.5545`** (`196/304` = `64.5%` at `diff_norm >= 0`, `203/304` after 200-item `pool` calibration which collapses to near-constant `NONE`), and **R5 binary ROC-AUC `0.7539`** (`74/105` = `70.5%` at `diff_norm >= 0`). It is neither fast enough nor accurate enough to ship.

### 3. What a Custom Hidden-State Export Would Require
1. **`litert-torch` graph modification:** Modify the Gemma 4 E2B PyTorch/LiteRT-Torch prefill wrapper to tap layer 16's `[1, T, 1536]` residual stream (or better, bake the `mean8` pool + `2×1536` probe weights directly inside the `prefill_128` / `prefill_1024` signatures so only `[1, 2]` probe margins cross the runtime boundary).
2. **Full model re-export & quantization:** Re-export `tf_lite_prefill_decode` with `litert-torch`, re-quantize via `ai-edge-quantizer`, and re-pack all 12 sections (`embedder`, `per_layer_embedder`, audio/vision submodels, `mtp_drafter`, tokenizer, metadata) with `litert-lm-builder` (~2.6 GB download replacement, plus separate re-export for E4B).
3. **LiteRT-LM C++ / JNI / Kotlin runtime fork:** Extend `Session` / `Executor` to read the new output tensor from `prefill_*` and surface it to `LiteRtLlmEngine.kt`. Even then, `Conversation` still fixes tools at creation, so a `SAVE` hit still forces recreating the `Conversation` with `save_note` unless LiteRT-LM also supports dynamic per-turn tool toggling without dropping KV cache.

*E4B note:* Gemma 4 E4B HF safetensors are not cached locally (only the `.litertlm` file is on disk) and E2B already settles both the long-message (`R5`) and LiteRT-LM shipping questions, so E4B was skipped per plan ("E4B only if time is left").

---

## How to Rerun

The shipped-baseline path in `gemma_probe.py` depends on the pre-revert evaluation helpers (`APP_MODEL_FILE`, `make_encoder`, and `time_messages`), which are absent from current `origin/main` after the lean-runtime reverts (`e2ebaaf`/`214e425`). Use `--skip-shipped` on current main.

```bash
# 1. Unit tests (87 passed: 11 in test_gemma_probe.py + 76 existing router tests)
~/venvs/gemma-probe/bin/pytest scripts/eval/test_gemma_probe.py scripts/eval/test_embed_router.py scripts/eval/test_router.py -v

# 2. Extract Gemma 4 E2B (bf16 MPS, whole + segments) and frozen stock MiniLM features to ~/cache/gemma-probe/
~/venvs/gemma-probe/bin/python scripts/eval/gemma_probe.py extract

# 3. LiteRT-LM Session.run_text_scoring proxy (needs litert-lm 0.18.1)
.venv/bin/python scripts/eval/gemma_probe_litert.py proxy --workers 4

On current main, use the proxy-only command above: `all` (and `shipped`) first
run the shipped-baseline path, which depends on helpers removed by the lean-runtime
revert (`e2ebaaf`/`214e425`). Those commands work only on a pre-revert checkout.
In `results.json`, the `shipped.reverted_int8_build` key was renamed by hand from
the script's `shipped_int8_main` key.

# 4. Run 5-fold OOF selection on pool + R1/R5 probe (whole & segmented) & anchor evals, and merge cached LiteRT/shipped results
~/venvs/gemma-probe/bin/python scripts/eval/gemma_probe.py all --skip-shipped
```
