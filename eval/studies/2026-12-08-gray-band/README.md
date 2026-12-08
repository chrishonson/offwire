# Gray-band router study, 2026-12-08

Card 377 (`agent/card-377`). Measures whether a narrow low-confidence band around the embedding intent router's thresholds catches most user-visible routing mistakes so the app can ask one spoken yes/no instead of guessing. Experiment only: no app code, router weights, or thresholds were changed.

## Recommendation

**Use the one-sided fired-`SAVE` gray band `[0, +1.75]` (`eff_delta_save in [0, +1.75]`) with the spoken question `"Save that as a note?"`.**

- On the v0.6.2 fp32 ONNX baseline (`SAVE` threshold `1.0`), when `ACTION` does not compete (`two=True` or `margin_action < t_a`), this asks when `SAVE` fires with `margin_save` in **`[1.00, 2.75]`**.
- On current `main` (`20fccfc`, PR #23 int8 LiteRT-LM, `SAVE` threshold `1.3`), when `ACTION` does not compete (`two=True` or `margin_action < t_a`), this asks when `SAVE` fires with `margin_save` in **`[1.30, 3.05]`**.
- Selected strictly on `combined_dev` (`heldout dev + long dev`) under the `<= 5%` ask budget, `upper 0/+1.75` independently wins for both models and clears the `<= 5%` ask & `>= 60%` caught bar on `combined_test` for both:
  - **fp32 (`model.onnx`) combined test**: asks **18/409 (4.40%)**, catches **11/15 (73.3%)** save errors (`11/14` false saves, `0/1` missed).
  - **int8 (`all-MiniLM-L6-v2-router-int8.litertlm`) combined test**: asks **15/409 (3.67%)**, catches **8/12 (66.7%)** save errors (`8/11` false saves, `0/1` missed).
- **Borderline pass — decision for Nick:** The `<= 5%` ask & `>= 60%` caught bar is met **only on combined test**: `combined_dev` recall is below 60% (`47.6%` fp32, `47.4%` int8), `heldout_test` (R1) alone is below 60% (`4/7 = 57.1%` fp32, `3/6 = 50.0%` int8), and `long_test` (R5) alone is above 5% ask (`9/105 = 8.57%` fp32, `7/105 = 6.67%` int8). With only `15` (fp32) and `12` (int8) combined-test save errors, a single turn moves recall by 7 to 8 percentage points (`1/15 = 6.7` pts fp32, `1/12 = 8.3` pts int8), making this a borderline pass that Nick should decide whether to ship.
- **App implementation requirement:** Any app implementation must use `eff_delta_save` as defined in `scripts/eval/gray_band.py` — i.e., the distance to `margin_action` (`margin_save - max(t_s, margin_action)`) when `ACTION` also fires on a single-request turn (`not two and margin_action >= t_a`), and `margin_save - t_s` otherwise — **not** raw `margin_save - t_s` (which mis-scores competing `ACTION` turns and asks on suppressed `ACTION` turns where `SAVE` did not fire, pushing fp32 combined-test ask to `5.38%`).
- **Do NOT use a symmetric band**: `sym +/-0.75` fails the bar everywhere (`4.65%` ask / `53.3%` caught on fp32 combined test; `5.87%` / `58.3%` on int8) because ~93% of test save errors (`14/15` fp32, `11/12` int8) are false saves above the threshold.
- **Do NOT use `"save anyway + undo"` (`"Saved. Say undo to drop it."`)**: more than half of upper-band saves are wrong (`11/18 = 61.1%` on fp32 combined test, `8/15 = 53.3%` on int8; `7/9 = 77.8%` fp32 and `5/7 = 71.4%` int8 on long messages), so saving anyway creates more bogus notes than valid ones.
- **Why not just raise `SAVE` threshold by `+1.75`?** Inside `[0, +1.75]` on combined test, `7/18` (fp32) and `7/15` (int8) are true saves. Raising `t_s` by `+1.75` would turn those 7 true saves into missed saves (raising missed saves from `1` to `8`); asking catches the false saves while keeping the true saves, interrupting only `7/409 (1.7%)` true-save turns.

### Caveats

1. **Combined test passes; individual splits miss on one metric each.** On `heldout_test` (R1) alone, `upper 0/+1.75` is one error short of 60% (`4/7 = 57.1%` fp32 at `2.96%` ask; `3/6 = 50.0%` int8 at `2.63%` ask). On `long_test` (R5) alone, it catches `7/8 = 87.5%` (fp32) and `5/6 = 83.3%` (int8) but asks on `9/105 = 8.57%` and `7/105 = 6.67%` (> 5%). On `combined_dev`, recall is `47.6%` (fp32) and `47.4%` (int8).
2. **Small error denominators.** Combined test has only `15` (fp32) and `12` (int8) save errors, so 1–2 turns shift recall by 7–17 percentage points.
3. **Half of test false saves are `ACTION -> SAVE+ACTION` (`two=True`).** On fp32, `7/14` test false saves are `ACTION -> SAVE+ACTION`, of which `6` are `action-email` and `1` (`h101cd717`) is `action-timer`. On int8, `6/11` test false saves are `ACTION -> SAVE+ACTION`, all `6` of which are `action-email`. Fixing over-calling of `SAVE` on email/multi-clause `ACTION` prompts in the router itself (card 376) would eliminate those errors without asking the user.

---

## Baseline & Sanity Check Reproduction

Both shipped baselines reproduce the expected release-gate counts (`router_heldout.py --split test --setups embed_mlp`):

| Model | Artifact & Config | Thresholds (`SAVE`, `ACTION`) | R1 (`heldout.jsonl` test, n=304) | R5 (`long.jsonl` test, n=105) |
|---|---|---|---|---|
| **fp32 (v0.6.2 baseline)** | `~/models/all-MiniLM-L6-v2-router/model.onnx` + `eval/router/embed-all-MiniLM-L6-v2-router-mlp.json` | `1.0`, `1.3` | **284/304** (save_on_none 1/125, missed_save 1/101) | **91/105** (save_on_none 6/64, missed_save 0/34) |
| **int8 (current `main` `20fccfc`, PR #23)** | `all-MiniLM-L6-v2-router-int8.litertlm` + `eval/router/embed-all-MiniLM-L6-v2-router-int8-mlp.json` | `1.3`, `1.05` | **284/304** (save_on_none 1/125, missed_save 1/101) | **92/105** (save_on_none 4/64, missed_save 0/34) |

**Card 376:** No card-376 router model was available locally, so only `main`'s model (alongside the v0.6.2 `fp32` baseline) was run.

---

## Method

1. **Margins (`scripts/eval/gray_band.py`):** Reuses `embed_router.EmbeddingRouter.split_margins()` and `embed_router.predict()` (which implements `combine()` / `fire()` from `IntentRouter.kt`), dumping per-message `margin_save`, `margin_action`, `delta_save = margin_save - t_s`, `delta_action = margin_action - t_a`, `two`, `save_suppressed`, and `eff_delta_save` into `margins-fp32.jsonl` and `margins-int8.jsonl` (811 rows each across `heldout` dev/test and `long` dev/test).
2. **Binary `turnToolsFor()` view:** In `core/.../TurnRouting.kt`, `turnToolsFor()` offers `save_note` iff `SAVE` fires (`SAVE` or `SAVE+ACTION`), and offers no tools for `ACTION` or `NONE`. User-visible errors today are:
   - `false_save`: `save_note` offered when gold is `NONE` or `ACTION`.
   - `missed_save`: `save_note` withheld when gold is `SAVE` or `SAVE+ACTION`.
   - `ACTION`/`NONE` confusions where the `SAVE` bit matches (`ACTION <-> NONE`, `SAVE <-> SAVE+ACTION`) are reported separately.
3. **Raw `delta_save` vs effective fired-SAVE margin `eff_delta_save`:** On single-request messages (`two=False`) where `ACTION` fires with `margin_action > margin_save >= t_s`, `fire()` suppresses `SAVE`. Thus `eff_delta_save = margin_save - max(t_s, margin_action)` when `not two and margin_action >= t_a`, else `margin_save - t_s`, so `eff_delta_save >= 0` iff `SAVE` actually fired (`pred_save == True`). Using raw `delta_save` would pointlessly ask `"Save that as a note?"` on 4 single-request `ACTION` test messages (`haa4115af`, `hea5f15cf`, `h386eca41`, `hb8d24d93`) where the router already suppressed `SAVE`. Any app implementation must compute `eff_delta_save` (distance to `margin_action` when `not two and margin_action >= t_a`), not `margin_save - t_s`. Both metrics are reported below.
4. **Dev-only band selection & success bar:** `select_best_band()` sweeps symmetric, asymmetric, and upper-only bands on dev (`grid_step=0.25`, `max_width=3.0`) under `ask_pct <= 5.0%` and maximizes error capture. Success bar: `ask_pct <= 5.0%` and `caught_pct >= 60.0%` on test.

---

## Baseline Error Breakdown

| Model & Split | n | Exact Intent Right | Binary SAVE Errors | `false_save` (on `NONE` / on `ACTION`) | `missed_save` | `ACTION`/`NONE` Confusions (user-invisible) |
|---|---|---|---|---|---|---|
| **fp32** `heldout_dev` | 297 | 272 | 6 | 5 (1 / 4) | 1 | 19 |
| **fp32** `long_dev` | 105 | 84 | 15 | 12 (8 / 4) | 3 | 6 |
| **fp32** `combined_dev` | 402 | 356 | 21 | 17 (9 / 8) | 4 | 25 |
| **fp32** `heldout_test` (R1) | 304 | 284 | 7 | 6 (1 / 5) | 1 | 13 |
| **fp32** `long_test` (R5) | 105 | 91 | 8 | 8 (6 / 2) | 0 | 6 |
| **fp32** `combined_test` | 409 | 375 | 15 | 14 (7 / 7) | 1 | 19 |
| **int8** `heldout_dev` | 297 | 274 | 5 | 4 (1 / 3) | 1 | 18 |
| **int8** `long_dev` | 105 | 85 | 14 | 11 (7 / 4) | 3 | 6 |
| **int8** `combined_dev` | 402 | 359 | 19 | 15 (8 / 7) | 4 | 24 |
| **int8** `heldout_test` (R1) | 304 | 284 | 6 | 5 (1 / 4) | 1 | 14 |
| **int8** `long_test` (R5) | 105 | 92 | 6 | 6 (4 / 2) | 0 | 7 |
| **int8** `combined_test` | 409 | 376 | 12 | 11 (5 / 6) | 1 | 21 |

---

## Dev-Selected `<= 5%` SAVE Bands

### Effective fired-SAVE margin (`eff_delta_save`)

| Model | Selected on | Mode | Chosen Band | Dev Ask / Caught | R1 Test (`heldout`) | R5 Test (`long`) | Combined Test | Combined Bar |
|---|---|---|---|---|---|---|---|---|
| **fp32** | `combined_dev` | sym | `+/-0.75` | 16/402 (3.98%) / 6/21 (28.6%) | 7/304 (2.30%) / 4/7 (57.1%) | 12/105 (11.43%) / 4/8 (50.0%) | 19/409 (4.65%) / 8/15 (53.3%) | fail |
| **fp32** | `combined_dev` | asym/upper | **`0/+1.75`** | 18/402 (4.48%) / 10/21 (47.6%) | 9/304 (2.96%) / 4/7 (57.1%) | 9/105 (8.57%) / 7/8 (87.5%) | **18/409 (4.40%) / 11/15 (73.3%)** | **PASS** |
| **fp32** | `heldout_dev` | sym | `+/-0.75` | 10/297 (3.37%) / 3/6 (50.0%) | 7/304 (2.30%) / 4/7 (57.1%) | 12/105 (11.43%) / 4/8 (50.0%) | 19/409 (4.65%) / 8/15 (53.3%) | fail |
| **fp32** | `heldout_dev` | asym/upper | `0/+2.25` | 11/297 (3.70%) / 4/6 (66.7%) | 12/304 (3.95%) / 5/7 (71.4%) | 11/105 (10.48%) / 8/8 (100.0%) | 23/409 (5.62%) / 13/15 (86.7%) | fail (ask >5%) |
| **int8** | `combined_dev` | sym | `+/-0.75` | 16/402 (3.98%) / 5/19 (26.3%) | 9/304 (2.96%) / 3/6 (50.0%) | 15/105 (14.29%) / 4/6 (66.7%) | 24/409 (5.87%) / 7/12 (58.3%) | fail |
| **int8** | `combined_dev` | asym/upper | **`0/+1.75`** | 18/402 (4.48%) / 9/19 (47.4%) | 8/304 (2.63%) / 3/6 (50.0%) | 7/105 (6.67%) / 5/6 (83.3%) | **15/409 (3.67%) / 8/12 (66.7%)** | **PASS** |
| **int8** | `heldout_dev` | sym | `+/-0.50` | 7/297 (2.36%) / 2/5 (40.0%) | 4/304 (1.32%) / 2/6 (33.3%) | 8/105 (7.62%) / 2/6 (33.3%) | 12/409 (2.93%) / 4/12 (33.3%) | fail |
| **int8** | `heldout_dev` | asym/upper | `0/+2.25` | 13/297 (4.38%) / 4/5 (80.0%) | 14/304 (4.61%) / 4/6 (66.7%) | 9/105 (8.57%) / 6/6 (100.0%) | 23/409 (5.62%) / 10/12 (83.3%) | fail (ask >5%) |

### Raw `delta_save` (for comparison)

Raw `delta_save` picks the exact same band widths on dev, catches the exact same errors on test (`eff_dS == dS` on all 15 fp32 and 12 int8 test save errors), and adds 4 suppressed single-request `ACTION` false alarms on `heldout_test`:
- **fp32 `combined_dev` `0/+1.75` (raw)**: dev `19/402 (4.73%)` / `10/21 (47.6%)`; R1 `13/304 (4.28%)` / `4/7 (57.1%)`; R5 `9/105 (8.57%)` / `7/8 (87.5%)`; combined `22/409 (5.38%)` / `11/15 (73.3%)` (fails `<= 5%` ask by 2 turns).
- **int8 `combined_dev` `0/+1.75` (raw)**: dev `18/402 (4.48%)` / `9/19 (47.4%)`; R1 `12/304 (3.95%)` / `3/6 (50.0%)`; R5 `7/105 (6.67%)` / `5/6 (83.3%)`; combined `19/409 (4.65%)` / `8/12 (66.7%)` (PASS).

---

## SAVE Gray-Band Curves on Test (`eff_delta_save`)

### fp32 (`model.onnx`, `SAVE` threshold `1.0`)

| Band | R1 Ask (`n=304`) | R1 Caught (`n=7`) | R5 Ask (`n=105`) | R5 Caught (`n=8`) | Combined Ask (`n=409`) | Combined Caught (`n=15`) | Save Anyway Upper (`wrong/total`) |
|---|---|---|---|---|---|---|---|
| `sym +/-0.25` | 1 (0.33%) | 1 (14.3%) | 6 (5.71%) | 2 (25.0%) | 7 (1.71%) | 3 (20.0%) | 3/3 |
| `sym +/-0.50` | 6 (1.97%) | 4 (57.1%) | 10 (9.52%) | 2 (25.0%) | 16 (3.91%) | 6 (40.0%) | 5/6 |
| `sym +/-0.75` | 7 (2.30%) | 4 (57.1%) | 12 (11.43%) | 4 (50.0%) | 19 (4.65%) | 8 (53.3%) | 7/8 |
| `sym +/-1.00` | 9 (2.96%) | 4 (57.1%) | 16 (15.24%) | 6 (75.0%) | 25 (6.11%) | 10 (66.7%) | 9/12 |
| `sym +/-1.50` | 15 (4.93%) | 5 (71.4%) | 25 (23.81%) | 7 (87.5%) | 40 (9.78%) | 12 (80.0%) | 11/16 |
| `sym +/-2.00` | 17 (5.59%) | 5 (71.4%) | 29 (27.62%) | 7 (87.5%) | 46 (11.25%) | 12 (80.0%) | 11/18 |
| `sym +/-2.50` | 25 (8.22%) | 6 (85.7%) | 37 (35.24%) | 8 (100.0%) | 62 (15.16%) | 14 (93.3%) | 13/24 |
| `sym +/-3.00` | 32 (10.53%) | 6 (85.7%) | 42 (40.00%) | 8 (100.0%) | 74 (18.09%) | 14 (93.3%) | 13/31 |
| `asym -0.25/+0.75` | 4 (1.32%) | 3 (42.9%) | 8 (7.62%) | 4 (50.0%) | 12 (2.93%) | 7 (46.7%) | 7/8 |
| `asym -0.25/+1.00` | 5 (1.64%) | 3 (42.9%) | 11 (10.48%) | 6 (75.0%) | 16 (3.91%) | 9 (60.0%) | 9/12 |
| `asym -0.50/+1.00` | 7 (2.30%) | 4 (57.1%) | 15 (14.29%) | 6 (75.0%) | 22 (5.38%) | 10 (66.7%) | 9/12 |
| `asym -0.50/+1.50` | 10 (3.29%) | 5 (71.4%) | 16 (15.24%) | 7 (87.5%) | 26 (6.36%) | 12 (80.0%) | 11/16 |
| `asym -0.50/+2.00` | 11 (3.62%) | 5 (71.4%) | 17 (16.19%) | 7 (87.5%) | 28 (6.85%) | 12 (80.0%) | 11/18 |
| `upper 0/+0.50` | 4 (1.32%) | 3 (42.9%) | 2 (1.90%) | 2 (25.0%) | 6 (1.47%) | 5 (33.3%) | 5/6 |
| `upper 0/+0.75` | 4 (1.32%) | 3 (42.9%) | 4 (3.81%) | 4 (50.0%) | 8 (1.96%) | 7 (46.7%) | 7/8 |
| `upper 0/+1.00` | 5 (1.64%) | 3 (42.9%) | 7 (6.67%) | 6 (75.0%) | 12 (2.93%) | 9 (60.0%) | 9/12 |
| `upper 0/+1.50` | 8 (2.63%) | 4 (57.1%) | 8 (7.62%) | 7 (87.5%) | 16 (3.91%) | 11 (73.3%) | 11/16 |
| **`upper 0/+1.75` (dev)** | **9 (2.96%)** | **4 (57.1%)** | **9 (8.57%)** | **7 (87.5%)** | **18 (4.40%)** | **11 (73.3%)** | **11/18** |
| `upper 0/+2.00` | 9 (2.96%) | 4 (57.1%) | 9 (8.57%) | 7 (87.5%) | 18 (4.40%) | 11 (73.3%) | 11/18 |
| `upper 0/+3.00` | 18 (5.92%) | 5 (71.4%) | 13 (12.38%) | 8 (100.0%) | 31 (7.58%) | 13 (86.7%) | 13/31 |

### int8 (`all-MiniLM-L6-v2-router-int8.litertlm`, `SAVE` threshold `1.3`)

| Band | R1 Ask (`n=304`) | R1 Caught (`n=6`) | R5 Ask (`n=105`) | R5 Caught (`n=6`) | Combined Ask (`n=409`) | Combined Caught (`n=12`) | Save Anyway Upper (`wrong/total`) |
|---|---|---|---|---|---|---|---|
| `sym +/-0.25` | 2 (0.66%) | 2 (33.3%) | 0 (0.00%) | 0 (0.0%) | 2 (0.49%) | 2 (16.7%) | 2/2 |
| `sym +/-0.50` | 4 (1.32%) | 2 (33.3%) | 8 (7.62%) | 2 (33.3%) | 12 (2.93%) | 4 (33.3%) | 4/5 |
| `sym +/-0.75` | 9 (2.96%) | 3 (50.0%) | 15 (14.29%) | 4 (66.7%) | 24 (5.87%) | 7 (58.3%) | 6/10 |
| `sym +/-1.00` | 10 (3.29%) | 4 (66.7%) | 16 (15.24%) | 5 (83.3%) | 26 (6.36%) | 9 (75.0%) | 8/12 |
| `sym +/-1.50` | 16 (5.26%) | 4 (66.7%) | 20 (19.05%) | 5 (83.3%) | 36 (8.80%) | 9 (75.0%) | 8/15 |
| `sym +/-2.00` | 20 (6.58%) | 4 (66.7%) | 29 (27.62%) | 6 (100.0%) | 49 (11.98%) | 10 (83.3%) | 9/18 |
| `sym +/-2.50` | 27 (8.88%) | 5 (83.3%) | 34 (32.38%) | 6 (100.0%) | 61 (14.91%) | 11 (91.7%) | 10/25 |
| `sym +/-3.00` | 35 (11.51%) | 6 (100.0%) | 40 (38.10%) | 6 (100.0%) | 75 (18.34%) | 12 (100.0%) | 11/31 |
| `asym -0.25/+0.75` | 5 (1.64%) | 2 (33.3%) | 5 (4.76%) | 4 (66.7%) | 10 (2.44%) | 6 (50.0%) | 6/10 |
| `asym -0.25/+1.00` | 6 (1.97%) | 3 (50.0%) | 6 (5.71%) | 5 (83.3%) | 12 (2.93%) | 8 (66.7%) | 8/12 |
| `asym -0.50/+1.00` | 7 (2.30%) | 3 (50.0%) | 12 (11.43%) | 5 (83.3%) | 19 (4.65%) | 8 (66.7%) | 8/12 |
| `asym -0.50/+1.50` | 9 (2.96%) | 3 (50.0%) | 13 (12.38%) | 5 (83.3%) | 22 (5.38%) | 8 (66.7%) | 8/15 |
| `asym -0.50/+2.00` | 11 (3.62%) | 3 (50.0%) | 14 (13.33%) | 6 (100.0%) | 25 (6.11%) | 9 (75.0%) | 9/18 |
| `upper 0/+0.50` | 3 (0.99%) | 2 (33.3%) | 2 (1.90%) | 2 (33.3%) | 5 (1.22%) | 4 (33.3%) | 4/5 |
| `upper 0/+0.75` | 5 (1.64%) | 2 (33.3%) | 5 (4.76%) | 4 (66.7%) | 10 (2.44%) | 6 (50.0%) | 6/10 |
| `upper 0/+1.00` | 6 (1.97%) | 3 (50.0%) | 6 (5.71%) | 5 (83.3%) | 12 (2.93%) | 8 (66.7%) | 8/12 |
| `upper 0/+1.50` | 8 (2.63%) | 3 (50.0%) | 7 (6.67%) | 5 (83.3%) | 15 (3.67%) | 8 (66.7%) | 8/15 |
| **`upper 0/+1.75` (dev)** | **8 (2.63%)** | **3 (50.0%)** | **7 (6.67%)** | **5 (83.3%)** | **15 (3.67%)** | **8 (66.7%)** | **8/15** |
| `upper 0/+2.00` | 10 (3.29%) | 3 (50.0%) | 8 (7.62%) | 6 (100.0%) | 18 (4.40%) | 9 (75.0%) | 9/18 |
| `upper 0/+3.00` | 20 (6.58%) | 5 (83.3%) | 11 (10.48%) | 6 (100.0%) | 31 (7.58%) | 11 (91.7%) | 11/31 |

---

## `"Save anyway"` Variant (Upper Part of Band)

In this variant, whenever `SAVE` fires with `0 <= eff_delta_save <= high`, the app saves immediately and says `"Saved. Say undo to drop it."` (no confirmation before saving; the counts below show how many of those automatic saves would be wrong).

| Model | Upper Bound (`0/+high`) | Combined Test Upper Saves (`n=409`) | Wrong Saves (`false_save`) | Right Saves | Remaining Test Errors (`missed + unflagged false`) |
|---|---|---|---|---|---|
| **fp32** | `0/+0.50` | 6 (1.47%) | **5 / 6** (83.3%) | 1 | 10 (1 + 9) |
| **fp32** | `0/+0.75` | 8 (1.96%) | **7 / 8** (87.5%) | 1 | 8 (1 + 7) |
| **fp32** | `0/+1.00` | 12 (2.93%) | **9 / 12** (75.0%) | 3 | 6 (1 + 5) |
| **fp32** | `0/+1.50` | 16 (3.91%) | **11 / 16** (68.8%) | 5 | 4 (1 + 3) |
| **fp32** | `0/+1.75` / `0/+2.00` | 18 (4.40%) | **11 / 18** (61.1%) | 7 | 4 (1 + 3) |
| **fp32** | `0/+3.00` | 31 (7.58%) | **13 / 31** (41.9%) | 18 | 2 (1 + 1) |
| **int8** | `0/+0.50` | 5 (1.22%) | **4 / 5** (80.0%) | 1 | 8 (1 + 7) |
| **int8** | `0/+0.75` | 10 (2.44%) | **6 / 10** (60.0%) | 4 | 6 (1 + 5) |
| **int8** | `0/+1.00` | 12 (2.93%) | **8 / 12** (66.7%) | 4 | 4 (1 + 3) |
| **int8** | `0/+1.50` / `0/+1.75` | 15 (3.67%) | **8 / 15** (53.3%) | 7 | 4 (1 + 3) |
| **int8** | `0/+2.00` | 18 (4.40%) | **9 / 18** (50.0%) | 9 | 3 (1 + 2) |
| **int8** | `0/+3.00` | 31 (7.58%) | **11 / 31** (35.5%) | 20 | 1 (1 + 0) |

For every band `<= 5%`, more than half (53–88%) of the upper-band saves are wrong, so asking `"Save that as a note?"` is cleaner than writing a spurious note and asking the user to undo it.

---

## `ACTION`/`NONE` Confusions (Reported Separately)

Under `turnToolsFor()`, `ACTION` and `NONE` both receive the identical no-tools prompt, so `ACTION <-> NONE` and `SAVE <-> SAVE+ACTION` confusions are user-invisible today. Even if the app later adds an `do_action` tool, a narrow band around the `ACTION` threshold catches very few of them:

| Band around `t_a` | fp32 Combined Test Ask (`n=409`) | fp32 `ACTION` Errors (`n=21`) | fp32 `ACTION`/`NONE` Confusions (`n=19`) | int8 Combined Test Ask (`n=409`) | int8 `ACTION` Errors (`n=23`) | int8 `ACTION`/`NONE` Confusions (`n=21`) |
|---|---|---|---|---|---|---|
| `sym +/-0.25` | 5 (1.22%) | 1 (4.8%) | 1 (5.3%) | 4 (0.98%) | 2 (8.7%) | 2 (9.5%) |
| `sym +/-0.50` | 13 (3.18%) | 3 (14.3%) | 3 (15.8%) | 10 (2.44%) | 4 (17.4%) | 4 (19.1%) |
| `sym +/-0.75` | 16 (3.91%) | 3 (14.3%) | 3 (15.8%) | 26 (6.36%) | 6 (26.1%) | 6 (28.6%) |
| `sym +/-1.00` | 30 (7.33%) | 4 (19.1%) | 4 (21.1%) | 44 (10.76%) | 8 (34.8%) | 8 (38.1%) |
| `sym +/-1.50` | 61 (14.91%) | 9 (42.9%) | 8 (42.1%) | 74 (18.09%) | 11 (47.8%) | 11 (52.4%) |
| `sym +/-2.00` | 88 (21.52%) | 12 (57.1%) | 11 (57.9%) | 91 (22.25%) | 14 (60.9%) | 13 (61.9%) |
| `sym +/-3.00` | 143 (34.96%) | 15 (71.4%) | 14 (73.7%) | 146 (35.70%) | 17 (73.9%) | 16 (76.2%) |

Within `<= 5%` ask rate, a symmetric band around `t_a` catches at most `15.8%` (fp32 at `+/-0.75`) or `19.1%` (int8 at `+/-0.50`) of `ACTION`/`NONE` confusions.

---

## Post-Hoc Diagnostic: All Test SAVE Errors

Listed for diagnosis only (nothing was chosen on test). Every test save error has `two=True` and `eff_delta_save == delta_save`.

### fp32 (`model.onnx`, 15 errors)

| Dataset | ID | Kind | Error | Gold -> Pred | `delta_save` | `delta_action` | In `0/+1.75`? |
|---|---|---|---|---|---|---|---|
| `heldout` | `h73eb63e1` | `save-ramble` | `missed_save` | `SAVE -> NONE` | `-0.28` | `-5.27` | no |
| `heldout` | `h101cd717` | `action-timer` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.04` | `+3.63` | yes |
| `heldout` | `hc8f9f9d5` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.32` | `+3.86` | yes |
| `heldout` | `hf6022895` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.46` | `+3.97` | yes |
| `heldout` | `h0814fa8d` | `none-unsupported` | `false_save` | `NONE -> SAVE+ACTION` | `+1.21` | `+3.42` | yes |
| `heldout` | `h9d8aeb7b` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+2.24` | `+3.94` | no |
| `heldout` | `h1e1166b1` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+3.22` | `+2.75` | no |
| `long` | `long-108` | `unsupported` | `false_save` | `NONE -> SAVE` | `+0.06` | `-3.56` | yes |
| `long` | `long-042` | `unsupported` | `false_save` | `NONE -> SAVE` | `+0.09` | `-3.14` | yes |
| `long` | `long-070` | `unsupported` | `false_save` | `NONE -> SAVE+ACTION` | `+0.73` | `+1.24` | yes |
| `long` | `long-092` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.73` | `+7.08` | yes |
| `long` | `long-032` | `memory-talk` | `false_save` | `NONE -> SAVE` | `+0.77` | `-0.34` | yes |
| `long` | `long-202` | `unsupported` | `false_save` | `NONE -> SAVE` | `+0.94` | `-1.65` | yes |
| `long` | `long-076` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+1.05` | `+5.56` | yes |
| `long` | `long-150` | `chat` | `false_save` | `NONE -> SAVE` | `+2.16` | `-2.18` | no |

### int8 (`all-MiniLM-L6-v2-router-int8.litertlm`, 12 errors)

| Dataset | ID | Kind | Error | Gold -> Pred | `delta_save` | `delta_action` | In `0/+1.75`? |
|---|---|---|---|---|---|---|---|
| `heldout` | `h73eb63e1` | `save-ramble` | `missed_save` | `SAVE -> NONE` | `-0.70` | `-5.07` | no |
| `heldout` | `hc8f9f9d5` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.18` | `+4.29` | yes |
| `heldout` | `hf6022895` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.22` | `+4.19` | yes |
| `heldout` | `h0814fa8d` | `none-unsupported` | `false_save` | `NONE -> SAVE+ACTION` | `+0.95` | `+3.63` | yes |
| `heldout` | `h9d8aeb7b` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+2.09` | `+4.27` | no |
| `heldout` | `h1e1166b1` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+2.94` | `+2.89` | no |
| `long` | `long-032` | `memory-talk` | `false_save` | `NONE -> SAVE` | `+0.40` | `-0.28` | yes |
| `long` | `long-092` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.40` | `+7.32` | yes |
| `long` | `long-070` | `unsupported` | `false_save` | `NONE -> SAVE+ACTION` | `+0.53` | `+1.57` | yes |
| `long` | `long-202` | `unsupported` | `false_save` | `NONE -> SAVE` | `+0.60` | `-1.46` | yes |
| `long` | `long-076` | `action-email` | `false_save` | `ACTION -> SAVE+ACTION` | `+0.76` | `+5.79` | yes |
| `long` | `long-150` | `chat` | `false_save` | `NONE -> SAVE` | `+1.90` | `-2.03` | no |

---

## How to Rerun

Only `margins-fp32.jsonl` and `margins-int8.jsonl` are committed in this directory; `summary-fp32.json` and `summary-int8.json` (~16k lines of derived tables summarized above) are omitted from git and regenerated whenever `--out-dir` is passed to `scripts/eval/gray_band.py`. Omit `--out-dir` to print tables to stdout without writing files, or pass a scratch directory (such as `/tmp/gray-band`) to keep the worktree clean.

From the repo root (using the repo virtualenv at `/Users/nick/git/offwire/.venv`, or any Python environment with `scripts/eval/requirements.txt` + `litert_lm`):

```bash
# 1. Sanity check R1 and R5 on v0.6.2 fp32 and current main int8
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --split test --setups embed_mlp --model-file model.onnx
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --file eval/router/long.jsonl --split test --setups embed_mlp --model-file model.onnx
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --split test --setups embed_mlp
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --file eval/router/long.jsonl --split test --setups embed_mlp

# 2. Print tables to stdout (or pass --out-dir /tmp/gray-band to also write margins-*.jsonl and summary-*.json)
/Users/nick/git/offwire/.venv/bin/python scripts/eval/gray_band.py --model-file model.onnx --tag fp32
/Users/nick/git/offwire/.venv/bin/python scripts/eval/gray_band.py --model-file all-MiniLM-L6-v2-router-int8.litertlm --tag int8

# 3. Unit tests
/Users/nick/git/offwire/.venv/bin/pytest scripts/eval/test_gray_band.py -v
```
