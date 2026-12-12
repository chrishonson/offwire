"""LiteRT-LM Session.run_text_scoring probe-free proxy and shipped baseline eval (card-378).

Run with the repo virtualenv that has litert-lm 0.18.1 installed:
  .venv/bin/python scripts/eval/gemma_probe_litert.py shipped
  .venv/bin/python scripts/eval/gemma_probe_litert.py proxy --workers 4
"""
import argparse
import json
import multiprocessing as mp
import os
import sys
import time
from pathlib import Path

import numpy as np

EVAL_DIR = Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import embed_router as er  # noqa: E402
import gemma_probe as gp  # noqa: E402
import router  # noqa: E402
import router_heldout as rh  # noqa: E402

DEFAULT_LITERT_MODEL = Path.home() / "models" / "gemma4" / "gemma-4-E2B-it.litertlm"
SAVE_OPENER = "I'll save that."
PLAIN_OPENER = "Sure, here is the answer."

_WORKER_ENGINE = None
_WORKER_SYS_PROMPT = None


def _init_worker(model_path: str, threads: int, sys_prompt: str) -> None:
    global _WORKER_ENGINE, _WORKER_SYS_PROMPT
    import litert_lm

    os.environ.setdefault("GLOG_minloglevel", "2")
    litert_lm.set_min_log_severity(litert_lm.LogSeverity.ERROR)
    _WORKER_ENGINE = litert_lm.Engine(model_path, backend=litert_lm.Backend.CPU(thread_count=threads))
    _WORKER_SYS_PROMPT = sys_prompt


def _score_one(item: tuple[int, str]) -> dict:
    idx, text = item
    prompt = f"<|turn>system\n{_WORKER_SYS_PROMPT}<turn|>\n<|turn>user\n{text}<turn|>\n<|turn>model\n"
    t0 = time.perf_counter()
    scores = {}
    lengths = {}
    for label, target in (("save", SAVE_OPENER), ("plain", PLAIN_OPENER)):
        # Each target needs a fresh session because run_text_scoring mutates KV state and accepts 1 target.
        sess = _WORKER_ENGINE.create_session(apply_prompt_template=False)
        try:
            sess.run_prefill([prompt])
            resp = sess.run_text_scoring([target], store_token_lengths=True)
        finally:
            sess.close()
        scores[label] = float(resp.scores[0])
        lengths[label] = int(resp.token_lengths[0])
    elapsed = time.perf_counter() - t0
    return {
        "idx": idx,
        "ll_save": scores["save"],
        "ll_plain": scores["plain"],
        "len_save": lengths["save"],
        "len_plain": lengths["plain"],
        "seconds": elapsed,
    }


def _pool_calibration_subset(pool_rows: list[dict], n_per_class: int = 100, seed: int = 0) -> list[dict]:
    """Deterministic stratified subset of pool (SAVE vs non-SAVE) for threshold calibration."""
    rng = np.random.default_rng(seed)
    save_rows = [r for r in pool_rows if router.SAVE in r["intent"].split("+")]
    non_rows = [r for r in pool_rows if router.SAVE not in r["intent"].split("+")]
    s_idx = sorted(rng.choice(len(save_rows), size=min(n_per_class, len(save_rows)), replace=False).tolist())
    n_idx = sorted(rng.choice(len(non_rows), size=min(n_per_class, len(non_rows)), replace=False).tolist())
    return [save_rows[i] for i in s_idx] + [non_rows[i] for i in n_idx]


def _roc_auc(y_true: np.ndarray, y_score: np.ndarray) -> float:
    """Rank-based ROC-AUC without requiring sklearn."""
    pos = y_score[y_true == 1]
    neg = y_score[y_true == 0]
    if len(pos) == 0 or len(neg) == 0:
        return 0.0
    diff = pos[:, None] - neg[None, :]
    return round(float(((diff > 0).sum() + 0.5 * (diff == 0).sum()) / (len(pos) * len(neg))), 4)


def _best_binary_threshold(scores: np.ndarray, gold_save: np.ndarray, none_cost: float = er.NONE_COST) -> tuple[float, float]:
    """Choose binary SAVE threshold strictly on calibration scores using NONE_COST on false saves."""
    candidates = np.unique(np.round(np.linspace(float(scores.min()) - 0.1, float(scores.max()) + 0.1, 401), 4))
    weight = np.where(~gold_save, none_cost, 1.0)
    best_cost = None
    best_ts = []
    for t in candidates:
        pred = scores >= t
        cost = float((weight * (pred != gold_save)).sum())
        if best_cost is None or cost < best_cost - 1e-9:
            best_cost = cost
            best_ts = [float(t)]
        elif abs(cost - best_cost) < 1e-9:
            best_ts.append(float(t))
    return round(float(np.median(best_ts)), 4), round(float(best_cost), 2)


def _score_proxy_split(rows: list[dict], recs: list[dict], score_key: str, threshold: float) -> dict:
    vals = np.array([r[score_key] for r in recs], dtype=np.float64)
    gold_save = np.array([router.SAVE in row["intent"].split("+") for row in rows], dtype=bool)
    preds = [router.SAVE if v >= threshold else router.NONE for v in vals]
    s = rh.score(rows, preds)
    s["binary"] = gp.binary_save_metrics(rows, preds)
    s["roc_auc"] = _roc_auc(gold_save.astype(int), vals)
    return s


def _score_records(raw_recs: list[dict]) -> list[dict]:
    out = []
    for r in raw_recs:
        diff_raw = r["ll_save"] - r["ll_plain"]
        diff_norm = (r["ll_save"] / max(r["len_save"], 1)) - (r["ll_plain"] / max(r["len_plain"], 1))
        out.append({**r, "diff_raw": diff_raw, "diff_norm": diff_norm})
    return out


def run_shipped(args) -> dict:
    cache_dir = Path(args.cache_dir).expanduser()
    cache_dir.mkdir(parents=True, exist_ok=True)
    r1_rows = rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")
    r5_rows = rh.load_heldout(gp.LONG_PATH, split="test")
    # The shipped-baseline path needs pre-revert eval helpers; current main supports --skip-shipped.
    shipped = gp._shipped_scores(r1_rows, r5_rows)
    out_path = cache_dir / "shipped_baselines.json"
    out_path.write_text(json.dumps(shipped, indent=2) + "\n")
    print(f"Wrote {out_path}")
    for name, val in shipped.items():
        print(
            f"  {name}: R1 {val['r1_test']['right']}/304 (bin {val['r1_test']['binary']['binary_right']}/304), "
            f"R5 {val['r5_test']['right']}/105 (bin {val['r5_test']['binary']['binary_right']}/105)"
        )
    return shipped


def run_proxy(args) -> dict:
    cache_dir = Path(args.cache_dir).expanduser()
    cache_dir.mkdir(parents=True, exist_ok=True)
    raw_cache = cache_dir / "litert_proxy_raw.json"

    pool_cal = _pool_calibration_subset(er.load_pool(), n_per_class=args.cal_per_class, seed=0)
    r1_rows = rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")
    r5_rows = rh.load_heldout(gp.LONG_PATH, split="test")

    if raw_cache.is_file() and not args.force:
        print(f"Loading cached LiteRT-LM proxy scores from {raw_cache}")
        cached = json.loads(raw_cache.read_text())
    else:
        sys_prompt = gp.routed_system_instruction("Computer", (), save_note=False)
        model_path = str(Path(args.model_path).expanduser())
        cached = {"model_path": model_path, "save_opener": SAVE_OPENER, "plain_opener": PLAIN_OPENER, "splits": {}}
        splits = [("pool_cal", pool_cal), ("r1_test", r1_rows), ("r5_test", r5_rows)]
        ctx = mp.get_context("spawn")
        with ctx.Pool(
            processes=args.workers,
            initializer=_init_worker,
            initargs=(model_path, args.threads_per_worker, sys_prompt),
        ) as pool:
            for name, rows in splits:
                t0 = time.perf_counter()
                items = list(enumerate(r["text"] for r in rows))
                recs = pool.map(_score_one, items)
                recs.sort(key=lambda x: x["idx"])
                cached["splits"][name] = recs
                med_ms = 1000.0 * float(np.median([r["seconds"] for r in recs]))
                print(f"  [{name}] scored {len(recs)} in {time.perf_counter() - t0:.1f}s (median {med_ms:.1f} ms/msg)")
        raw_cache.write_text(json.dumps(cached, indent=2) + "\n")
        print(f"Wrote {raw_cache}")

    cal_recs = _score_records(cached["splits"]["pool_cal"])
    r1_recs = _score_records(cached["splits"]["r1_test"])
    r5_recs = _score_records(cached["splits"]["r5_test"])
    cal_gold_save = np.array([router.SAVE in row["intent"].split("+") for row in pool_cal], dtype=bool)

    variants = {}
    for key in ("diff_raw", "diff_norm"):
        cal_vals = np.array([r[key] for r in cal_recs], dtype=np.float64)
        cal_thresh, cal_cost = _best_binary_threshold(cal_vals, cal_gold_save, none_cost=er.NONE_COST)
        variants[f"{key}_zeroshot"] = {
            "threshold": 0.0,
            "r1_test": _score_proxy_split(r1_rows, r1_recs, key, 0.0),
            "r5_test": _score_proxy_split(r5_rows, r5_recs, key, 0.0),
        }
        variants[f"{key}_pool_cal"] = {
            "threshold": cal_thresh,
            "cal_n": len(pool_cal),
            "cal_cost": cal_cost,
            "r1_test": _score_proxy_split(r1_rows, r1_recs, key, cal_thresh),
            "r5_test": _score_proxy_split(r5_rows, r5_recs, key, cal_thresh),
        }

    all_times = np.array([r["seconds"] for r in (r1_recs + r5_recs)], dtype=np.float64)
    summary = {
        "save_opener": SAVE_OPENER,
        "plain_opener": PLAIN_OPENER,
        "workers": args.workers,
        "threads_per_worker": args.threads_per_worker,
        "timing_r1_r5": gp._timing_summary(all_times),
        "timing_r1": gp._timing_summary(np.array([r["seconds"] for r in r1_recs])),
        "timing_r5": gp._timing_summary(np.array([r["seconds"] for r in r5_recs])),
        "variants": variants,
    }
    out_path = cache_dir / "litert_proxy_summary.json"
    out_path.write_text(json.dumps(summary, indent=2) + "\n")
    print(f"Wrote {out_path}")
    for name, v in variants.items():
        r1 = v["r1_test"]
        r5 = v["r5_test"]
        print(
            f"  {name:20} thr={v['threshold']:+.4f} | "
            f"R1 bin {r1['binary']['binary_right']}/304 (4cls {r1['right']}/304, auc {r1['roc_auc']}) | "
            f"R5 bin {r5['binary']['binary_right']}/105 (4cls {r5['right']}/105, auc {r5['roc_auc']})"
        )
    return summary


def main(argv=None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["shipped", "proxy", "all"])
    parser.add_argument("--model-path", default=str(DEFAULT_LITERT_MODEL))
    parser.add_argument("--cache-dir", default=str(gp.DEFAULT_CACHE_DIR))
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--threads-per-worker", type=int, default=2)
    parser.add_argument("--cal-per-class", type=int, default=100)
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args(argv)

    if args.command in ("shipped", "all"):
        run_shipped(args)
    if args.command in ("proxy", "all"):
        run_proxy(args)


if __name__ == "__main__":
    main()
