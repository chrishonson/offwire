# E2B LoRA on the Mac, 2026-11-29

LoRA on Gemma 4 E2B, trained on When2Call to decide better when to call a tool. Run on an M1 Max (64 GB) with PyTorch MPS instead of Colab.

Result: the tuned model makes fewer false tool calls but also misses more real ones. It is not an app change. The app does not load adapters, and no release eval was run.

## Scores

Greedy decoding, the same cases and scorer as the notebook. Stock is bf16 E2B on this Mac.

| Eval | Measure | Stock | Tuned |
|---|---|---|---|
| When2Call, 300 | Call-or-not decision right | 244 | 249 |
| | Called a tool when it should not have, of 200 | 38 | 25 |
| | Called a tool when it should have, of 100 | 82 | 74 |
| | Exact category | 188 | 224 |
| BFCL irrelevance, 240 | No tool call | 199 | 212 |
| BFCL live irrelevance, 250 (seed 42) | No tool call | 226 | 225 |

The stock row matches the earlier Q4_K_M CPU baseline within a few cases (241, 38, 79, 204, 219), so bf16 on MPS is a fair stand-in for it.

Missing 8 more of 100 real calls is the cost of 13 fewer false calls of 200. Offwire's router already keeps tools off most no-tool turns (R2 and R3 show 0 over-calls at v0.5.0), so the false-call gain matters less in the app than the missed calls do.

## Recipe

`code/offwire_qlora_colab.py` is the notebook's harness, unchanged. `code/offwire_lora_mps.py` runs it on MPS. `code/run_all.sh` runs baseline, train and tuned in order.

- 2,400 When2Call rows, 800 per category, none overlapping the eval questions. 2,393 fit under 1,280 tokens.
- LoRA r16, alpha 32, on the language model's attention and MLP projections. lr 2e-4 cosine, 10 warmup steps, 1 epoch, batch 1, grad accum 8, 300 steps.
- bf16 base weights, not 4-bit, because bitsandbytes does not run on MPS. So this is LoRA, not QLoRA. Adapter weights fp32, plain AdamW.
- torch 2.15.0, transformers 5.24.1, peft 0.22.0, accelerate 1.16.0.

## Run

| Step | Time |
|---|---|
| Stock evals | 29 min |
| Training, 300 steps | 2 h 21 min |
| Tuned evals | 11 min |

Loss went from 2.30 at step 5 to about 0.3 by the end, with no non-finite values (`loss.jsonl`). The full log is `run_all.log`.

## Files

- `results/{base,tuned}_{when2call,bfcl_irr,bfcl_live}.jsonl`: every case with the model's output and score.
- `results/scores.json`, `results/SCORES.txt`: the totals above.
- The adapter (123 MB) is not committed. It is in `~/models/offwire-qlora/adapter/` on the Mac.
