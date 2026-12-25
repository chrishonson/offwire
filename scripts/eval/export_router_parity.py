"""Writes what the Python card-379 request tagger does on the R1 and R5 test sets, for the Kotlin port to match.

The app runs the same tagger (core/.../router/) on the phone: the same WordPiece tokenizer (max_length=512), the
same top-2 fine-tuned MiniLM ONNX model (last_hidden_state, no mean-pooling), the same 384 -> 5 linear head, and
the same exclusive 2-token span margin decoder. Its JVM test reads this file and checks:
  - token ids for all 818 test cases (R1/R5 test, punctuated and stripped) and tokenizer edge cases
  - forwardHead logits, margins, and intent on 16 diverse hidden-state cases (including >128-token R5)
  - margins, intent, and exact card-379 accuracy counts on all 818 test cases from Python's content logits

Usage (from repo root, with onnxruntime, tokenizers and numpy installed):
  python scripts/eval/export_router_parity.py [--run-dir DIR]
writes eval/router/parity-all-MiniLM-L6-v2-tagger-linear.json
"""
import argparse
import json
from pathlib import Path

import numpy as np

import embed_router as er
import request_tagger as rt
import router_heldout as rh

MAX_LENGTH = 512
DEFAULT_RUN_DIR = Path.home() / "models" / "card-379" / "top2_linear_r1"
FALLBACK_RUN_DIR = Path.home() / "models" / "all-MiniLM-L6-v2-tagger"

# Tokenizer edge cases including accents, punctuation, emoji, CJK, >100-char word, unknown pieces, >128 tokens.
EDGE_TEXTS = [
    "Café résumé naïve: São Paulo, Zürich & Ångström!",
    "Wi-Fi password is hunter2... (don't tell!) $5.99 @ 7:30pm #notes",
    "remember 🎉 the party is at 6 👍",
    "我的笔记 note this 東京",
    "x" * 120 + " short",
    "supercalifragilisticexpialidocious antidisestablishmentarianism",
    "  Hey   computer,\tremember\nthe   spacing ",
    " ".join(["remember the milk and the eggs and the bread"] * 20),
    "ＦＵＬＬＷＩＤＴＨ text and ﬁ ligature",
    "",
]


def _pick_hidden_cases(split_cases: list[dict], split_raw: dict[str, tuple[np.ndarray, np.ndarray, np.ndarray]]):
    """Pick 4 diverse cases per split (NONE, SAVE, ACTION, SAVE+ACTION), preferring >128 tokens for R5."""
    picked: list[dict] = []
    used_ids: set[str] = set()
    target_intents = ["NONE", "SAVE", "ACTION", "SAVE+ACTION"]
    for intent in target_intents:
        candidates = [c for c in split_cases if c["intent"] == intent and c["id"] not in used_ids]
        if not candidates:
            continue
        # For R5, prefer the longest candidate first so >128-token messages are exercised end-to-end.
        if split_cases[0]["split"].startswith("r5_"):
            candidates.sort(key=lambda c: len(c["ids"]), reverse=True)
        chosen = candidates[0]
        used_ids.add(chosen["id"])
        hidden, logits, _ = split_raw[chosen["id"]]
        picked.append({
            "split": chosen["split"],
            "id": chosen["id"],
            "text": chosen["text"],
            "hidden": np.round(hidden, 6).tolist(),
            "logits": np.round(logits, 5).tolist(),
            "margins": chosen["margins"],
            "intent": chosen["intent"],
        })
    return picked


def main(argv=None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--run-dir", type=Path, default=None)
    args = parser.parse_args(argv)

    run_dir = args.run_dir.expanduser() if args.run_dir else (
        DEFAULT_RUN_DIR if DEFAULT_RUN_DIR.is_dir() else FALLBACK_RUN_DIR
    )
    tagger = rt.RequestTagger.from_dir(run_dir, backend="onnx", threads=1)
    tokenizer = tagger.encoder.tokenizer

    r1_test = rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")
    r5_test = rh.load_heldout(er.ROUTER_DIR / "long.jsonl", split="test")
    splits = [
        ("r1_test", r1_test),
        ("r1_test_nopunct", rt._strip_rows(r1_test)),
        ("r5_test", r5_test),
        ("r5_test_nopunct", rt._strip_rows(r5_test)),
    ]

    all_cases: list[dict] = []
    hidden_cases: list[dict] = []
    summary: dict[str, str] = {}

    for split_name, rows in splits:
        split_cases: list[dict] = []
        split_raw: dict[str, tuple[np.ndarray, np.ndarray, np.ndarray]] = {}
        right = 0
        for row in rows:
            text = row["text"]
            enc = tokenizer.encode(text)
            hidden, content_mask = tagger.encoder.encode_tokens(text)
            logits = rt.forward_head_numpy(hidden, tagger.weights, tagger.head_type)
            scores = rt.max_span_scores(
                logits, content_mask, min_span=tagger.min_span, mode=tagger.mode, exclusive=tagger.exclusive
            )
            intent, _ = rt.decode_spans(
                logits, content_mask, tagger.thresholds,
                min_span=tagger.min_span, mode=tagger.mode, exclusive=tagger.exclusive
            )
            if intent == row["intent"]:
                right += 1
            case_obj = {
                "split": split_name,
                "id": row["id"],
                "text": text,
                "gold": row["intent"],
                "ids": enc.ids,
                "content_logits": np.round(logits[content_mask], 5).tolist(),
                "margins": {k: round(float(v), 6) for k, v in scores.items()},
                "intent": intent,
            }
            split_cases.append(case_obj)
            split_raw[row["id"]] = (hidden, logits, content_mask)
        all_cases.extend(split_cases)
        hidden_cases.extend(_pick_hidden_cases(split_cases, split_raw))
        summary[split_name] = f"{right}/{len(rows)}"

    edges = [{"text": t, "ids": tokenizer.encode(t).ids} for t in EDGE_TEXTS]
    out_path = er.ROUTER_DIR / "parity-all-MiniLM-L6-v2-tagger-linear.json"
    data = {
        "_comment": "Written by scripts/eval/export_router_parity.py; read by RouterParityTest.",
        "model": "all-MiniLM-L6-v2-tagger-top2_linear_r1",
        "head_type": tagger.head_type,
        "tags": list(rt.TAGS),
        "thresholds": tagger.thresholds,
        "min_span": tagger.min_span,
        "mode": tagger.mode,
        "exclusive": tagger.exclusive,
        "max_length": MAX_LENGTH,
        "cases": all_cases,
        "hidden_cases": hidden_cases,
        "tokenizer_edges": edges,
    }
    out_path.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n")
    max_hidden_len = max(len(h["hidden"]) for h in hidden_cases)
    print(
        f"wrote {out_path} ({out_path.stat().st_size / 1e6:.2f} MB): "
        f"{len(all_cases)} cases, {len(hidden_cases)} hidden_cases (max_len={max_hidden_len}), "
        f"{len(edges)} tokenizer_edges"
    )
    print(f"scores: {summary}")


if __name__ == "__main__":
    main()
