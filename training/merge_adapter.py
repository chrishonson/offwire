"""Fold a LoRA adapter into Gemma 4 E2B's original safetensors, tensor by tensor.

Working on the checkpoint files, not on a loaded transformers model, keeps the merged
checkpoint in exactly the layout Google published (same config.json, same tensor names), so the
LiteRT and llama.cpp converters see the format they already handle for stock E2B.

For each adapted Linear:  W' = W + (B @ A) * scale,  scale = alpha / r  (alpha / sqrt(r) with rsLoRA).
The sum is done in float32 and cast back to the tensor's own dtype (bfloat16 for E2B).
"""
import json, math, os, shutil, sys

PEFT_PREFIX = "base_model.model."


def lora_pairs(adapter_tensors):
    """{module path: (A, B)} from a PEFT adapter state dict."""
    pairs = {}
    for k, v in adapter_tensors.items():
        if not k.startswith(PEFT_PREFIX):
            raise ValueError(f"unexpected adapter key {k}")
        for part in ("lora_A", "lora_B"):
            tag = f".{part}."
            if tag in k:
                path = k[len(PEFT_PREFIX):].split(tag)[0]
                pairs.setdefault(path, {})[part] = v
                break
        else:
            raise ValueError(f"adapter key is not a LoRA A/B weight: {k} (DoRA and bias adapters are not supported)")
    bad = [p for p, ab in pairs.items() if set(ab) != {"lora_A", "lora_B"}]
    if bad:
        raise ValueError(f"adapter is missing an A or B weight for {bad[:3]}")
    return {p: (ab["lora_A"], ab["lora_B"]) for p, ab in pairs.items()}


def match_key(path, base_keys):
    """Find the base checkpoint tensor for an adapted module path."""
    exact = path + ".weight"
    if exact in base_keys:
        return exact
    # The loaded model class can nest modules differently from the checkpoint
    # (for example model.language_model... vs language_model...). Match on the part
    # from "language_model." on, and insist on exactly one hit.
    anchor = "language_model."
    tail = path[path.index(anchor):] + ".weight" if anchor in path else exact
    hits = [k for k in base_keys if k == tail or k.endswith("." + tail)]
    if len(hits) != 1:
        raise KeyError(f"{path}: {len(hits)} base tensors match {tail}")
    return hits[0]


def merge_tensors(base, pairs, scale):
    """Returns (merged dict, number of tensors changed). Leaves `base` untouched."""
    import torch
    out = dict(base)
    keys = set(base)
    for path, (a, b) in pairs.items():
        k = match_key(path, keys)
        w = base[k]
        delta = (b.to(torch.float32) @ a.to(torch.float32)) * scale
        if tuple(delta.shape) != tuple(w.shape):
            raise ValueError(f"{k}: delta {tuple(delta.shape)} does not fit weight {tuple(w.shape)}")
        out[k] = (w.to(torch.float32) + delta).to(w.dtype).contiguous()
    return out, len(pairs)


def adapter_scale(cfg):
    if cfg.get("use_dora"):
        raise ValueError("DoRA adapters are not supported")
    if cfg.get("fan_in_fan_out"):
        raise ValueError("fan_in_fan_out adapters are not supported")
    r, alpha = cfg["r"], cfg["lora_alpha"]
    return alpha / math.sqrt(r) if cfg.get("use_rslora") else alpha / r


def merge(base_dir, adapter_dir, out_dir):
    from safetensors.torch import load_file, save_file
    cfg = json.load(open(os.path.join(adapter_dir, "adapter_config.json")))
    scale = adapter_scale(cfg)
    pairs = lora_pairs(load_file(os.path.join(adapter_dir, "adapter_model.safetensors")))
    os.makedirs(out_dir, exist_ok=True)
    shards = sorted(f for f in os.listdir(base_dir) if f.endswith(".safetensors"))
    if not shards:
        raise FileNotFoundError(f"no .safetensors in {base_dir}")
    remaining, changed = dict(pairs), 0
    for shard in shards:
        base = load_file(os.path.join(base_dir, shard))
        here = {}
        for path in list(remaining):
            try:
                match_key(path, set(base))
            except KeyError:
                continue
            here[path] = remaining.pop(path)
        merged, n = merge_tensors(base, here, scale)
        changed += n
        save_file(merged, os.path.join(out_dir, shard), metadata={"format": "pt"})
        del base, merged
    if remaining:
        raise KeyError(f"{len(remaining)} adapted modules had no base tensor, e.g. {next(iter(remaining))}")
    for f in os.listdir(base_dir):
        src = os.path.join(base_dir, f)
        if not f.endswith(".safetensors") and os.path.isfile(src):
            shutil.copy(src, os.path.join(out_dir, f))
    print(f"merged {changed} LoRA modules (scale {scale}) into {out_dir}", flush=True)
    return changed


if __name__ == "__main__":
    if len(sys.argv) != 4:
        raise SystemExit("usage: merge_adapter.py BASE_DIR ADAPTER_DIR OUT_DIR")
    merge(*sys.argv[1:])
