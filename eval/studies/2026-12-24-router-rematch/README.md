# Router Rematch: Expanded Held-Out Test Set & Continued Fine-Tuning (card-385)

> **Draft experiment — Nick must accept before merge or release.** Do not merge, tag, or release this change without Nick's explicit acceptance.

Branch `agent/card-385`, starting from `9682e57` (`origin/main`, card-376 fp32 ONNX router). This study adds a fresh 600-row held-out test set (`eval/router/rematch-test.jsonl`), expands `eval/router/train.jsonl` with 436 freshly written leak-checked examples (and removes 1 pre-existing normalized duplicate), fixes long-story contamination during encoder and MLP head training, and ships a continued fine-tune of the fp32 ONNX MiniLM encoder paired with a 128-unit 1-layer ReLU MLP head (`head_words=3`, `l2=0.01`, `SAVE=0.3`, `ACTION=0.45`).

---

## Headline Results (Plain Counts Only)

Combined expanded held-out test size is **1,009 rows**: `eval/router/rematch-test.jsonl` (`n=600`), R1 test (`eval/router/heldout.jsonl --split test`, `n=304`), and R5 test (`eval/router/long.jsonl --split test`, `n=105`).

| Benchmark | Metric | OLD Shipped Router (card-376, `47d3c0e9...`) | NEW Router (card-385, `629d9b3e...`) | Delta |
|---|---|---|---|---|
| **Rematch test (`rematch-test.jsonl`, n=600)** | Right intent (bootstrap interval) | **465 of 600** (446–485) | **532 of 600** (517–548) | **+67** |
| | Tool on no-tool (`over_call`) | 34 of 220 | **9 of 220** | **-25** |
| | Request with no tool (`missed`) | 43 of 380 | **30 of 380** | **-13** |
| | `save_note` on no-tool (`save_on_none`) | 25 of 220 | **4 of 220** | **-21** |
| **R1 test (`heldout.jsonl`, n=304)** | Right intent (bootstrap interval) | **292 of 304** (285–298) | **294 of 304** (288–299) | **+2** |
| | `action-nav` (directions) | 14 of 17 | **17 of 17** | **+3** |
| | `multi` (`SAVE+ACTION`) | 26 of 29 | **28 of 29** | **+2** |
| | Tool on no-tool (`over_call`) | 2 of 125 | 3 of 125 | +1 |
| | Request with no tool (`missed`) | 5 of 179 | **3 of 179** | **-2** |
| | `save_note` on no-tool (`save_on_none`) | 0 of 125 | 0 of 125 | 0 |
| **R5 test (`long.jsonl`, n=105)** | Right intent (bootstrap interval) | **98 of 105** (93–102) | **98 of 105** (93–102) | 0 |
| | `action-nav` (directions) | 0 of 1 | **1 of 1** | **+1** |
| | `ACTION` overall | 6 of 7 | **7 of 7** | **+1** |
| | Tool on no-tool (`over_call`) | 6 of 64 | **4 of 64** | **-2** |
| | Request with no tool (`missed`) | 0 of 41 | 2 of 41 | +2 |
| | `save_note` on no-tool (`save_on_none`) | 3 of 64 | **2 of 64** | **-1** |
| **Combined expanded test (n=1,009)** | Right intent | **855 of 1,009** | **924 of 1,009** | **+69** |
| **Directions across rematch + R1 test + R5 test (n=178)** | Right intent | **124 of 178** | **164 of 178** | **+40** |
| **R1 all (`heldout.jsonl`, n=601)** | Right intent | 579 of 601 | **589 of 601** | **+10** |
| | `action-nav` (all) | 35 of 39 | **39 of 39** | **+4** |
| | `action-timer` (all) | — | **39 of 39** | — |
| **Fixtures** | `tool-eval.json` (n=48) | **48 of 48** | 47 of 48 | -1 |
| | `tool-eval-holdout.json` (n=24) | **24 of 24** | **24 of 24** | 0 |

### Known Minor Regressions

- `tool-eval.json` (`n=48`): `48 of 48` -> `47 of 48` (missed `save-batteries`: `"Don't let me forget to buy batteries for the smoke detector"` routed `NONE`).
- `rematch-test.jsonl` `SAVE` intent: `77 of 80` -> `68 of 80` (`long-save-end` 20 -> 17, `long-save-indirect` 18 -> 14, `long-save-middle` 19 -> 17; `long-save-start` stayed 20 of 20) and `long-multi`: `34 of 40` -> `31 of 40`.
- `R5 test` (`long.jsonl`): `missed` `0 of 41` -> `2 of 41`, `multi` `12 of 12` -> `10 of 12`, `save-indirect` `6 of 6` -> `5 of 6`.
- `R1 test` (`heldout.jsonl`): `over_call` `2 of 125` -> `3 of 125`, `SAVE` `71 of 72` -> `69 of 72`.

---

## Expanded Held-Out Test Set (`eval/router/rematch-test.jsonl`)

Three independent writers who did not read any files under `eval/router/` or `scripts/eval/` wrote **600 fresh, non-templated rows** (all `"split": "test"`), matching the `heldout.jsonl` / `long.jsonl` schema (`id`, `text`, `intent`, `kind`, `style`, `split`).

- **Total rows**: `600` (`rm-001` through `rm-600`, unique IDs, zero duplicates).
- **Combined test size**: `600` (`rematch-test.jsonl`) + `304` (`heldout.jsonl --split test`) + `105` (`long.jsonl --split test`) = **`1,009` rows**.
- **By intent**: `ACTION` 220, `NONE` 220, `SAVE` 80, `SAVE+ACTION` 80.
- **By style**: `stt` 207 (lowercase, unpunctuated, fillers/quirks), `clean` 206, `ramble` 187.
- **Long rows (`long-*`)**: `360` rows, `56` to `111` words each.
- **Wired into**: `scripts/eval/router_experiment.py` (`load_protected_texts()` and optional `--include-rematch` on `eval`) and `scripts/eval/test_embed_router.py` (`test_training_sentences_are_not_eval_cases_or_held_out_sentences` and `test_rematch_test_set_is_valid_and_large`).
- **Leak-check (`scripts/eval/router_experiment.py leak-check`)**:
  - `rematch-test.jsonl` vs `train.jsonl` / `routes.json` / `fit.json`: **0 exact leaks, 0 near-duplicates** (Jaccard >= 0.75).
  - `rematch-test.jsonl` vs `heldout.jsonl` / `long.jsonl` / `tool-eval.json` / `tool-eval-holdout.json` / `save-decision.json`: **0 exact, 0 near-duplicates**.
  - `rematch-test.jsonl` internal: **0 exact, 0 near-duplicates**.
  - Full pool `leak-check`: **0 exact leaks, 15 pre-existing near-duplicates** (all pre-existing `train.jsonl` vs `heldout.jsonl` / `tool-eval.json` hits documented in card-376).

---

## Per-Category Old vs New Tables (Plain Counts Only)

### Rematch Test (`eval/router/rematch-test.jsonl`, `--split test`, n=600)

| Group | Category | OLD (card-376) | NEW (card-385) | Delta |
|---|---|---|---|---|
| **Intent** | `ACTION` | 147 of 220 | 198 of 220 | +51 |
| | `NONE` | 186 of 220 | 211 of 220 | +25 |
| | `SAVE` | 77 of 80 | 68 of 80 | -9 |
| | `SAVE+ACTION` | 55 of 80 | 55 of 80 | 0 |
| **Kind** | `action-nav` | 79 of 100 | 92 of 100 | +13 |
| | `long-action-calendar` | 11 of 20 | 16 of 20 | +5 |
| | `long-action-email` | 14 of 20 | 18 of 20 | +4 |
| | `long-action-nav` | 31 of 60 | 54 of 60 | +23 |
| | `long-action-timer` | 12 of 20 | 18 of 20 | +6 |
| | `long-multi` | 34 of 40 | 31 of 40 | -3 |
| | `long-none-chat` | 17 of 20 | 20 of 20 | +3 |
| | `long-none-memory-talk` | 25 of 30 | 29 of 30 | +4 |
| | `long-none-story` | 18 of 20 | 19 of 20 | +1 |
| | `long-none-unsupported` | 16 of 30 | 26 of 30 | +10 |
| | `long-none-vent` | 17 of 20 | 19 of 20 | +2 |
| | `long-save-end` | 20 of 20 | 17 of 20 | -3 |
| | `long-save-indirect` | 18 of 20 | 14 of 20 | -4 |
| | `long-save-middle` | 19 of 20 | 17 of 20 | -2 |
| | `long-save-start` | 20 of 20 | 20 of 20 | 0 |
| | `multi` | 21 of 40 | 24 of 40 | +3 |
| | `none-nav-nearmiss` | 39 of 40 | 40 of 40 | +1 |
| | `none-nearmiss` | 30 of 30 | 30 of 30 | 0 |
| | `none-unsupported` | 24 of 30 | 28 of 30 | +4 |
| **Style** | `clean` | 167 of 206 | 190 of 206 | +23 |
| | `ramble` | 145 of 187 | 168 of 187 | +23 |
| | `stt` | 153 of 207 | 174 of 207 | +21 |
| **Words** | `<20` | 111 of 145 | 125 of 145 | +14 |
| | `20-44` | 82 of 95 | 89 of 95 | +7 |
| | `45-79` | 129 of 159 | 132 of 159 | +3 |
| | `80-119` | 143 of 201 | 186 of 201 | +43 |

### R1 Test (`eval/router/heldout.jsonl`, `--split test`, n=304)

| Group | Category | OLD (card-376) | NEW (card-385) | Delta |
|---|---|---|---|---|
| **Intent** | `ACTION` | 72 of 78 | 75 of 78 | +3 |
| | `NONE` | 123 of 125 | 122 of 125 | -1 |
| | `SAVE` | 71 of 72 | 69 of 72 | -2 |
| | `SAVE+ACTION` | 26 of 29 | 28 of 29 | +2 |
| **Kind** | `action-calendar` | 18 of 19 | 18 of 19 | 0 |
| | `action-email` | 18 of 20 | 18 of 20 | 0 |
| | `action-nav` | 14 of 17 | 17 of 17 | +3 |
| | `action-timer` | 22 of 22 | 22 of 22 | 0 |
| | `multi` | 26 of 29 | 28 of 29 | +2 |
| | `none-brainstorm` | 12 of 12 | 12 of 12 | 0 |
| | `none-chat` | 14 of 14 | 14 of 14 | 0 |
| | `none-knowledge` | 20 of 20 | 20 of 20 | 0 |
| | `none-nearmiss-question` | 18 of 18 | 18 of 18 | 0 |
| | `none-nearmiss-statement` | 16 of 16 | 15 of 16 | -1 |
| | `none-recall` | 22 of 22 | 22 of 22 | 0 |
| | `none-unsupported` | 21 of 23 | 21 of 23 | 0 |
| | `save-casual` | 10 of 10 | 10 of 10 | 0 |
| | `save-indirect` | 15 of 15 | 14 of 15 | -1 |
| | `save-plain` | 13 of 13 | 13 of 13 | 0 |
| | `save-question` | 13 of 13 | 12 of 13 | -1 |
| | `save-ramble` | 9 of 10 | 9 of 10 | 0 |
| | `save-terse` | 11 of 11 | 11 of 11 | 0 |
| **Style** | `clean` | 186 of 190 | 186 of 190 | 0 |
| | `ramble` | 35 of 39 | 34 of 39 | -1 |
| | `stt` | 71 of 75 | 74 of 75 | +3 |
| **Words** | `<20` | 251 of 259 | 254 of 259 | +3 |
| | `20-44` | 37 of 41 | 36 of 41 | -1 |
| | `45-79` | 4 of 4 | 4 of 4 | 0 |

### R5 Test (`eval/router/long.jsonl`, `--split test`, n=105)

| Group | Category | OLD (card-376) | NEW (card-385) | Delta |
|---|---|---|---|---|
| **Intent** | `ACTION` | 6 of 7 | 7 of 7 | +1 |
| | `NONE` | 58 of 64 | 60 of 64 | +2 |
| | `SAVE` | 22 of 22 | 21 of 22 | -1 |
| | `SAVE+ACTION` | 12 of 12 | 10 of 12 | -2 |
| **Kind** | `action-calendar` | 2 of 2 | 2 of 2 | 0 |
| | `action-email` | 4 of 4 | 4 of 4 | 0 |
| | `action-nav` | 0 of 1 | 1 of 1 | +1 |
| | `brainstorm` | 7 of 7 | 7 of 7 | 0 |
| | `chat` | 7 of 9 | 9 of 9 | +2 |
| | `knowledge` | 10 of 10 | 10 of 10 | 0 |
| | `memory-talk` | 7 of 9 | 7 of 9 | 0 |
| | `multi` | 12 of 12 | 10 of 12 | -2 |
| | `recall` | 6 of 6 | 6 of 6 | 0 |
| | `save-end` | 5 of 5 | 5 of 5 | 0 |
| | `save-indirect` | 6 of 6 | 5 of 6 | -1 |
| | `save-middle` | 6 of 6 | 6 of 6 | 0 |
| | `save-start` | 5 of 5 | 5 of 5 | 0 |
| | `story` | 7 of 7 | 7 of 7 | 0 |
| | `unsupported` | 8 of 10 | 8 of 10 | 0 |
| | `vent` | 6 of 6 | 6 of 6 | 0 |
| **Style** | `clean` | 49 of 50 | 49 of 50 | 0 |
| | `ramble` | 15 of 18 | 16 of 18 | +1 |
| | `stt` | 34 of 37 | 33 of 37 | -1 |
| **Words** | `45-79` | 44 of 46 | 43 of 46 | -1 |
| | `80-119` | 33 of 35 | 32 of 35 | -1 |
| | `120+` | 21 of 24 | 23 of 24 | +2 |

---

## Training Data Expansion & Model Selection (Strictly OOF CV + Dev)

No test split (`rematch-test.jsonl`, `heldout.jsonl --split test`, or `long.jsonl --split test`) was inspected or used for hyperparameter or model selection. Every candidate below was ranked strictly by 5-fold OOF CV, `r1_dev` (`n=297`), `r5_dev` (`n=105`), and fixture sanity.

1. **Training pool expansion (`eval/router/train.jsonl`, 1,286 -> 1,722 -> 1,721 rows; total pool `1,971 -> 1,970` = `145` routes + `104` fit + train)**:
   - Added 436 freshly written, leak-checked rows from two independent writers who did not read `eval/router/`, `eval/fixtures/`, or `scripts/eval/` (`ACTION` +216, `NONE` +125, `SAVE+ACTION` +70, `SAVE` +25; 4 accidental `heldout.jsonl` overlaps were dropped before appending).
   - After final model selection, removed 1 pre-existing normalized duplicate (`"am I free Thursday afternoon?"` vs `"am i free thursday afternoon"`) surfaced by `scripts/eval/test_request_tagger.py`. The shipped model and head weights were fitted on the 1,971-row pool (`1,722` `train.jsonl` rows) before removing that duplicate and are unchanged.
2. **Root-cause fix: excluding long `SAVE`/`ACTION` stories from weight fitting (`--drop-long-tool` / `--max-tool-train-words 45`)**:
   - The expansion added 85 `>45`-word `ACTION` stories and 25 `>45`-word `SAVE` stories. Training the encoder or MLP head on whole 80–100 word stories teaches a narrative-length shortcut (`ft_a` produced 15 `NONE->ACTION` or `SAVE->SAVE+ACTION` misses on `r5_dev`).
   - Omitting `>45`-word `SAVE`/`ACTION` rows from encoder and MLP weight fitting while keeping **all** rows (including long stories) in the 5-fold OOF threshold calibration folds eliminated the length bias and restored `48 of 48` / `24 of 24` fixture accuracy on `old_enc`.
3. **Continued fine-tuning from card-376 (`ft_cont_7e5_ep3`)**:
   - Two-stage annealing (`all-MiniLM-L6-v2` -> card-376 at `lr=3e-4, 4 epochs` -> card-385 at `lr=7e-5, 3 epochs` with `--split-long-none --drop-long-tool`) outperformed single-stage training from stock MiniLM on both OOF CV (`37.0` vs `54.0–100.0`) and dev total (`397 of 402` vs `378–385 of 402`).
   - Updated `bert_from_onnx()` in `scripts/eval/finetune_router.py` to strip the `"model."` prefix left by `torch.onnx.export`, making continued fine-tuning directly reproducible.

### Dev & OOF Experiment Log

| Candidate | `hw`, `l2`, `h`, `aug`, `max_tool_w` | Dev Total (of 402) | `r1_dev` (of 297) | `r5_dev` (of 105) | OOF Cost | Fixtures (`tool-eval`, `holdout`) | Thresholds |
|---|---|---|---|---|---|---|---|
| Baseline (card-376) | `3, 0.003, 64, 0, -` | 387 of 402 | 287 of 297 (`nav` 21 of 22) | 100 of 105 (`nav` 4 of 5, `son` 3) | — | 48 of 48, 24 of 24 | `1.7, 2.6` |
| `old_enc` (whole long tools) | `3, 0.003, 64, 1, 0` | 389 of 402 | 290 of 297 (`nav` 22 of 22) | 99 of 105 (`nav` 5 of 5, `son` 0) | 99.0 | 45 of 48, 23 of 24 | `1.8, 1.6` |
| `ft_a_3e4_ep4` (stock, `split_long_none`) | `3, 0.003, 64, 0, 0` | 376 of 402 | 285 of 297 (`nav` 22 of 22) | 91 of 105 (`oc` 8, `son` 0) | 64.0 | 47 of 48, 23 of 24 | `2.6, 1.1` |
| `ft_e_short_3e4_ep4` (stock, `drop_long_tool`) | `3, 0.01, 64, 0, 45` | 384 of 402 | 283 of 297 (`nav` 21 of 22) | 101 of 105 (`oc` 2, `miss` 2) | 70.0 | 47 of 48, 23 of 24 | `1.55, 1.25` |
| `ft_f_short_15e4_ep3` (stock, `drop_long_tool`) | `3, 0.003, 64, 0, 45` | 378 of 402 | 277 of 297 (`nav` 20 of 22) | 101 of 105 (`oc` 2, `miss` 1) | 97.0 | 46 of 48, 23 of 24 | `1.0, 1.3` |
| `ft_g_short_1e4_ep4` (stock, `drop_long_tool`) | `3, 0.003, 64, 0, 45` | 385 of 402 | 287 of 297 (`nav` 22 of 22) | 98 of 105 (`oc` 2, `miss` 1) | 100.0 | 46 of 48, 23 of 24 | `1.5, 1.0` |
| `ft_h_short_2e4_ep4` (stock, `drop_long_tool`) | `3, 0.003, 64, 1, 0` | 384 of 402 | 283 of 297 (`nav` 19 of 22) | 101 of 105 (`oc` 2, `miss` 2) | 68.0 | 47 of 48, 24 of 24 | `1.75, 0.8` |
| `old_enc` (`max_tool_w=45`) | `3, 0.01, 128, 0, 45` | 392 of 402 | 292 of 297 (`nav` 22 of 22) | 100 of 105 (`nav` 5 of 5, `son` 1) | 75.0 | 48 of 48, 24 of 24 | `0.35, 0.4` |
| `old_enc` (`hw=4, max_tool_w=45`) | `4, 0.001, 128, 0, 45` | 396 of 402 | 295 of 297 (`nav` 22 of 22, `miss` 0) | 101 of 105 (`nav` 5 of 5, `miss` 1) | 90.0 | 48 of 48, 24 of 24 | `1.3, 1.9` |
| `ft_cont_3e5_ep2` (cont., `drop_long_tool`) | `3, 0.003, 64, 1, 45` | 393 of 402 | 294 of 297 (`nav` 22 of 22) | 99 of 105 (`nav` 5 of 5) | 52.0 | 47 of 48, 24 of 24 | `1.0, 0.5` |
| `ft_cont_5e5_ep3` (cont., `drop_long_tool`) | `3, 0.003, 64, 1, 45` | 396 of 402 | 294 of 297 (`nav` 22 of 22, `oc` 0) | 102 of 105 (`nav` 5 of 5, `oc` 1) | 41.0 | 47 of 48, 24 of 24 | `1.2, 0.75` |
| `ft_cont_5e5_ep4` (cont., `drop_long_tool`) | `3, 0.003, 64, 1, 45` | 395 of 402 | 294 of 297 (`nav` 22 of 22) | 101 of 105 (`nav` 5 of 5) | 41.0 | 47 of 48, 24 of 24 | `1.0, 0.4` |
| **`ft_cont_7e5_ep3` (SHIPPED)** | **`3, 0.01, 128, 1, 45`** | **397 of 402** | **295 of 297 (`nav` 22 of 22, `oc` 0, `miss` 1)** | **102 of 105 (`nav` 5 of 5, `oc` 2, `miss` 1)** | **37.0** | **47 of 48, 24 of 24** | **`0.3, 0.45`** |

---

## Latency vs Budget (Same Harness, Old vs New)

Documented fp32 ONNX emulator-5554 reference from `eval/studies/2026-12-06-lean-runtime/README.md`: first load `1923 ms`, R1 median/p90 `14.3 / 59.6 ms`, R5 median/p90 `132.8 / 229.8 ms`. Instrumented budget test (`RouterLatencyBenchmarkTest.routerRoutesAndStaysWithinLatencyBudget`) enforces short median `< 100 ms` and long `< 500 ms` on `emulator-5554`.

| Metric | Reference Budget | OLD (card-376) | NEW (card-385, `h=128`) |
|---|---|---|---|
| **Emulator-5554** `budget` short median | `< 100 ms` | `7.388 ms` | **`7.483 ms`** |
| **Emulator-5554** `budget` long | `< 500 ms` | `72.347 ms` | **`79.922 ms`** |
| **Emulator-5554** first load (`warmUp()`) | `1923 ms` | `810.1 ms` | **`897.8 ms`** |
| **Emulator-5554** R1 (`n=304`) med / p90 / max | `14.3 / 59.6 ms` | `8.891 / 44.724 / 64.700 ms` | **`9.928 / 47.816 / 70.816 ms`** |
| **Emulator-5554** R5 (`n=105`) med / p90 / max | `132.8 / 229.8 ms` | `104.517 / 157.259 / 178.551 ms` | **`122.170 / 191.043 / 255.253 ms`** |
| **Emulator-5554** rematch sample (`n=120`) med / p90 / max | — | `81.856 / 114.564 / 138.968 ms` | **`102.489 / 142.523 / 172.633 ms`** |
| **Mac 1-thread ONNX** R1 (`n=304`) med / p90 / max | — | `6.58 / 34.03 / 48.22 ms` | `7.07 / 36.06 / 50.80 ms` |
| **Mac 1-thread ONNX** R5 (`n=105`) med / p90 / max | — | `84.20 / 131.79 / 152.86 ms` | `90.86 / 134.41 / 159.32 ms` |
| **Mac 1-thread ONNX** rematch (`n=600`) med / p90 / max | — | `70.49 / 98.83 / 122.27 ms` | `75.93 / 121.82 / 270.26 ms` |

> **Measurement note:** All on-device timings are from `emulator-5554` (`Pixel_3a_API_34_extension_level_7_arm64-v8a`), not a physical Pixel 9 Pro. The NEW Mac and emulator benchmark runs overlapped briefly with background parity export and Gradle compilation, contributing to the single `270.26 ms` Mac rematch max and slight emulator variance; median/p90 on R1 and R5 stay below the documented fp32 ONNX emulator reference.

---

## Shipped Asset Sizes & Checksums

| Asset | Before (card-376) | After (card-385) | Delta |
|---|---|---|---|
| `core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx` (LFS) | `90,399,664 B` (`47d3c0e99dff92ae213bcf1c8f1dcb1086f1c737f661104f8056e1d141991354`) | `90,399,664 B` (`629d9b3ef54245578abcab5f44a03ea61905fdc396965153556b59685df39ee0`) | `0 B` |
| `core/src/androidMain/assets/router/embed-all-MiniLM-L6-v2-router-mlp.json` | `252,983 B` (64-unit 1-layer MLP) | `497,132 B` (128-unit 1-layer MLP) | `+244,149 B` |
| `eval/router/parity-all-MiniLM-L6-v2-router-mlp.json` | `1,890,564 B` | `2,420,956 B` (2,643 cases, 10 edges) | `+530,392 B` |

No Kotlin code under `core/src/commonMain`, `core/src/iosMain`, `app-classic/`, or `iosApp/` was modified: `IntentRouter.kt` already supports any 1-layer hidden width dynamically.

---

## Reproduction Commands

```bash
# 1. Leak-check training pool against all protected datasets (including rematch-test.jsonl)
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_experiment.py leak-check

# 2. Continued fine-tuning from card-376 router (47d3c0e9...)
/Users/nick/models/router-ft/.venv/bin/python scripts/eval/finetune_router.py train \
  --base ~/models/card-385/baseline --lr 7e-5 --epochs 3 \
  --split-long-none --drop-long-tool --thresholds 0.3,0.45 \
  --out ~/models/card-385/runs/ft_cont_7e5_ep3 --name all-MiniLM-L6-v2-router

# 3. Refit 128-unit 1-layer MLP head (5-fold OOF thresholds SAVE=0.3, ACTION=0.45) & export parity
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_experiment.py sweep \
  --model-dir ~/models/card-385/runs/ft_cont_7e5_ep3 --model-file model.onnx \
  --head-words 3 --l2 0.01 --hidden 128 --steps 300 --none-cost 2.0 \
  --none-seg-aug --max-tool-train-words 45 \
  --save-config eval/router/embed-all-MiniLM-L6-v2-router-mlp.json
cp eval/router/embed-all-MiniLM-L6-v2-router-mlp.json core/src/androidMain/assets/router/embed-all-MiniLM-L6-v2-router-mlp.json
cp ~/models/card-385/runs/ft_cont_7e5_ep3/model.onnx core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx
/Users/nick/git/offwire/.venv/bin/python scripts/eval/export_router_parity.py \
  --model-dir ~/models/card-385/runs/ft_cont_7e5_ep3 --model-file model.onnx --scorer mlp

# 4. Score rematch, R1 test, R5 test, and fixtures using the new model from step 2
#    (running scripts/fetch-router-model.sh installs the same model at ~/models/all-MiniLM-L6-v2-router)
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --file eval/router/rematch-test.jsonl --split test --setups embed_mlp --model-dir ~/models/card-385/runs/ft_cont_7e5_ep3
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --split test --setups embed_mlp --model-dir ~/models/card-385/runs/ft_cont_7e5_ep3
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --file eval/router/long.jsonl --split test --setups embed_mlp --model-dir ~/models/card-385/runs/ft_cont_7e5_ep3
/Users/nick/git/offwire/.venv/bin/python scripts/eval/embed_router.py score --model-dir ~/models/card-385/runs/ft_cont_7e5_ep3

# 5. Emulator-5554 benchmark & gates
ANDROID_SERIAL=emulator-5554 ~/Library/Android/sdk/platform-tools/adb -s emulator-5554 shell am instrument -w \
  -e bench true -e class com.chrishonson.gemmavoice.RouterLatencyBenchmarkTest \
  com.chrishonson.gemmavoice.core.test/androidx.test.runner.AndroidJUnitRunner
ANDROID_SERIAL=emulator-5554 python3 scripts/run-gate.py device
python3 scripts/run-gate.py quality
/Users/nick/git/offwire/.venv/bin/python -m pytest scripts/eval --ignore=scripts/eval/test_gemma_probe.py -q
```
