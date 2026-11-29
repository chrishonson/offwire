"""Offwire LoRA on Gemma 4 E2B, run on an Apple-silicon Mac with PyTorch MPS.

The same recipe as offwire_qlora_colab_phone.ipynb (offwire_qlora_colab.py, unchanged):
the same When2Call training rows (800 per category, eval questions dropped), the same
chat rendering, LoRA r16 / alpha 32 on the language model's attention and MLP projections,
lr 2e-4 cosine, 1 epoch, batch 1 x grad accum 8, max 1280 tokens, and the same greedy evals
and scoring as run_eval.py on the CPU baseline.

Two differences, because bitsandbytes 4-bit does not run on MPS:
  - the base model is loaded in bf16 instead of 4-bit NF4, so this is LoRA, not QLoRA;
  - the LoRA weights are kept in fp32 and the optimizer is plain AdamW.

  python offwire_lora_mps.py baseline|train|tuned|report [--max-steps N] [--limit N]
"""
import argparse
import glob
import json
import math
import os
import sys
import time

import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import offwire_qlora_colab as q  # noqa: E402  the notebook's module, unchanged

ROOT = os.path.expanduser("~/models/offwire-qlora")
DATA, RESULTS, MODEL_DIR = f"{ROOT}/data", f"{ROOT}/results", f"{ROOT}/gemma-4-E2B-it"
CKPT, ADAPTER = f"{ROOT}/checkpoints", f"{ROOT}/adapter"
N_PER_CAT, EPOCHS, LR, LORA_R, LORA_ALPHA, MAX_LEN, GRAD_ACCUM, SAVE_STEPS = 800, 1, 2e-4, 16, 32, 1280, 8, 25
DEVICE = "mps"


def load_model():
    from transformers import AutoModelForCausalLM, AutoTokenizer
    tok = AutoTokenizer.from_pretrained(MODEL_DIR)
    tok.padding_side = "left"
    model = AutoModelForCausalLM.from_pretrained(MODEL_DIR, dtype=torch.bfloat16, attn_implementation="eager")
    model.to(DEVICE)
    model.generation_config.do_sample = False
    for k in ("temperature", "top_p", "top_k"):
        setattr(model.generation_config, k, None)
    return model, tok


class LossLog:
    """Writes every logged loss and stops training if it is not finite or blows up."""

    def __init__(self, path):
        self.path = path

    def callback(self):
        from transformers import TrainerCallback
        path = self.path

        class Cb(TrainerCallback):
            def on_log(self, args, state, control, logs=None, **kw):
                if not logs or "loss" not in logs:
                    return
                rec = {"step": state.global_step, "loss": logs["loss"], "lr": logs.get("learning_rate"),
                       "grad_norm": logs.get("grad_norm"), "time": time.strftime("%H:%M:%S")}
                with open(path, "a") as fh:
                    fh.write(json.dumps(rec) + "\n")
                if not math.isfinite(logs["loss"]) or logs["loss"] > 20:
                    q.log("STOPPING: loss misbehaved", rec)
                    control.should_training_stop = True
        return Cb()


def train(max_steps=-1):
    from transformers import Trainer, TrainingArguments
    if os.path.exists(os.path.join(ADAPTER, "adapter_config.json")):
        q.log("adapter already trained:", ADAPTER)
        return
    model, tok = load_model()
    model = q.add_lora(model, LORA_R, LORA_ALPHA)  # peft keeps the adapter weights in fp32
    rows = q.build_train(DATA, N_PER_CAT)
    enc = [e for e in (q.encode(tok, x, MAX_LEN) for x in rows) if e]
    q.log(f"tokenized {len(enc)} of {len(rows)} examples (dropped {len(rows) - len(enc)} over {MAX_LEN} tokens)")
    probe = enc[:2]
    if not q.numeric_check(model, tok, probe, fp16=False):
        raise SystemExit("loss or gradients are not finite on the first examples")
    args = TrainingArguments(
        output_dir=CKPT, per_device_train_batch_size=1, gradient_accumulation_steps=GRAD_ACCUM,
        num_train_epochs=EPOCHS, max_steps=max_steps, learning_rate=LR, lr_scheduler_type="cosine",
        warmup_steps=10, logging_steps=5, save_strategy="steps", save_steps=SAVE_STEPS, save_total_limit=2,
        bf16=False, fp16=False, optim="adamw_torch", report_to="none", remove_unused_columns=False,
        dataloader_num_workers=0, dataloader_pin_memory=False, seed=q.SEED)
    trainer = Trainer(model=model, args=args, train_dataset=enc, data_collator=q.Collator(tok.pad_token_id),
                      callbacks=[LossLog(f"{ROOT}/loss.jsonl").callback()])
    resume = bool(glob.glob(os.path.join(CKPT, "checkpoint-*")))
    q.log("training", "(resuming)" if resume else "(fresh start)", "| steps per epoch",
          math.ceil(len(enc) / GRAD_ACCUM))
    trainer.train(resume_from_checkpoint=True if resume else None)
    if max_steps > 0:
        q.log("test run done, adapter not saved")
        return
    trainer.save_model(ADAPTER)
    tok.save_pretrained(ADAPTER)
    q.log("adapter saved to", ADAPTER)


def evaluate(tag, limit=0):
    model, tok = load_model()
    if tag == "tuned":
        from peft import PeftModel
        model = PeftModel.from_pretrained(model, ADAPTER).to(DEVICE)
    for name in q.EVAL_SETS:
        cases = q.load_eval(DATA, name)
        if limit:
            cases = cases[:limit]
        q.run_eval(model, tok, cases, f"{RESULTS}/{tag}_{name}.jsonl", f"{tag}:{name}")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("step", choices=["baseline", "train", "tuned", "report"])
    p.add_argument("--max-steps", type=int, default=-1, help="train: stop after N optimizer steps (a test run)")
    p.add_argument("--limit", type=int, default=0, help="eval: only the first N cases of each set (a test run)")
    a = p.parse_args()
    os.makedirs(RESULTS, exist_ok=True)
    if a.step == "baseline":
        evaluate("base", a.limit)
    elif a.step == "train":
        train(a.max_steps)
    elif a.step == "tuned":
        evaluate("tuned", a.limit)
    q.report(RESULTS)


if __name__ == "__main__":
    main()
