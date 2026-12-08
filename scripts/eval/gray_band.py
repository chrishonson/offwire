"""Gray-band analysis for the embedding intent router.

Measures whether a narrow low-confidence band around the router's thresholds
catches most SAVE errors without asking the user too often, using existing
embedding/routing code from embed_router.py and router_heldout.py.

Usage (from repo root):
  python scripts/eval/gray_band.py --model-file model.onnx --tag fp32 --out-dir eval/studies/2026-12-08-gray-band
  python scripts/eval/gray_band.py --model-file all-MiniLM-L6-v2-router-int8.litertlm --tag int8 --out-dir eval/studies/2026-12-08-gray-band
"""
import argparse
import json
from dataclasses import dataclass
from pathlib import Path

import numpy as np

import embed_router as er
import router
import router_heldout as rh

LONG = er.ROUTER_DIR / "long.jsonl"


@dataclass(frozen=True)
class Band:
    """Margin delta interval [-low, +high] around a threshold (inclusive)."""

    name: str
    low: float
    high: float

    def __post_init__(self):
        if self.low < 0.0 or self.high < 0.0:
            raise ValueError(f"band bounds must be non-negative: low={self.low}, high={self.high}")

    def contains(self, delta: float) -> bool:
        return -self.low <= delta <= self.high

    def upper_contains(self, delta: float) -> bool:
        return 0.0 <= delta <= self.high

    def lower_contains(self, delta: float) -> bool:
        return -self.low <= delta < 0.0


def standard_save_bands() -> list[Band]:
    """Fixed a-priori curve bands: symmetric, asymmetric, and upper-only."""
    bands = [
        Band(f"sym +/-{w:.2f}", w, w)
        for w in (0.25, 0.50, 0.75, 1.00, 1.50, 2.00, 2.50, 3.00)
    ]
    bands.extend([
        Band("asym -0.25/+0.75", 0.25, 0.75),
        Band("asym -0.25/+1.00", 0.25, 1.00),
        Band("asym -0.50/+1.00", 0.50, 1.00),
        Band("asym -0.50/+1.50", 0.50, 1.50),
        Band("asym -0.50/+2.00", 0.50, 2.00),
    ])
    bands.extend([
        Band(f"upper 0/+{w:.2f}", 0.0, w)
        for w in (0.50, 0.75, 1.00, 1.50, 2.00, 3.00)
    ])
    return bands


def standard_action_bands() -> list[Band]:
    """Fixed symmetric bands for reporting ACTION/NONE confusions separately."""
    return [Band(f"sym +/-{w:.2f}", w, w) for w in (0.25, 0.50, 0.75, 1.00, 1.50, 2.00, 3.00)]


def classify_record(
    gold: str,
    pred: str,
    margin_save: float,
    margin_action: float,
    thresholds: dict[str, float],
    two: bool,
) -> dict:
    """Classify one turn under turnToolsFor() binary SAVE view and full ACTION/NONE view."""
    gold_parts = gold.split("+")
    pred_parts = pred.split("+")
    gold_save = router.SAVE in gold_parts
    pred_save = router.SAVE in pred_parts
    if pred_save and not gold_save:
        save_error = "false_save"
    elif gold_save and not pred_save:
        save_error = "missed_save"
    else:
        save_error = "none"

    gold_action = router.ACTION in gold_parts
    pred_action = router.ACTION in pred_parts
    if pred_action and not gold_action:
        action_error = "false_action"
    elif gold_action and not pred_action:
        action_error = "missed_action"
    else:
        action_error = "none"

    action_none_confusion = bool(gold_save == pred_save and gold_action != pred_action)
    t_s = float(thresholds[router.SAVE])
    t_a = float(thresholds[router.ACTION])
    delta_save = float(margin_save - t_s)
    delta_action = float(margin_action - t_a)
    save_suppressed = bool(
        margin_save >= t_s and margin_action >= t_a and (not two) and margin_action > margin_save
    )
    eff_delta_save = float(
        (margin_save - max(t_s, margin_action))
        if (not two and margin_action >= t_a)
        else (margin_save - t_s)
    )
    return {
        "gold_save": gold_save,
        "pred_save": pred_save,
        "save_error": save_error,
        "gold_action": gold_action,
        "pred_action": pred_action,
        "action_error": action_error,
        "action_none_confusion": action_none_confusion,
        "delta_save": round(delta_save, 6),
        "delta_action": round(delta_action, 6),
        "save_suppressed": save_suppressed,
        "eff_delta_save": round(eff_delta_save, 6),
    }


def extract_margins(embedder: er.EmbeddingRouter, rows: list[dict], dataset: str) -> list[dict]:
    """Run embedder.split_margins() + predict() and build per-message margin records."""
    if not rows:
        return []
    texts = [r["text"] for r in rows]
    _, margins, two = embedder.split_margins(texts)
    preds = er.predict(margins, embedder.thresholds, two)
    records = []
    for i, (row, pred) in enumerate(zip(rows, preds)):
        ms = float(margins[router.SAVE][i])
        ma = float(margins[router.ACTION][i])
        is_two = bool(two[i])
        cls = classify_record(row["intent"], str(pred), ms, ma, embedder.thresholds, is_two)
        records.append({
            "dataset": dataset,
            "split": row["split"],
            "id": row["id"],
            "kind": row["kind"],
            "style": row["style"],
            "words": len(row["text"].split()),
            "text": row["text"],
            "gold": row["intent"],
            "pred": str(pred),
            "margin_save": round(ms, 6),
            "margin_action": round(ma, 6),
            "two": is_two,
            **cls,
        })
    return records


def _pct(num: int, den: int) -> float:
    return round(100.0 * num / den, 2) if den else 0.0


def score_save_band(records: list[dict], band: Band, use_effective: bool = False) -> dict:
    """Score a SAVE gray band under the binary turnToolsFor() view."""
    n = len(records)
    delta_key = "eff_delta_save" if use_effective else "delta_save"
    in_band = [r for r in records if band.contains(r[delta_key])]
    save_errs = [r for r in records if r["save_error"] != "none"]
    false_saves = [r for r in save_errs if r["save_error"] == "false_save"]
    missed_saves = [r for r in save_errs if r["save_error"] == "missed_save"]
    caught = [r for r in in_band if r["save_error"] != "none"]
    caught_false = [r for r in caught if r["save_error"] == "false_save"]
    caught_missed = [r for r in caught if r["save_error"] == "missed_save"]

    upper_saves = [r for r in records if r["pred_save"] and band.upper_contains(r[delta_key])]
    upper_wrong = [r for r in upper_saves if not r["gold_save"]]
    upper_right = [r for r in upper_saves if r["gold_save"]]
    lower_asks = [r for r in records if band.lower_contains(r[delta_key])]
    lower_caught_missed = [r for r in lower_asks if r["save_error"] == "missed_save"]

    ask_pct = _pct(len(in_band), n)
    caught_pct = _pct(len(caught), len(save_errs))
    return {
        "band": band.name,
        "low": band.low,
        "high": band.high,
        "use_effective": use_effective,
        "n": n,
        "ask_n": len(in_band),
        "ask_pct": ask_pct,
        "save_err_n": len(save_errs),
        "false_save_n": len(false_saves),
        "missed_save_n": len(missed_saves),
        "false_save_from_none_n": sum(1 for r in false_saves if r["gold"] == router.NONE),
        "false_save_from_action_n": sum(1 for r in false_saves if r["gold"] == router.ACTION),
        "caught_n": len(caught),
        "caught_pct": caught_pct,
        "caught_false_save_n": len(caught_false),
        "caught_missed_save_n": len(caught_missed),
        "remaining_err_n": len(save_errs) - len(caught),
        "remaining_false_save_n": len(false_saves) - len(caught_false),
        "remaining_missed_save_n": len(missed_saves) - len(caught_missed),
        "upper_save_n": len(upper_saves),
        "upper_save_pct": _pct(len(upper_saves), n),
        "upper_wrong_save_n": len(upper_wrong),
        "upper_right_save_n": len(upper_right),
        "lower_ask_n": len(lower_asks),
        "lower_caught_missed_n": len(lower_caught_missed),
        "meets_bar": bool(ask_pct <= 5.0 and caught_pct >= 60.0 and len(save_errs) > 0),
    }


def score_action_band(records: list[dict], band: Band) -> dict:
    """Score a band around ACTION threshold, reporting ACTION/NONE confusions separately."""
    n = len(records)
    in_band = [r for r in records if band.contains(r["delta_action"])]
    act_errs = [r for r in records if r["action_error"] != "none"]
    false_act = [r for r in act_errs if r["action_error"] == "false_action"]
    missed_act = [r for r in act_errs if r["action_error"] == "missed_action"]
    caught_act = [r for r in in_band if r["action_error"] != "none"]
    confs = [r for r in records if r["action_none_confusion"]]
    caught_confs = [r for r in in_band if r["action_none_confusion"]]
    return {
        "band": band.name,
        "low": band.low,
        "high": band.high,
        "n": n,
        "ask_n": len(in_band),
        "ask_pct": _pct(len(in_band), n),
        "action_err_n": len(act_errs),
        "false_action_n": len(false_act),
        "missed_action_n": len(missed_act),
        "caught_action_err_n": len(caught_act),
        "caught_action_err_pct": _pct(len(caught_act), len(act_errs)),
        "action_none_confusion_n": len(confs),
        "caught_confusion_n": len(caught_confs),
        "caught_confusion_pct": _pct(len(caught_confs), len(confs)),
    }


def select_best_band(
    dev_records: list[dict],
    max_ask_pct: float = 5.0,
    grid_step: float = 0.25,
    max_width: float = 3.0,
    symmetric_only: bool = False,
    upper_only: bool = False,
    target: str = "save",
    use_effective: bool = False,
) -> tuple[Band, dict]:
    """Select the dev band within max_ask_pct that maximizes error capture."""
    if symmetric_only and upper_only:
        raise ValueError("symmetric_only and upper_only cannot both be True")
    if target not in ("save", "action"):
        raise ValueError(f"unknown target: {target}")

    steps = int(round(max_width / grid_step))
    grid = [round(i * grid_step, 4) for i in range(steps + 1)]
    candidates: list[tuple[tuple[float, float, float, float], Band, dict]] = []

    for low in grid:
        if upper_only and low != 0.0:
            continue
        high_values = [low] if symmetric_only else grid
        for high in high_values:
            if low == 0.0 and high == 0.0:
                continue
            label = (
                f"sym +/-{high:.2f}"
                if symmetric_only
                else f"upper 0/+{high:.2f}"
                if upper_only
                else f"asym -{low:.2f}/+{high:.2f}"
            )
            band = Band(label, low, high)
            if target == "save":
                metrics = score_save_band(dev_records, band, use_effective=use_effective)
                caught_key = "caught_pct"
            else:
                metrics = score_action_band(dev_records, band)
                caught_key = "caught_action_err_pct"
            if metrics["ask_pct"] <= max_ask_pct + 1e-9:
                rank = (-metrics[caught_key], metrics["ask_pct"], round(low + high, 4), low)
                candidates.append((rank, band, metrics))

    if not candidates:
        raise ValueError(f"no band satisfied ask_pct <= {max_ask_pct} on dev set (n={len(dev_records)})")
    candidates.sort(key=lambda item: item[0])
    _, best_band, best_metrics = candidates[0]
    return best_band, best_metrics


def baseline_summary(records: list[dict]) -> dict:
    """Compute exact-intent and binary SAVE metrics matching router_heldout.py."""
    n = len(records)
    right = sum(1 for r in records if r["gold"] == r["pred"])
    none_recs = [r for r in records if r["gold"] == router.NONE]
    call_recs = [r for r in records if r["gold"] != router.NONE]
    save_recs = [r for r in records if r["gold_save"]]
    over_call = sum(1 for r in none_recs if r["pred"] != router.NONE)
    save_on_none = sum(1 for r in none_recs if r["pred_save"])
    missed = sum(1 for r in call_recs if r["pred"] == router.NONE)
    missed_save = sum(1 for r in save_recs if not r["pred_save"])
    false_save = sum(1 for r in records if r["save_error"] == "false_save")
    false_save_action = sum(1 for r in records if r["save_error"] == "false_save" and r["gold"] == router.ACTION)
    action_none_conf = sum(1 for r in records if r["action_none_confusion"])
    return {
        "n": n,
        "right": right,
        "over_call": over_call,
        "no_call_n": len(none_recs),
        "save_on_none": save_on_none,
        "missed": missed,
        "call_n": len(call_recs),
        "missed_save": missed_save,
        "save_n": len(save_recs),
        "false_save": false_save,
        "false_save_on_action": false_save_action,
        "save_err_n": false_save + missed_save,
        "action_none_confusion": action_none_conf,
    }


def _default_tag(model_file: str, encoder_name: str) -> str:
    if model_file == "model.onnx":
        return "fp32"
    if "int8" in model_file or "int8" in encoder_name:
        return "int8"
    return encoder_name


def _format_save_row(s: dict) -> str:
    return (
        f"  {s['band']:18} ask={s['ask_n']:3}/{s['n']:<3} ({s['ask_pct']:5.2f}%)  "
        f"caught={s['caught_n']:2}/{s['save_err_n']:<2} ({s['caught_pct']:5.1f}%) "
        f"[fs={s['caught_false_save_n']}/{s['false_save_n']} ms={s['caught_missed_save_n']}/{s['missed_save_n']}]  "
        f"save_anyway={s['upper_save_n']:2} (wrong={s['upper_wrong_save_n']}/{s['upper_save_n']})  "
        f"bar={'PASS' if s['meets_bar'] else 'fail'}"
    )


def _format_action_row(s: dict) -> str:
    return (
        f"  {s['band']:18} ask={s['ask_n']:3}/{s['n']:<3} ({s['ask_pct']:5.2f}%)  "
        f"act_err={s['caught_action_err_n']:2}/{s['action_err_n']:<2} ({s['caught_action_err_pct']:5.1f}%)  "
        f"act/none_conf={s['caught_confusion_n']:2}/{s['action_none_confusion_n']:<2} ({s['caught_confusion_pct']:5.1f}%)"
    )


def _eval_dev_selected(
    datasets: dict[str, list[dict]],
    combined_dev: list[dict],
    combined_test: list[dict],
    use_effective: bool = False,
) -> dict:
    """Select <=5% dev bands (sym, asym, upper) on combined_dev and heldout_dev and evaluate all splits."""
    sources = {"combined_dev": combined_dev, "heldout_dev": datasets["heldout_dev"]}
    out = {}
    for source_name, dev_set in sources.items():
        modes = {
            "sym": select_best_band(dev_set, symmetric_only=True, use_effective=use_effective),
            "asym": select_best_band(dev_set, use_effective=use_effective),
            "upper": select_best_band(dev_set, upper_only=True, use_effective=use_effective),
        }
        out[source_name] = {}
        for mode_name, (band, dev_metrics) in modes.items():
            out[source_name][mode_name] = {
                "band": {"name": band.name, "low": band.low, "high": band.high},
                "dev": dev_metrics,
                "heldout_dev": score_save_band(datasets["heldout_dev"], band, use_effective=use_effective),
                "long_dev": score_save_band(datasets["long_dev"], band, use_effective=use_effective),
                "heldout_test": score_save_band(datasets["heldout_test"], band, use_effective=use_effective),
                "long_test": score_save_band(datasets["long_test"], band, use_effective=use_effective),
                "combined_test": score_save_band(combined_test, band, use_effective=use_effective),
            }
    return out


def run_study(model_dir: Path, model_file: str, tag: str | None = None) -> dict:
    """Run margin extraction, dev band selection, and test scoring for one router model."""
    encoder = er.CachedEncoder(er.make_encoder(model_dir, model_file))
    embedder = er.load_router(model_dir, model_file, er.APP_SCORER, encoder)
    resolved_tag = tag or _default_tag(model_file, encoder.name)

    datasets = {
        "heldout_dev": extract_margins(embedder, rh.load_heldout(rh.HELDOUT, split="dev"), "heldout"),
        "heldout_test": extract_margins(embedder, rh.load_heldout(rh.HELDOUT, split="test"), "heldout"),
        "long_dev": extract_margins(embedder, rh.load_heldout(LONG, split="dev"), "long"),
        "long_test": extract_margins(embedder, rh.load_heldout(LONG, split="test"), "long"),
    }
    combined_dev = datasets["heldout_dev"] + datasets["long_dev"]
    combined_test = datasets["heldout_test"] + datasets["long_test"]
    splits = {**datasets, "combined_dev": combined_dev, "combined_test": combined_test}

    baselines = {k: baseline_summary(v) for k, v in splits.items()}

    curve_bands = standard_save_bands()
    save_curves = {
        split_name: [score_save_band(recs, band) for band in curve_bands]
        for split_name, recs in splits.items()
    }
    effective_diff_count = {
        split_name: sum(1 for r in recs if abs(r["eff_delta_save"] - r["delta_save"]) > 1e-9)
        for split_name, recs in splits.items()
    }
    effective_save_curves = {
        split_name: [score_save_band(recs, band, use_effective=True) for band in curve_bands]
        for split_name in ("heldout_test", "long_test", "combined_test")
        for recs in [splits[split_name]]
    }

    selected_eval = _eval_dev_selected(datasets, combined_dev, combined_test, use_effective=False)
    selected_eval_effective = _eval_dev_selected(datasets, combined_dev, combined_test, use_effective=True)

    action_bands = standard_action_bands()
    action_curves = {
        split_name: [score_action_band(splits[split_name], band) for band in action_bands]
        for split_name in ("heldout_dev", "long_dev", "combined_dev", "heldout_test", "long_test", "combined_test")
    }

    test_save_errors = [
        {
            "dataset": r["dataset"],
            "id": r["id"],
            "kind": r["kind"],
            "style": r["style"],
            "words": r["words"],
            "gold": r["gold"],
            "pred": r["pred"],
            "save_error": r["save_error"],
            "margin_save": r["margin_save"],
            "delta_save": r["delta_save"],
            "eff_delta_save": r["eff_delta_save"],
            "margin_action": r["margin_action"],
            "delta_action": r["delta_action"],
            "two": r["two"],
            "save_suppressed": r["save_suppressed"],
        }
        for r in combined_test
        if r["save_error"] != "none"
    ]

    all_records = datasets["heldout_dev"] + datasets["heldout_test"] + datasets["long_dev"] + datasets["long_test"]
    summary = {
        "tag": resolved_tag,
        "encoder": encoder.name,
        "model_file": model_file,
        "thresholds": embedder.thresholds,
        "head_words": embedder.head_words,
        "split": embedder.split,
        "baselines": baselines,
        "effective_diff_count": effective_diff_count,
        "dev_selected": selected_eval,
        "dev_selected_effective": selected_eval_effective,
        "save_curves": save_curves,
        "effective_save_curves": effective_save_curves,
        "action_curves": action_curves,
        "test_save_errors": test_save_errors,
    }
    return {"summary": summary, "records": all_records}


def _print_dev_selected(title: str, selected: dict) -> None:
    print(f"\n{title}")
    for source_name, modes in selected.items():
        print(f"  selected on {source_name}:")
        for mode_name, entry in modes.items():
            b = entry["band"]
            print(f"    [{mode_name}] {b['name']} (low={b['low']}, high={b['high']})")
            for eval_split in ("dev", "heldout_test", "long_test", "combined_test"):
                label = source_name if eval_split == "dev" else eval_split
                print(f"      {label:13}: {_format_save_row(entry[eval_split]).strip()}")


def print_study(summary: dict) -> None:
    """Print concise sanity check, dev-selected bands, test curves, and error details."""
    print(f"\n=== Gray-band study: {summary['tag']} ({summary['encoder']}, {summary['model_file']}) ===")
    print(f"thresholds={summary['thresholds']} head_words={summary['head_words']} split={summary['split']}")

    for name in ("heldout_dev", "long_dev", "combined_dev", "heldout_test", "long_test", "combined_test"):
        b = summary["baselines"][name]
        print(
            f"  {name:13}: right {b['right']:3}/{b['n']:<3} | "
            f"save_err {b['save_err_n']:2} (false_save={b['false_save']} [on_none={b['save_on_none']}, on_action={b['false_save_on_action']}], missed_save={b['missed_save']}) | "
            f"act/none_conf={b['action_none_confusion']}"
        )

    _print_dev_selected("-- Dev-selected <=5% SAVE bands (raw delta_save) --", summary["dev_selected"])
    _print_dev_selected("-- Dev-selected <=5% SAVE bands (effective fired-SAVE delta) --", summary["dev_selected_effective"])

    for split_name in ("heldout_test", "long_test", "combined_test"):
        print(f"\n-- SAVE curve on {split_name} (effective diffs={summary['effective_diff_count'][split_name]}) --")
        for row in summary["save_curves"][split_name]:
            print(_format_save_row(row))

    for split_name in ("heldout_test", "long_test", "combined_test"):
        print(f"\n-- ACTION/NONE confusion curve on {split_name} --")
        for row in summary["action_curves"][split_name]:
            print(_format_action_row(row))

    print(f"\n-- Test SAVE errors ({len(summary['test_save_errors'])}) --")
    for e in sorted(summary["test_save_errors"], key=lambda r: (r["dataset"], r["delta_save"])):
        print(
            f"  {e['dataset']:7} {e['id']:10} ({e['kind']:22}) {e['save_error']:11} "
            f"{e['gold']:11}->{e['pred']:11} dS={e['delta_save']:+6.2f} eff_dS={e['eff_delta_save']:+6.2f} "
            f"dA={e['delta_action']:+6.2f} two={str(e['two']):5}"
        )


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model-dir", default=str(er.DEFAULT_MODEL_DIR))
    parser.add_argument("--model-file", default="model.onnx")
    parser.add_argument("--tag", default=None, help="output tag (default: fp32, int8, or encoder name)")
    parser.add_argument("--out-dir", type=Path, default=None, help="directory for margins-<tag>.jsonl and summary-<tag>.json")
    args = parser.parse_args(argv)

    result = run_study(Path(args.model_dir).expanduser(), args.model_file, args.tag)
    summary = result["summary"]
    print_study(summary)

    if args.out_dir is not None:
        args.out_dir.mkdir(parents=True, exist_ok=True)
        tag = summary["tag"]
        margins_path = args.out_dir / f"margins-{tag}.jsonl"
        summary_path = args.out_dir / f"summary-{tag}.json"
        margins_path.write_text("".join(json.dumps(r) + "\n" for r in result["records"]))
        summary_path.write_text(json.dumps(summary, indent=2) + "\n")
        print(f"\nwrote {margins_path} ({len(result['records'])} rows) and {summary_path}")


if __name__ == "__main__":
    main()
