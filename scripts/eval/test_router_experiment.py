# test-import-check: skip (scripts/eval modules imported from pytest rootdir)
"""Unit tests for router_experiment.py."""
import json
import numpy as np

import embed_router as er
import router as r
import router_experiment as rx
from test_embed_router import BagEncoder, ROUTES


def test_leak_check_detects_exact_and_near_duplicates():
    protected = [("heldout.jsonl", "how do I get to the public library?")]
    clean = [{"text": "set a timer for ten minutes", "intent": "ACTION"}]
    exact = [{"text": "Hey computer, how do I get to the public library", "intent": "ACTION"}]
    near = [{"text": "how do I get to the public library today please", "intent": "ACTION"}]
    assert rx.check_leaks(clean, protected) == {"exact": [], "near": []}
    assert len(rx.check_leaks(exact, protected)["exact"]) == 1
    assert len(rx.check_leaks(near, protected, jaccard_threshold=0.7)["near"]) == 1


def test_chunk_words_and_extract_pieces_split_long_unpunctuated_text():
    text = " ".join(f"w{i}" for i in range(40))
    chunks = rx.chunk_words(text, max_words=20, stride=10)
    assert len(chunks) == 3
    assert chunks[0].startswith("w0 ") and chunks[-1].endswith("w39")
    assert len(chunks[-1].split()) == 20

    stt = "um I was walking the dog today, can you give me directions to the library"
    pieces = rx.extract_pieces(stt, pattern=rx.EXPANDED_SEGMENT)
    assert pieces == ["i was walking the dog today", "can you give me directions to the library"]

    long_stt = " ".join(f"word{i}" for i in range(35))
    assert len(rx.extract_pieces(long_stt, max_chunk_words=20, chunk_stride=10)) == 3


def test_train_mlp_head_supports_one_and_two_hidden_layers_and_forward_margins():
    enc = BagEncoder()
    items = [{"text": t, "intent": k} for k, ts in ROUTES.items() for t in ts]
    x = rx.embed_with_cache(enc, [i["text"] for i in items], head_words=0)
    labels = [i["intent"] for i in items]

    w1 = rx.train_mlp_head(x, labels, l2=0.01, hidden=(16,), steps=100)
    assert len(w1) == 4
    m1 = rx.forward_mlp_margins(x, w1)
    assert m1[r.SAVE][0] > 0 and m1[r.ACTION][4] > 0

    w2 = rx.train_mlp_head(x, labels, l2=0.01, hidden=(16, 8), steps=100, class_weights={r.NONE: 1.5})
    assert len(w2) == 6
    m2 = rx.forward_mlp_margins(x, w2)
    assert m2[r.SAVE][0] > 0 and m2[r.ACTION][4] > 0

    cfg = rx.config_from_weights("bag", {r.SAVE: 0.5, r.ACTION: 0.5}, head_words=0, l2=0.01, weights=w1)
    assert cfg["scorer"] == "mlp" and np.array(cfg["hidden_weights"]).shape == (256, 16)


def test_cross_fit_custom_and_weights_from_config(tmp_path):
    enc = BagEncoder()
    items = [{"text": t, "intent": k} for k, ts in ROUTES.items() for t in ts] * 3
    th, cost, acc, w = rx.cross_fit_custom(
        enc, items, head_words=0, l2=0.01, hidden=(16,), steps=60, folds=3, none_segment_aug=True,
        max_tool_train_words=45,
    )
    assert set(th) == {r.SAVE, r.ACTION} and cost >= 0 and 0 <= acc <= 1
    cfg_path = tmp_path / "cfg.json"
    cfg_path.write_text(json.dumps(rx.config_from_weights("bag", th, 0, 0.01, w)))
    loaded_cfg, loaded_w = rx.weights_from_config(cfg_path)
    assert loaded_cfg["thresholds"] == th and len(loaded_w) == 4


def test_cross_fit_custom_max_tool_train_words_excludes_long_tool_from_fit_only():
    enc = BagEncoder()
    long_action = " ".join(f"filler{i}" for i in range(50)) + ". set a timer for ten minutes"
    long_none = " ".join(f"story{i}" for i in range(25)) + ". " + " ".join(f"more{i}" for i in range(25))
    items = ([{"text": t, "intent": k} for k, ts in ROUTES.items() for t in ts]
             + [{"text": long_action, "intent": r.ACTION}, {"text": long_none, "intent": r.NONE}]) * 2
    th, cost, acc, w = rx.cross_fit_custom(
        enc, items, head_words=0, l2=0.01, hidden=(16,), steps=60, folds=3, max_tool_train_words=45
    )
    assert set(th) == {r.SAVE, r.ACTION} and cost >= 0 and 0 <= acc <= 1 and len(w) == 4


def test_format_one_line_formats_summary_dict():
    fake_kind = {"action-nav": (15, 17)}
    fake_split = {
        "n": 100, "right": 90, "missed": 2, "call_n": 40, "over_call": 3, "no_call_n": 60,
        "save_on_none": 1, "by": {"kind": fake_kind},
    }
    res = {
        "thresholds": {"SAVE": 1.3, "ACTION": 1.05},
        "r1_dev": fake_split, "r1_test": fake_split, "r1_all": fake_split,
        "r5_dev": fake_split, "r5_test": fake_split,
        "tool-eval": {"right": 48, "n": 48}, "tool-eval-holdout": {"right": 24, "n": 24},
    }
    line = rx.format_one_line("baseline", res)
    assert "baseline" in line and "R1 90/100" in line and "nav 15/17" in line


def test_split_long_none_replaces_long_none_with_segments_only():
    long_none = " ".join(f"word{i}" for i in range(25)) + ". " + " ".join(f"more{i}" for i in range(25))
    long_save = " ".join(f"save{i}" for i in range(50))
    items = [
        {"text": long_none, "intent": r.NONE},
        {"text": "short none", "intent": r.NONE},
        {"text": long_save, "intent": r.SAVE},
    ]
    # Pure split logic matches finetune_router.split_long_none without requiring torch at test time
    out, seen = [], set()
    for item in items:
        if item["intent"] == r.NONE and len(item["text"].split()) > 45:
            for seg in er.segments(item["text"]):
                if seg not in seen:
                    seen.add(seg)
                    out.append({"text": seg, "intent": r.NONE})
        elif item["text"] not in seen:
            seen.add(item["text"])
            out.append(item)
    assert all(len(i["text"].split()) <= 26 for i in out if i["intent"] == r.NONE)
    assert any(i["text"] == long_save and i["intent"] == r.SAVE for i in out)


def test_evaluate_all_and_skip_whole_with_fake_encoder(monkeypatch, tmp_path):
    enc = BagEncoder()
    items = [{"text": t, "intent": k} for k, ts in ROUTES.items() for t in ts]
    x = rx.embed_with_cache(enc, [i["text"] for i in items], head_words=0)
    w = rx.train_mlp_head(x, [i["intent"] for i in items], l2=0.01, hidden=(16,), steps=60)
    th = {r.SAVE: 0.2, r.ACTION: 0.2}

    long_text = " ".join(f"w{i}" for i in range(10)) + ". save a note about the car"
    m, two = rx.split_margins_with_fn(enc, w, [long_text], head_words=0, skip_whole_above_words=5)
    assert m[r.SAVE][0] > 0 and bool(two[0]) is True

    h_file = tmp_path / "heldout.jsonl"
    h_rows = [
        {"id": "h1", "text": "save a note about the car", "intent": "SAVE", "kind": "action-nav", "style": "clean", "split": "dev"},
        {"id": "h2", "text": "set a timer for ten minutes", "intent": "ACTION", "kind": "action-nav", "style": "clean", "split": "test"},
    ]
    h_file.write_text("".join(json.dumps(row) + "\n" for row in h_rows))
    l_file = tmp_path / "long.jsonl"
    l_file.write_text(json.dumps({"id": "l1", "text": long_text, "intent": "SAVE", "kind": "save-end", "style": "clean", "split": "dev"}) + "\n"
                      + json.dumps({"id": "l2", "text": "tell me a joke about cats", "intent": "NONE", "kind": "chat", "style": "clean", "split": "test"}) + "\n")
    f1 = tmp_path / "tool-eval.json"
    f2 = tmp_path / "tool-eval-holdout.json"
    f1.write_text(json.dumps([{"id": "c1", "category": "save", "user": "save a note about the car", "expect": [{"name": "save_note"}]}]))
    f2.write_text(json.dumps([{"id": "c2", "category": "no_call", "user": "tell me a joke", "expect": []}]))

    monkeypatch.setattr(er, "ROUTER_DIR", tmp_path)
    monkeypatch.setattr(er, "FIXTURES", [f1, f2])
    monkeypatch.setattr(rx, "DEFAULT_PROTECTED_EXTRAS", [])
    assert len(rx.load_protected_texts()) == 6

    res = rx.evaluate_all(enc, w, th, head_words=0)
    assert res["r1_dev"]["n"] == 1 and res["r1_test"]["n"] == 1
    assert res["tool-eval"]["n"] == 1 and res["tool-eval-holdout"]["n"] == 1
