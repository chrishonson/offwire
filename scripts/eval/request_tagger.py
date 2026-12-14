"""Per-token BIO request tagger on MiniLM token representations (card-379).

Tags where SAVE and ACTION requests start and end inside long or unpunctuated speech
transcripts using BIO tags (O, B-SAVE, I-SAVE, B-ACTION, I-ACTION) over WordPiece
tokens, with a small linear (384 -> 5) or 64-unit MLP (384 -> 64 -> 5) head on top of
the MiniLM encoder (frozen first, optionally unfreezing the top 2 encoder layers).

Training data comes strictly from the training pool (eval/router/routes.json, fit.json,
train.jsonl) plus synthetic multi-sentence / STT-style compositions built only from each
fold's training split. Thresholds are fitted out-of-fold on held-out pool folds (never on
heldout.jsonl or long.jsonl).
"""
import argparse
import json
import math
import re
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

import numpy as np

import embed_router as er
import gemma_probe as gp
import router
import router_experiment as rx
import router_heldout as rh

TAGS = ("O", "B-SAVE", "I-SAVE", "B-ACTION", "I-ACTION")
TAG_TO_ID = {tag: idx for idx, tag in enumerate(TAGS)}
IGNORE_INDEX = -100

DEFAULT_MODEL_DIR = er.DEFAULT_MODEL_DIR
CARD376_MODEL_DIR = Path.home() / "models" / "card-376" / "ft_4b_3e4"
OUT_MODELS_DIR = Path.home() / "models" / "card-379"
STUDY_DIR = er.REPO / "eval" / "studies" / "2026-12-13-request-tagger"

FILLERS = (
    "um",
    "uh",
    "so yeah",
    "anyway",
    "like",
    "you know",
    "so",
    "uh anyway",
    "yeah so",
    "alright so",
    "oh and",
    "uh so",
    "um so",
)
WAKE_PREFIXES = ("hey computer", "ok computer", "okay computer")
CONNECTORS = ("and", "and also", "also", "then", "and then", "oh and", "plus")

SCORE_GRIDS = {
    "margin": np.round(np.arange(-6.0, 6.01, 0.1), 2),
    "prob": np.round(np.arange(0.05, 0.96, 0.01), 2),
}

_SENTENCE_SPLIT = re.compile(r"(?<=[.!?])\s+")
_DASH_OR_SLASH = re.compile(r"[\u2014\u2013\-/]+")
_EDGE_APOS = re.compile(r"(?<!\w)'|'(?!\w)")
_NON_STT_CHARS = re.compile(r"[^a-z0-9'\s]")
_E2EBAAF_SEGMENT = re.compile(
    r"[.!?;]+\s+|,\s*(?=(?:and|then|also|plus|oh|so|but)\b)"
    r"|\s+(?:and then|and also|oh and|then|also)\s+"
    r"|\s+and\s+(?=(?:save|jot|write|note|make|take|keep|add|put|set|start|remind|"
    r"navigate|get|show|text|email|send|tell|give|find|directions)\b)",
    re.IGNORECASE | re.ASCII,
)


@dataclass(frozen=True)
class Span:
    start: int
    end: int
    intent: str


@dataclass
class TaggedExample:
    text: str
    spans: list[Span]
    intent: str
    style: str
    is_synthetic: bool


@dataclass
class TaggerDecision:
    intent: str
    spans: list[tuple[int, int, str]]
    scores: dict[str, float]
    seconds: float = 0.0


def strip_punctuation(text: str, drop_apostrophes: bool = False) -> str:
    """Lowercases text and strips punctuation for STT-style training and evaluation."""
    s = _DASH_OR_SLASH.sub(" ", text.lower())
    if drop_apostrophes:
        s = s.replace("'", "")
    else:
        s = _EDGE_APOS.sub(" ", s)
    s = _NON_STT_CHARS.sub(" ", s)
    return " ".join(s.split())


def split_none_sentences(none_items: list[dict]) -> list[str]:
    """Extracts individual NONE sentences and blocks from pool NONE items."""
    blocks: list[str] = []
    seen: set[str] = set()
    for item in none_items:
        text = item["text"].strip()
        if not text:
            continue
        if text not in seen and len(text.split()) >= 3:
            seen.add(text)
            blocks.append(text)
        parts = [p.strip() for p in _SENTENCE_SPLIT.split(text) if len(p.strip().split()) >= 3]
        for p in parts:
            if p not in seen:
                seen.add(p)
                blocks.append(p)
    return blocks


def _prep_piece(text: str, stt: bool, rng: np.random.Generator, drop_apos_prob: float = 0.15) -> str:
    t = " ".join(text.strip().split())
    if stt:
        return strip_punctuation(t, drop_apostrophes=bool(rng.random() < drop_apos_prob))
    return t


def _trim_span_end(piece: str) -> int:
    """Excludes trailing sentence punctuation from request span end when content remains."""
    trimmed = piece.rstrip(".!?,;:")
    return len(trimmed) if len(trimmed.split()) >= 2 else len(piece)


def _assemble_segments(
    segments_spec: list[tuple[str, str | None]],
    stt: bool,
    rng: np.random.Generator,
) -> tuple[str, list[Span]]:
    """Joins (text, intent_or_none) segments, inserting optional fillers outside spans."""
    parts: list[str] = []
    spans: list[Span] = []
    cursor = 0

    def append_text(txt: str, intent: str | None) -> None:
        nonlocal cursor
        if not txt:
            return
        if parts:
            parts.append(" ")
            cursor += 1
        start = cursor
        parts.append(txt)
        cursor += len(txt)
        if intent is not None:
            spans.append(Span(start, start + _trim_span_end(txt), intent))

    if stt and rng.random() < 0.25:
        append_text(str(rng.choice(WAKE_PREFIXES if rng.random() < 0.35 else FILLERS)), None)

    for idx, (raw_txt, intent) in enumerate(segments_spec):
        if idx > 0 and stt and rng.random() < 0.45:
            append_text(str(rng.choice(FILLERS)), None)
        elif idx > 0 and (not stt) and intent is not None and rng.random() < 0.25:
            append_text(str(rng.choice(("Also,", "Anyway,", "Oh and", "So"))), None)
        append_text(raw_txt, intent)

    return "".join(parts), spans


def _fit_none_blocks(
    none_blocks: list[str],
    req_words: int,
    rng: np.random.Generator,
    min_words: int,
    max_words: int,
    stt: bool,
) -> list[str]:
    """Samples 1-4 NONE blocks (plus top-ups if needed) so total words land in [min_words, max_words]."""
    n_none = int(rng.integers(1, 5))
    chosen = [str(none_blocks[i]) for i in rng.integers(0, len(none_blocks), size=n_none)]
    prepped = [_prep_piece(c, stt, rng) for c in chosen]
    prepped = [p for p in prepped if p]

    # Add extra NONE sentences if under min_words (common when drawing short pool sentences).
    attempts = 0
    while sum(len(p.split()) for p in prepped) + req_words < min_words and attempts < 16:
        extra = _prep_piece(str(none_blocks[int(rng.integers(0, len(none_blocks)))]), stt, rng)
        if extra:
            prepped.append(extra)
        attempts += 1

    # Trim excess NONE blocks or trailing NONE words if above max_words.
    while len(prepped) > 1 and sum(len(p.split()) for p in prepped) + req_words > max_words:
        prepped.pop()

    total_words = sum(len(p.split()) for p in prepped) + req_words
    if total_words > max_words and prepped:
        budget = max(4, max_words - req_words)
        kept: list[str] = []
        used = 0
        for p in prepped:
            ws = p.split()
            if used + len(ws) <= budget:
                kept.append(p)
                used += len(ws)
            elif budget - used >= 4:
                kept.append(" ".join(ws[: budget - used]))
                used = budget
                break
        prepped = kept or [" ".join(prepped[0].split()[:budget])]
    return prepped


def compose_long_example(
    none_blocks: list[str],
    save_sents: list[str],
    action_sents: list[str],
    rng: np.random.Generator,
    stt: bool = False,
    min_words: int = 45,
    max_words: int = 160,
    intent_probs: tuple[float, float, float, float] = (0.45, 0.21, 0.21, 0.13),
) -> TaggedExample:
    """Composes a 45-160 word message from 1-4 NONE blocks plus 0-2 request sentences."""
    choices = (router.NONE, router.SAVE, router.ACTION, f"{router.SAVE}+{router.ACTION}")
    target_intent = str(rng.choice(choices, p=intent_probs))

    reqs: list[tuple[str, str]] = []
    if target_intent == router.SAVE:
        reqs.append((_prep_piece(str(save_sents[int(rng.integers(0, len(save_sents)))]), stt, rng), router.SAVE))
    elif target_intent == router.ACTION:
        reqs.append((_prep_piece(str(action_sents[int(rng.integers(0, len(action_sents)))]), stt, rng), router.ACTION))
    elif target_intent == f"{router.SAVE}+{router.ACTION}":
        pair = [
            (_prep_piece(str(save_sents[int(rng.integers(0, len(save_sents)))]), stt, rng), router.SAVE),
            (_prep_piece(str(action_sents[int(rng.integers(0, len(action_sents)))]), stt, rng), router.ACTION),
        ]
        if rng.random() < 0.5:
            pair.reverse()
        reqs = pair

    req_words = sum(len(t.split()) for t, _ in reqs)
    reserve_filler_words = 5 if stt else 2
    nones = _fit_none_blocks(
        none_blocks,
        req_words + reserve_filler_words,
        rng,
        min_words=min_words,
        max_words=max_words,
        stt=stt,
    )

    spec: list[tuple[str, str | None]] = [(b, None) for b in nones]
    if len(reqs) == 1:
        pos = str(rng.choice(("start", "middle", "end")))
        if pos == "start":
            spec.insert(0, reqs[0])
        elif pos == "end":
            spec.append(reqs[0])
        else:
            mid = max(1, len(spec) // 2) if len(spec) > 1 else 1
            if len(spec) == 1:
                words = spec[0][0].split()
                half = max(3, len(words) // 2)
                spec = [(" ".join(words[:half]), None), reqs[0], (" ".join(words[half:]), None)]
            else:
                spec.insert(mid, reqs[0])
    elif len(reqs) == 2:
        mode = str(rng.choice(("separated", "joined")))
        if mode == "joined" or len(spec) < 2:
            pos = str(rng.choice(("start", "middle", "end")))
            joined = [reqs[0], (str(rng.choice(CONNECTORS)), None), reqs[1]]
            if pos == "start":
                spec = joined + spec
            elif pos == "end":
                spec = spec + joined
            else:
                mid = max(1, len(spec) // 2)
                spec = spec[:mid] + joined + spec[mid:]
        else:
            p1, p2 = sorted(rng.choice(len(spec) + 1, size=2, replace=False))
            spec.insert(int(p1), reqs[0])
            spec.insert(int(p2) + 1, reqs[1])

    text, spans = _assemble_segments(spec, stt=stt, rng=rng)
    # Final word-count guard: pad tail with NONE words if short, trim trailing NONE if long.
    words = text.split()
    if len(words) < min_words:
        pad = _prep_piece(str(none_blocks[int(rng.integers(0, len(none_blocks)))]), stt, rng)
        need = min_words - len(words) + 2
        pad_txt = " ".join(pad.split()[:need])
        if pad_txt:
            text = f"{text} {pad_txt}"
    elif len(words) > max_words:
        last_span_end = max((s.end for s in spans), default=0)
        prefix = text[:last_span_end]
        tail_words = text[last_span_end:].split()
        prefix_words = prefix.split()
        keep_tail = max(0, max_words - len(prefix_words))
        if len(prefix_words) <= max_words:
            text = (prefix + (" " + " ".join(tail_words[:keep_tail]) if keep_tail and tail_words else "")).strip()

    return TaggedExample(
        text=text,
        spans=spans,
        intent=target_intent,
        style="stt" if stt else "clean",
        is_synthetic=True,
    )


def compose_medium_example(
    none_blocks: list[str],
    save_sents: list[str],
    action_sents: list[str],
    rng: np.random.Generator,
    stt: bool = False,
) -> TaggedExample:
    """Composes a 12-44 word example (joined SAVE+ACTION or 1 NONE clause + 1 request)."""
    kind = str(rng.choice(("multi", "single_ramble"), p=(0.45, 0.55)))
    if kind == "multi":
        s_txt = _prep_piece(str(save_sents[int(rng.integers(0, len(save_sents)))]), stt, rng)
        a_txt = _prep_piece(str(action_sents[int(rng.integers(0, len(action_sents)))]), stt, rng)
        pair = [(s_txt, router.SAVE), (a_txt, router.ACTION)]
        if rng.random() < 0.5:
            pair.reverse()
        conn = str(rng.choice(CONNECTORS))
        spec = [pair[0], (conn, None), pair[1]]
        text, spans = _assemble_segments(spec, stt=stt, rng=rng)
        return TaggedExample(text, spans, f"{router.SAVE}+{router.ACTION}", "stt" if stt else "clean", True)

    intent = str(rng.choice((router.SAVE, router.ACTION)))
    pool = save_sents if intent == router.SAVE else action_sents
    req_txt = _prep_piece(str(pool[int(rng.integers(0, len(pool)))]), stt, rng)
    none_raw = _prep_piece(str(none_blocks[int(rng.integers(0, len(none_blocks)))]), stt, rng)
    none_txt = " ".join(none_raw.split()[:22])
    spec = [(req_txt, intent), (none_txt, None)] if rng.random() < 0.35 else [(none_txt, None), (req_txt, intent)]
    text, spans = _assemble_segments(spec, stt=stt, rng=rng)
    return TaggedExample(text, spans, intent, "stt" if stt else "clean", True)


def build_training_dataset(
    pool_items: list[dict],
    seed: int = 0,
    n_long: int = 2400,
    n_medium: int = 800,
    short_repeat: int = 2,
    short_max_words: int = 20,
    intent_probs: tuple[float, float, float, float] = (0.45, 0.21, 0.21, 0.13),
) -> tuple[list[TaggedExample], list[dict]]:
    """Builds exact-span training examples and weak bag-level examples strictly from pool_items."""
    rng = np.random.default_rng(seed)
    none_items = [it for it in pool_items if it["intent"] == router.NONE]
    short_save = [it["text"] for it in pool_items if it["intent"] == router.SAVE and len(it["text"].split()) <= short_max_words]
    short_action = [it["text"] for it in pool_items if it["intent"] == router.ACTION and len(it["text"].split()) <= short_max_words]
    none_blocks = split_none_sentences(none_items)

    examples: list[TaggedExample] = []
    weak_items: list[dict] = []

    for it in pool_items:
        intent = it["intent"]
        text = it["text"].strip()
        n_words = len(text.split())
        if intent == router.NONE:
            for _ in range(short_repeat):
                examples.append(TaggedExample(text, [], router.NONE, "clean", False))
                stt_txt = strip_punctuation(text, drop_apostrophes=bool(rng.random() < 0.15))
                if stt_txt:
                    examples.append(TaggedExample(stt_txt, [], router.NONE, "stt", False))
        elif intent in er.TOOL_INTENTS and n_words <= short_max_words:
            for _ in range(short_repeat):
                examples.append(TaggedExample(text, [Span(0, _trim_span_end(text), intent)], intent, "clean", False))
                stt_core = strip_punctuation(text, drop_apostrophes=bool(rng.random() < 0.15))
                if stt_core:
                    if rng.random() < 0.3:
                        prefix = str(rng.choice(WAKE_PREFIXES if rng.random() < 0.4 else FILLERS))
                        full = f"{prefix} {stt_core}"
                        examples.append(TaggedExample(full, [Span(len(prefix) + 1, len(full), intent)], intent, "stt", False))
                    else:
                        examples.append(TaggedExample(stt_core, [Span(0, len(stt_core), intent)], intent, "stt", False))
        else:
            weak_items.append({"text": text, "intent": intent})
            stt_weak = strip_punctuation(text, drop_apostrophes=False)
            if stt_weak:
                weak_items.append({"text": stt_weak, "intent": intent})

    if none_blocks and short_save and short_action:
        for i in range(n_medium):
            examples.append(compose_medium_example(none_blocks, short_save, short_action, rng, stt=(i % 2 == 1)))
        for i in range(n_long):
            examples.append(
                compose_long_example(
                    none_blocks, short_save, short_action, rng, stt=(i % 2 == 1), intent_probs=intent_probs
                )
            )

    return examples, weak_items


def build_oof_eval_dataset(
    val_items: list[dict],
    seed: int = 0,
    n_long_per_fold: int = 160,
    short_max_words: int = 20,
) -> list[dict]:
    """Builds clean/STT short + synthetic long validation messages strictly from val_items."""
    rng = np.random.default_rng(seed)
    rows: list[dict] = []
    for it in val_items:
        rows.append({"text": it["text"], "intent": it["intent"], "bucket": "short_clean"})
        rows.append({"text": strip_punctuation(it["text"]), "intent": it["intent"], "bucket": "short_stt"})

    none_blocks = split_none_sentences([it for it in val_items if it["intent"] == router.NONE])
    save_sents = [it["text"] for it in val_items if it["intent"] == router.SAVE and len(it["text"].split()) <= short_max_words]
    action_sents = [it["text"] for it in val_items if it["intent"] == router.ACTION and len(it["text"].split()) <= short_max_words]
    if none_blocks and save_sents and action_sents:
        for i in range(n_long_per_fold):
            stt = i % 2 == 1
            ex = compose_long_example(none_blocks, save_sents, action_sents, rng, stt=stt)
            rows.append({"text": ex.text, "intent": ex.intent, "bucket": "long_stt" if stt else "long_clean"})
    return rows


def align_spans_to_tokens(offsets: list[tuple[int, int]], spans: list[Span]) -> list[int]:
    """Maps character spans onto WordPiece tokens as BIO tags; special tokens get IGNORE_INDEX."""
    labels = [IGNORE_INDEX if ts >= te else TAG_TO_ID["O"] for ts, te in offsets]
    for span in spans:
        started = False
        b_id = TAG_TO_ID[f"B-{span.intent}"]
        i_id = TAG_TO_ID[f"I-{span.intent}"]
        for idx, (ts, te) in enumerate(offsets):
            if ts >= te:
                continue
            if max(ts, span.start) < min(te, span.end):
                labels[idx] = i_id if started else b_id
                started = True
    return labels


def token_intent_scores(
    logits: np.ndarray,
    mode: str = "margin",
    exclusive: bool = True,
) -> tuple[np.ndarray, np.ndarray]:
    """Per-token SAVE and ACTION scores from (L, 5) BIO logits."""
    z = np.asarray(logits, dtype=np.float64)
    if mode == "margin":
        # logsumexp(B, I) - O smoothly combines B and I evidence against O.
        m_s = np.maximum(z[:, 1], z[:, 2])
        s_save = m_s + np.log(np.exp(z[:, 1] - m_s) + np.exp(z[:, 2] - m_s)) - z[:, 0]
        m_a = np.maximum(z[:, 3], z[:, 4])
        s_action = m_a + np.log(np.exp(z[:, 3] - m_a) + np.exp(z[:, 4] - m_a)) - z[:, 0]
        floor = -1e9
    elif mode == "prob":
        z_shift = z - z.max(axis=-1, keepdims=True)
        probs = np.exp(z_shift)
        probs /= probs.sum(axis=-1, keepdims=True)
        s_save = probs[:, 1] + probs[:, 2]
        s_action = probs[:, 3] + probs[:, 4]
        floor = 0.0
    else:
        raise ValueError(f"unknown score mode: {mode}")

    if exclusive:
        save_wins = s_save >= s_action
        s_save = np.where(save_wins, s_save, floor)
        s_action = np.where(~save_wins, s_action, floor)
    return s_save, s_action


def max_span_scores(
    logits: np.ndarray,
    content_mask: np.ndarray,
    min_span: int = 2,
    mode: str = "margin",
    exclusive: bool = True,
    agg: str = "min",
) -> dict[str, float]:
    """Maximum contiguous [min_span]-token window score per intent (exact firing criterion for agg='min')."""
    mask = np.asarray(content_mask, dtype=bool)
    c_logits = np.asarray(logits)[mask]
    floor = -1e9 if mode == "margin" else 0.0
    if len(c_logits) < min_span:
        return {router.SAVE: floor, router.ACTION: floor}

    s_save, s_action = token_intent_scores(c_logits, mode=mode, exclusive=exclusive)
    out: dict[str, float] = {}
    for intent, arr in ((router.SAVE, s_save), (router.ACTION, s_action)):
        windows = np.lib.stride_tricks.sliding_window_view(arr, min_span)
        vals = windows.min(axis=1) if agg == "min" else windows.mean(axis=1)
        out[intent] = float(vals.max())
    return out


def decode_spans(
    logits: np.ndarray,
    content_mask: np.ndarray,
    thresholds: dict[str, float],
    min_span: int = 2,
    mode: str = "margin",
    exclusive: bool = True,
) -> tuple[str, list[tuple[int, int, str]]]:
    """Finds contiguous content-token spans of length >= min_span beating thresholds."""
    mask = np.asarray(content_mask, dtype=bool)
    content_indices = np.flatnonzero(mask)
    if len(content_indices) < min_span:
        return router.NONE, []

    c_logits = np.asarray(logits)[content_indices]
    s_save, s_action = token_intent_scores(c_logits, mode=mode, exclusive=exclusive)
    found: list[tuple[int, int, str]] = []
    fired: set[str] = set()

    for intent, scores in ((router.SAVE, s_save), (router.ACTION, s_action)):
        tau = thresholds[intent]
        above = scores >= tau
        run_start: int | None = None
        for idx, ok in enumerate(above):
            if ok and run_start is None:
                run_start = idx
            elif (not ok) and run_start is not None:
                if idx - run_start >= min_span:
                    found.append((int(content_indices[run_start]), int(content_indices[idx - 1]), intent))
                    fired.add(intent)
                run_start = None
        if run_start is not None and len(above) - run_start >= min_span:
            found.append((int(content_indices[run_start]), int(content_indices[len(above) - 1]), intent))
            fired.add(intent)

    found.sort(key=lambda sp: sp[0])
    ordered = [r for r in er.TOOL_INTENTS if r in fired]
    return ("+".join(ordered) if ordered else router.NONE), found


def predict_from_span_scores(
    scores_save: np.ndarray,
    scores_action: np.ndarray,
    thresholds: dict[str, float],
) -> np.ndarray:
    """Vectorized message label prediction from max_span_scores."""
    s = np.asarray(scores_save) >= thresholds[router.SAVE]
    a = np.asarray(scores_action) >= thresholds[router.ACTION]
    return np.where(
        s & a,
        f"{router.SAVE}+{router.ACTION}",
        np.where(s, router.SAVE, np.where(a, router.ACTION, router.NONE)),
    )


def fit_span_thresholds(
    scores_save: np.ndarray,
    scores_action: np.ndarray,
    gold: np.ndarray,
    grid: np.ndarray,
    none_cost: float = er.NONE_COST,
    sample_weights: np.ndarray | None = None,
) -> tuple[dict[str, float], float]:
    """Joint grid search over (SAVE, ACTION) thresholds minimizing weighted error cost."""
    base_w = np.where(gold == router.NONE, none_cost, 1.0)
    if sample_weights is not None:
        base_w = base_w * np.asarray(sample_weights, dtype=np.float64)

    s_arr = np.asarray(scores_save)
    a_arr = np.asarray(scores_action)
    g_save = np.array([router.SAVE in g.split("+") for g in gold])
    g_act = np.array([router.ACTION in g.split("+") for g in gold])

    # Because exact-match cost decomposes cleanly into exact 4-class mismatch,
    # evaluating over the 2D grid vectorized is ~100x faster than looping in Python.
    s_mat = s_arr[None, :] >= grid[:, None]  # (G, N)
    a_mat = a_arr[None, :] >= grid[:, None]  # (G, N)
    best_cost = None
    best_pairs: list[tuple[float, float]] = []

    for i_s, ts in enumerate(grid):
        ps = s_mat[i_s]
        for i_a, ta in enumerate(grid):
            pa = a_mat[i_a]
            wrong = (ps != g_save) | (pa != g_act)
            cost = float((base_w * wrong).sum())
            if best_cost is None or cost < best_cost - 1e-9:
                best_cost = cost
                best_pairs = [(float(ts), float(ta))]
            elif abs(cost - best_cost) < 1e-9:
                best_pairs.append((float(ts), float(ta)))

    thresholds = {
        router.SAVE: round(float(np.median([p[0] for p in best_pairs])), 3),
        router.ACTION: round(float(np.median([p[1] for p in best_pairs])), 3),
    }
    return thresholds, float(best_cost)


def make_stratified_folds(items: list[dict], folds: int = er.FOLDS, seed: int = 0) -> np.ndarray:
    """Stratified deterministic fold assignment by intent."""
    rng = np.random.default_rng(seed)
    fold_ids = np.zeros(len(items), dtype=int)
    for intent in sorted({it["intent"] for it in items}):
        idx = np.array([i for i, it in enumerate(items) if it["intent"] == intent])
        rng.shuffle(idx)
        for k, i in enumerate(idx):
            fold_ids[i] = k % folds
    return fold_ids


# ---- Heads & Size Accounting --------------------------------------------------------------------------------


def forward_head_numpy(hidden: np.ndarray, weights: dict[str, np.ndarray], head_type: str) -> np.ndarray:
    """Runs token head in NumPy on (L, 384) hidden states."""
    if head_type == "linear":
        return hidden @ weights["w"] + weights["b"]
    if head_type == "mlp":
        h = np.maximum(0.0, hidden @ weights["w1"] + weights["b1"])
        return h @ weights["w2"] + weights["b2"]
    raise ValueError(f"unknown head_type: {head_type}")


def head_param_count(weights: dict[str, np.ndarray]) -> int:
    return int(sum(np.asarray(v).size for v in weights.values()))


def save_head_config(
    path: Path,
    *,
    head_type: str,
    weights: dict[str, np.ndarray],
    thresholds: dict[str, float],
    min_span: int,
    mode: str,
    exclusive: bool,
    meta: dict | None = None,
) -> dict:
    payload = {
        "head_type": head_type,
        "tags": list(TAGS),
        "thresholds": thresholds,
        "min_span": min_span,
        "mode": mode,
        "exclusive": exclusive,
        "param_count": head_param_count(weights),
        "fp32_bytes": head_param_count(weights) * 4,
        "weights": {k: np.round(np.asarray(v, dtype=np.float32), 6).tolist() for k, v in weights.items()},
        "meta": meta or {},
    }
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(payload, separators=(",", ":")) + "\n")
    payload["json_bytes"] = path.stat().st_size
    return payload


def load_head_config(path: Path) -> tuple[dict, dict[str, np.ndarray]]:
    data = json.loads(Path(path).read_text())
    weights = {k: np.asarray(v, dtype=np.float32) for k, v in data["weights"].items()}
    return data, weights


# ---- Encoders (ONNX & Torch) --------------------------------------------------------------------------------


def load_tokenizer(model_dir: Path, max_length: int = 512):
    from tokenizers import Tokenizer

    tok = Tokenizer.from_file(str(Path(model_dir).expanduser() / "tokenizer.json"))
    tok.enable_truncation(max_length=max_length)
    tok.no_padding()
    return tok


class OnnxTokenEncoder:
    """Unpadded single-text MiniLM ONNX encoder returning token hidden states (L, 384)."""

    def __init__(self, model_dir: Path | str = DEFAULT_MODEL_DIR, model_file: str = "model.onnx",
                 threads: int = 1, max_length: int = 512):
        import onnxruntime as ort

        self.model_dir = Path(model_dir).expanduser()
        self.model_file = model_file
        path = self.model_dir / model_file
        if not path.is_file():
            raise SystemExit(f"model not found: {path}")
        self.tokenizer = load_tokenizer(self.model_dir, max_length=max_length)
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        opts.inter_op_num_threads = 1
        self.session = ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])
        self.inputs = {i.name for i in self.session.get_inputs()}

    def encode_tokens(self, text: str) -> tuple[np.ndarray, np.ndarray]:
        enc = self.tokenizer.encode(text)
        ids = np.array([enc.ids], dtype=np.int64)
        mask = np.array([enc.attention_mask], dtype=np.int64)
        feed = {"input_ids": ids, "attention_mask": mask, "token_type_ids": np.zeros_like(ids)}
        hidden = self.session.run(None, {k: v for k, v in feed.items() if k in self.inputs})[0][0]
        content_mask = np.array([s < e for s, e in enc.offsets], dtype=bool)
        return hidden, content_mask


def load_bert_from_onnx(model_dir: Path, model_file: str = "model.onnx"):
    """Rebuilds a BertModel from a MiniLM ONNX file, handling optional 'model.' initializer prefixes."""
    import onnx
    import torch
    from onnx import numpy_helper
    from transformers import BertConfig, BertModel
    import finetune_router as ft

    model_dir = Path(model_dir).expanduser()
    graph = onnx.load(str(model_dir / model_file)).graph
    arrays = {i.name: numpy_helper.to_array(i) for i in graph.initializer}
    cfg_raw = json.loads((model_dir / "config.json").read_text())
    config = BertConfig(**{k: v for k, v in cfg_raw.items() if k in BertConfig().to_dict() and not k.startswith("_")})
    config._attn_implementation = "eager"
    model = BertModel(config, add_pooling_layer=False)
    state = {k.removeprefix("model."): torch.tensor(v) for k, v in arrays.items() if not k.startswith("onnx::")}
    matmuls = sorted((k for k in arrays if k.startswith("onnx::MatMul_")), key=lambda k: int(k.rsplit("_", 1)[1]))
    expected = len(ft.MATMULS_PER_LAYER) * config.num_hidden_layers
    if len(matmuls) != expected:
        raise SystemExit(f"expected {expected} MatMul weights, found {len(matmuls)}")
    for idx, name in enumerate(matmuls):
        layer, part = divmod(idx, len(ft.MATMULS_PER_LAYER))
        state[f"encoder.layer.{layer}.{ft.MATMULS_PER_LAYER[part]}.weight"] = torch.tensor(arrays[name].T.copy())
    state.pop("embeddings.position_ids", None)
    missing, unexpected = model.load_state_dict(state, strict=False)
    missing = [m for m in missing if not m.endswith("position_ids")]
    if missing or unexpected:
        raise SystemExit(f"weights mismatch: missing={missing}, unexpected={unexpected}")
    return model.eval()


class TorchTokenEncoder:
    """Unpadded single-text PyTorch MiniLM CPU encoder for 1-thread speed checks and validation."""

    def __init__(self, model_dir: Path | str, model_file: str = "model.onnx", threads: int = 1, max_length: int = 512):
        import torch

        torch.set_num_threads(threads)
        self.model_dir = Path(model_dir).expanduser()
        self.tokenizer = load_tokenizer(self.model_dir, max_length=max_length)
        self.model = load_bert_from_onnx(self.model_dir, model_file).cpu().eval()

    def encode_tokens(self, text: str) -> tuple[np.ndarray, np.ndarray]:
        import torch

        enc = self.tokenizer.encode(text)
        ids = torch.tensor([enc.ids], dtype=torch.long)
        mask = torch.tensor([enc.attention_mask], dtype=torch.long)
        with torch.no_grad():
            hidden = self.model(
                input_ids=ids, attention_mask=mask, token_type_ids=torch.zeros_like(ids)
            ).last_hidden_state[0].numpy()
        content_mask = np.array([s < e for s, e in enc.offsets], dtype=bool)
        return hidden, content_mask


class RequestTagger:
    """End-to-end token-tagging intent router."""

    def __init__(
        self,
        encoder,
        head_config: dict,
        weights: dict[str, np.ndarray],
        clock: Callable[[], float] = time.perf_counter,
        json_bytes: int | None = None,
    ):
        self.encoder = encoder
        self.head_type = head_config["head_type"]
        self.thresholds = head_config["thresholds"]
        self.min_span = int(head_config["min_span"])
        self.mode = head_config["mode"]
        self.exclusive = bool(head_config["exclusive"])
        self.weights = weights
        self.clock = clock
        self.json_bytes = json_bytes

    @classmethod
    def from_dir(cls, run_dir: Path, backend: str = "onnx", threads: int = 1,
                 model_dir: Path | None = None, model_file: str = "model.onnx"):
        run_dir = Path(run_dir).expanduser()
        head_path = run_dir / "head.json"
        cfg, weights = load_head_config(head_path)
        enc_dir = Path(model_dir).expanduser() if model_dir else run_dir
        if backend == "onnx":
            enc = OnnxTokenEncoder(enc_dir, model_file=model_file, threads=threads, max_length=512)
        elif backend == "torch":
            enc = TorchTokenEncoder(enc_dir, model_file=model_file, threads=threads, max_length=512)
        else:
            raise ValueError(f"unknown backend: {backend}")
        return cls(enc, cfg, weights, json_bytes=head_path.stat().st_size)

    def head_size_bytes(self) -> dict[str, int]:
        n_params = head_param_count(self.weights)
        return {
            "params": n_params,
            "fp32_bytes": n_params * 4,
            "json_bytes": int(self.json_bytes or 0),
        }

    def decide(self, transcript: str) -> TaggerDecision:
        t0 = self.clock()
        hidden, content_mask = self.encoder.encode_tokens(transcript)
        logits = forward_head_numpy(hidden, self.weights, self.head_type)
        scores = max_span_scores(
            logits, content_mask, min_span=self.min_span, mode=self.mode, exclusive=self.exclusive
        )
        intent, spans = decode_spans(
            logits, content_mask, self.thresholds, min_span=self.min_span, mode=self.mode, exclusive=self.exclusive
        )
        return TaggerDecision(intent=intent, spans=spans, scores=scores, seconds=self.clock() - t0)


# ---- PyTorch Training & ONNX Export -------------------------------------------------------------------------


def _pick_device():
    import torch

    if torch.backends.mps.is_available():
        return torch.device("mps")
    return torch.device("cpu")


def _make_torch_head(head_type: str, hidden_dim: int = 64, dropout: float = 0.1):
    import torch.nn as nn

    if head_type == "linear":
        return nn.Linear(384, len(TAGS))
    if head_type == "mlp":
        return nn.Sequential(
            nn.Dropout(dropout),
            nn.Linear(384, hidden_dim),
            nn.ReLU(),
            nn.Dropout(dropout),
            nn.Linear(hidden_dim, len(TAGS)),
        )
    raise ValueError(f"unknown head_type: {head_type}")


def _extract_head_weights(torch_head, head_type: str) -> dict[str, np.ndarray]:
    if head_type == "linear":
        return {
            "w": torch_head.weight.detach().cpu().numpy().T.copy(),
            "b": torch_head.bias.detach().cpu().numpy().copy(),
        }
    linears = [m for m in torch_head.modules() if type(m).__name__ == "Linear"]
    return {
        "w1": linears[0].weight.detach().cpu().numpy().T.copy(),
        "b1": linears[0].bias.detach().cpu().numpy().copy(),
        "w2": linears[1].weight.detach().cpu().numpy().T.copy(),
        "b2": linears[1].bias.detach().cpu().numpy().copy(),
    }


def _tokenize_examples(examples: list[TaggedExample], tokenizer):
    encs = tokenizer.encode_batch([ex.text for ex in examples])
    ids = [e.ids for e in encs]
    labels = [align_spans_to_tokens(e.offsets, ex.spans) for e, ex in zip(encs, examples)]
    return ids, labels


def _tokenize_weak(weak_items: list[dict], tokenizer):
    encs = tokenizer.encode_batch([w["text"] for w in weak_items])
    rows = []
    for e, w in zip(encs, weak_items):
        cmask = [s < end for s, end in e.offsets]
        target = [1.0 if router.SAVE in w["intent"].split("+") else 0.0,
                  1.0 if router.ACTION in w["intent"].split("+") else 0.0]
        rows.append((e.ids, cmask, target))
    return rows


def _pad_batch(batch_ids: list[list[int]], batch_labels: list[list[int]]):
    import torch

    width = max(len(x) for x in batch_ids)
    ids = torch.tensor([x + [0] * (width - len(x)) for x in batch_ids], dtype=torch.long)
    mask = torch.tensor([[1] * len(x) + [0] * (width - len(x)) for x in batch_ids], dtype=torch.long)
    y = torch.tensor([lb + [IGNORE_INDEX] * (width - len(lb)) for lb in batch_labels], dtype=torch.long)
    return ids, mask, y


def _token_loss(logits, y, o_weight: float):
    import torch
    import torch.nn.functional as F

    cw = torch.tensor([o_weight, 1.0, 1.0, 1.0, 1.0], device=logits.device, dtype=logits.dtype)
    return F.cross_entropy(logits.view(-1, len(TAGS)), y.view(-1), weight=cw, ignore_index=IGNORE_INDEX)


def _weak_mil_loss(logits, content_mask, targets):
    """Weak bag-level loss: max token margin per intent must match bag binary label on long/multi items."""
    import torch
    import torch.nn.functional as F

    m_s = torch.logsumexp(logits[:, :, 1:3], dim=-1) - logits[:, :, 0]
    m_a = torch.logsumexp(logits[:, :, 3:5], dim=-1) - logits[:, :, 0]
    neg_inf = torch.tensor(-1e4, device=logits.device, dtype=logits.dtype)
    m_s = torch.where(content_mask, m_s, neg_inf)
    m_a = torch.where(content_mask, m_a, neg_inf)
    # Top-2 mean encourages at least 2 tokens to carry the request score.
    top2_s = torch.topk(m_s, k=min(2, m_s.shape[1]), dim=1).values.mean(dim=1)
    top2_a = torch.topk(m_a, k=min(2, m_a.shape[1]), dim=1).values.mean(dim=1)
    pred_bag = torch.stack([top2_s, top2_a], dim=1)
    return F.binary_cross_entropy_with_logits(pred_bag, targets)


def _length_bucket_batches(lengths: list[int], batch_size: int, rng: np.random.Generator) -> list[list[int]]:
    """Groups similar-length sequences into batches to minimize padding, then shuffles batch order."""
    noisy = [(ln + float(rng.uniform(0.0, 8.0)), idx) for idx, ln in enumerate(lengths)]
    noisy.sort()
    ordered = [idx for _, idx in noisy]
    batches = [ordered[i:i + batch_size] for i in range(0, len(ordered), batch_size)]
    batch_order = rng.permutation(len(batches))
    return [batches[int(i)] for i in batch_order]


def _encode_cached_hidden(
    model,
    tokenizer,
    texts: list[str],
    device,
    batch_size: int = 64,
    cache: dict[str, tuple] | None = None,
):
    import torch

    model.eval()
    missing = [t for t in dict.fromkeys(texts) if cache is None or t not in cache]
    if missing:
        encs_all = tokenizer.encode_batch(missing)
        order = sorted(range(len(missing)), key=lambda i: len(encs_all[i].ids))
        encoded_map: dict[str, tuple] = {}
        with torch.no_grad():
            for b in range(0, len(order), batch_size):
                sub_idx = order[b:b + batch_size]
                encs = [encs_all[i] for i in sub_idx]
                width = max(len(e.ids) for e in encs)
                ids = torch.tensor([e.ids + [0] * (width - len(e.ids)) for e in encs], device=device)
                mask = torch.tensor([[1] * len(e.ids) + [0] * (width - len(e.ids)) for e in encs], device=device)
                out = model(input_ids=ids, attention_mask=mask, token_type_ids=torch.zeros_like(ids)).last_hidden_state
                out_cpu = out.cpu()
                for j, idx in enumerate(sub_idx):
                    e = encs_all[idx]
                    encoded_map[missing[idx]] = (
                        out_cpu[j, : len(e.ids)].clone(),
                        [s < end for s, end in e.offsets],
                    )
        if cache is not None:
            cache.update(encoded_map)
        else:
            return [encoded_map[t][0] for t in texts], [encoded_map[t][1] for t in texts]

    assert cache is not None
    return [cache[t][0] for t in texts], [cache[t][1] for t in texts]


def _fit_frozen_head_on_fold(
    examples: list[TaggedExample],
    weak_items: list[dict],
    base_model,
    tokenizer,
    device,
    *,
    head_type: str,
    hidden_dim: int = 64,
    dropout: float = 0.1,
    lr: float = 2e-3,
    weight_decay: float = 0.01,
    epochs: int = 12,
    batch_size: int = 128,
    o_weight: float = 0.4,
    weak_weight: float = 0.0,
    seed: int = 0,
    hidden_cache: dict | None = None,
):
    import torch

    torch.manual_seed(seed)
    rng = np.random.default_rng(seed)
    hiddens, _ = _encode_cached_hidden(
        base_model, tokenizer, [ex.text for ex in examples], device, cache=hidden_cache
    )
    encs = tokenizer.encode_batch([ex.text for ex in examples])
    labels_list = [align_spans_to_tokens(e.offsets, ex.spans) for e, ex in zip(encs, examples)]
    lengths = [h.shape[0] for h in hiddens]

    weak_h, weak_m, weak_t = [], [], []
    if weak_weight > 0 and weak_items:
        weak_h, weak_m = _encode_cached_hidden(
            base_model, tokenizer, [w["text"] for w in weak_items], device, cache=hidden_cache
        )
        weak_t = [[1.0 if router.SAVE in w["intent"].split("+") else 0.0,
                   1.0 if router.ACTION in w["intent"].split("+") else 0.0] for w in weak_items]

    head = _make_torch_head(head_type, hidden_dim=hidden_dim, dropout=dropout).to(device)
    opt = torch.optim.AdamW(head.parameters(), lr=lr, weight_decay=weight_decay)
    steps = epochs * int(np.ceil(len(hiddens) / batch_size))
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=max(steps, 1))

    for _ in range(epochs):
        head.train()
        for idx in _length_bucket_batches(lengths, batch_size, rng):
            width = max(lengths[i] for i in idx)
            xb = torch.zeros((len(idx), width, 384), dtype=torch.float32)
            yb = torch.full((len(idx), width), IGNORE_INDEX, dtype=torch.long)
            for row, i in enumerate(idx):
                L = lengths[i]
                xb[row, :L] = hiddens[i]
                yb[row, :L] = torch.tensor(labels_list[i], dtype=torch.long)
            logits = head(xb.to(device))
            loss = _token_loss(logits, yb.to(device), o_weight=o_weight)

            if weak_weight > 0 and weak_h:
                w_idx = rng.integers(0, len(weak_h), size=min(16, len(weak_h)))
                ww = max(weak_h[int(i)].shape[0] for i in w_idx)
                wxb = torch.zeros((len(w_idx), ww, 384), dtype=torch.float32)
                wmb = torch.zeros((len(w_idx), ww), dtype=torch.bool)
                wtb = torch.tensor([weak_t[int(i)] for i in w_idx], dtype=torch.float32, device=device)
                for row, i in enumerate(w_idx):
                    ii = int(i)
                    L = weak_h[ii].shape[0]
                    wxb[row, :L] = weak_h[ii]
                    wmb[row, :L] = torch.tensor(weak_m[ii], dtype=torch.bool)
                loss = loss + weak_weight * _weak_mil_loss(head(wxb.to(device)), wmb.to(device), wtb)

            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()

    head.eval()
    return _extract_head_weights(head, head_type)


def _score_texts_with_model(
    model,
    tokenizer,
    weights: dict[str, np.ndarray],
    head_type: str,
    texts: list[str],
    device,
    min_span: int = 2,
    mode: str = "margin",
    exclusive: bool = True,
    hidden_cache: dict | None = None,
) -> tuple[np.ndarray, np.ndarray]:
    hiddens, masks = _encode_cached_hidden(model, tokenizer, texts, device, cache=hidden_cache)
    s_save = np.zeros(len(texts), dtype=np.float64)
    s_act = np.zeros(len(texts), dtype=np.float64)
    for i, (h, m) in enumerate(zip(hiddens, masks)):
        logits = forward_head_numpy(h.numpy(), weights, head_type)
        sc = max_span_scores(logits, np.array(m, dtype=bool), min_span=min_span, mode=mode, exclusive=exclusive)
        s_save[i] = sc[router.SAVE]
        s_act[i] = sc[router.ACTION]
    return s_save, s_act


def _oof_summary_and_thresholds(
    oof_rows: list[dict],
    s_save: np.ndarray,
    s_act: np.ndarray,
    mode: str,
    none_cost: float = er.NONE_COST,
) -> dict:
    gold = np.array([r["intent"] for r in oof_rows])
    # Balance short and long buckets equally in threshold fitting.
    buckets = np.array([r["bucket"] for r in oof_rows])
    is_long = np.char.startswith(buckets, "long_")
    n_short = max(int((~is_long).sum()), 1)
    n_long = max(int(is_long.sum()), 1)
    sw = np.where(is_long, n_short / n_long, 1.0)
    thresholds, cost = fit_span_thresholds(s_save, s_act, gold, SCORE_GRIDS[mode], none_cost=none_cost, sample_weights=sw)
    preds = predict_from_span_scores(s_save, s_act, thresholds)
    by_bucket = {}
    for b in sorted(set(buckets)):
        mask = buckets == b
        by_bucket[str(b)] = {
            "right": int((preds[mask] == gold[mask]).sum()),
            "n": int(mask.sum()),
        }
    return {
        "thresholds": thresholds,
        "oof_cost": round(cost, 2),
        "oof_acc": round(float((preds == gold).mean()), 4),
        "oof_right": int((preds == gold).sum()),
        "oof_n": len(oof_rows),
        "by_bucket": by_bucket,
    }


def train_frozen_pipeline(
    base_dir: Path,
    out_dir: Path,
    *,
    head_type: str = "mlp",
    hidden_dim: int = 64,
    dropout: float = 0.1,
    lr: float = 2e-3,
    weight_decay: float = 0.01,
    epochs: int = 12,
    o_weight: float = 0.4,
    weak_weight: float = 0.0,
    n_long: int = 2400,
    n_medium: int = 800,
    short_repeat: int = 2,
    min_span: int = 2,
    mode: str = "margin",
    exclusive: bool = True,
    seed: int = 0,
    log=print,
) -> dict:
    """5-fold CV for threshold selection + full-pool frozen head training."""
    t0 = time.time()
    device = _pick_device()
    tokenizer = load_tokenizer(base_dir, max_length=256)
    base_model = load_bert_from_onnx(base_dir).to(device).eval()
    pool = er.load_pool()
    folds = make_stratified_folds(pool, folds=er.FOLDS, seed=0)

    oof_rows: list[dict] = []
    oof_save: list[np.ndarray] = []
    oof_act: list[np.ndarray] = []
    hidden_cache: dict = {}

    for f in range(er.FOLDS):
        train_items = [pool[i] for i in np.flatnonzero(folds != f)]
        val_items = [pool[i] for i in np.flatnonzero(folds == f)]
        examples, weak_items = build_training_dataset(
            train_items, seed=seed + f * 101, n_long=n_long, n_medium=n_medium, short_repeat=short_repeat
        )
        w = _fit_frozen_head_on_fold(
            examples, weak_items, base_model, tokenizer, device,
            head_type=head_type, hidden_dim=hidden_dim, dropout=dropout, lr=lr,
            weight_decay=weight_decay, epochs=epochs, o_weight=o_weight, weak_weight=weak_weight,
            seed=seed + f, hidden_cache=hidden_cache,
        )
        val_eval = build_oof_eval_dataset(val_items, seed=seed + 1000 + f)
        ss, sa = _score_texts_with_model(
            base_model, tokenizer, w, head_type, [r["text"] for r in val_eval],
            device, min_span=min_span, mode=mode, exclusive=exclusive, hidden_cache=hidden_cache,
        )
        oof_rows.extend(val_eval)
        oof_save.append(ss)
        oof_act.append(sa)
        log(f"  frozen {head_type} fold {f + 1}/{er.FOLDS} done ({time.time() - t0:.1f}s)")

    oof_info = _oof_summary_and_thresholds(
        oof_rows, np.concatenate(oof_save), np.concatenate(oof_act), mode=mode
    )
    log(f"  OOF: {oof_info['oof_right']}/{oof_info['oof_n']} (cost {oof_info['oof_cost']}), "
        f"buckets={oof_info['by_bucket']}, th={oof_info['thresholds']}")

    full_ex, full_weak = build_training_dataset(
        pool, seed=seed + 999, n_long=n_long, n_medium=n_medium, short_repeat=short_repeat
    )
    final_w = _fit_frozen_head_on_fold(
        full_ex, full_weak, base_model, tokenizer, device,
        head_type=head_type, hidden_dim=hidden_dim, dropout=dropout, lr=lr,
        weight_decay=weight_decay, epochs=epochs, o_weight=o_weight, weak_weight=weak_weight,
        seed=seed, hidden_cache=hidden_cache,
    )
    cfg = save_head_config(
        out_dir / "head.json",
        head_type=head_type,
        weights=final_w,
        thresholds=oof_info["thresholds"],
        min_span=min_span,
        mode=mode,
        exclusive=exclusive,
        meta={
            "base_dir": str(base_dir),
            "frozen": True,
            "epochs": epochs,
            "lr": lr,
            "o_weight": o_weight,
            "weak_weight": weak_weight,
            "n_long": n_long,
            "n_medium": n_medium,
            "short_repeat": short_repeat,
            "oof": oof_info,
        },
    )
    return cfg


def _fit_top2_on_fold(
    base_dir: Path,
    examples: list[TaggedExample],
    weak_items: list[dict],
    tokenizer,
    device,
    *,
    head_type: str,
    hidden_dim: int = 64,
    dropout: float = 0.1,
    lr_enc: float = 1e-4,
    lr_head: float = 1e-3,
    weight_decay: float = 0.01,
    epochs: int = 4,
    batch_size: int = 32,
    o_weight: float = 0.4,
    weak_weight: float = 0.1,
    unfreeze_layers: int = 2,
    seed: int = 0,
    log=print,
):
    import torch

    torch.manual_seed(seed)
    rng = np.random.default_rng(seed)
    model = load_bert_from_onnx(base_dir).to(device)
    for p in model.parameters():
        p.requires_grad = False
    n_layers = model.config.num_hidden_layers
    for layer_idx in range(n_layers - unfreeze_layers, n_layers):
        for p in model.encoder.layer[layer_idx].parameters():
            p.requires_grad = True

    head = _make_torch_head(head_type, hidden_dim=hidden_dim, dropout=dropout).to(device)
    enc_params = [p for p in model.parameters() if p.requires_grad]
    opt = torch.optim.AdamW(
        [
            {"params": enc_params, "lr": lr_enc, "weight_decay": weight_decay},
            {"params": head.parameters(), "lr": lr_head, "weight_decay": weight_decay},
        ]
    )
    ids_list, labels_list = _tokenize_examples(examples, tokenizer)
    seq_lengths = [len(x) for x in ids_list]
    weak_tok = _tokenize_weak(weak_items, tokenizer) if (weak_weight > 0 and weak_items) else []
    steps = epochs * int(np.ceil(len(ids_list) / batch_size))
    sched = torch.optim.lr_scheduler.LambdaLR(
        opt, lambda s: min(1.0, (s + 1) / max(1.0, 0.1 * steps)) * max(0.0, (steps - s) / max(steps, 1))
    )

    for ep in range(epochs):
        model.train()
        head.train()
        tot = 0.0
        for idx in _length_bucket_batches(seq_lengths, batch_size, rng):
            ids, mask, y = _pad_batch([ids_list[i] for i in idx], [labels_list[i] for i in idx])
            ids, mask, y = ids.to(device), mask.to(device), y.to(device)
            hidden = model(input_ids=ids, attention_mask=mask, token_type_ids=torch.zeros_like(ids)).last_hidden_state
            loss = _token_loss(head(hidden), y, o_weight=o_weight)

            if weak_tok:
                w_idx = rng.integers(0, len(weak_tok), size=min(8, len(weak_tok)))
                w_ids_l = [weak_tok[int(i)][0] for i in w_idx]
                w_m_l = [weak_tok[int(i)][1] for i in w_idx]
                w_t_l = [weak_tok[int(i)][2] for i in w_idx]
                ww = max(len(x) for x in w_ids_l)
                w_ids = torch.tensor([x + [0] * (ww - len(x)) for x in w_ids_l], dtype=torch.long, device=device)
                w_att = torch.tensor([[1] * len(x) + [0] * (ww - len(x)) for x in w_ids_l], dtype=torch.long, device=device)
                w_cm = torch.tensor([m + [False] * (ww - len(m)) for m in w_m_l], dtype=torch.bool, device=device)
                w_tgt = torch.tensor(w_t_l, dtype=torch.float32, device=device)
                wh = model(input_ids=w_ids, attention_mask=w_att, token_type_ids=torch.zeros_like(w_ids)).last_hidden_state
                loss = loss + weak_weight * _weak_mil_loss(head(wh), w_cm, w_tgt)

            opt.zero_grad()
            loss.backward()
            torch.nn.utils.clip_grad_norm_(enc_params + list(head.parameters()), 1.0)
            opt.step()
            sched.step()
            tot += float(loss.detach()) * len(idx)
        log(f"    ep {ep + 1}/{epochs}: loss {tot / len(ids_list):.4f}")

    model.eval()
    head.eval()
    return model, _extract_head_weights(head, head_type)


def export_tagger_onnx(model, tokenizer, out_dir: Path, name: str) -> float:
    """Exports encoder as LastHidden ONNX (dynamic batch/sequence) and verifies ORT parity."""
    import torch
    import finetune_router as ft

    out_dir = Path(out_dir).expanduser()
    out_dir.mkdir(parents=True, exist_ok=True)
    model_cpu = model.cpu().eval()
    ids = torch.tensor([tokenizer.encode("set a timer for ten minutes").ids], dtype=torch.long)
    axes = {0: "batch", 1: "sequence"}
    onnx_path = out_dir / "model.onnx"
    torch.onnx.export(
        ft.LastHidden(model_cpu).eval(),
        (ids, torch.ones_like(ids), torch.zeros_like(ids)),
        str(onnx_path),
        input_names=["input_ids", "attention_mask", "token_type_ids"],
        output_names=["last_hidden_state"],
        opset_version=14,
        dynamo=False,
        dynamic_axes={"input_ids": axes, "attention_mask": axes, "token_type_ids": axes, "last_hidden_state": axes},
    )
    tokenizer.save(str(out_dir / "tokenizer.json"))
    vocab = tokenizer.get_vocab()
    (out_dir / "vocab.txt").write_text("".join(t + "\n" for t, _ in sorted(vocab.items(), key=lambda kv: kv[1])))
    config = model_cpu.config.to_dict()
    config["_name_or_path"] = name
    (out_dir / "config.json").write_text(json.dumps(config, indent=2) + "\n")

    # Verify parity on a long (>128 token) text as well as a short text.
    ort_enc = OnnxTokenEncoder(out_dir, "model.onnx", threads=1, max_length=512)
    test_txt = " ".join(["um we talked about the trip and checked the weather forecast"] * 12) + " remind me in ten minutes"
    oh, _ = ort_enc.encode_tokens(test_txt)
    enc = ort_enc.tokenizer.encode(test_txt)
    t_ids = torch.tensor([enc.ids], dtype=torch.long)
    t_mask = torch.tensor([enc.attention_mask], dtype=torch.long)
    with torch.no_grad():
        th = model_cpu(input_ids=t_ids, attention_mask=t_mask, token_type_ids=torch.zeros_like(t_ids)).last_hidden_state[0].numpy()
    diff = float(np.abs(oh - th).max())
    if diff > 1e-4:
        raise SystemExit(f"exported ONNX parity diff {diff:.2e} > 1e-4")
    return diff


def train_top2_pipeline(
    base_dir: Path,
    out_dir: Path,
    *,
    head_type: str = "mlp",
    hidden_dim: int = 64,
    dropout: float = 0.1,
    lr_enc: float = 1e-4,
    lr_head: float = 1e-3,
    weight_decay: float = 0.01,
    epochs: int = 4,
    o_weight: float = 0.4,
    weak_weight: float = 0.1,
    n_long: int = 2400,
    n_medium: int = 800,
    short_repeat: int = 2,
    min_span: int = 2,
    mode: str = "margin",
    exclusive: bool = True,
    unfreeze_layers: int = 2,
    seed: int = 0,
    skip_cv_thresholds: tuple[float, float] | None = None,
    log=print,
) -> dict:
    """5-fold CV (unfreezing top 2 layers per fold) + full-pool train + ONNX export."""
    t0 = time.time()
    device = _pick_device()
    tokenizer = load_tokenizer(base_dir, max_length=256)
    pool = er.load_pool()

    if skip_cv_thresholds is not None:
        oof_info = {"thresholds": {router.SAVE: skip_cv_thresholds[0], router.ACTION: skip_cv_thresholds[1]},
                    "skipped_cv": True}
    else:
        folds = make_stratified_folds(pool, folds=er.FOLDS, seed=0)
        oof_rows: list[dict] = []
        oof_save: list[np.ndarray] = []
        oof_act: list[np.ndarray] = []

        for f in range(er.FOLDS):
            log(f"  top-{unfreeze_layers} fold {f + 1}/{er.FOLDS} ({time.time() - t0:.1f}s)")
            train_items = [pool[i] for i in np.flatnonzero(folds != f)]
            val_items = [pool[i] for i in np.flatnonzero(folds == f)]
            examples, weak_items = build_training_dataset(
                train_items, seed=seed + f * 101, n_long=n_long, n_medium=n_medium, short_repeat=short_repeat
            )
            model, w = _fit_top2_on_fold(
                base_dir, examples, weak_items, tokenizer, device,
                head_type=head_type, hidden_dim=hidden_dim, dropout=dropout,
                lr_enc=lr_enc, lr_head=lr_head, weight_decay=weight_decay,
                epochs=epochs, o_weight=o_weight, weak_weight=weak_weight,
                unfreeze_layers=unfreeze_layers, seed=seed + f, log=log,
            )
            val_eval = build_oof_eval_dataset(val_items, seed=seed + 1000 + f)
            ss, sa = _score_texts_with_model(
                model, tokenizer, w, head_type, [r["text"] for r in val_eval],
                device, min_span=min_span, mode=mode, exclusive=exclusive,
            )
            oof_rows.extend(val_eval)
            oof_save.append(ss)
            oof_act.append(sa)

        oof_info = _oof_summary_and_thresholds(
            oof_rows, np.concatenate(oof_save), np.concatenate(oof_act), mode=mode
        )
        log(f"  OOF: {oof_info['oof_right']}/{oof_info['oof_n']} (cost {oof_info['oof_cost']}), "
            f"buckets={oof_info['by_bucket']}, th={oof_info['thresholds']}")

    full_ex, full_weak = build_training_dataset(
        pool, seed=seed + 999, n_long=n_long, n_medium=n_medium, short_repeat=short_repeat
    )
    log(f"  training full pool ({len(full_ex)} exact, {len(full_weak)} weak)...")
    final_model, final_w = _fit_top2_on_fold(
        base_dir, full_ex, full_weak, tokenizer, device,
        head_type=head_type, hidden_dim=hidden_dim, dropout=dropout,
        lr_enc=lr_enc, lr_head=lr_head, weight_decay=weight_decay,
        epochs=epochs, o_weight=o_weight, weak_weight=weak_weight,
        unfreeze_layers=unfreeze_layers, seed=seed, log=log,
    )
    full_tok = load_tokenizer(base_dir, max_length=512)
    diff = export_tagger_onnx(final_model, full_tok, out_dir, name=f"all-MiniLM-L6-v2-tagger-{out_dir.name}")
    log(f"  exported {out_dir / 'model.onnx'}, parity max diff={diff:.2e}")
    cfg = save_head_config(
        out_dir / "head.json",
        head_type=head_type,
        weights=final_w,
        thresholds=oof_info["thresholds"],
        min_span=min_span,
        mode=mode,
        exclusive=exclusive,
        meta={
            "base_dir": str(base_dir),
            "frozen": False,
            "unfreeze_layers": unfreeze_layers,
            "epochs": epochs,
            "lr_enc": lr_enc,
            "lr_head": lr_head,
            "o_weight": o_weight,
            "weak_weight": weak_weight,
            "n_long": n_long,
            "n_medium": n_medium,
            "short_repeat": short_repeat,
            "oof": oof_info,
            "onnx_parity_diff": diff,
        },
    )
    return cfg


# ---- Evaluation & Benchmarking ------------------------------------------------------------------------------


def _latency_summary(times_s: list[float]) -> dict[str, float]:
    ms = np.array(times_s, dtype=np.float64) * 1000.0
    return {
        "median_ms": round(float(np.median(ms)), 2),
        "mean_ms": round(float(np.mean(ms)), 2),
        "p90_ms": round(float(np.percentile(ms, 90)), 2),
        "max_ms": round(float(np.max(ms)), 2),
    }


def _score_dataset(rows: list[dict], preds: list[str]) -> dict:
    s = rh.score(rows, preds)
    s["binary"] = gp.binary_save_metrics(rows, preds)
    return s


def _strip_rows(rows: list[dict]) -> list[dict]:
    return [{**r, "text": strip_punctuation(r["text"])} for r in rows]


class _CountingEncoder:
    def __init__(self, inner):
        self.inner = inner
        self.name = inner.name
        self.calls = 0

    def encode(self, texts: list[str]) -> np.ndarray:
        self.calls += len(texts)
        return self.inner.encode(texts)


def _e2ebaaf_segments(transcript: str) -> list[str]:
    parts = [p.strip(" ,") for p in _E2EBAAF_SEGMENT.split(er.normalize(transcript))]
    parts = [p for p in parts if len(p.split()) >= 2]
    return parts if len(parts) > 1 else []


def _eval_embedding_baseline(
    name: str,
    model_dir: Path,
    cfg: dict,
    segment_fn: Callable[[str], list[str]],
    passes: int = 3,
) -> dict:
    """Evaluates an EmbeddingRouter baseline on R1/R5 test (punct + stripped) and 1-thread ORT timing."""
    weights = (
        np.array(cfg["hidden_weights"]),
        np.array(cfg["hidden_bias"]),
        np.array(cfg["weights"]),
        np.array(cfg["bias"]),
    )
    hw = int(cfg["head_words"])
    th = cfg["thresholds"]

    cached = er.CachedEncoder(er.OnnxEncoder(model_dir, "model.onnx", threads=1))
    r1_test = rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")
    r5_test = rh.load_heldout(er.ROUTER_DIR / "long.jsonl", split="test")
    r1_nopunct = _strip_rows(r1_test)
    r5_nopunct = _strip_rows(r5_test)

    def run_cached(rows: list[dict]) -> dict:
        m, two = rx.split_margins_with_fn(cached, weights, [r["text"] for r in rows], head_words=hw, segment_fn=segment_fn)
        preds = [str(p) for p in er.predict(m, th, two)]
        return _score_dataset(rows, preds)

    res = {
        "name": name,
        "head_json_bytes": len(json.dumps(cfg).encode("utf-8")),
        "head_fp32_bytes": sum(p.size * 4 for p in weights),
        "r1_test": run_cached(r1_test),
        "r1_test_nopunct": run_cached(r1_nopunct),
        "r5_test": run_cached(r5_test),
        "r5_test_nopunct": run_cached(r5_nopunct),
    }

    # Uncached 1-thread ORT latency (best of 3 passes per message, matching card-376).
    uncached = _CountingEncoder(er.OnnxEncoder(model_dir, "model.onnx", threads=1))
    # Warm up ORT session once.
    rx.split_margins_with_fn(uncached, weights, [r1_test[0]["text"]], head_words=hw, segment_fn=segment_fn)

    for key, rows in (("r1_test", r1_test), ("r5_test", r5_test)):
        best = [float("inf")] * len(rows)
        total_calls = 0
        for p_idx in range(passes):
            uncached.calls = 0
            for idx, r in enumerate(rows):
                t0 = time.perf_counter()
                rx.split_margins_with_fn(uncached, weights, [r["text"]], head_words=hw, segment_fn=segment_fn)
                dt = time.perf_counter() - t0
                if dt < best[idx]:
                    best[idx] = dt
            if p_idx == 0:
                total_calls = uncached.calls
        res[f"{key}_latency_ort1"] = {
            **_latency_summary(best),
            "avg_encoder_calls": round(total_calls / len(rows), 2),
        }
    return res


def eval_baselines(out_json: Path | None = None) -> dict:
    e2e_cfg = json.loads(
        subprocess.check_output(["git", "show", "e2ebaaf:eval/router/embed-all-MiniLM-L6-v2-router-mlp.json"], cwd=er.REPO)
    )
    c376_cfg = json.loads((er.ROUTER_DIR / "embed-all-MiniLM-L6-v2-router-mlp.json").read_text())
    results = {
        "v062_shipped": _eval_embedding_baseline(
            "Shipped v0.6.2 (e2ebaaf)", DEFAULT_MODEL_DIR, e2e_cfg, _e2ebaaf_segments
        ),
        "card376_shipped": _eval_embedding_baseline(
            "Card-376 shipped (fp32 ONNX)", CARD376_MODEL_DIR, c376_cfg, er.segments
        ),
    }
    if out_json:
        out_json.parent.mkdir(parents=True, exist_ok=True)
        out_json.write_text(json.dumps(results, indent=2) + "\n")
    return results


def eval_tagger(
    run_dir: Path,
    model_dir: Path | None = None,
    include_torch_timing: bool = True,
    passes: int = 3,
    out_json: Path | None = None,
) -> dict:
    """Evaluates a trained RequestTagger on R1/R5 dev/test (punct + stripped) and 1-thread timings."""
    tagger = RequestTagger.from_dir(run_dir, backend="onnx", threads=1, model_dir=model_dir)
    sets = {
        "r1_dev": rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="dev"),
        "r1_test": rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test"),
        "r5_dev": rh.load_heldout(er.ROUTER_DIR / "long.jsonl", split="dev"),
        "r5_test": rh.load_heldout(er.ROUTER_DIR / "long.jsonl", split="test"),
    }
    sets["r1_dev_nopunct"] = _strip_rows(sets["r1_dev"])
    sets["r5_dev_nopunct"] = _strip_rows(sets["r5_dev"])
    sets["r1_test_nopunct"] = _strip_rows(sets["r1_test"])
    sets["r5_test_nopunct"] = _strip_rows(sets["r5_test"])

    res: dict = {
        "run_dir": str(run_dir),
        "model_dir": str(model_dir or run_dir),
        "head_type": tagger.head_type,
        "thresholds": tagger.thresholds,
        "head_size": tagger.head_size_bytes(),
    }
    for name, rows in sets.items():
        preds = [tagger.decide(r["text"]).intent for r in rows]
        res[name] = _score_dataset(rows, preds)

    # 1-thread unpadded timing (best of 3 passes) on R1 test & R5 test.
    def measure(tgr: RequestTagger, rows: list[dict]) -> dict[str, float]:
        tgr.decide(rows[0]["text"])  # warmup
        best = [float("inf")] * len(rows)
        for _ in range(passes):
            for idx, r in enumerate(rows):
                dt = tgr.decide(r["text"]).seconds
                if dt < best[idx]:
                    best[idx] = dt
        return {**_latency_summary(best), "avg_encoder_calls": 1.0}

    res["r1_test_latency_ort1"] = measure(tagger, sets["r1_test"])
    res["r5_test_latency_ort1"] = measure(tagger, sets["r5_test"])
    if include_torch_timing:
        torch_tagger = RequestTagger.from_dir(run_dir, backend="torch", threads=1, model_dir=model_dir)
        res["r1_test_latency_torch1"] = measure(torch_tagger, sets["r1_test"])
        res["r5_test_latency_torch1"] = measure(torch_tagger, sets["r5_test"])

    if out_json:
        out_json.parent.mkdir(parents=True, exist_ok=True)
        out_json.write_text(json.dumps(res, indent=2) + "\n")
    return res


def format_summary_line(label: str, res: dict) -> str:
    r1 = res["r1_test"]
    r1n = res["r1_test_nopunct"]
    r5 = res["r5_test"]
    r5n = res["r5_test_nopunct"]
    return (
        f"{label:28} | R1 {r1['right']}/{r1['n']} (np {r1n['right']}/{r1n['n']}, bin {r1['binary']['binary_right']}/{r1['n']}) | "
        f"R5 {r5['right']}/{r5['n']} (np {r5n['right']}/{r5n['n']}, miss {r5['missed']}/{r5['call_n']}, "
        f"oc {r5['over_call']}/{r5['no_call_n']}, bin {r5['binary']['binary_right']}/{r5['n']})"
    )


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="cmd", required=True)

    b = sub.add_parser("eval-baselines")
    b.add_argument("--json", type=Path)

    tf = sub.add_parser("train-frozen")
    tf.add_argument("--base", type=Path, default=DEFAULT_MODEL_DIR)
    tf.add_argument("--out", type=Path, required=True)
    tf.add_argument("--head", default="mlp", choices=["linear", "mlp"])
    tf.add_argument("--epochs", type=int, default=12)
    tf.add_argument("--lr", type=float, default=2e-3)
    tf.add_argument("--o-weight", type=float, default=0.4)
    tf.add_argument("--weak-weight", type=float, default=0.0)
    tf.add_argument("--n-long", type=int, default=2400)
    tf.add_argument("--n-medium", type=int, default=800)
    tf.add_argument("--mode", default="margin", choices=["margin", "prob"])
    tf.add_argument("--no-exclusive", action="store_true")

    tt = sub.add_parser("train-top2")
    tt.add_argument("--base", type=Path, default=DEFAULT_MODEL_DIR)
    tt.add_argument("--out", type=Path, required=True)
    tt.add_argument("--head", default="mlp", choices=["linear", "mlp"])
    tt.add_argument("--epochs", type=int, default=4)
    tt.add_argument("--lr-enc", type=float, default=1e-4)
    tt.add_argument("--lr-head", type=float, default=1e-3)
    tt.add_argument("--o-weight", type=float, default=0.4)
    tt.add_argument("--weak-weight", type=float, default=0.1)
    tt.add_argument("--n-long", type=int, default=2400)
    tt.add_argument("--n-medium", type=int, default=800)
    tt.add_argument("--unfreeze-layers", type=int, default=2)
    tt.add_argument("--thresholds", help="optional SAVE,ACTION thresholds to skip 5-fold CV")

    ev = sub.add_parser("eval-tagger")
    ev.add_argument("--run-dir", type=Path, required=True)
    ev.add_argument("--model-dir", type=Path)
    ev.add_argument("--no-torch-timing", action="store_true")
    ev.add_argument("--json", type=Path)

    args = parser.parse_args(argv)
    if args.cmd == "eval-baselines":
        res = eval_baselines(out_json=args.json)
        for k, v in res.items():
            print(format_summary_line(k, v))
            print(f"  latency ort1 R1={v['r1_test_latency_ort1']} R5={v['r5_test_latency_ort1']}")
        return

    if args.cmd == "train-frozen":
        cfg = train_frozen_pipeline(
            args.base, args.out, head_type=args.head, epochs=args.epochs, lr=args.lr,
            o_weight=args.o_weight, weak_weight=args.weak_weight, n_long=args.n_long,
            n_medium=args.n_medium, mode=args.mode, exclusive=not args.no_exclusive,
        )
        print(f"saved frozen head ({cfg['fp32_bytes']} B fp32, {cfg['json_bytes']} B json) -> {args.out / 'head.json'}")
        return

    if args.cmd == "train-top2":
        skip_th = tuple(float(x) for x in args.thresholds.split(",")) if args.thresholds else None
        cfg = train_top2_pipeline(
            args.base, args.out, head_type=args.head, epochs=args.epochs, lr_enc=args.lr_enc,
            lr_head=args.lr_head, o_weight=args.o_weight, weak_weight=args.weak_weight,
            n_long=args.n_long, n_medium=args.n_medium, unfreeze_layers=args.unfreeze_layers,
            skip_cv_thresholds=skip_th,
        )
        print(f"saved top-{args.unfreeze_layers} tagger ({cfg['fp32_bytes']} B fp32, {cfg['json_bytes']} B json) -> {args.out}")
        return

    res = eval_tagger(args.run_dir, model_dir=args.model_dir, include_torch_timing=not args.no_torch_timing, out_json=args.json)
    print(format_summary_line(Path(args.run_dir).name, res))
    print(f"  head_size={res['head_size']}, ort1 R1={res['r1_test_latency_ort1']} R5={res['r5_test_latency_ort1']}")
    if "r1_test_latency_torch1" in res:
        print(f"  torch1 R1={res['r1_test_latency_torch1']} R5={res['r5_test_latency_torch1']}")


if __name__ == "__main__":
    main()
