"""Writes what the Python embedding router does on every known message, for the app's Kotlin port to match.

The app runs the same router (core/.../router/) on the phone: the same WordPiece tokenizer, the same MiniLM model, the same "whole message averaged with its first words" embedding, the same split into sentences and
clauses, and the same fitted linear layer and thresholds. Its JVM tests read this file and check, case by case:
  - the normalized text, head words and pieces (segments) of every message
  - token ids for the whole message and for its head words (the tokenizer port, exactly)
  - the route intents and margins, given this file's embeddings of the message and its pieces (the scoring port)
Cases: both eval fixtures, every training sentence, every held-out sentence and every long message (R5), whose
truncated text checks the app's cut to 128 tokens. Vectors are written only for the
fixture cases and the first held-out sentences that split, to keep the file small.

Usage (from scripts/eval, with onnxruntime, tokenizers and numpy installed):
  python export_router_parity.py [--model-dir DIR] [--model-file all-MiniLM-L6-v2-router-int8.litertlm] [--scorer mlp]
writes eval/router/parity-<model>-<scorer>.json
"""
import argparse
import json
from pathlib import Path

import numpy as np

import embed_router as er
from tokenizers import Tokenizer

# Tokenizer edge cases the fixtures do not cover: accents, punctuation runs, digits, emoji, CJK, a word longer
# than WordPiece's 100-character limit, unknown pieces, and messages past the 128-token truncation, one with
# [UNK] words in the part kept.
EDGE_TEXTS = [
    "Café résumé naïve: São Paulo, Zürich & Ångström!",
    "Wi-Fi password is hunter2... (don't tell!) $5.99 @ 7:30pm #notes",
    "remember 🎉 the party is at 6 👍",
    "我的笔记 note this 東京",
    "x" * 120 + " short",
    "supercalifragilisticexpialidocious antidisestablishmentarianism",
    "  Hey   computer,\tremember\nthe   spacing ",
    " ".join(["remember the milk and the eggs and the bread"] * 20),
    " ".join(["x" * 120 + " remember the milk and the eggs"] * 30),  # [UNK] words inside the first 128 tokens
    "ＦＵＬＬＷＩＤＴＨ text and ﬁ ligature",
    "",
]
HELDOUT_VECTORS = 40
MAX_PIECES = 126  # 128 tokens with [CLS] and [SEP]


def main(argv=None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model-dir", default=str(er.DEFAULT_MODEL_DIR))
    parser.add_argument("--model-file", default=er.APP_MODEL_FILE)
    parser.add_argument("--scorer", default=er.APP_SCORER, choices=["linear", "mlp"])
    args = parser.parse_args(argv)

    model_dir = Path(args.model_dir).expanduser()
    encoder = er.make_encoder(model_dir, args.model_file)
    router = er.load_router(model_dir, args.model_file, args.scorer, er.CachedEncoder(encoder))
    tokenizer = Tokenizer.from_file(str(model_dir / "tokenizer.json"))
    tokenizer.no_padding()
    tokenizer.no_truncation()

    def ids(text: str) -> list[int]:
        """[CLS], the first MAX_PIECES pieces and [SEP], as the app's tokenizer cuts a message."""
        enc = tokenizer.encode(text)
        return enc.ids[:1 + MAX_PIECES] + enc.ids[-1:] if len(enc.ids) > MAX_PIECES + 2 else enc.ids

    def truncate(text: str) -> str | None:
        """The words that make up a longer message's first MAX_PIECES pieces, as normalized text, as
        WordPieceTokenizer.truncate writes them for the app's EmbeddingEngine; None when the message fits. Whole words
        stay as they are (a word with no piece stays the word, never "[UNK]"); a word cut partway is its kept pieces."""
        words = [w for w, _ in tokenizer.pre_tokenizer.pre_tokenize_str(tokenizer.normalizer.normalize_str(text))]
        kept, count = [], 0
        for word in words:
            pieces = [t.value for t in tokenizer.model.tokenize(word)]
            if count + len(pieces) > MAX_PIECES:
                room = pieces[:MAX_PIECES - count]
                if room:
                    kept.append("".join(p.removeprefix("##") for p in room))
                return " ".join(kept)
            kept.append(word)
            count += len(pieces)
        return None

    cases = []
    for fixture in er.FIXTURES:
        for case in json.loads(fixture.read_text()):
            cases.append({"source": fixture.name, "id": case["id"], "text": case["user"], "vector": True})
    cases += [{"source": "training", "id": f"train-{i}", "text": item["text"], "vector": False}
              for i, item in enumerate(er.load_pool())]
    heldout = [json.loads(line) for line in (er.ROUTER_DIR / "heldout.jsonl").read_text().splitlines() if line.strip()]
    split_rows = [row["id"] for row in heldout if er.segments(row["text"])][:HELDOUT_VECTORS]
    cases += [{"source": "heldout.jsonl", "id": row["id"], "text": row["text"], "vector": row["id"] in split_rows}
              for row in heldout]
    long = [json.loads(line) for line in (er.ROUTER_DIR / "long.jsonl").read_text().splitlines() if line.strip()]
    cases += [{"source": "long.jsonl", "id": row["id"], "text": row["text"], "vector": False} for row in long]

    out = []
    for case in cases:
        text = case["text"]
        normalized = er.normalize(text)
        head = " ".join(normalized.split()[: router.head_words])
        vector = router.embed([text])
        pieces = er.segments(text)
        _, margins, _ = router.split_margins([text])
        d = router.decide(text)
        row = {"source": case["source"], "id": case["id"], "text": text, "normalized": normalized, "head": head,
               "segments": pieces, "ids": ids(normalized), "head_ids": ids(head),
               "margins": {r: round(float(m[0]), 6) for r, m in margins.items()}, "intent": d.intent}
        if cut := truncate(normalized):
            row["truncated"] = cut
        if case["vector"]:
            row["vector"] = [round(float(v), 7) for v in vector[0]]
            vectors = router.embed(pieces) if pieces else []
            row["segment_vectors"] = [[round(float(v), 7) for v in vec] for vec in vectors]
        out.append(row)
    edges = [{"text": t, "ids": ids(t), **({"truncated": cut} if (cut := truncate(t)) else {})} for t in EDGE_TEXTS]

    path = er.ROUTER_DIR / f"parity-{encoder.name}-{args.scorer}.json"
    data = {"_comment": "Written by scripts/eval/export_router_parity.py; read by the app's router tests.",
            "model": encoder.name, "scorer": args.scorer, "head_words": router.head_words, "split": router.split,
            "thresholds": router.thresholds, "cases": out, "tokenizer_edges": edges}
    path.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n")
    counts = {}
    for row in out:
        counts[row["intent"]] = counts.get(row["intent"], 0) + 1
    print(f"wrote {path} ({path.stat().st_size / 1e3:.0f} KB): {len(out)} cases {counts}, {len(edges)} tokenizer edges")


if __name__ == "__main__":
    main()
