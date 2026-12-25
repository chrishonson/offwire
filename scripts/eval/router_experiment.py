"""Fast experiment harness for router weak-spot iteration (card 376).

Provides:
1. Standardized evaluation of any EmbeddingRouter or model dir/file across heldout dev/test (R1),
   long dev/test (R5), all action-nav (39 cases), and tool-eval / tool-eval-holdout fixtures.
2. Strict leakage checking (exact normalized key match + Jaccard word-set overlap) against all
   eval fixtures and held-out splits.
3. Fast cached-vector head training & cross-fit threshold selection supporting 1-layer and
   2-layer MLPs, class weights, none_cost, and NONE-segment augmentation.
4. Configurable clause segmentation and long-segment sliding-window chunking ablations.
"""
import argparse
import json
import re
import sys
from pathlib import Path
from typing import Callable

import numpy as np

import embed_router as er
import router
import router_heldout as rh

STOP_FILLERS = {"um", "uh", "er", "hmm", "like", "so", "ok", "okay", "hey", "please", "computer"}
SAVES_FIXTURE = er.REPO / "eval" / "fixtures" / "save-decision.json"
DEFAULT_PROTECTED_EXTRAS = [SAVES_FIXTURE]

EXPANDED_SEGMENT = re.compile(
    r"[.!?;]+\s+"
    r"|,\s*(?=(?:and|then|also|plus|oh|so|but|can you|could you|would you|will you|am i|when is|"
    r"what's|whats|how do|give me|get me|show me|export|shoot|send|email|remind|set|start|"
    r"save|note|jot|write|put|add|remember|don't let me forget|navigate|nav|directions|route|"
    r"take me|drive me)\b)"
    r"|\s+(?:and then|and also|oh and|then|also|anyway|uh so|um so|while i think of it)\s+"
    r"|\s+so\s+(?=(?:set|start|remind|save|note|put|add|jot|write|don't let me forget|give|get|"
    r"navigate|export|send|email|can you|could you)\b)"
    r"|\s+and\s+(?=(?:save|jot|write|note|make|take|keep|add|put|set|start|remind|navigate|"
    r"get|show|text|email|send|tell|give|find|directions)\b)",
    re.IGNORECASE | re.ASCII,
)


def norm_key(text: str) -> str:
    """Exact alphanumeric normalized key matching test_embed_router._key."""
    return re.sub(r"[^a-z0-9 ]", "", er.normalize(text)).strip()


def word_set(text: str) -> frozenset[str]:
    """Content-word set for near-duplicate checks, dropping spoken fillers."""
    return frozenset(w for w in re.findall(r"[a-z0-9']+", text.lower()) if w not in STOP_FILLERS)


def jaccard(a: frozenset[str], b: frozenset[str]) -> float:
    union = a | b
    return (len(a & b) / len(union)) if union else 0.0


def load_protected_texts() -> list[tuple[str, str]]:
    """All eval/held-out texts that must never leak into training data."""
    out: list[tuple[str, str]] = []
    for f in list(er.FIXTURES) + DEFAULT_PROTECTED_EXTRAS:
        if f.is_file():
            for c in json.loads(f.read_text()):
                out.append((f.name, c["user"]))
    for fname in ("heldout.jsonl", "long.jsonl", "rematch-test.jsonl"):
        p = er.ROUTER_DIR / fname
        if p.is_file():
            for line in p.read_text().splitlines():
                if line.strip():
                    out.append((fname, json.loads(line)["text"]))
    return out


def check_leaks(
    train_items: list[dict],
    protected: list[tuple[str, str]] | None = None,
    jaccard_threshold: float = 0.75,
    allowed_exact: set[str] | None = None,
) -> dict:
    """Checks train_items against protected texts for exact key matches and high Jaccard overlap."""
    protected = load_protected_texts() if protected is None else protected
    allowed = {"hello", "got it", "send my notes to my email address"} if allowed_exact is None else allowed_exact
    prot_keys = {}
    prot_words = []
    for src, text in protected:
        k = norm_key(text)
        prot_keys.setdefault(k, (src, text))
        prot_words.append((src, text, word_set(text)))

    exact_hits = []
    near_hits = []
    for item in train_items:
        t = item["text"]
        k = norm_key(t)
        if k in prot_keys and k not in allowed:
            exact_hits.append({"train": t, "source": prot_keys[k][0], "protected": prot_keys[k][1]})
        ws = word_set(t)
        if len(ws) < 4:
            continue
        for src, pt, pws in prot_words:
            if len(pws) < 4:
                continue
            sim = jaccard(ws, pws)
            if sim >= jaccard_threshold and norm_key(pt) not in allowed:
                near_hits.append({"sim": round(sim, 3), "train": t, "source": src, "protected": pt})
    return {"exact": exact_hits, "near": near_hits}


def chunk_words(text: str, max_words: int = 30, stride: int = 15) -> list[str]:
    """Splits a long segment into overlapping word windows, including a tail-aligned final window."""
    words = text.split()
    if len(words) <= max_words:
        return [text]
    chunks = []
    pos = 0
    while pos + max_words < len(words):
        chunks.append(" ".join(words[pos:pos + max_words]))
        pos += stride
    tail = " ".join(words[max(0, len(words) - max_words):])
    if not chunks or chunks[-1] != tail:
        chunks.append(tail)
    return chunks


def extract_pieces(
    transcript: str,
    pattern: re.Pattern = er.SEGMENT,
    max_chunk_words: int = 0,
    chunk_stride: int = 15,
) -> list[str]:
    """Segments transcript using [pattern], optionally chunking any long piece with sliding windows."""
    norm = er.normalize(transcript)
    raw_parts = [p.strip(" ,") for p in pattern.split(norm)]
    parts = [p for p in raw_parts if len(p.split()) >= 2]
    if max_chunk_words > 0:
        base = parts if len(parts) > 1 else [norm]
        chunked: list[str] = []
        for p in base:
            chunked.extend(chunk_words(p, max_words=max_chunk_words, stride=chunk_stride))
        return chunked if len(chunked) > 1 else []
    return parts if len(parts) > 1 else []


def train_mlp_head(
    x: np.ndarray,
    labels: list[str],
    l2: float,
    hidden: tuple[int, ...] = (64,),
    steps: int = 300,
    lr: float = 0.01,
    class_weights: dict[str, float] | None = None,
    seed: int = 0,
) -> tuple[np.ndarray, ...]:
    """Trains a 1-hidden-layer or 2-hidden-layer ReLU MLP head by full-batch Adam."""
    idx_labels = [er.LABELS.index(label) for label in labels]
    y = np.eye(len(er.LABELS))[idx_labels]
    sample_w = np.ones((len(labels), 1), dtype=np.float64)
    if class_weights:
        sample_w = np.array([[class_weights.get(label, 1.0)] for label in labels], dtype=np.float64)
        sample_w = sample_w / sample_w.mean()

    rng = np.random.default_rng(seed)
    dims = [x.shape[1], *hidden, len(er.LABELS)]
    params: list[np.ndarray] = []
    for fan_in, fan_out in zip(dims[:-1], dims[1:]):
        params.append(rng.normal(0, 1.0 / np.sqrt(fan_in), (fan_in, fan_out)))
        params.append(np.zeros(fan_out))

    m = [np.zeros_like(p) for p in params]
    v = [np.zeros_like(p) for p in params]
    n_layers = len(dims) - 1

    for t in range(1, steps + 1):
        acts = [x]
        cur = x
        for layer_idx in range(n_layers):
            w = params[2 * layer_idx]
            b = params[2 * layer_idx + 1]
            scale = er.LINEAR_SCALE if layer_idx == 0 else 1.0
            z = scale * cur @ w + b
            if layer_idx < n_layers - 1:
                cur = np.maximum(0.0, z)
                acts.append(cur)
            else:
                logits = z

        p = np.exp(logits - logits.max(axis=1, keepdims=True))
        p /= p.sum(axis=1, keepdims=True)
        g = sample_w * (p - y) / len(x)

        grads: list[np.ndarray] = [np.empty(0)] * len(params)
        grad_cur = g
        for layer_idx in range(n_layers - 1, -1, -1):
            w = params[2 * layer_idx]
            prev = acts[layer_idx]
            scale = er.LINEAR_SCALE if layer_idx == 0 else 1.0
            grads[2 * layer_idx] = scale * prev.T @ grad_cur + l2 * w
            grads[2 * layer_idx + 1] = grad_cur.sum(axis=0)
            if layer_idx > 0:
                grad_cur = (grad_cur @ w.T) * (prev > 0)

        for i, (param, grad) in enumerate(zip(params, grads)):
            m[i] = 0.9 * m[i] + 0.1 * grad
            v[i] = 0.999 * v[i] + 0.001 * grad * grad
            param -= lr * (m[i] / (1 - 0.9 ** t)) / (np.sqrt(v[i] / (1 - 0.999 ** t)) + 1e-8)

    return tuple(params)


def forward_mlp_margins(x: np.ndarray, weights: tuple[np.ndarray, ...]) -> dict[str, np.ndarray]:
    """Computes SAVE and ACTION margins vs NONE for normalized input vectors."""
    n_layers = len(weights) // 2
    cur = x
    for layer_idx in range(n_layers):
        w = np.asarray(weights[2 * layer_idx])
        b = np.asarray(weights[2 * layer_idx + 1])
        scale = er.LINEAR_SCALE if layer_idx == 0 else 1.0
        cur = scale * cur @ w + b
        if layer_idx < n_layers - 1:
            cur = np.maximum(0.0, cur)
    return {
        router.SAVE: cur[:, 0] - cur[:, 2],
        router.ACTION: cur[:, 1] - cur[:, 2],
    }


def embed_with_cache(encoder: er.Encoder, transcripts: list[str], head_words: int) -> np.ndarray:
    """Computes EmbeddingRouter.embed vectors via [encoder]."""
    texts = [er.normalize(t) for t in transcripts]
    full = encoder.encode(texts)
    if not head_words:
        return full
    mixed = full + encoder.encode([" ".join(t.split()[:head_words]) for t in texts])
    return mixed / np.linalg.norm(mixed, axis=1, keepdims=True)


def split_margins_with_fn(
    encoder: er.Encoder,
    weights: tuple[np.ndarray, ...],
    transcripts: list[str],
    head_words: int = 3,
    segment_fn: Callable[[str], list[str]] = er.segments,
    skip_whole_above_words: int = 0,
) -> tuple[dict[str, np.ndarray], np.ndarray]:
    """Computes (margins, two) over whole transcripts and their segments."""
    whole_x = embed_with_cache(encoder, transcripts, head_words)
    margins = forward_mlp_margins(whole_x, weights)
    margins = {r: m.copy() for r, m in margins.items()}
    best_piece = {r: np.zeros(len(transcripts), dtype=int) for r in er.TOOL_INTENTS}
    pieces = [segment_fn(t) for t in transcripts]
    flat = [p for ps in pieces for p in ps]
    if flat:
        piece_x = embed_with_cache(encoder, flat, head_words)
        piece_margins = forward_mlp_margins(piece_x, weights)
        j = 0
        for i, ps in enumerate(pieces):
            if ps and skip_whole_above_words > 0 and len(transcripts[i].split()) > skip_whole_above_words:
                for r in er.TOOL_INTENTS:
                    margins[r][i] = -1e9
            for k in range(len(ps)):
                for r in er.TOOL_INTENTS:
                    if piece_margins[r][j] > margins[r][i]:
                        margins[r][i], best_piece[r][i] = piece_margins[r][j], k + 1
                j += 1
    two = np.array([
        bool(er.TWO_REQUESTS.search(t)) or best_piece[router.SAVE][i] != best_piece[router.ACTION][i]
        for i, t in enumerate(transcripts)
    ])
    return margins, two


def cross_fit_custom(
    encoder: er.Encoder,
    items: list[dict],
    head_words: int = 3,
    l2: float = 0.01,
    hidden: tuple[int, ...] = (64,),
    steps: int = 300,
    lr: float = 0.01,
    none_cost: float = er.NONE_COST,
    class_weights: dict[str, float] | None = None,
    none_segment_aug: bool = False,
    segment_fn: Callable[[str], list[str]] = er.segments,
    skip_whole_above_words: int = 0,
    max_tool_train_words: int = 0,
    folds: int = er.FOLDS,
) -> tuple[dict[str, float], float, float, tuple[np.ndarray, ...]]:
    """5-fold out-of-fold threshold fitting and final full-pool head training.

    When max_tool_train_words > 0, SAVE/ACTION items longer than that are excluded from MLP weight fitting
    (avoiding whole-story filler noise and length bias) while staying in the OOF threshold calibration folds.
    """
    fold = np.arange(len(items)) % folds
    np.random.default_rng(0).shuffle(fold)
    margins = {r: np.zeros(len(items)) for r in er.TOOL_INTENTS}
    two = np.zeros(len(items), dtype=bool)

    def build_train_xy(train_items: list[dict]) -> tuple[np.ndarray, list[str]]:
        single = [i for i in train_items if i["intent"] in er.LABELS]
        texts: list[str] = []
        labels: list[str] = []
        for i in single:
            wc = len(i["text"].split())
            if max_tool_train_words > 0 and i["intent"] in er.TOOL_INTENTS and wc > max_tool_train_words:
                continue
            if max_tool_train_words > 0 and i["intent"] == router.NONE and wc > max_tool_train_words:
                for seg in er.segments(i["text"]):
                    texts.append(seg)
                    labels.append(router.NONE)
                continue
            texts.append(i["text"])
            labels.append(i["intent"])
        if none_segment_aug:
            seen = set(texts)
            for i in single:
                if i["intent"] == router.NONE:
                    for seg in er.segments(i["text"]):
                        if seg not in seen:
                            seen.add(seg)
                            texts.append(seg)
                            labels.append(router.NONE)
        return embed_with_cache(encoder, texts, head_words), labels

    for f in range(folds):
        test_idx = np.flatnonzero(fold == f)
        train_items = [items[i] for i in np.flatnonzero(fold != f)]
        tx, ty = build_train_xy(train_items)
        w = train_mlp_head(tx, ty, l2=l2, hidden=hidden, steps=steps, lr=lr, class_weights=class_weights)
        m, t = split_margins_with_fn(
            encoder, w, [items[i]["text"] for i in test_idx],
            head_words=head_words, segment_fn=segment_fn, skip_whole_above_words=skip_whole_above_words,
        )
        for r in er.TOOL_INTENTS:
            margins[r][test_idx] = m[r]
        two[test_idx] = t

    gold = np.array([i["intent"] for i in items])
    thresholds, cost = er.best_thresholds(margins, two, gold, er.GRIDS["mlp"], none_cost=none_cost)
    acc = round(float((er.predict(margins, thresholds, two) == gold).mean()), 3)
    full_x, full_y = build_train_xy(items)
    final_weights = train_mlp_head(
        full_x, full_y, l2=l2, hidden=hidden, steps=steps, lr=lr, class_weights=class_weights
    )
    return thresholds, cost, acc, final_weights


def config_from_weights(
    model_name: str,
    thresholds: dict[str, float],
    head_words: int,
    l2: float,
    weights: tuple[np.ndarray, ...],
    split: bool = True,
) -> dict:
    """Serializes a 1-hidden-layer MLP head into the standard router config dict."""
    if len(weights) != 4:
        raise ValueError("standard config format expects a 1-hidden-layer MLP (4 weight/bias tensors)")
    w1, b1, w2, b2 = weights
    return {
        "model": model_name,
        "scorer": "mlp",
        "thresholds": thresholds,
        "head_words": head_words,
        "split": split,
        "l2": l2,
        "scale": er.LINEAR_SCALE,
        "labels": list(er.LABELS),
        "hidden_weights": np.round(np.asarray(w1), 6).tolist(),
        "hidden_bias": np.round(np.asarray(b1), 6).tolist(),
        "weights": np.round(np.asarray(w2), 6).tolist(),
        "bias": np.round(np.asarray(b2), 6).tolist(),
    }


def evaluate_all(
    encoder: er.Encoder,
    weights: tuple[np.ndarray, ...],
    thresholds: dict[str, float],
    head_words: int = 3,
    segment_fn: Callable[[str], list[str]] = er.segments,
    skip_whole_above_words: int = 0,
    include_rematch: bool = False,
) -> dict:
    """Runs standardized eval across heldout dev/test, long dev/test, and both tool-eval fixtures."""
    datasets = {
        "r1_dev": rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="dev"),
        "r1_test": rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test"),
        "r1_all": rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="all"),
        "r5_dev": rh.load_heldout(er.ROUTER_DIR / "long.jsonl", split="dev"),
        "r5_test": rh.load_heldout(er.ROUTER_DIR / "long.jsonl", split="test"),
    }
    rematch_path = er.ROUTER_DIR / "rematch-test.jsonl"
    if include_rematch and rematch_path.is_file():
        datasets["rematch_test"] = rh.load_heldout(rematch_path, split="test")
    summary: dict = {"thresholds": thresholds}
    for name, rows in datasets.items():
        m, two = split_margins_with_fn(
            encoder, weights, [r["text"] for r in rows],
            head_words=head_words, segment_fn=segment_fn, skip_whole_above_words=skip_whole_above_words,
        )
        preds = list(er.predict(m, thresholds, two))
        summary[name] = rh.score(rows, preds)

    def decide_str(t: str) -> str:
        m, two = split_margins_with_fn(
            encoder, weights, [t],
            head_words=head_words, segment_fn=segment_fn, skip_whole_above_words=skip_whole_above_words,
        )
        return str(er.predict(m, thresholds, two)[0])

    for fixture in er.FIXTURES:
        cases = json.loads(fixture.read_text())
        s = er.score_cases(cases, decide_str)
        summary[fixture.stem] = {
            "right": s["intent_match"],
            "n": s["n"],
            "over_call": s["over_call"],
            "missed": s["missed"],
        }
    return summary


def format_one_line(label: str, res: dict) -> str:
    r1d, r1t, r1a = res["r1_dev"], res["r1_test"], res["r1_all"]
    r5d, r5t = res["r5_dev"], res["r5_test"]
    nav_d = r1d["by"]["kind"]["action-nav"]
    nav_t = r1t["by"]["kind"]["action-nav"]
    nav_a = r1a["by"]["kind"]["action-nav"]
    f1, f2 = res["tool-eval"], res["tool-eval-holdout"]
    if "rematch_test" in res:
        rm = res["rematch_test"]
        rematch_part = (
            f" | REMATCH {rm['right']}/{rm['n']} (oc {rm['over_call']}/{rm['no_call_n']} "
            f"miss {rm['missed']}/{rm['call_n']} son {rm['save_on_none']})"
        )
    else:
        rematch_part = ""
    return (
        f"{label:28} | "
        f"dev: R1 {r1d['right']}/{r1d['n']} nav {nav_d[0]}/{nav_d[1]} R5 {r5d['right']}/{r5d['n']} "
        f"(miss {r5d['missed']}/{r5d['call_n']} oc {r5d['over_call']}/{r5d['no_call_n']}) | "
        f"TEST: R1 {r1t['right']}/{r1t['n']} (oc {r1t['over_call']} miss {r1t['missed']}) "
        f"nav {nav_t[0]}/{nav_t[1]} (all {nav_a[0]}/{nav_a[1]}) "
        f"R5 {r5t['right']}/{r5t['n']} (miss {r5t['missed']}/{r5t['call_n']} oc {r5t['over_call']}/{r5t['no_call_n']} "
        f"son {r5t['save_on_none']}){rematch_part} | "
        f"fix {f1['right']}/{f1['n']}, {f2['right']}/{f2['n']} | th={res['thresholds']}"
    )


def weights_from_config(path: Path) -> tuple[dict, tuple[np.ndarray, ...]]:
    data = json.loads(path.read_text())
    weights = (
        np.array(data["hidden_weights"]),
        np.array(data["hidden_bias"]),
        np.array(data["weights"]),
        np.array(data["bias"]),
    )
    return data, weights


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("leak-check")

    ev = sub.add_parser("eval")
    ev.add_argument("--model-dir", default=str(er.DEFAULT_MODEL_DIR))
    ev.add_argument("--model-file", default="model.onnx")
    ev.add_argument("--config", help="optional path to router config JSON")
    ev.add_argument("--label", default="eval")
    ev.add_argument("--include-rematch", action="store_true", help="also evaluate eval/router/rematch-test.jsonl")
    ev.add_argument("--json", help="optional path to write full summary JSON")

    sw = sub.add_parser("sweep")
    sw.add_argument("--model-dir", default=str(er.DEFAULT_MODEL_DIR))
    sw.add_argument("--model-file", default="model.onnx")
    sw.add_argument("--head-words", default="3")
    sw.add_argument("--l2", default="0.01")
    sw.add_argument("--hidden", default="64", help="comma-separated configs joined by +, e.g. 64,128,128+64")
    sw.add_argument("--steps", default="300")
    sw.add_argument("--none-cost", default="2.0")
    sw.add_argument("--none-seg-aug", action="store_true")
    sw.add_argument("--max-tool-train-words", type=int, default=0,
                    help="if >0, fit MLP weights on <=N-word tool items + split NONE clauses (OOF still uses all items)")
    sw.add_argument("--save-config", help="if set and single config, write best config JSON here")
    sw.add_argument("--json", help="optional path to write sweep results JSON")

    args = parser.parse_args(argv)
    if args.cmd == "leak-check":
        res = check_leaks(er.load_pool())
        print(f"exact leaks: {len(res['exact'])}, near leaks (>=0.75): {len(res['near'])}")
        for hit in res["exact"] + res["near"]:
            print(" ", hit)
        if res["exact"]:
            raise SystemExit(1)
        return

    encoder = er.CachedEncoder(er.OnnxEncoder(Path(args.model_dir).expanduser(), args.model_file))

    if args.cmd == "eval":
        cfg_path = Path(args.config) if args.config else er.config_path(encoder.name, "mlp")
        cfg, weights = weights_from_config(cfg_path)
        res = evaluate_all(
            encoder, weights, cfg["thresholds"], head_words=cfg["head_words"], include_rematch=args.include_rematch
        )
        print(format_one_line(args.label, res))
        if args.json:
            Path(args.json).write_text(json.dumps(res, indent=2) + "\n")
        return

    items = er.load_pool()
    results = []
    for hw in [int(x) for x in args.head_words.split(",")]:
        for l2 in [float(x) for x in args.l2.split(",")]:
            for h_str in args.hidden.split(","):
                hidden = tuple(int(u) for u in h_str.split("+"))
                for steps in [int(x) for x in args.steps.split(",")]:
                    for nc in [float(x) for x in args.none_cost.split(",")]:
                        th, cost, acc, w = cross_fit_custom(
                            encoder, items, head_words=hw, l2=l2, hidden=hidden,
                            steps=steps, none_cost=nc, none_segment_aug=args.none_seg_aug,
                            max_tool_train_words=args.max_tool_train_words,
                        )
                        res = evaluate_all(encoder, w, th, head_words=hw)
                        label = f"hw={hw},l2={l2},h={h_str},st={steps},nc={nc}"
                        print(format_one_line(label, res), flush=True)
                        results.append({"label": label, "cv_cost": cost, "cv_acc": acc, "res": res})
                        if args.save_config and len(hidden) == 2 - 1:
                            Path(args.save_config).write_text(
                                json.dumps(config_from_weights(encoder.name, th, hw, l2, w)) + "\n"
                            )
    if args.json:
        Path(args.json).write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    sys.exit(main())
