# test-import-check: skip (gray_band, embed_router and router are scripts/eval modules, imported from the pytest rootdir like the sibling tests)
"""Model-free unit tests for gray_band.py."""
import re
import zlib

import numpy as np
import pytest

import embed_router as er
import gray_band as gb
import router as r


class FakeEncoder:
    """Hashed bag-of-words encoder for deterministic model-free router tests."""

    name = "fake"

    def __init__(self, dims: int = 128):
        self.dims = dims

    def encode(self, texts: list[str]) -> np.ndarray:
        out = np.zeros((len(texts), self.dims))
        for i, text in enumerate(texts):
            for word in re.findall(r"[a-z']+", text.lower()):
                out[i, zlib.crc32(word.encode()) % self.dims] += 1.0
            out[i, -1] += 0.01
        return out / np.linalg.norm(out, axis=1, keepdims=True)


ROUTES = {
    r.SAVE: ["remember that the code is 12", "save a note about the car", "write down the plumber number"],
    r.ACTION: ["set a timer for ten minutes", "remind me in five minutes", "directions to the store"],
    r.NONE: ["tell me a joke", "how are you", "what is the capital of france"],
}

THRESHOLDS = {r.SAVE: 1.0, r.ACTION: 1.3}


def test_classify_record_binary_save_and_action_none_confusion():
    fs_none = gb.classify_record("NONE", "SAVE", 1.2, 0.1, THRESHOLDS, two=False)
    assert fs_none["gold_save"] is False
    assert fs_none["pred_save"] is True
    assert fs_none["save_error"] == "false_save"
    assert fs_none["action_none_confusion"] is False
    assert fs_none["delta_save"] == pytest.approx(0.2)

    fs_action = gb.classify_record("ACTION", "SAVE+ACTION", 1.5, 2.5, THRESHOLDS, two=True)
    assert fs_action["save_error"] == "false_save"
    assert fs_action["action_none_confusion"] is False

    ms_none = gb.classify_record("SAVE", "NONE", 0.6, -1.0, THRESHOLDS, two=False)
    assert ms_none["gold_save"] is True
    assert ms_none["pred_save"] is False
    assert ms_none["save_error"] == "missed_save"
    assert ms_none["delta_save"] == pytest.approx(-0.4)

    ms_action = gb.classify_record("SAVE+ACTION", "ACTION", 1.4, 2.5, THRESHOLDS, two=False)
    assert ms_action["save_error"] == "missed_save"
    assert ms_action["save_suppressed"] is True
    assert ms_action["eff_delta_save"] == pytest.approx(1.4 - 2.5)

    for gold, pred in [("ACTION", "NONE"), ("NONE", "ACTION"), ("SAVE", "SAVE+ACTION")]:
        conf = gb.classify_record(gold, pred, 1.5 if "SAVE" in gold else 0.0, 1.2, THRESHOLDS, two=True)
        assert conf["save_error"] == "none"
        assert conf["action_none_confusion"] is True

    # (eff_delta_save >= 0) == pred_save across normal, tied, and suppressed cases
    for ms, ma, two in [(1.0, 0.5, False), (0.99, 0.5, False), (1.3, 1.3, False), (1.4, 2.5, False), (1.4, 2.5, True)]:
        pred = str(er.predict({r.SAVE: np.array([ms]), r.ACTION: np.array([ma])}, THRESHOLDS, np.array([two]))[0])
        cls = gb.classify_record("NONE", pred, ms, ma, THRESHOLDS, two=two)
        assert (cls["eff_delta_save"] >= 0.0) is cls["pred_save"]


def test_score_save_band_boundaries_bar_and_save_anyway():
    records = [
        {
            "gold": "NONE",
            "pred": "SAVE",
            "gold_save": False,
            "pred_save": True,
            "save_error": "false_save",
            "delta_save": 0.5,
            "eff_delta_save": 0.5,
        },
        {
            "gold": "SAVE",
            "pred": "NONE",
            "gold_save": True,
            "pred_save": False,
            "save_error": "missed_save",
            "delta_save": -0.25,
            "eff_delta_save": -0.25,
        },
        {
            "gold": "SAVE",
            "pred": "SAVE",
            "gold_save": True,
            "pred_save": True,
            "save_error": "none",
            "delta_save": 0.4,
            "eff_delta_save": 0.4,
        },
        {
            "gold": "ACTION",
            "pred": "ACTION",
            "gold_save": False,
            "pred_save": False,
            "save_error": "none",
            "delta_save": 0.3,
            "eff_delta_save": -1.2,
        },
        *[
            {
                "gold": "NONE",
                "pred": "NONE",
                "gold_save": False,
                "pred_save": False,
                "save_error": "none",
                "delta_save": -3.0,
                "eff_delta_save": -3.0,
            }
            for _ in range(96)
        ],
    ]

    band = gb.Band("asym -0.25/+0.50", 0.25, 0.50)
    res = gb.score_save_band(records, band)
    assert res["n"] == 100
    assert res["ask_n"] == 4
    assert res["ask_pct"] == 4.0
    assert res["caught_n"] == 2
    assert res["caught_pct"] == 100.0
    assert res["remaining_err_n"] == 0
    assert res["upper_save_n"] == 2  # excludes ACTION->ACTION whose pred_save is False
    assert res["upper_wrong_save_n"] == 1
    assert res["upper_right_save_n"] == 1
    assert res["lower_ask_n"] == 1
    assert res["lower_caught_missed_n"] == 1
    assert res["meets_bar"] is True

    eff_res = gb.score_save_band(records, band, use_effective=True)
    assert eff_res["ask_n"] == 3  # suppressed ACTION->ACTION falls outside [-0.25, +0.50]


def test_score_action_band_separates_action_errors_and_confusions():
    records = [
        {"delta_action": 0.2, "action_error": "false_action", "action_none_confusion": True},
        {"delta_action": -0.4, "action_error": "missed_action", "action_none_confusion": True},
        {"delta_action": -1.0, "action_error": "missed_action", "action_none_confusion": False},
        {"delta_action": -3.0, "action_error": "none", "action_none_confusion": False},
    ]
    res = gb.score_action_band(records, gb.Band("sym +/-0.50", 0.50, 0.50))
    assert res["ask_n"] == 2
    assert res["action_err_n"] == 3
    assert res["caught_action_err_n"] == 2
    assert res["action_none_confusion_n"] == 2
    assert res["caught_confusion_n"] == 2
    assert res["caught_confusion_pct"] == 100.0


def test_select_best_band_respects_ask_budget_modes_and_ties():
    dev = [
        {"gold": "NONE", "pred": "SAVE", "gold_save": False, "pred_save": True, "save_error": "false_save", "delta_save": 0.25, "eff_delta_save": 0.25},
        {"gold": "NONE", "pred": "SAVE", "gold_save": False, "pred_save": True, "save_error": "false_save", "delta_save": 0.75, "eff_delta_save": 0.75},
        {"gold": "SAVE", "pred": "NONE", "gold_save": True, "pred_save": False, "save_error": "missed_save", "delta_save": -0.50, "eff_delta_save": -0.50},
        *[
            {"gold": "NONE", "pred": "NONE", "gold_save": False, "pred_save": False, "save_error": "none", "delta_save": -4.0, "eff_delta_save": -4.0}
            for _ in range(97)
        ],
    ]
    sym_band, sym_metrics = gb.select_best_band(dev, max_ask_pct=5.0, grid_step=0.25, max_width=1.0, symmetric_only=True)
    assert sym_band == gb.Band("sym +/-0.75", 0.75, 0.75)
    assert sym_metrics["caught_n"] == 3
    assert sym_metrics["ask_pct"] == 3.0

    asym_band, asym_metrics = gb.select_best_band(dev, max_ask_pct=5.0, grid_step=0.25, max_width=1.0)
    assert asym_band == gb.Band("asym -0.50/+0.75", 0.50, 0.75)
    assert asym_metrics["caught_n"] == 3

    up_band, up_metrics = gb.select_best_band(dev, max_ask_pct=5.0, grid_step=0.25, max_width=1.0, upper_only=True)
    assert up_band == gb.Band("upper 0/+0.75", 0.0, 0.75)
    assert up_metrics["caught_n"] == 2

    with pytest.raises(ValueError, match="ask_pct"):
        gb.select_best_band(dev, max_ask_pct=0.5, grid_step=0.25, max_width=1.0, symmetric_only=True)


def test_extract_margins_matches_embedding_router_decide():
    embedder = er.EmbeddingRouter(
        FakeEncoder(),
        ROUTES,
        "knn",
        thresholds={r.SAVE: 0.05, r.ACTION: 0.05},
        head_words=3,
        top_k=1,
    )
    rows = [
        {"id": "1", "split": "dev", "kind": "save-plain", "style": "clean", "intent": "SAVE", "text": "save a note about the car"},
        {"id": "2", "split": "dev", "kind": "action-timer", "style": "clean", "intent": "ACTION", "text": "set a timer for ten minutes"},
        {"id": "3", "split": "dev", "kind": "story", "style": "ramble", "intent": "SAVE", "text": "we walked to the park today. write down the plumber number"},
        {"id": "4", "split": "dev", "kind": "none-chat", "style": "clean", "intent": "NONE", "text": "what is the capital of france"},
    ]
    extracted = gb.extract_margins(embedder, rows, "heldout")
    _, split_m, split_two = embedder.split_margins([row["text"] for row in rows])
    for i, (row, rec) in enumerate(zip(rows, extracted)):
        decision = embedder.decide(row["text"])
        assert rec["pred"] == decision.intent
        assert rec["two"] is bool(split_two[i])
        assert rec["margin_save"] == pytest.approx(float(split_m[r.SAVE][i]), abs=1e-6)
        assert rec["margin_action"] == pytest.approx(float(split_m[r.ACTION][i]), abs=1e-6)
        assert rec["delta_save"] == pytest.approx(float(split_m[r.SAVE][i]) - 0.05, abs=1e-6)
        assert rec["delta_action"] == pytest.approx(float(split_m[r.ACTION][i]) - 0.05, abs=1e-6)
