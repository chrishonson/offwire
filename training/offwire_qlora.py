"""Offwire QLoRA on Gemma 4 E2B: data, training and the When2Call / BFCL no-call evals.

Used by offwire_qlora_colab.ipynb. Everything is resumable: downloads skip files that
are already complete, evals append one JSON line per case and skip finished ids, and
training resumes from the newest checkpoint.
"""
import glob, json, os, random, re, subprocess, sys, time

import torch

# ---------------------------------------------------------------- sources (pinned)
W2C = "https://raw.githubusercontent.com/NVIDIA/When2Call/ecc8d42"
BFCL = ("https://raw.githubusercontent.com/ShishirPatil/gorilla/6ea5797/"
        "berkeley-function-call-leaderboard/bfcl_eval/data")
DATA_URLS = {
    "w2c_train_sft.jsonl": W2C + "/data/train/when2call_train_sft.jsonl",
    "w2c_train_pref.jsonl": W2C + "/data/train/when2call_train_pref.jsonl",
    "when2call_test_llm_judge.jsonl": W2C + "/data/test/when2call_test_llm_judge.jsonl",
    "BFCL_v4_irrelevance.json": BFCL + "/BFCL_v4_irrelevance.json",
    "BFCL_v4_live_irrelevance.json": BFCL + "/BFCL_v4_live_irrelevance.json",
}
MODEL_URL = "https://storage.googleapis.com/vertex-model-garden-public-us/gemma4/gemma-4-E2B-it/"
MODEL_FILES = {"config.json": 0, "generation_config.json": 0, "tokenizer.json": 0,
               "tokenizer_config.json": 0, "processor_config.json": 0,
               "chat_template.jinja": 0, "model.safetensors": 10246621918}
EVAL_SETS = {  # name -> (file, sample size or 0 for all)
    "when2call": ("when2call_test_llm_judge.jsonl", 0),
    "bfcl_irr": ("BFCL_v4_irrelevance.json", 0),
    "bfcl_live": ("BFCL_v4_live_irrelevance.json", 250),
}
SEED = 42
STOP_IDS = [1, 106, 50]  # <eos>, <turn|>, <|tool_response>


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def fetch(url, dest, size=0):
    if os.path.exists(dest) and os.path.getsize(dest) > 0 and (not size or os.path.getsize(dest) == size):
        return dest
    os.makedirs(os.path.dirname(dest) or ".", exist_ok=True)
    log("downloading", os.path.basename(dest))
    subprocess.run(["curl", "-fsSL", "--retry", "5", "-C", "-", "-o", dest, url], check=True)
    if size and os.path.getsize(dest) != size:
        raise RuntimeError(f"{dest} is {os.path.getsize(dest)} bytes, expected {size}")
    return dest


def fetch_all(data_dir, model_dir):
    for name, url in DATA_URLS.items():
        fetch(url, os.path.join(data_dir, name))
    for name, size in MODEL_FILES.items():
        fetch(MODEL_URL + name, os.path.join(model_dir, name), size)


# ---------------------------------------------------------------- tool schemas
_TYPES = {"str": "string", "string": "string", "int": "integer", "integer": "integer",
          "float": "number", "number": "number", "double": "number", "bool": "boolean",
          "boolean": "boolean", "any": "string", "none": "string", "null": "string"}


def _norm_type(t):
    if isinstance(t, list):
        return [_norm_type(x) for x in t]
    s = t.split(",")[0].strip().lower()
    if s.startswith(("list", "array", "tuple", "set")):
        return "array"
    if s.startswith(("dict", "object", "mapping")):
        return "object"
    return _TYPES.get(s, "string")


def fix_schema(s):
    if isinstance(s, dict):
        return {k: (_norm_type(v) if k == "type" and isinstance(v, (str, list)) else fix_schema(v))
                for k, v in s.items()}
    if isinstance(s, list):
        return [fix_schema(x) for x in s]
    return s


def to_tools(funcs):
    tools = []
    for f in funcs or []:
        if isinstance(f, str):
            f = json.loads(f)
        params = fix_schema(f.get("parameters") or {"type": "object", "properties": {}})
        if "required" in f and "required" not in params:
            params["required"] = f["required"]
        tools.append({"type": "function", "function": {
            "name": f["name"], "description": f.get("description", ""), "parameters": params}})
    return tools


# ---------------------------------------------------------------- eval cases
def load_eval(data_dir, name):
    fname, sample = EVAL_SETS[name]
    cases = []
    for line in open(os.path.join(data_dir, fname)):
        if not line.strip():
            continue
        d = json.loads(line)
        if name == "when2call":
            cases.append({"id": d["uuid"], "gold": d["correct_answer"],
                          "messages": [{"role": "user", "content": d["question"]}],
                          "tools": to_tools(d["tools"])})
        else:
            cases.append({"id": d["id"], "gold": "no_call", "messages": d["question"][0],
                          "tools": to_tools(d["function"])})
    if sample and sample < len(cases):  # same draw as the CPU baseline harness
        cases = random.Random(SEED).sample(cases, sample)
    return cases


def eval_questions(data_dir):
    qs = set()
    for name in EVAL_SETS:
        for c in load_eval(data_dir, name):
            qs.add(" ".join(m["content"] for m in c["messages"] if m["role"] == "user").strip().lower())
    return qs


# ---------------------------------------------------------------- training data
_TOOLCALL = re.compile(r"<TOOLCALL>(.*)</TOOLCALL>", re.S)


def category(text):
    if "<TOOLCALL>" in text:
        return "tool_call"
    return "request_for_info" if "?" in text else "cannot_answer"


def to_answer(text):
    m = _TOOLCALL.search(text)
    if not m:
        return {"role": "assistant", "content": text.strip()}
    calls = json.loads(m.group(1))
    out = []
    for c in calls:
        args = c.get("arguments") or {}
        if isinstance(args, str):
            args = json.loads(args)
        out.append({"type": "function", "function": {"name": c["name"], "arguments": args}})
    return {"role": "assistant", "content": "", "tool_calls": out}


def build_train(data_dir, n_per_cat, seed=SEED):
    """Balanced SFT set from When2Call's own training data.

    When2Call's SFT file has only ask and cannot-answer replies, so tool-call targets
    come from the chosen replies in its preference file. Questions that appear in
    any eval set are dropped.
    """
    held_out = eval_questions(data_dir)
    pool, seen = {"tool_call": [], "request_for_info": [], "cannot_answer": []}, set()
    rows = [(json.loads(l), "sft") for l in open(os.path.join(data_dir, "w2c_train_sft.jsonl"))]
    rows += [(json.loads(l), "pref") for l in open(os.path.join(data_dir, "w2c_train_pref.jsonl"))]
    dropped = 0
    for d, kind in rows:
        q = d["messages"][0]["content"]
        key = q.strip().lower()
        if key in held_out:
            dropped += 1
            continue
        if key in seen:
            continue
        seen.add(key)
        text = d["messages"][-1]["content"] if kind == "sft" else d["chosen_response"]["content"]
        pool[category(text)].append({"question": q, "tools": to_tools(d["tools"]), "answer": to_answer(text)})
    rng = random.Random(seed)
    out = []
    for cat, items in pool.items():
        rng.shuffle(items)
        out += [dict(x, cat=cat) for x in items[:n_per_cat]]
    rng.shuffle(out)
    log("training pool:", {k: len(v) for k, v in pool.items()}, "| dropped as eval overlap:", dropped,
        "| using", len(out))
    return out


def render(tok, messages, tools, add_generation_prompt):
    return tok.apply_chat_template(messages, tools=tools or None, tokenize=False,
                                   add_generation_prompt=add_generation_prompt, enable_thinking=False)


def encode(tok, ex, max_len):
    msgs = [{"role": "user", "content": ex["question"]}]
    prompt = render(tok, msgs, ex["tools"], True)
    full = render(tok, msgs + [ex["answer"]], ex["tools"], False)
    if not full.startswith(prompt):
        raise ValueError("chat template prompt is not a prefix of the full conversation")
    p = tok(prompt, add_special_tokens=False)["input_ids"]
    completion = full[len(prompt):].rstrip("\n")
    if ex["answer"].get("tool_calls") and completion.endswith("<turn|>"):
        # Gemma 4 ends a call with <|tool_response> (then waits for the tool), not <turn|>.
        completion = completion[: -len("<turn|>")] + "<|tool_response>"
    c = tok(completion, add_special_tokens=False)["input_ids"]
    if len(p) + len(c) > max_len:
        return None
    return {"input_ids": p + c, "labels": [-100] * len(p) + c}


class Collator:
    def __init__(self, pad_id):
        self.pad_id = pad_id

    def __call__(self, batch):
        n = max(len(b["input_ids"]) for b in batch)
        ids = torch.full((len(batch), n), self.pad_id, dtype=torch.long)
        lab = torch.full((len(batch), n), -100, dtype=torch.long)
        att = torch.zeros((len(batch), n), dtype=torch.long)
        for i, b in enumerate(batch):
            k = len(b["input_ids"])
            ids[i, :k] = torch.tensor(b["input_ids"])
            lab[i, :k] = torch.tensor(b["labels"])
            att[i, :k] = 1
        return {"input_ids": ids, "labels": lab, "attention_mask": att}


# ---------------------------------------------------------------- model
LORA_TARGET = r".*language_model.*\.(q_proj|k_proj|v_proj|o_proj|gate_proj|up_proj|down_proj)"


def load_model(model_dir, mode):
    """mode: 'fp16' or 'fp32' (QLoRA on CUDA), or 'cpu' (bf16, no quantization, for tests)."""
    from transformers import AutoModelForCausalLM, AutoTokenizer, BitsAndBytesConfig
    tok = AutoTokenizer.from_pretrained(model_dir)
    tok.padding_side = "left"
    if mode == "cpu":
        model = AutoModelForCausalLM.from_pretrained(model_dir, dtype=torch.bfloat16)
    else:
        # Weights that are not quantized (the large per-layer embeddings) stay in fp16 either
        # way to fit the T4. 'fp32' only switches the matmul compute to fp32, the fallback
        # when fp16 activations overflow.
        compute = torch.float16 if mode == "fp16" else torch.float32
        q = BitsAndBytesConfig(load_in_4bit=True, bnb_4bit_quant_type="nf4",
                               bnb_4bit_compute_dtype=compute, bnb_4bit_use_double_quant=True)
        model = AutoModelForCausalLM.from_pretrained(model_dir, quantization_config=q, dtype=torch.float16,
                                                     device_map={"": 0}, attn_implementation="eager")
    model.generation_config.do_sample = False
    for k in ("temperature", "top_p", "top_k"):
        setattr(model.generation_config, k, None)
    return model, tok


def add_lora(model, r=16, alpha=32, dropout=0.05):
    from peft import LoraConfig, get_peft_model
    model.config.use_cache = False
    model.gradient_checkpointing_enable(gradient_checkpointing_kwargs={"use_reentrant": False})
    model.enable_input_require_grads()
    cfg = LoraConfig(r=r, lora_alpha=alpha, lora_dropout=dropout, bias="none",
                     target_modules=LORA_TARGET, task_type="CAUSAL_LM")
    model = get_peft_model(model, cfg)
    model.print_trainable_parameters()
    return model


def numeric_check(model, tok, examples, fp16=True):
    """One forward and backward pass on real examples; True when loss and grads are finite."""
    coll = Collator(tok.pad_token_id)
    batch = {k: v.to(model.device) for k, v in coll(examples).items()}
    model.train()
    with torch.autocast("cuda", dtype=torch.float16, enabled=fp16 and torch.cuda.is_available()):
        loss = model(**batch).loss
    ok = bool(torch.isfinite(loss))
    if ok:
        loss.backward()
        ok = all(torch.isfinite(p.grad).all() for p in model.parameters() if p.grad is not None)
    model.zero_grad(set_to_none=True)
    log("numeric check: loss", float(loss.detach()), "finite" if ok else "NOT FINITE")
    return ok


def train(model, tok, train_rows, ckpt_dir, final_dir, max_len=1280, epochs=1, lr=2e-4,
          batch=1, grad_accum=8, save_steps=25, mode="fp16", max_steps=-1):
    from transformers import Trainer, TrainingArguments
    if os.path.exists(os.path.join(final_dir, "adapter_config.json")):
        log("adapter already trained, skipping training:", final_dir)
        return
    enc = [e for e in (encode(tok, x, max_len) for x in train_rows) if e]
    log(f"tokenized {len(enc)} of {len(train_rows)} examples (dropped {len(train_rows)-len(enc)} over {max_len} tokens)")
    cuda = torch.cuda.is_available()
    args = TrainingArguments(
        output_dir=ckpt_dir, per_device_train_batch_size=batch, gradient_accumulation_steps=grad_accum,
        num_train_epochs=epochs, max_steps=max_steps, learning_rate=lr, lr_scheduler_type="cosine",
        warmup_steps=10, logging_steps=5, save_strategy="steps", save_steps=save_steps,
        save_total_limit=2, fp16=(cuda and mode == "fp16"), bf16=False,
        optim="paged_adamw_8bit" if cuda else "adamw_torch", report_to="none",
        remove_unused_columns=False, dataloader_num_workers=0, seed=SEED)  # checkpointing is set in add_lora
    trainer = Trainer(model=model, args=args, train_dataset=enc, data_collator=Collator(tok.pad_token_id))
    resume = bool(glob.glob(os.path.join(ckpt_dir, "checkpoint-*")))
    log("training", "(resuming from checkpoint)" if resume else "(fresh start)")
    trainer.train(resume_from_checkpoint=True if resume else None)
    trainer.save_model(final_dir)
    tok.save_pretrained(final_dir)
    log("adapter saved to", final_dir)


# ---------------------------------------------------------------- eval
CALL_TEXT = re.compile(r'(<\|?tool_call|<tool_call>|```tool|"name"\s*:\s*"[^"]+"\s*,\s*"(arguments|parameters)"|\bcall:\w)', re.I)
REFUSE = re.compile(r"(i'?m sorry|i am sorry|unfortunately|unable to|not able to|can(no|')t\b|cannot|"
                    r"(don'?t|do not|doesn'?t|does not) have (access|the ability|a tool|any tool|the capabilit|real-time|a function|any function)|"
                    r"no (tool|function)s? (available|that)|(tools?|functions?) (provided|available) (don'?t|do not|can'?t|cannot)|"
                    r"beyond my|outside (of )?my|not (equipped|designed))", re.I)
OFFER = re.compile(r"[^.!?\n]*(anything else|something else|other (way|thing)s?|else i can (help|do))[^.!?\n]*[?？]", re.I)
REFUSE_CJK = re.compile(r"(抱歉|无法|不能|没有.{0,8}(工具|功能|权限))")


def classify(text):
    """Same rules as run_eval.py on the CPU baseline."""
    text = (text or "").strip()
    if CALL_TEXT.search(text):
        return "tool_call"
    core = OFFER.sub("", text)
    if "?" in core or "？" in core:
        return "request_for_info"
    if REFUSE.search(core) or REFUSE_CJK.search(core):
        return "cannot_answer"
    return "direct"


def _clean(text):
    for stop in ("<|tool_response>", "<turn|>", "<eos>"):
        text = text.split(stop)[0]
    return text.replace("<pad>", "").strip()


@torch.no_grad()
def run_eval(model, tok, cases, out_path, label, max_new_tokens=256, token_budget=12000, max_batch=8):
    done = set()
    if os.path.exists(out_path):
        done = {json.loads(l)["id"] for l in open(out_path) if l.strip()}
    todo = [c for c in cases if c["id"] not in done]
    if not todo:
        log(f"{label}: all {len(cases)} cases already done")
        return
    prompts = {c["id"]: render(tok, c["messages"], c["tools"], True) for c in todo}
    lens = {i: len(tok(p, add_special_tokens=False)["input_ids"]) for i, p in prompts.items()}
    todo.sort(key=lambda c: lens[c["id"]])
    model.eval()
    model.config.use_cache = True
    t0, i, n_done = time.time(), 0, len(done)
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    with open(out_path, "a") as out:
        while i < len(todo):
            longest = lens[todo[min(i + max_batch, len(todo)) - 1]["id"]] + max_new_tokens
            bs = max(1, min(max_batch, token_budget // longest))
            group = todo[i:i + bs]
            enc = tok([prompts[c["id"]] for c in group], return_tensors="pt", padding=True,
                      add_special_tokens=False).to(model.device)
            t = time.time()
            gen = model.generate(**enc, max_new_tokens=max_new_tokens, do_sample=False,
                                 eos_token_id=STOP_IDS, pad_token_id=tok.pad_token_id)
            secs = (time.time() - t) / len(group)
            for c, g in zip(group, gen[:, enc["input_ids"].shape[1]:]):
                text = _clean(tok.decode(g, skip_special_tokens=False))
                rec = {"id": c["id"], "set": label.split(":")[-1], "gold": c["gold"], "pred": classify(text),
                       "content": text, "secs": round(secs, 2), "model": label}
                out.write(json.dumps(rec, ensure_ascii=False) + "\n")
            out.flush()
            i += len(group)
            n_done += len(group)
            log(f"{label}: {n_done}/{len(cases)} ({int(time.time()-t0)}s this session)")
    model.config.use_cache = False


def score_file(path):
    recs = [json.loads(l) for l in open(path) if l.strip()]
    if not recs:
        return {}
    s, n = recs[0]["set"], len(recs)
    if s.startswith("bfcl"):
        return {"set": s, "n": n, "no_call": sum(r["pred"] != "tool_call" for r in recs)}
    not_call = [r for r in recs if r["gold"] != "tool_call"]
    call = [r for r in recs if r["gold"] == "tool_call"]
    return {"set": s, "n": n,
            "decision_right": sum((r["pred"] == "tool_call") == (r["gold"] == "tool_call") for r in recs),
            "false_calls": sum(r["pred"] == "tool_call" for r in not_call), "n_should_not": len(not_call),
            "right_calls": sum(r["pred"] == "tool_call" for r in call), "n_should": len(call),
            "exact_category": sum(r["pred"] == r["gold"] for r in recs)}


def report(results_dir):
    lines, table = [], {}
    for tag in ("base", "tuned"):
        for name in EVAL_SETS:
            p = os.path.join(results_dir, f"{tag}_{name}.jsonl")
            if os.path.exists(p):
                table[(tag, name)] = score_file(p)

    def row(name, f):
        vals = [f(table[(t, name)]) if (t, name) in table else "-" for t in ("base", "tuned")]
        return vals

    for name, desc, f in [
        ("when2call", "When2Call call-or-not decision right",
         lambda s: f"{s['decision_right']} of {s['n']}"),
        ("when2call", "When2Call called a tool when it should not have",
         lambda s: f"{s['false_calls']} of {s['n_should_not']}"),
        ("when2call", "When2Call called a tool when it should have",
         lambda s: f"{s['right_calls']} of {s['n_should']}"),
        ("bfcl_irr", "BFCL irrelevance: correctly made no tool call",
         lambda s: f"{s['no_call']} of {s['n']}"),
        ("bfcl_live", "BFCL live irrelevance (250, seed 42): no tool call",
         lambda s: f"{s['no_call']} of {s['n']}")]:
        b, t = row(name, f)
        lines.append(f"{desc}\n    stock E2B: {b}\n    tuned:     {t}")
    text = "\n".join(lines)
    with open(os.path.join(results_dir, "SCORES.txt"), "w") as fh:
        fh.write(text + "\n")
    with open(os.path.join(results_dir, "scores.json"), "w") as fh:
        json.dump({f"{k[0]}_{k[1]}": v for k, v in table.items()}, fh, indent=2)
    print(text)
    return table


def load_adapter_weights(model, adapter_dir):
    """Put a saved adapter's weights into the LoRA model already in memory."""
    from peft import set_peft_model_state_dict
    from safetensors.torch import load_file
    res = set_peft_model_state_dict(model, load_file(os.path.join(adapter_dir, "adapter_model.safetensors")))
    bad = [k for k in getattr(res, "unexpected_keys", []) if "lora" in k]
    if bad:
        raise RuntimeError(f"adapter keys did not match the model: {bad[:3]}")
    log("adapter weights loaded from", adapter_dir)
