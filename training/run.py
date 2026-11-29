#!/usr/bin/env python3
"""Offwire cloud training pipeline: one container, the same stages on Vertex AI and SageMaker.

Stages
  train   download the data and Gemma 4 E2B-it, score stock E2B (or reuse cached scores),
          QLoRA-train, score the tuned adapter, write metrics.json. Resumable: a restarted
          job (Spot preemption) picks up from the newest checkpoint and the finished eval cases.
  gate    compare tuned to stock with the rules in gate.json; writes gate_result.json.
  export  merge the adapter into the base weights, then export LiteRT-LM and GGUF Q4_K_M.

Where things go
  Vertex AI custom job   --work and --out point at the run's GCS FUSE folder
                         (/gcs/<bucket>/runs/<run_id>); --cache at /gcs/<bucket>/cache.
  SageMaker training     called as `run.py train` with no flags. Hyperparameters come from
                         /opt/ml/input/config/hyperparameters.json, resumable state lives in
                         /opt/ml/checkpoints (synced to S3 by CheckpointConfig), final files go to
                         /opt/ml/model, and an optional "baseline" input channel holds cached
                         stock scores.
  SageMaker processing   gate and export take explicit paths under /opt/ml/processing.
Big downloads (the 10 GB model) always go to local scratch, never to a synced folder.
"""
import argparse, glob, hashlib, json, os, shutil, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

SM_CONFIG = "/opt/ml/input/config/hyperparameters.json"
SM_CHECKPOINTS = "/opt/ml/checkpoints"
SM_MODEL = "/opt/ml/model"
SM_BASELINE = "/opt/ml/input/data/baseline"

DEFAULTS = {"n_per_cat": 800, "epochs": 1, "lr": 2e-4, "lora_r": 16, "lora_alpha": 32,
            "max_len": 1280, "grad_accum": 8, "save_steps": 25, "max_steps": -1,
            "baseline": "cache", "smoke": False}
SMOKE = {"n_per_cat": 8, "max_steps": 2, "save_steps": 1, "eval_cases": 4}


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def on_sagemaker():
    return os.path.exists(SM_CONFIG)


def _coerce(v, like):
    if isinstance(like, bool):
        return str(v).lower() in ("1", "true", "yes")
    if isinstance(like, int):
        return int(v)
    if isinstance(like, float):
        return float(v)
    return str(v)


def sagemaker_hparams():
    """SageMaker passes every hyperparameter as a string."""
    raw = json.load(open(SM_CONFIG)) if on_sagemaker() else {}
    return {k: _coerce(v, DEFAULTS[k]) for k, v in raw.items() if k in DEFAULTS}


def recipe_key():
    """Cached stock scores are reused only while the recipe file is byte-for-byte the same."""
    with open(os.path.join(HERE, "offwire_qlora.py"), "rb") as fh:
        return "e2b-it-nf4-" + hashlib.sha256(fh.read()).hexdigest()[:12]


def write_json(path, obj):
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w") as fh:
        json.dump(obj, fh, indent=2)
    os.replace(tmp, path)


def copy_tree(src, dst):
    if os.path.abspath(src) == os.path.abspath(dst):
        return
    shutil.copytree(src, dst, dirs_exist_ok=True)


# ---------------------------------------------------------------- train
def resolve_train_paths(args):
    if on_sagemaker() and not args.work:
        return {"work": SM_CHECKPOINTS, "out": SM_MODEL,
                "cache": SM_BASELINE if os.path.isdir(SM_BASELINE) else None, "cache_writable": False}
    if not (args.work and args.out):
        raise SystemExit("train needs --work and --out (or run inside a SageMaker training job)")
    return {"work": args.work, "out": args.out, "cache": args.cache, "cache_writable": True}


def baseline_complete(results_dir, cases_by_set):
    for name, cases in cases_by_set.items():
        p = os.path.join(results_dir, f"base_{name}.jsonl")
        if not os.path.exists(p):
            return False
        done = {json.loads(l)["id"] for l in open(p) if l.strip()}
        if not {c["id"] for c in cases} <= done:
            return False
    return True


def stage_train(args):
    import torch
    import offwire_qlora as q

    hp = dict(DEFAULTS)
    hp.update(sagemaker_hparams())
    for k in DEFAULTS:
        v = getattr(args, k, None)
        if v is not None:
            hp[k] = v
    eval_cases = 0
    if hp["smoke"]:
        hp.update({k: v for k, v in SMOKE.items() if k != "eval_cases"})
        eval_cases = SMOKE["eval_cases"]
    p = resolve_train_paths(args)
    work, out = p["work"], p["out"]
    scratch = args.scratch
    data, model_dir = f"{scratch}/data", f"{scratch}/gemma-4-E2B-it"
    results, ckpts, adapter = f"{work}/results", f"{work}/checkpoints", f"{work}/adapter"
    for d in (work, out, results, scratch):
        os.makedirs(d, exist_ok=True)
    timings, t0 = {}, time.time()
    log("hyperparameters:", json.dumps(hp))
    assert torch.cuda.is_available(), "No GPU visible in the container"
    gpu = torch.cuda.get_device_name(0)
    log("gpu:", gpu)

    t = time.time()
    q.fetch_all(data, model_dir)
    train_rows = q.build_train(data, hp["n_per_cat"])
    cases = {name: q.load_eval(data, name) for name in q.EVAL_SETS}
    if eval_cases:
        cases = {k: v[:eval_cases] for k, v in cases.items()}
    timings["fetch_s"] = round(time.time() - t)

    t = time.time()
    mode = "fp16"
    model, tok = q.load_model(model_dir, mode)
    model = q.add_lora(model, hp["lora_r"], hp["lora_alpha"])
    probe = [e for e in (q.encode(tok, r, hp["max_len"]) for r in train_rows[:8]) if e][:2]
    if not q.numeric_check(model, tok, probe, fp16=True):
        import gc
        del model
        gc.collect()
        torch.cuda.empty_cache()
        mode = "fp32"
        model, tok = q.load_model(model_dir, mode)
        model = q.add_lora(model, hp["lora_r"], hp["lora_alpha"])
        if not q.numeric_check(model, tok, probe, fp16=False):
            raise SystemExit("loss is not finite even with fp32 compute")
    timings["load_s"] = round(time.time() - t)

    t = time.time()
    key = recipe_key() + ("-smoke" if hp["smoke"] else "")
    cache_dir = os.path.join(p["cache"], "baseline", key) if p["cache"] else None
    if hp["baseline"] != "skip":
        if hp["baseline"] == "cache" and cache_dir and baseline_complete(cache_dir, cases):
            log("reusing stock scores from", cache_dir)
            for f in glob.glob(f"{cache_dir}/base_*.jsonl"):
                shutil.copy(f, results)
        else:
            with model.disable_adapter():
                for name, cs in cases.items():
                    q.run_eval(model, tok, cs, f"{results}/base_{name}.jsonl", "base:" + name)
            if cache_dir and p["cache_writable"]:
                os.makedirs(cache_dir, exist_ok=True)
                for f in glob.glob(f"{results}/base_*.jsonl"):
                    shutil.copy(f, cache_dir)
    timings["baseline_s"] = round(time.time() - t)

    t = time.time()
    q.train(model, tok, train_rows, ckpts, adapter, max_len=hp["max_len"], epochs=hp["epochs"],
            lr=hp["lr"], grad_accum=hp["grad_accum"], save_steps=hp["save_steps"], mode=mode,
            max_steps=hp["max_steps"])
    timings["train_s"] = round(time.time() - t)

    t = time.time()
    q.load_adapter_weights(model, adapter)
    for name, cs in cases.items():
        q.run_eval(model, tok, cs, f"{results}/tuned_{name}.jsonl", "tuned:" + name)
    table = q.report(results)
    timings["tuned_eval_s"] = round(time.time() - t)
    timings["total_s"] = round(time.time() - t0)

    metrics = {"base": {}, "tuned": {}}
    for (tag, name), s in table.items():
        metrics[tag][name] = s
    write_json(f"{results}/metrics.json", metrics)
    write_json(f"{results}/run.json", {"hyperparameters": hp, "compute_mode": mode, "gpu": gpu,
                                       "recipe_key": recipe_key(), "timings": timings,
                                       "git_sha": os.environ.get("GIT_SHA", "unknown")})
    copy_tree(adapter, f"{out}/adapter")
    copy_tree(results, f"{out}/results")
    log("done in", timings["total_s"], "s; outputs in", out)


# ---------------------------------------------------------------- gate
def unpack(path, scratch):
    """SageMaker hands later steps model.tar.gz; extract it once and return the folder."""
    if not path.endswith(".tar.gz"):
        return path
    import tarfile
    dest = os.path.join(scratch, "model_tar")
    if not os.path.isdir(dest):
        with tarfile.open(path) as tf:
            tf.extractall(dest, filter="data")
    return dest


def stage_gate(args):
    import gate
    metrics_path = args.metrics
    if args.model_tar:
        metrics_path = os.path.join(unpack(args.model_tar, args.scratch), "results", "metrics.json")
    metrics = json.load(open(metrics_path))
    rules = json.load(open(args.rules))
    result = gate.evaluate(metrics, rules)
    write_json(args.result, result)
    if args.passed_file:
        os.makedirs(os.path.dirname(args.passed_file) or ".", exist_ok=True)
        with open(args.passed_file, "w") as fh:
            fh.write("true" if result["passed"] else "false")
    if args.baseline_out and args.model_tar:  # SageMaker: publish this run's stock scores for reuse
        os.makedirs(args.baseline_out, exist_ok=True)
        for f in glob.glob(os.path.join(unpack(args.model_tar, args.scratch), "results", "base_*.jsonl")):
            shutil.copy(f, args.baseline_out)
    for c in result["checks"]:
        log("PASS" if c["ok"] else "FAIL", c["desc"])
    log("gate", "passed" if result["passed"] else "failed")
    if args.fail_on_reject and not result["passed"]:
        sys.exit(3)


# ---------------------------------------------------------------- export
def stage_export(args):
    import merge_adapter
    import offwire_qlora as q
    model_dir = args.model_dir or f"{args.scratch}/gemma-4-E2B-it"
    for name, size in q.MODEL_FILES.items():
        q.fetch(q.MODEL_URL + name, os.path.join(model_dir, name), size)
    merged = f"{args.scratch}/merged"
    adapter = args.adapter
    if adapter.endswith(".tar.gz"):
        adapter = os.path.join(unpack(adapter, args.scratch), "adapter")
    merge_adapter.merge(model_dir, adapter, merged)
    os.makedirs(args.out, exist_ok=True)
    made = []
    if not args.skip_litert:
        for recipe in args.litert_recipes.split(","):
            dest = os.path.join(args.out, "litert", recipe)
            subprocess.run(["litert-torch", "export_hf", f"--model={merged}", f"--output_dir={dest}",
                            f"--quantization_recipe={recipe}", "--bundle_litert_lm=True"], check=True)
            made += glob.glob(f"{dest}/**/*.litertlm", recursive=True)
    if not args.skip_gguf:
        llama = os.environ.get("LLAMA_CPP", "/opt/llama.cpp")
        q8 = f"{args.scratch}/offwire-e2b-q8_0.gguf"
        gguf = os.path.join(args.out, "offwire-e2b-Q4_K_M.gguf")
        subprocess.run([sys.executable, f"{llama}/convert_hf_to_gguf.py", merged, "--outtype", "q8_0",
                        "--outfile", q8], check=True)
        subprocess.run([f"{llama}/build/bin/llama-quantize", "--allow-requantize", q8, gguf, "Q4_K_M",
                        str(os.cpu_count())], check=True)
        made.append(gguf)
    sums = {}
    for f in made:
        h = hashlib.sha256()
        with open(f, "rb") as fh:
            for chunk in iter(lambda: fh.read(1 << 24), b""):
                h.update(chunk)
        sums[os.path.relpath(f, args.out)] = {"sha256": h.hexdigest(), "bytes": os.path.getsize(f)}
    write_json(os.path.join(args.out, "export.json"), {"files": sums})
    log("exported:", json.dumps(sums, indent=1))


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="stage", required=True)

    t = sub.add_parser("train")
    t.add_argument("--work", help="resumable state: checkpoints, eval progress (durable)")
    t.add_argument("--out", help="final adapter and results")
    t.add_argument("--cache", help="shared cache root for stock scores")
    t.add_argument("--scratch", default="/tmp/offwire", help="local disk for the 10 GB download")
    for k, v in DEFAULTS.items():
        if isinstance(v, bool):
            t.add_argument(f"--{k.replace('_', '-')}", dest=k, action="store_true", default=None)
        else:
            t.add_argument(f"--{k.replace('_', '-')}", dest=k, type=type(v), default=None)

    g = sub.add_parser("gate")
    src = g.add_mutually_exclusive_group(required=True)
    src.add_argument("--metrics", help="metrics.json from the train stage")
    src.add_argument("--model-tar", help="SageMaker model.tar.gz from the training job")
    g.add_argument("--rules", default=os.path.join(HERE, "gate.json"))
    g.add_argument("--result", required=True)
    g.add_argument("--passed-file", help="write true or false here (Vertex Pipelines output)")
    g.add_argument("--baseline-out", help="copy the stock eval files here (SageMaker baseline cache)")
    g.add_argument("--scratch", default="/tmp/offwire")
    g.add_argument("--fail-on-reject", action="store_true")

    e = sub.add_parser("export")
    e.add_argument("--adapter", required=True, help="adapter folder, or SageMaker model.tar.gz")
    e.add_argument("--out", required=True)
    e.add_argument("--model-dir")
    e.add_argument("--scratch", default="/tmp/offwire")
    e.add_argument("--litert-recipes", default="dynamic_wi8_afp32",
                   help="comma list; one LiteRT-LM export per recipe, e.g. dynamic_wi8_afp32,dynamic_wi4_afp32")
    e.add_argument("--skip-litert", action="store_true")
    e.add_argument("--skip-gguf", action="store_true")

    args = ap.parse_args(argv)
    {"train": stage_train, "gate": stage_gate, "export": stage_export}[args.stage](args)


if __name__ == "__main__":
    main()
