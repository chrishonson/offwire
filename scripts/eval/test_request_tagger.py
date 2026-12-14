# test-import-check: skip (scripts/eval modules imported from pytest rootdir)
"""Model-free unit tests for request_tagger.py: data composition, WordPiece BIO labeling, and span decoding."""
import numpy as np
import pytest

import embed_router as er
import request_tagger as rt
import router as r
import router_experiment as rx


def test_strip_punctuation_handles_stt_casing_dashes_and_apostrophes():
    raw = "Hey Computer! Wait — don't forget: buy milk, eggs & bread (please)?"
    assert rt.strip_punctuation(raw) == "hey computer wait don't forget buy milk eggs bread please"
    assert rt.strip_punctuation(raw, drop_apostrophes=True) == "hey computer wait dont forget buy milk eggs bread please"
    assert rt.strip_punctuation("  'quoted'  set-timer / 10m! ") == "quoted set timer 10m"


def test_compose_long_example_spans_positions_and_lengths():
    none_blocks = [
        "We went to the park this morning and walked around the lake for an hour while the dog chased squirrels.",
        "Then we stopped by the coffee shop on fifth street to grab pastries and talk about the weekend plans.",
        "My sister called on the way home to say she might visit next month if her flight is affordable.",
        "Anyway the weather was sunny and cool with barely any wind at all across the whole neighborhood.",
    ]
    save_sents = ["remember that the gate code is 4512", "save a note that the oil filter is wix 51348"]
    action_sents = ["set a timer for ten minutes", "give me directions to the public library"]

    rng = np.random.default_rng(7)
    examples = [
        rt.compose_long_example(none_blocks, save_sents, action_sents, rng, stt=(i % 2 == 1))
        for i in range(60)
    ]

    intents = {ex.intent for ex in examples}
    assert intents == {r.NONE, r.SAVE, r.ACTION, f"{r.SAVE}+{r.ACTION}"}

    positions = set()
    for ex in examples:
        n_words = len(ex.text.split())
        assert 45 <= n_words <= 160
        if ex.intent == r.NONE:
            assert ex.spans == []
            continue
        expected_intents = set(ex.intent.split("+"))
        assert {sp.intent for sp in ex.spans} == expected_intents
        for sp in ex.spans:
            sub = ex.text[sp.start:sp.end]
            assert len(sub.split()) >= 2
            pool = save_sents if sp.intent == r.SAVE else action_sents
            assert any(rt.strip_punctuation(sub, True) in rt.strip_punctuation(p, True) for p in pool)
            if sp.start == 0:
                positions.add("start")
            elif sp.end >= len(ex.text) - 2:
                positions.add("end")
            else:
                positions.add("middle")
            # Fillers inserted outside spans must not land inside span boundaries unless part of the pool sentence.
            for wake in rt.WAKE_PREFIXES:
                assert not sub.startswith(wake)

    assert positions >= {"start", "middle", "end"}


def test_build_training_and_oof_datasets_keep_folds_disjoint_and_leak_free():
    pool = er.load_pool()
    folds = rt.make_stratified_folds(pool, folds=5, seed=0)
    train_items = [pool[i] for i in np.flatnonzero(folds != 0)]
    val_items = [pool[i] for i in np.flatnonzero(folds == 0)]

    train_ex, weak = rt.build_training_dataset(train_items, seed=0, n_long=40, n_medium=20, short_repeat=1)
    val_eval = rt.build_oof_eval_dataset(val_items, seed=10, n_long_per_fold=20)

    assert len(train_ex) > len(train_items)
    assert any(ex.is_synthetic for ex in train_ex)
    assert len(weak) > 0
    assert {row["bucket"] for row in val_eval} == {"short_clean", "short_stt", "long_clean", "long_stt"}

    # Val items' short texts must not appear inside synthetic training examples' pool.
    val_texts = {rx.norm_key(it["text"]) for it in val_items}
    train_short_texts = {rx.norm_key(it["text"]) for it in train_items}
    assert val_texts.isdisjoint(train_short_texts) or (val_texts & train_short_texts) == {""}


def test_align_spans_to_tokens_assigns_bio_and_subwords():
    # Simulated WordPiece offsets for: "[CLS] um rem ##ember code save and tim ##er [SEP]"
    text = "um remember code save and timer"
    # indices:
    # "um": (0,2), "rem": (3,6), "##ember": (6,11), "code": (12,16), "save": (17,21),
    # "and": (22,25), "tim": (26,29), "##er": (29,31)
    offsets = [(0, 0), (0, 2), (3, 6), (6, 11), (12, 16), (17, 21), (22, 25), (26, 29), (29, 31), (0, 0)]
    spans = [rt.Span(3, 21, r.SAVE), rt.Span(26, 31, r.ACTION)]
    labels = rt.align_spans_to_tokens(offsets, spans)

    assert labels == [
        rt.IGNORE_INDEX,        # [CLS]
        rt.TAG_TO_ID["O"],      # um
        rt.TAG_TO_ID["B-SAVE"], # rem
        rt.TAG_TO_ID["I-SAVE"], # ##ember
        rt.TAG_TO_ID["I-SAVE"], # code
        rt.TAG_TO_ID["I-SAVE"], # save
        rt.TAG_TO_ID["O"],      # and
        rt.TAG_TO_ID["B-ACTION"],  # tim
        rt.TAG_TO_ID["I-ACTION"],  # ##er
        rt.IGNORE_INDEX,        # [SEP]
    ]
    assert text[3:21] == "remember code save"
    assert text[26:31] == "timer"


def test_decode_spans_requires_two_contiguous_tokens_and_handles_multi():
    # 7 tokens: [CLS], t1, t2, t3, t4, t5, [SEP]
    mask = np.array([False, True, True, True, True, True, False])
    logits = np.zeros((7, 5), dtype=np.float64)
    logits[:, 0] = 2.0  # strong O baseline

    # Isolated 1-token SAVE spike at index 1 must NOT fire.
    logits[1, 1] = 5.0
    th = {r.SAVE: 0.5, r.ACTION: 0.5}
    intent, spans = rt.decode_spans(logits, mask, th, min_span=2, mode="margin", exclusive=True)
    assert intent == r.NONE and spans == []

    # 2-token SAVE span at indices 1..2 fires SAVE; 2-token ACTION span at indices 4..5 fires SAVE+ACTION.
    logits[2, 2] = 4.5
    logits[4, 3] = 4.0
    logits[5, 4] = 4.2
    intent, spans = rt.decode_spans(logits, mask, th, min_span=2, mode="margin", exclusive=True)
    assert intent == f"{r.SAVE}+{r.ACTION}"
    assert spans == [(1, 2, r.SAVE), (4, 5, r.ACTION)]


def test_decode_spans_matches_max_span_scores_and_exclusive_prevents_double_fire():
    rng = np.random.default_rng(42)
    for _ in range(30):
        L = 16
        mask = np.ones(L, dtype=bool)
        mask[0] = False
        mask[-1] = False
        logits = rng.normal(0.0, 2.0, size=(L, 5))
        th = {r.SAVE: float(rng.uniform(-1.0, 2.0)), r.ACTION: float(rng.uniform(-1.0, 2.0))}
        sc = rt.max_span_scores(logits, mask, min_span=2, mode="margin", exclusive=True)
        intent, _ = rt.decode_spans(logits, mask, th, min_span=2, mode="margin", exclusive=True)
        pred = str(rt.predict_from_span_scores([sc[r.SAVE]], [sc[r.ACTION]], th)[0])
        assert intent == pred

    # Single 2-token ambiguous span where SAVE slightly beats ACTION must fire only SAVE under exclusive=True.
    mask = np.array([False, True, True, False])
    logits = np.array([
        [2.0, 0.0, 0.0, 0.0, 0.0],
        [0.0, 4.0, 0.0, 3.0, 0.0],
        [0.0, 0.0, 4.0, 0.0, 3.0],
        [2.0, 0.0, 0.0, 0.0, 0.0],
    ])
    intent, spans = rt.decode_spans(logits, mask, {r.SAVE: 0.5, r.ACTION: 0.5}, min_span=2, exclusive=True)
    assert intent == r.SAVE and spans == [(1, 2, r.SAVE)]


def test_fit_span_thresholds_respects_none_cost_and_head_size_bytes():
    s_save = np.array([2.0, 2.0, 0.5, -1.0, 2.5])
    s_act = np.array([-1.0, -1.0, -1.0, 2.0, 2.5])
    gold = np.array([r.SAVE, r.SAVE, r.NONE, r.ACTION, f"{r.SAVE}+{r.ACTION}"])
    grid = np.array([0.0, 0.5, 1.0, 1.5, 2.0])
    th, cost = rt.fit_span_thresholds(s_save, s_act, gold, grid, none_cost=2.0)
    assert cost == 0.0
    # Tied valid SAVE thresholds are 1.0, 1.5, 2.0 -> median 1.5.
    assert th[r.SAVE] == pytest.approx(1.5)
    assert 0.0 <= th[r.ACTION] <= 2.0

    # Trade-off: SAVE at 0.8 vs NONE at 0.9. With none_cost=2.0, threshold moves above 0.9 to avoid NONE over-call.
    s_save2 = np.array([0.8, 0.9, 2.0])
    s_act2 = np.array([-1.0, -1.0, -1.0])
    gold2 = np.array([r.SAVE, r.NONE, r.SAVE])
    th_low, _ = rt.fit_span_thresholds(s_save2, s_act2, gold2, np.array([0.5, 1.5]), none_cost=0.5)
    th_high, _ = rt.fit_span_thresholds(s_save2, s_act2, gold2, np.array([0.5, 1.5]), none_cost=2.0)
    assert th_low[r.SAVE] == pytest.approx(0.5)
    assert th_high[r.SAVE] == pytest.approx(1.5)

    class DummyEnc:
        def encode_tokens(self, text: str):
            return np.zeros((4, 384), dtype=np.float32), np.array([False, True, True, False])

    lin_w = {"w": np.zeros((384, 5), dtype=np.float32), "b": np.zeros(5, dtype=np.float32)}
    lin_tgr = rt.RequestTagger(DummyEnc(), {"head_type": "linear", "thresholds": th, "min_span": 2,
                                            "mode": "margin", "exclusive": True}, lin_w, json_bytes=1000)
    assert lin_tgr.head_size_bytes() == {"params": 1925, "fp32_bytes": 7700, "json_bytes": 1000}

    mlp_w = {
        "w1": np.zeros((384, 64), dtype=np.float32),
        "b1": np.zeros(64, dtype=np.float32),
        "w2": np.zeros((64, 5), dtype=np.float32),
        "b2": np.zeros(5, dtype=np.float32),
    }
    mlp_tgr = rt.RequestTagger(DummyEnc(), {"head_type": "mlp", "thresholds": th, "min_span": 2,
                                            "mode": "margin", "exclusive": True}, mlp_w, json_bytes=2000)
    assert mlp_tgr.head_size_bytes() == {"params": 24965, "fp32_bytes": 99860, "json_bytes": 2000}
