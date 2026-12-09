"""Unit tests for scripts/eval/gemma_probe.py."""
import re
import sys
from pathlib import Path

import numpy as np
import pytest

EVAL_DIR = Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import embed_router as er  # noqa: E402
import gemma_probe as gp  # noqa: E402
import gemma_probe_litert as gpl  # noqa: E402
import router  # noqa: E402
import router_heldout as rh  # noqa: E402

SYS_KT = gp.REPO / "core" / "src" / "commonMain" / "kotlin" / "com" / "chrishonson" / "gemmavoice" / "llm" / "SystemInstruction.kt"


def _kt_const(src: str, name: str) -> str:
    m = re.search(rf'private const val {name} = ((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)', src)
    assert m, f"missing {name} in SystemInstruction.kt"
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
    return "".join(parts).encode("utf-8").decode("unicode_escape")


def test_routed_system_instruction_matches_kotlin():
    src = SYS_KT.read_text()
    prompt = gp.routed_system_instruction(assistant_name="Computer", notes=(), save_note=False)
    for const_name in ("NO_LIVE", "LIMITS", "OWN_KNOWLEDGE", "PUSHBACK"):
        assert _kt_const(src, const_name) in prompt
    for absent in ("NO_FLATTERY", "SHORTER_ON_ASK", "REACH_BACK", "HONEST", "RECAP_NOTES"):
        assert _kt_const(src, absent) not in prompt
    assert "No notes yet.\n" in prompt
    assert "You are Computer, a voice assistant running fully on this phone." in prompt
    assert "This message does not, so you have no tools in this reply." in prompt

    prompt_e4b = gp.routed_system_instruction(assistant_name="Computer", notes=("a",), save_note=False, shorter_on_ask=True)
    for const_name in ("NO_FLATTERY", "SHORTER_ON_ASK", "REACH_BACK", "HONEST", "RECAP_NOTES"):
        assert _kt_const(src, const_name) in prompt_e4b


def test_selected_layers_for_35():
    assert gp.selected_layers(35) == [4, 8, 12, 16, 20, 24, 28, 32, 33, 34, 35]


def test_pool_hidden_states_normal_and_short():
    h = np.arange(10 * 4, dtype=np.float32).reshape(10, 4)
    last, mean8 = gp.pool_hidden_states(h, tail_k=8)
    np.testing.assert_allclose(last, h[-1])
    np.testing.assert_allclose(mean8, h[-8:].mean(axis=0))

    h_short = np.arange(3 * 4, dtype=np.float32).reshape(3, 4)
    last_s, mean8_s = gp.pool_hidden_states(h_short, tail_k=8)
    np.testing.assert_allclose(last_s, h_short[-1])
    np.testing.assert_allclose(mean8_s, h_short.mean(axis=0))


def test_synthetic_two_margin_probe_supports_save_plus_action():
    rng = np.random.default_rng(7)
    n_per = 30
    x_none = rng.normal([0.0, 0.0, 0.0], 0.15, size=(n_per, 3))
    x_save = rng.normal([3.0, 0.0, 0.0], 0.15, size=(n_per, 3))
    x_act = rng.normal([0.0, 3.0, 0.0], 0.15, size=(n_per, 3))
    x_both = rng.normal([3.0, 3.0, 0.0], 0.15, size=(n_per, 3))
    x = np.vstack([x_none, x_save, x_act, x_both])
    intents = (
        [router.NONE] * n_per
        + [router.SAVE] * n_per
        + [router.ACTION] * n_per
        + [f"{router.SAVE}+{router.ACTION}"] * n_per
    )
    rows = [{"text": f"msg {i}", "intent": intent} for i, intent in enumerate(intents)]

    best, _ = gp.select_probe_config({("syn",): x}, rows, c_grid=(0.1, 1.0), threshold_grid=np.round(np.arange(-3.0, 3.1, 0.25), 2))
    assert best["oof_acc"] >= 0.98

    preds, _ = gp.fit_and_predict_probe(x, intents, x, best["C"], best["thresholds"])
    assert (preds == np.array(intents)).mean() >= 0.98


def test_binary_save_metrics_semantics():
    rows = [
        {"intent": router.NONE},
        {"intent": router.ACTION},
        {"intent": router.SAVE},
        {"intent": f"{router.SAVE}+{router.ACTION}"},
        {"intent": f"{router.SAVE}+{router.ACTION}"},
    ]
    preds = [router.SAVE, router.NONE, router.NONE, f"{router.SAVE}+{router.ACTION}", router.SAVE]
    m = gp.binary_save_metrics(rows, preds)
    assert m["binary_right"] == 3
    assert m["binary_errors"] == 2
    assert m["false_save"] == 1
    assert m["false_save_on_none"] == 1
    assert m["false_save_on_action"] == 0
    assert m["missed_save"] == 1
    assert m["same_save_mismatches"] == 2
    assert "action_none_confusions" not in m
    assert m["binary_errors"] + m["same_save_mismatches"] == 4


def test_extract_gemma_split_uses_pool_hidden_states(tmp_path, monkeypatch):
    import types
    import torch

    calls = []
    orig_pool = gp.pool_hidden_states

    def spy_pool(hidden, tail_k=8):
        calls.append((hidden.shape, tail_k))
        return orig_pool(hidden, tail_k=tail_k)

    monkeypatch.setattr(gp, "pool_hidden_states", spy_pool)

    class FakeTokenizer:
        bos_token_id = 2

        def apply_chat_template(self, msgs, tokenize=False, add_generation_prompt=True):
            return msgs[-1]["content"]

        def __call__(self, rendered, return_tensors="pt", add_special_tokens=False):
            n_tok = 10 if "long" in rendered else 3
            return {"input_ids": torch.tensor([[2] + list(range(10, 10 + n_tok - 1))], dtype=torch.long)}

    class FakeModel:
        config = types.SimpleNamespace(hidden_size=4)

        def __call__(self, input_ids, output_hidden_states=True, use_cache=False):
            seq_len = input_ids.shape[1]
            h0 = torch.zeros((1, seq_len, 4), dtype=torch.float32)
            h1 = torch.arange(seq_len * 4, dtype=torch.float32).reshape(1, seq_len, 4)
            h2 = h1 + 100.0
            return types.SimpleNamespace(hidden_states=(h0, h1, h2))

    out_path = tmp_path / "e2b_test.npz"
    summary = gp.extract_gemma_split(
        FakeModel(),
        FakeTokenizer(),
        "cpu",
        ["short", "long message"],
        "sys",
        [1, 2],
        out_path,
        warmup=0,
        log=lambda *_: None,
    )
    assert summary["n"] == 2
    assert len(calls) == 4
    data = np.load(out_path)
    expected_short = np.arange(3 * 4, dtype=np.float32).reshape(3, 4)
    np.testing.assert_allclose(data["last"][0, 0], expected_short[-1])
    np.testing.assert_allclose(data["mean8"][0, 0], expected_short.mean(axis=0))
    expected_long = np.arange(10 * 4, dtype=np.float32).reshape(10, 4) + 100.0
    np.testing.assert_allclose(data["last"][1, 1], expected_long[-1])
    np.testing.assert_allclose(data["mean8"][1, 1], expected_long[-8:].mean(axis=0))


def test_predict_segmented_probe_and_rules_overlay():
    texts = [
        "we landed and it rained. remember my gate code 42",
        "save the code, timer for 5 min",
        "single sentence over both thresholds",
    ]
    whole_margins = {
        router.SAVE: np.array([-2.0, -2.0, 2.0]),
        router.ACTION: np.array([-2.0, -2.0, 1.5]),
    }
    pieces = [
        ["we landed and it rained", "remember my gate code 42"],
        ["save the code", "timer for 5 min"],
        [],
    ]
    seg_margins = {
        router.SAVE: np.array([-1.0, 1.5, 1.5, -1.0]),
        router.ACTION: np.array([-1.0, -1.0, -1.0, 1.2]),
    }
    thresholds = {router.SAVE: -0.5, router.ACTION: 0.8}
    preds, _ = gp.predict_segmented_probe(texts, whole_margins, pieces, seg_margins, thresholds)
    assert preds.tolist() == [router.SAVE, f"{router.SAVE}+{router.ACTION}", router.SAVE]

    t_summary = gp.segmented_timing(
        np.array([0.5, 0.4, 0.3]),
        pieces,
        np.array([0.1, 0.2, 0.1, 0.1]),
    )
    assert t_summary["split_n"] == 2
    assert t_summary["seg_count"] == 4
    assert t_summary["median_ms"] == pytest.approx(600.0, abs=0.1)

    overlay = gp.apply_rules_overlay(
        [
            "Remind me in 20 minutes to check the oven",
            "Remember that movie with the talking dog?",
            "What's on my calendar today?",
        ],
        [router.NONE, router.NONE, router.ACTION],
    )
    assert overlay == [router.ACTION, router.NONE, router.ACTION]


def test_pool_and_test_splits_have_no_text_overlap():
    pool_texts = {r["text"] for r in er.load_pool()}
    r1_test = {r["text"] for r in rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")}
    r5_test = {r["text"] for r in rh.load_heldout(gp.LONG_PATH, split="test")}
    assert pool_texts.isdisjoint(r1_test)
    assert pool_texts.isdisjoint(r5_test)


def test_litert_proxy_helpers():
    y = np.array([1, 1, 0, 0])
    s = np.array([2.0, 1.0, -1.0, -2.0])
    assert gpl._roc_auc(y, s) == 1.0

    thresh, cost = gpl._best_binary_threshold(s, y.astype(bool), none_cost=2.0)
    assert cost == 0.0
    assert -1.0 < thresh < 1.0

    pool = er.load_pool()
    sub = gpl._pool_calibration_subset(pool, n_per_class=25, seed=0)
    assert len(sub) == 50
    n_save = sum(router.SAVE in r["intent"].split("+") for r in sub)
    assert n_save == 25


def test_split_segments_preserves_original_casing():
    rows = [
        {"text": "Hey computer, take me to Main Street and note Dr. Lund is our dentist."},
        {"text": "Okay, the vet called about Pepper. Can you write that down?"},
        {"text": "Save this"},
    ]
    pieces, flat = gp.split_segments(rows)
    assert pieces == [
        ["Hey computer, take me to Main Street", "note Dr", "Lund is our dentist."],
        ["Okay, the vet called about Pepper", "Can you write that down?"],
        [],
    ]
    assert flat == [
        "Hey computer, take me to Main Street",
        "note Dr",
        "Lund is our dentist.",
        "Okay, the vet called about Pepper",
        "Can you write that down?",
    ]
    # embed_router.segments() for the shipped router remains unchanged (lowercased + prefix-stripped).
    assert er.segments(rows[0]["text"]) == [
        "take me to main street",
        "note dr",
        "lund is our dentist.",
    ]


def test_run_eval_skips_segmented_when_seg_cache_missing(tmp_path, monkeypatch, capsys):
    import json
    import types

    cache_dir = tmp_path / "cache"
    out_dir = tmp_path / "out"
    cache_dir.mkdir()

    intents_4 = [router.NONE, router.SAVE, router.ACTION, f"{router.SAVE}+{router.ACTION}"]
    pool_rows = [
        {"text": f"pool {i}", "intent": intents_4[i % 4]}
        for i in range(40)
    ]
    r1_rows = [
        {"text": f"r1 {i}", "intent": intent, "kind": "k", "style": "clean"}
        for i, intent in enumerate(intents_4)
    ]
    r5_rows = [
        {"text": f"r5 {i}", "intent": intent, "kind": "k", "style": "clean"}
        for i, intent in enumerate(intents_4)
    ]

    monkeypatch.setattr(er, "load_pool", lambda: pool_rows)
    monkeypatch.setattr(
        rh,
        "load_heldout",
        lambda path, split="all": r1_rows if path == er.ROUTER_DIR / "heldout.jsonl" else r5_rows,
    )

    rng = np.random.default_rng(123)

    def _save_e2b(path: Path, n: int) -> None:
        feat = rng.normal(size=(n, 1, 3)).astype(np.float32)
        np.savez(
            path,
            last=feat,
            mean8=feat,
            layers=np.array([4], dtype=np.int32),
            times_s=np.full(n, 0.01, dtype=np.float64),
            token_lens=np.full(n, 5, dtype=np.int32),
        )

    _save_e2b(cache_dir / "e2b_pool.npz", len(pool_rows))
    _save_e2b(cache_dir / "e2b_r1_test.npz", len(r1_rows))
    _save_e2b(cache_dir / "e2b_r5_test.npz", len(r5_rows))
    # Present one segment cache and omit the other to verify missing either triggers skip without loading.
    np.savez(cache_dir / "e2b_r1_test_segs.npz", dummy=np.array([1]))

    np.savez(
        cache_dir / "minilm_stock.npz",
        pool_x=rng.normal(size=(len(pool_rows), 3)).astype(np.float32),
        r1_test_x=rng.normal(size=(len(r1_rows), 3)).astype(np.float32),
        r5_test_x=rng.normal(size=(len(r5_rows), 3)).astype(np.float32),
        pool_t=np.full(len(pool_rows), 0.001, dtype=np.float64),
        r1_test_t=np.full(len(r1_rows), 0.001, dtype=np.float64),
        r5_test_t=np.full(len(r5_rows), 0.001, dtype=np.float64),
    )

    args = types.SimpleNamespace(cache_dir=str(cache_dir), out_dir=str(out_dir), skip_shipped=True)
    results = gp.run_eval(args, c_grid=(1.0,), threshold_grid=np.array([-0.5, 0.0, 0.5]))

    assert "gemma_e2b_probe" in results
    assert "minilm_stock_probe" in results
    assert "gemma_e2b_probe_segmented" not in results
    assert "gemma_e2b_probe_segmented_with_rules" not in results

    out_json = json.loads((out_dir / "results.json").read_text())
    assert "gemma_e2b_probe_segmented" not in out_json
    assert "gemma_e2b_probe_segmented_with_rules" not in out_json

    captured = capsys.readouterr().out
    assert "warning" in captured.lower()
    assert "e2b_r5_test_segs.npz" in captured
