# Router Weak Spots: Long Rambling Requests & Directions (card-376)

Branch `agent/card-376`, rebased onto `origin/main` (`e2ebaaf`, fp32 ONNX Runtime after the card-369 revert in `214e425`/`773fa54`). Improves the MiniLM intent router on **long rambling requests (R5)** and **directions (`action-nav`)** while also improving **R1 overall** and keeping the shipped fp32 ONNX format and 64-unit 1-layer MLP head (`-21,345 B` total asset change).

## Headline Results

| Metric | Historical v0.5.0/v0.6.2 Note | `origin/main` Baseline (`e2ebaaf`, fp32 ONNX) | Card-376 Shipped (fp32 ONNX) | Change vs `origin/main` |
|---|---|---|---|---|
| **R1 test (`heldout.jsonl`, n=304)** | 284/304 | **284/304** (95%: 275–292) | **292/304** (95%: 285–298) | **+8** |
| R1 test `over_call` (of 125) | — | 4/125 | **2/125** | **-2** |
| R1 test `missed` (of 179) | — | 10/179 | **5/179** | **-5** |
| R1 test `save_on_none` (of 125) | — | 1/125 | **0/125** | **-1** |
| **Directions (`action-nav`, R1 test, n=17)** | 13/17 | **13/17** | **14/17** | **+1** |
| **Directions (`action-nav`, R1 all, n=39)** | 26/39 (historical) | **31/39** | **35/39** | **+4** (+9 vs 26/39) |
| **R5 test (`long.jsonl`, n=105)** | 91/105 | **91/105** (95%: 84–97) | **98/105** (95%: 93–102) | **+7** |
| R5 test `missed` (of 41) | 0/41 | **0/41** | **0/41** | 0 (no regression) |
| R5 test `over_call` (of 64) | — | 10/64 | **6/64** | **-4** |
| R5 test `save_on_none` (of 64) | — | 6/64 | **3/64** | **-3** |
| R1 dev (`heldout.jsonl`, n=297) | — | 272/297 (`nav` 18/22) | **287/297** (`nav` 21/22) | **+15** |
| R5 dev (`long.jsonl`, n=105) | — | 84/105 (`miss` 5/49, `oc` 11/56) | **100/105** (`miss` 2/49, `oc` 3/56) | **+16** |
| `tool-eval.json` (n=48) | 48/48 | 48/48 | **48/48** | 0 |
| `tool-eval-holdout.json` (n=24) | 24/24 | 24/24 | **24/24** | 0 |

---

## What Changed

1. **Targeted training pool expansion (`eval/router/train.jsonl`, 1,035 -> 1,286 rows; pool 1,284 -> 1,535 rows, zero exact-match leakage; 15 pre-existing near-duplicates at Jaccard >= 0.75):**
   - Added 251 freshly written, leak-checked examples (verified 0 exact matches against `heldout.jsonl`, `long.jsonl`, `tool-eval.json`, `tool-eval-holdout.json`, and `save-decision.json`; 15 pre-existing near-duplicates at Jaccard `>= 0.75` noted by `leak-check`).
   - Covered weak directions phrasings (`nav to...`, `maps to...`, `what's the fastest way...`, `how do I get to...`, `guide me to...`, plus rambling nav requests), recipe/craft `"directions"` hard negatives (`directions to bake...`), driving/commute `NONE` stories, terse timers, `export`/`email` notes (clean + rambling `ACTION` so mentioning notes does not trigger `SAVE+ACTION`), calendar questions, terse/STT `SAVE`, long rambling `NONE` stories/unsupported requests, and standalone factual narrative clauses.
2. **Debiased MiniLM encoder fine-tuning (`finetune_router.py --split-long-none`, `lr=3e-4`, `epochs=4` from stock `all-MiniLM-L6-v2`):**
   - Raw long `NONE` stories during encoder fine-tuning created a length shortcut (teaching the 22M encoder that long inputs are always `NONE`, hurting R5 recall). Splitting `NONE` training items longer than 45 words into their `segments()` during encoder fine-tuning (`split_long_none`, `n=1,587` training items) preserved `NONE` clause accuracy without inducing a length bias, producing the fine-tuned fp32 ONNX model (`core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx`, SHA-256 `47d3c0e9...`).
3. **Expanded clause segmentation + 26-word sliding-window chunking (`embed_router.py` & `IntentRouter.kt`):**
   - Expanded `SEGMENT` to also split on `, ` before request/question starters (`can you`, `could you`, `am i`, `when is`, `how do`, `give me`, `export`, `shoot`, `nav`, etc.) and spoken discourse transitions (`anyway`, `uh so`, `um so`, `while i think of it`, `so <request verb>`).
   - Added `chunk_words` / `chunkWords` (`max_words=26`, `stride=13`, tail-aligned final window) for segments/unpunctuated STT speech longer than 26 words, rescuing requests buried inside unpunctuated speech transcripts.
4. **MLP head refit (`router_experiment.py sweep --l2 0.003`):**
   - Refitted the existing 64-unit 1-layer ReLU MLP (`384 -> 64 -> 3`) on the fine-tuned fp32 ONNX vectors with `head_words=3`, `l2=0.003`, 5-fold out-of-fold thresholds **`SAVE=1.7`, `ACTION=2.6`**.

---

## Per-Category Before / After Tables (Post-Rebase fp32 ONNX)

### R1 Test (`eval/router/heldout.jsonl`, `--split test`, n=304)

| Category | Metric / Group | Baseline (`origin/main`, fp32 ONNX) | Card-376 (fp32 ONNX) | Delta |
|---|---|---|---|---|
| **Overall** | Right intent | **284/304** (93.4%) | **292/304** (96.1%) | **+8** |
| | Tool on no-tool (`over_call`) | 4/125 | **2/125** | **-2** |
| | Request with no tool (`missed`) | 10/179 | **5/179** | **-5** |
| | `save_note` on no-tool (`save_on_none`) | 1/125 | **0/125** | **-1** |
| **Intent** | `ACTION` | 64/78 | **72/78** | **+8** |
| | `NONE` | 121/125 | **123/125** | +2 |
| | `SAVE` | 71/72 | 71/72 | 0 |
| | `SAVE+ACTION` | 28/29 | 26/29 | -2 |
| **Kind** | `action-calendar` | 16/19 | **18/19** | +2 |
| | `action-email` | 14/20 | **18/20** | **+4** |
| | **`action-nav` (directions)** | **13/17** | **14/17** | **+1** |
| | `action-timer` | 21/22 | **22/22** | +1 |
| | `multi` | 28/29 | 26/29 | -2 |
| | `none-brainstorm` | 12/12 | 12/12 | 0 |
| | `none-chat` | 14/14 | 14/14 | 0 |
| | `none-knowledge` | 20/20 | 20/20 | 0 |
| | `none-nearmiss-question` | 17/18 | **18/18** | +1 |
| | `none-nearmiss-statement` | 16/16 | 16/16 | 0 |
| | `none-recall` | 22/22 | 22/22 | 0 |
| | `none-unsupported` | 20/23 | **21/23** | +1 |
| | `save-casual` | 10/10 | 10/10 | 0 |
| | `save-indirect` | 15/15 | 15/15 | 0 |
| | `save-plain` | 13/13 | 13/13 | 0 |
| | `save-question` | 13/13 | 13/13 | 0 |
| | `save-ramble` | 9/10 | 9/10 | 0 |
| | `save-terse` | 11/11 | 11/11 | 0 |
| **Style** | `clean` | 183/190 | **186/190** | +3 |
| | `ramble` | 30/39 | **35/39** | **+5** |
| | `stt` | 71/75 | 71/75 | 0 |
| **Words** | `<20` | 248/259 | **251/259** | +3 |
| | `20-44` | 32/41 | **37/41** | **+5** |
| | `45-79` | 4/4 | 4/4 | 0 |

### R5 Test (`eval/router/long.jsonl`, `--split test`, n=105)

| Category | Metric / Group | Baseline (`origin/main`, fp32 ONNX) | Card-376 (fp32 ONNX) | Delta |
|---|---|---|---|---|
| **Overall** | Right intent | **91/105** (86.7%) | **98/105** (93.3%) | **+7** |
| | Tool on no-tool (`over_call`) | 10/64 | **6/64** | **-4** |
| | Request with no tool (`missed`) | 0/41 | **0/41** | 0 |
| | `save_note` on no-tool (`save_on_none`) | 6/64 | **3/64** | **-3** |
| **Intent** | `ACTION` | 5/7 | **6/7** | +1 |
| | `NONE` | 54/64 | **58/64** | **+4** |
| | `SAVE` | 21/22 | **22/22** | +1 |
| | `SAVE+ACTION` | 11/12 | **12/12** | +1 |
| **Kind** | `action-calendar` | 2/2 | 2/2 | 0 |
| | `action-email` | 2/4 | **4/4** | +2 |
| | `action-nav` | 1/1 | 0/1 | -1 |
| | `brainstorm` | 7/7 | 7/7 | 0 |
| | `chat` | 7/9 | 7/9 | 0 |
| | `knowledge` | 10/10 | 10/10 | 0 |
| | `memory-talk` | 8/9 | 7/9 | -1 |
| | `multi` | 11/12 | **12/12** | +1 |
| | `recall` | 6/6 | 6/6 | 0 |
| | `save-end` | 5/5 | 5/5 | 0 |
| | `save-indirect` | 6/6 | 6/6 | 0 |
| | `save-middle` | 5/6 | **6/6** | +1 |
| | `save-start` | 5/5 | 5/5 | 0 |
| | `story` | 7/7 | 7/7 | 0 |
| | `unsupported` | 3/10 | **8/10** | **+5** |
| | `vent` | 6/6 | 6/6 | 0 |
| **Style** | `clean` | 43/50 | **49/50** | **+6** |
| | `ramble` | 15/18 | 15/18 | 0 |
| | `stt` | 33/37 | **34/37** | +1 |
| **Words** | `45-79` | 40/46 | **44/46** | **+4** |
| | `80-119` | 29/35 | **33/35** | **+4** |
| | `120+` | 22/24 | 21/24 | -1 |

### Held-out Dev, Full `action-nav`, Fixtures, and Latency (fp32 ONNX)

| Check | Baseline (`origin/main`, fp32 ONNX) | Card-376 (fp32 ONNX) |
|---|---|---|
| R1 dev (`heldout.jsonl`, n=297) | 272/297 (`nav` 18/22, `miss` 15/164, `oc` 3/133) | **287/297** (`nav` **21/22**, `miss` 5/164, `oc` 1/133) |
| R5 dev (`long.jsonl`, n=105) | 84/105 (`miss` 5/49, `oc` 11/56, `son` 8/56) | **100/105** (`miss` **2/49**, `oc` **3/56**, `son` **3/56**) |
| R1 all (`heldout.jsonl`, n=601) | 556/601 (`action-nav` 31/39) | **579/601** (`action-nav` **35/39**) |
| `tool-eval.json` / `tool-eval-holdout.json` | 48/48, 24/24 | **48/48, 24/24** |
| Mac 1-thread ONNX latency R1 test (best of 3) | median 6.70 ms, p90 23.72 ms, max 44.81 ms | median **6.61 ms**, p90 **34.14 ms**, max **49.81 ms** |
| Mac 1-thread ONNX latency R5 test (best of 3) | median 72.63 ms, p90 119.60 ms, max 133.18 ms | median **84.36 ms**, p90 **130.64 ms**, max **151.68 ms** |
| `embed_router.py score` fixture latency | — | median **6.2 ms**, max **23.2 ms** |

> **Latency note:** R5 Mac latency rose ~12 ms at median (72.6 ms -> 84.4 ms, p90 119.6 ms -> 130.6 ms, max 133.2 ms -> 151.7 ms; Pixel on-device latency not measured) because of the 26-word sliding-window chunking (`chunk_words` / `chunkWords`).

### Known Per-Category Regressions (fp32 ONNX vs `origin/main`)

- R1 `multi` (`SAVE+ACTION`): `28/29 -> 26/29`
- R5 `action-nav`: `1/1 -> 0/1`
- R5 `memory-talk`: `8/9 -> 7/9`
- R5 `120+` words: `22/24 -> 21/24`

---

## Per-Approach Experiment Log (Including Failures)

Approaches 1–5 below were iterated on the pre-revert int8 LiteRT-LM runtime (selected using **dev**, scored on **held-out test**); the final row shows the post-rebase **fp32 ONNX** runtime that ships after `origin/main` reverted card-369. `nav` in `dev` is `/22`; `nav` in `TEST` is `/17` (`all /39`).

| Approach & Run | Dev R1 | Dev `nav` | Dev R5 (`miss`, `oc`) | Test R1 (`oc`, `miss`) | Test `nav` (`all`) | Test R5 (`miss`, `oc`, `son`) | Fixtures | Notes |
|---|---|---|---|---|---|---|---|---|
| **Baseline (pre-revert int8)** | 274/297 | 19/22 | 85/105 (5/49, 10/56) | 284/304 (4, 10) | 13/17 (32/39) | 92/105 (0/41, 8/64, 4) | 48/48, 24/24 | Pre-revert `46471d6` (int8) |
| **1A: +208 examples + head refit** | 284/297 | 21/22 | 92/105 (6/49, 5/56) | 286/304 (5, 8) | 14/17 (35/39) | 93/105 (1/41, 7/64, 2) | 47/48, 23/24 | Fail on fixtures (`save-wifi`, `ho-pancake-directions`) |
| **1B: +43 examples + head refit** | 284/297 | 21/22 | 91/105 (6/49, 5/56) | 285/304 (5, 9) | 14/17 (35/39) | 95/105 (1/41, 7/64, 2) | 48/48, 24/24 | Committed (`661463e`) |
| **1B + `NONE`-seg aug (head)** | 286/297 | 21/22 | 93/105 (6/49, 4/56) | 285/304 (5, 8) | 14/17 (35/39) | 95/105 (1/41, 6/64, 2) | 48/48, 24/24 | Cuts over-calls |
| **2A: `head_words=0` (frozen enc)** | 288/297 | 21/22 | 87/105 (2/49, 12/56) | 287/304 (2, 12) | 14/17 (35/39) | 89/105 (0/41, 12/64, 10) | 46/48, 24/24 | Fails R5 & fixtures |
| **2A: `head_words=2`** | 288/297 | 21/22 | 89/105 (4/49, 8/56) | 288/304 (5, 7) | 14/17 (35/39) | 88/105 (0/41, 12/64, 7) | 48/48, 23/24 | Fails R5 & holdout fixture |
| **2A: `head_words=4`** | 285/297 | 21/22 | 86/105 (6/49, 8/56) | 287/304 (4, 8) | 14/17 (35/39) | 90/105 (0/41, 7/64, 4) | 48/48, 24/24 | Regresses R5 |
| **2A: `l2=0.003`** | 284/297 | 21/22 | 91/105 (6/49, 5/56) | 287/304 (5, 7) | 14/17 (35/39) | 95/105 (1/41, 7/64, 2) | 48/48, 24/24 | +2 R1 test over 1B |
| **2A: `l2=0.03` / `l2=0.05` / `st=600`** | 281–286 | 21/22 | 89–90/105 | 284–288/304 | 14/17 (35/39) | 91–93/105 | 48/48, 24/24 | No gain over `l2=0.003` |
| **2A: `none_cost` 1.5/2.5/3.0 & class wts** | 284–286 | 21/22 | 81–91/105 | 284–285/304 | 14/17 (35/39) | 89–95/105 | 48/48, 24/24 | `NONE` weight 1.5 hurt R5 dev (`81/105`) |
| **2B: `hidden=128` (1-layer, frozen enc)** | 286–287 | 21/22 | 88–91/105 | 284–286/304 | 14/17 (35/39) | 91–93/105 | 48/48, 24/24 | No gain on frozen encoder |
| **2C: `hidden=128+64` (2-layer) + aug** | 286/297 | 21/22 | 93/105 (6/49, 4/56) | 285/304 (4, 9) | 14/17 (35/39) | 98/105 (1/41, 4/64, 2) | 48/48, 24/24 | Good R5 test, still 6/49 dev miss |
| **3A: `EXPANDED_SEGMENT` (frozen enc)** | 288/297 | 21/22 | 96/105 (0/49, 5/56) | 285/304 (5, 9) | 14/17 (35/39) | 95/105 (1/41, 7/64, 2) | 48/48, 24/24 | Eliminates dev STT misses |
| **3B: chunk `24/30/36` (frozen enc)** | 284–285 | 21/22 | 89–96/105 | 282–286/304 | 14/17 (35/39) | 91–95/105 (oc 7–11) | 48/48, 24/24 | Chunking hurts old enc (`oc` up) |
| **3C: `skip_whole > 60/80` (frozen enc)** | 284/297 | 21/22 | 90–91/105 | 285/304 (5, 9) | 14/17 (35/39) | 96/105 (1/41, 6/64, 2) | 48/48, 24/24 | Small R5 gain only |
| **3ABC: combined seg+chunk+sw60 (frozen)** | 288–291 | 21/22 | 94–96/105 | 282–286/304 | 14/17 (35/39) | 89–93/105 | 48/48, 24/24 | Plateau on frozen encoder |
| **4A: FT stock MiniLM (`3e-4, 4ep`), std** | 281/297 | 21/22 | 91/105 (12/49, 1/56) | 293/304 (3, 3) | 16/17 (37/39) | 85/105 (9/41, 4/64, 1) | 48/48, 24/24 | Fail R5: long `NONE` caused length bias |
| **4A + `expseg + chunk24`** | 285/297 | 21/22 | 100/105 (1/49, 1/56) | 290/304 (4, 3) | 16/17 (37/39) | 93/105 (1/41, 6/64, 2) | 48/48, 24/24 | Chunking recovers from length bias |
| **4B: FT debiased (`split-long-none`, `3e-4`), std** | 284/297 | 20/22 | 93/105 (9/49, 2/56) | 294/304 (1, 6) | 14/17 (34/39) | 92/105 (5/41, 4/64, 3) | 48/48, 24/24 | Needs `expseg` + `l2=0.003` |
| **4B: FT debiased (`2e-4`), `expseg`** | 287/297 | 21/22 | 97/105 (2/49, 2/56) | 288/304 (4, 7) | 16/17 (37/39) | 92/105 (1/41, 4/64, 1) | 48/48, 24/24 | Weaker than `3e-4` |
| **4C: Continued FT (`5e-5, 3ep`), `expseg+aug`** | 289/297 | 22/22 | 99/105 (0/49, 3/56) | 289/304 (4, 8) | 14/17 (36/39) | 96/105 (1/41, 4/64, 2) | 48/48, 24/24 | Strong R5, lower R1/nav than 4B |
| **5: `4B (3e-4) + l2=0.003 + expseg`** | 289/297 | 21/22 | 98/105 (4/49, 3/56) | 295/304 (3, 4) | 16/17 (37/39) | 95/105 (2/41, 4/64, 2) | 48/48, 24/24 | 2/41 R5 test misses (unsplit STT) |
| **5: `4B (3e-4) + h128 + l2=0.003 + expseg`** | 288/297 | 21/22 | 98/105 (4/49, 2/56) | 295/304 (2, 4) | 16/17 (37/39) | 96/105 (2/41, 4/64, 2) | 48/48, 24/24 | Still 2/41 R5 test misses |
| **5: `4B (3e-4) + l2=0.003 + expseg + c24`** | 291/297 | 21/22 | 99/105 (1/49, 4/56) | 294/304 (3, 4) | 16/17 (37/39) | 95/105 (0/41, 7/64, 3) | 48/48, 24/24 | Close runner-up |
| **5: `4B (3e-4) + l2=0.003 + expseg + c26` (int8)** | 291/297 | 21/22 | 100/105 (1/49, 4/56) | 295/304 (3, 3) | 16/17 (37/39) | 97/105 (0/41, 6/64, 3) | 48/48, 24/24 | Pre-rebase int8 winner |
| **5: `4B (3e-4) + l2=0.003 + expseg + c28`** | 288/297 | 20/22 | 98/105 (1/49, 4/56) | 295/304 (3, 3) | 16/17 (36/39) | 98/105 (0/41, 4/64, 2) | 48/48, 24/24 | Lower dev (`98/105`, `288/297`) and `nav 36/39` |
| **5: `4C + h128+64 + expseg + aug`** | 290/297 | 22/22 | 100/105 (0/49, 3/56) | 288/304 (4, 8) | 14/17 (36/39) | 97/105 (1/41, 4/64, 2) | 48/48, 24/24 | 2-layer head adds complexity, lower R1 |
| **Baseline (`origin/main`, fp32 ONNX)** | 272/297 | 18/22 | 84/105 (5/49, 11/56) | 284/304 (4, 10) | 13/17 (31/39) | 91/105 (0/41, 10/64, 6) | 48/48, 24/24 | `origin/main` (`e2ebaaf`) |
| **Shipped (`4B (3e-4) + l2=0.003 + expseg + c26`, fp32 ONNX)** | **287/297** | **21/22** | **100/105 (2/49, 3/56)** | **292/304 (2, 5)** | **14/17 (35/39)** | **98/105 (0/41, 6/64, 3)** | **48/48, 24/24** | **Post-rebase fp32 ONNX shipped** |

---

## Shipped Asset Sizes & Format

| Asset | Before (`origin/main`) | After (card-376) | Delta |
|---|---|---|---|
| `core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx` | 90,419,576 B (fp32 ONNX) | 90,399,664 B (fp32 ONNX) | -19,912 B |
| `core/src/androidMain/assets/router/embed-all-MiniLM-L6-v2-router-mlp.json` | 254,416 B (64-unit 1-layer MLP) | 252,983 B (64-unit 1-layer MLP) | -1,433 B |
| Total shipped router asset change | — | — | **-21,345 B (-20.8 KB)** |

---

## Reproduction Commands

```bash
# Train debiased encoder (torch venv; --thresholds 1.7,2.6 skips 5-fold encoder CV
# and does not affect model.onnx weights; the next step refits the shipped head)
/Users/nick/models/router-ft/.venv/bin/python scripts/eval/finetune_router.py train \
  --lr 3e-4 --epochs 4 --split-long-none --thresholds 1.7,2.6 \
  --out ~/models/card-376/ft_4b_3e4 --name all-MiniLM-L6-v2-router

# Refit 64-unit MLP head (l2=0.003, 5-fold OOF thresholds SAVE=1.7, ACTION=2.6) on fp32 ONNX & export parity (eval venv)
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_experiment.py sweep \
  --model-dir ~/models/card-376/ft_4b_3e4 --model-file model.onnx \
  --head-words 3 --l2 0.003 --hidden 64 --steps 300 --none-cost 2.0 \
  --save-config eval/router/embed-all-MiniLM-L6-v2-router-mlp.json
cp eval/router/embed-all-MiniLM-L6-v2-router-mlp.json core/src/androidMain/assets/router/embed-all-MiniLM-L6-v2-router-mlp.json
cp ~/models/card-376/ft_4b_3e4/model.onnx core/src/androidMain/assets/router/all-MiniLM-L6-v2-router.onnx
/Users/nick/git/offwire/.venv/bin/python scripts/eval/export_router_parity.py \
  --model-dir ~/models/card-376/ft_4b_3e4 --model-file model.onnx --scorer mlp

# Final evals against the shipped fp32 ONNX model
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --split test --setups embed_mlp --model-dir ~/models/card-376/ft_4b_3e4
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --file eval/router/long.jsonl --split test --setups embed_mlp --model-dir ~/models/card-376/ft_4b_3e4
/Users/nick/git/offwire/.venv/bin/python scripts/eval/router_heldout.py --split all --setups embed_mlp --model-dir ~/models/card-376/ft_4b_3e4
/Users/nick/git/offwire/.venv/bin/python scripts/eval/embed_router.py score --model-dir ~/models/card-376/ft_4b_3e4
```
