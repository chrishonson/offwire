"""Linear probe on Gemma 4 E2B hidden states for intent routing (card-378).

Tests whether two L2 logistic-regression probes (SAVE vs not, ACTION vs not) on
Gemma 4 E2B prefill hidden states can replace the separate MiniLM intent router.

Subcommands:
  extract   Extract and cache Gemma 4 E2B hidden states (pool, R1 test, R5 test)
            and frozen stock MiniLM vectors to an external cache directory.
  eval      Run 5-fold out-of-fold selection on the 1,284-sentence training pool
            ONLY, then score R1 (heldout test) and R5 (long test) plus baselines.
  all       Run extract (skipping cached files unless --force) followed by eval.
"""
import argparse
import json
import sys
import time
from pathlib import Path

import numpy as np

EVAL_DIR = Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import embed_router as er  # noqa: E402
import router  # noqa: E402
import router_heldout as rh  # noqa: E402

REPO = er.REPO
DEFAULT_GEMMA_DIR = Path.home() / "models" / "offwire-qlora" / "gemma-4-E2B-it"
DEFAULT_CACHE_DIR = Path.home() / "cache" / "gemma-probe"
DEFAULT_OUT_DIR = REPO / "eval" / "studies" / "2026-12-08-gemma-probe"
LONG_PATH = er.ROUTER_DIR / "long.jsonl"

C_GRID = (1e-4, 3e-4, 1e-3, 3e-3, 1e-2, 3e-2, 0.1, 0.3, 1.0, 3.0, 10.0)
THRESHOLD_GRID = np.round(np.arange(-6.0, 6.01, 0.1), 2)
POOLINGS = ("last", "mean8")

# Exact constants from core/src/commonMain/kotlin/com/chrishonson/gemmavoice/llm/SystemInstruction.kt
_NO_LIVE = "You cannot look anything up live, so you have no news, weather, scores or prices from today. "
_OWN_KNOWLEDGE = "from what you learned in training: general knowledge, ideas, advice and conversation."
_LIMITS = (
    "You cannot set reminders, alarms or timers, call, text, email or message anyone, "
    "or book appointments. When asked, say plainly that you cannot. Never say you will search, check or get "
    "back to the user later.\n"
)
_NO_FLATTERY = "Don't praise the user's ideas, and don't end by asking whether that sounds good."
_SHORTER_ON_ASK = "When the user asks for shorter answers, answer in one or two sentences."
_REACH_BACK = (
    "When the user says the one before or the one after, count through the topics in the "
    "order you raised them and answer about that one."
)
_HONEST = (
    "Say a name, date or number only when you are sure of it. If you are not sure, say you "
    "are not sure, or give your best guess as a guess. When the user says you are wrong, think again: keep your "
    "answer if you are sure of it, and otherwise say you are not sure. Never make up details about a person or "
    "thing you do not know."
)
_PUSHBACK = (
    "When the user says you are wrong, do not just agree: keep your answer if you know it, "
    "and otherwise say you are not sure. Never make up details about a person or thing you do not know."
)
_RECAP_NOTES = "When the user asks for a recap or what you came up with, include any note about it. "
_MAX_NOTES_IN_INSTRUCTION = 40


def routed_system_instruction(
    assistant_name: str = "Computer",
    notes: tuple[str, ...] | list[str] = (),
    save_note: bool = False,
    device_word: str = "phone",
    shorter_on_ask: bool = False,
) -> str:
    """Exact reproduction of SystemInstruction.kt's routedSystemInstruction()."""
    intro = (
        f"You are {assistant_name}, a voice assistant running fully on this {device_word}. "
        "The user talks to you out loud or types, and your replies are read aloud, so speak in plain "
        "conversational sentences with no lists or markup. "
        "Never say you cannot hear, listen or speak.\n"
    )
    saves_notes = f"This app can save notes to the user's Notes screen on this {device_word}."
    if save_note:
        tools = (
            f"You have one tool, save_note. {saves_notes} The user's message asks for what it does: call "
            "it once, before you say anything, then tell the user once, in a sentence, what you did. Never say you "
            "did anything the tool did not do.\n"
        )
    else:
        extra = f" {_NO_FLATTERY} {_SHORTER_ON_ASK} {_REACH_BACK}" if shorter_on_ask else ""
        tools = (
            f"{saves_notes} The app gives you that tool only on a message that asks for a save. This "
            "message does not, so you have no tools in this reply. When asked what you can do, say you can talk, "
            "answer questions and save notes. When asked whether you can save notes, say yes. "
            "Never say you saved, noted, set, sent or added anything. When you brainstorm or suggest ideas, give "
            "two or three in a few sentences and ask at most one question. "
            "When the user points back to something you "
            f"said, like the second one or the flight one, build on that exact idea from your last reply.{extra}\n"
        )
    recent = list(notes)[-_MAX_NOTES_IN_INSTRUCTION:]
    listed = "\n".join(f"- {n}" for n in recent) if recent else "No notes yet."
    recap = _RECAP_NOTES if recent else ""
    notes_and_answers = (
        f"The user's saved notes:\n{listed}\n"
        "When the notes answer what the user asks, answer from them with the exact words and values. "
        f"{recap}"
        "When the user asks what they saved about something no note mentions, say they have no note about it. "
        f"Answer everything else {_OWN_KNOWLEDGE}"
    )
    tail = _HONEST if shorter_on_ask else _PUSHBACK
    return intro + tools + _NO_LIVE + _LIMITS + notes_and_answers + " " + tail


def selected_layers(num_hidden_layers: int) -> list[int]:
    """1-based transformer layer indices into hidden_states: every 4th layer plus last 3."""
    return sorted(set(range(4, num_hidden_layers + 1, 4)) | {num_hidden_layers - 2, num_hidden_layers - 1, num_hidden_layers})


def pool_hidden_states(hidden: np.ndarray, tail_k: int = 8) -> tuple[np.ndarray, np.ndarray]:
    """Return (last_token, mean_last_k_tokens) from [seq_len, hidden_dim]."""
    k = min(tail_k, hidden.shape[0])
    return hidden[-1], hidden[-k:].mean(axis=0)


def build_prompt_ids(tokenizer, system_prompt: str, user_text: str):
    """Render Gemma chat template with system + user turn and generation prompt."""
    msgs = [{"role": "system", "content": system_prompt}, {"role": "user", "content": user_text}]
    rendered = tokenizer.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True)
    return tokenizer(rendered, return_tensors="pt", add_special_tokens=False)


def _sync_device(device: str) -> None:
    import torch
    if device == "mps":
        torch.mps.synchronize()


def _num_hidden_layers(model) -> int:
    cfg = getattr(model.config, "text_config", None) or model.config
    return int(cfg.num_hidden_layers)


def extract_gemma_split(
    model,
    tokenizer,
    device: str,
    texts: list[str],
    system_prompt: str,
    layer_indices: list[int],
    out_path: Path,
    warmup: int = 2,
    log=print,
) -> dict:
    """Extract last and mean8 hidden states for selected layers and cache to npz."""
    import torch

    if texts:
        first = build_prompt_ids(tokenizer, system_prompt, texts[0])
        ids0 = first["input_ids"][0].tolist()
        assert tokenizer.bos_token_id is None or (
            ids0[0] == tokenizer.bos_token_id and (len(ids0) < 2 or ids0[1] != tokenizer.bos_token_id)
        ), f"unexpected BOS tokenization: {ids0[:5]} (bos={tokenizer.bos_token_id})"

    for i in range(min(warmup, len(texts))):
        enc = {k: v.to(device) for k, v in build_prompt_ids(tokenizer, system_prompt, texts[i]).items()}
        with torch.inference_mode():
            _ = model(**enc, output_hidden_states=True, use_cache=False)
        _sync_device(device)

    n = len(texts)
    hidden_dim = int(model.config.text_config.hidden_size if hasattr(model.config, "text_config") else model.config.hidden_size)
    n_layers = len(layer_indices)
    last_arr = np.zeros((n, n_layers, hidden_dim), dtype=np.float32)
    mean8_arr = np.zeros((n, n_layers, hidden_dim), dtype=np.float32)
    times_s = np.zeros(n, dtype=np.float64)
    token_lens = np.zeros(n, dtype=np.int32)

    t_start = time.perf_counter()
    for i, text in enumerate(texts):
        enc = build_prompt_ids(tokenizer, system_prompt, text)
        token_lens[i] = int(enc["input_ids"].shape[1])
        enc_dev = {k: v.to(device) for k, v in enc.items()}
        _sync_device(device)
        t0 = time.perf_counter()
        with torch.inference_mode():
            out = model(**enc_dev, output_hidden_states=True, use_cache=False)
            for j, layer_idx in enumerate(layer_indices):
                h = out.hidden_states[layer_idx][0].float().cpu().numpy()
                last_arr[i, j], mean8_arr[i, j] = pool_hidden_states(h, tail_k=8)
        _sync_device(device)
        times_s[i] = time.perf_counter() - t0
        if (i + 1) % 100 == 0 or i + 1 == n:
            elapsed = time.perf_counter() - t_start
            med_ms = 1000.0 * float(np.median(times_s[: i + 1]))
            log(f"  [{out_path.stem}] {i + 1}/{n} ({elapsed:.1f}s elapsed, median {med_ms:.1f} ms/msg)")

    out_path.parent.mkdir(parents=True, exist_ok=True)
    np.savez(
        out_path,
        last=last_arr,
        mean8=mean8_arr,
        layers=np.array(layer_indices, dtype=np.int32),
        times_s=times_s,
        token_lens=token_lens,
    )
    return {
        "n": n,
        "layers": layer_indices,
        "hidden_dim": hidden_dim,
        "median_ms": round(1000.0 * float(np.median(times_s)), 2),
        "p90_ms": round(1000.0 * float(np.percentile(times_s, 90)), 2),
        "mean_ms": round(1000.0 * float(np.mean(times_s)), 2),
        "max_ms": round(1000.0 * float(np.max(times_s)), 2),
        "median_tokens": int(np.median(token_lens)),
        "max_tokens": int(np.max(token_lens)),
    }


def extract_minilm_stock(splits: dict[str, list[str]], out_path: Path, threads: int = 1) -> dict:
    """Extract and time frozen stock all-MiniLM-L6-v2 vectors (CPU, 1 thread)."""
    encoder = er.OnnxEncoder(er.STOCK_MODEL_DIR, "model.onnx", threads=threads)
    encoder.encode(["warmup"])
    arrays = {}
    timing = {}
    for name, texts in splits.items():
        vecs = []
        times = []
        for text in texts:
            t0 = time.perf_counter()
            v = encoder.encode([text])[0]
            times.append(time.perf_counter() - t0)
            vecs.append(v)
        arrays[f"{name}_x"] = np.asarray(vecs, dtype=np.float32)
        arrays[f"{name}_t"] = np.asarray(times, dtype=np.float64)
        ms = 1000.0 * arrays[f"{name}_t"]
        timing[name] = {
            "n": len(texts),
            "median_ms": round(float(np.median(ms)), 2),
            "p90_ms": round(float(np.percentile(ms, 90)), 2),
            "mean_ms": round(float(np.mean(ms)), 2),
            "max_ms": round(float(np.max(ms)), 2),
        }
    out_path.parent.mkdir(parents=True, exist_ok=True)
    np.savez(out_path, **arrays)
    return timing


def cased_segments(transcript: str) -> list[str]:
    """Split transcript on embed_router.SEGMENT boundaries without lowercasing or stripping prefixes."""
    parts = [p.strip(" ,") for p in er.SEGMENT.split(transcript.strip())]
    parts = [p for p in parts if len(p.split()) >= 2]
    return parts if len(parts) > 1 else []


def split_segments(rows: list[dict]) -> tuple[list[list[str]], list[str]]:
    """Split each row's text with original casing and return (per_row_pieces, flat_segments)."""
    pieces = [cased_segments(r["text"]) for r in rows]
    flat = [p for ps in pieces for p in ps]
    return pieces, flat


def run_extract(args) -> None:
    import torch
    from transformers import AutoModelForCausalLM, AutoTokenizer

    cache_dir = Path(args.cache_dir).expanduser()
    cache_dir.mkdir(parents=True, exist_ok=True)

    pool = er.load_pool()
    r1_test = rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")
    r5_test = rh.load_heldout(LONG_PATH, split="test")
    _, r1_segs = split_segments(r1_test)
    _, r5_segs = split_segments(r5_test)
    minilm_splits = {
        "pool": [r["text"] for r in pool],
        "r1_test": [r["text"] for r in r1_test],
        "r5_test": [r["text"] for r in r5_test],
    }
    gemma_splits = {
        **minilm_splits,
        "r1_test_segs": r1_segs,
        "r5_test_segs": r5_segs,
    }

    minilm_path = cache_dir / "minilm_stock.npz"
    if args.force or not minilm_path.is_file():
        print(f"Extracting stock MiniLM vectors -> {minilm_path}")
        minilm_timing = extract_minilm_stock(minilm_splits, minilm_path)
        (cache_dir / "minilm_timing.json").write_text(json.dumps(minilm_timing, indent=2) + "\n")
    else:
        print(f"Using cached {minilm_path}")

    gemma_paths = {k: cache_dir / f"e2b_{k}.npz" for k in gemma_splits}
    if not args.force and all(p.is_file() for p in gemma_paths.values()):
        print(f"All Gemma cache files already exist in {cache_dir}")
        return

    model_dir = str(Path(args.model_dir).expanduser()) if Path(args.model_dir).expanduser().exists() else args.model_dir
    device = args.device
    if device == "auto":
        device = "mps" if torch.backends.mps.is_available() else "cpu"
    dtype = torch.bfloat16 if device != "cpu" else torch.float32

    print(f"Loading {model_dir} on {device} ({dtype})...")
    t_load = time.perf_counter()
    tokenizer = AutoTokenizer.from_pretrained(model_dir)
    model = AutoModelForCausalLM.from_pretrained(model_dir, dtype=dtype, attn_implementation="eager")
    model.to(device).eval()
    num_layers = _num_hidden_layers(model)
    layers = selected_layers(num_layers)
    print(f"Loaded in {time.perf_counter() - t_load:.1f}s; layers={layers}")

    sys_prompt = routed_system_instruction(assistant_name="Computer", notes=(), save_note=False)
    timing_path = cache_dir / "e2b_timing.json"
    if not args.force and timing_path.is_file():
        timing = json.loads(timing_path.read_text())
    else:
        timing = {}
    timing.update({"device": device, "dtype": str(dtype), "model": model_dir, "system_prompt_chars": len(sys_prompt)})
    for name, texts in gemma_splits.items():
        out_path = gemma_paths[name]
        if not args.force and out_path.is_file():
            print(f"Skipping cached {out_path}")
            continue
        print(f"Extracting Gemma E2B hidden states for {name} ({len(texts)} messages)...")
        timing[name] = extract_gemma_split(model, tokenizer, device, texts, sys_prompt, layers, out_path)

    timing_path.write_text(json.dumps(timing, indent=2) + "\n")
    print(f"Saved extraction timing to {timing_path}")


def _make_probe(c_val: float):
    from sklearn.linear_model import LogisticRegression
    from sklearn.pipeline import Pipeline
    from sklearn.preprocessing import StandardScaler

    return Pipeline([
        ("scaler", StandardScaler()),
        ("clf", LogisticRegression(C=c_val, max_iter=1000, solver="lbfgs")),
    ])


def _binary_labels(intents: list[str], target: str) -> np.ndarray:
    return np.array([target in intent.split("+") for intent in intents], dtype=int)


def oof_probe_margins(
    x: np.ndarray,
    intents: list[str],
    c_val: float,
    folds: int = er.FOLDS,
) -> dict[str, np.ndarray]:
    """5-fold out-of-fold decision_function margins for SAVE and ACTION probes."""
    fold = np.arange(len(intents)) % folds
    np.random.default_rng(0).shuffle(fold)
    y_save = _binary_labels(intents, router.SAVE)
    y_action = _binary_labels(intents, router.ACTION)
    margins = {router.SAVE: np.zeros(len(intents)), router.ACTION: np.zeros(len(intents))}
    for f in range(folds):
        tr = fold != f
        va = fold == f
        clf_s = _make_probe(c_val).fit(x[tr], y_save[tr])
        clf_a = _make_probe(c_val).fit(x[tr], y_action[tr])
        margins[router.SAVE][va] = clf_s.decision_function(x[va])
        margins[router.ACTION][va] = clf_a.decision_function(x[va])
    return margins


def fit_probe(x_train: np.ndarray, train_intents: list[str], c_val: float):
    """Fit (SAVE, ACTION) L2 logistic regressions on training pool."""
    y_save = _binary_labels(train_intents, router.SAVE)
    y_action = _binary_labels(train_intents, router.ACTION)
    clf_s = _make_probe(c_val).fit(x_train, y_save)
    clf_a = _make_probe(c_val).fit(x_train, y_action)
    return clf_s, clf_a


def probe_margins(clfs, x: np.ndarray) -> dict[str, np.ndarray]:
    """Compute SAVE and ACTION decision_function margins from fitted probes."""
    clf_s, clf_a = clfs
    return {
        router.SAVE: clf_s.decision_function(x),
        router.ACTION: clf_a.decision_function(x),
    }


def fit_and_predict_probe(
    x_train: np.ndarray,
    train_intents: list[str],
    x_test: np.ndarray,
    c_val: float,
    thresholds: dict[str, float],
    two_test: np.ndarray | None = None,
) -> tuple[np.ndarray, dict[str, np.ndarray]]:
    """Train two L2 logistic regressions on full pool and predict test intents."""
    clfs = fit_probe(x_train, train_intents, c_val)
    margins = probe_margins(clfs, x_test)
    if two_test is None:
        two_test = np.ones(len(x_test), dtype=bool)
    preds = er.predict(margins, thresholds, two_test)
    return preds, margins


def predict_segmented_probe(
    texts: list[str],
    whole_margins: dict[str, np.ndarray],
    pieces: list[list[str]],
    seg_margins: dict[str, np.ndarray],
    thresholds: dict[str, float],
) -> tuple[np.ndarray, dict[str, np.ndarray]]:
    """Combine whole-message and segment margins using EmbeddingRouter.split_margins() semantics."""
    best_margins = {r: whole_margins[r].copy() for r in er.TOOL_INTENTS}
    best_piece = {r: np.zeros(len(texts), dtype=int) for r in er.TOOL_INTENTS}
    j = 0
    for i, ps in enumerate(pieces):
        for k in range(len(ps)):
            for r in er.TOOL_INTENTS:
                if seg_margins[r][j] > best_margins[r][i]:
                    best_margins[r][i], best_piece[r][i] = seg_margins[r][j], k + 1
            j += 1
    assert j == len(seg_margins[router.SAVE]), f"segment count mismatch: {j} != {len(seg_margins[router.SAVE])}"
    two = np.array(
        [
            bool(er.TWO_REQUESTS.search(t)) or best_piece[router.SAVE][i] != best_piece[router.ACTION][i]
            for i, t in enumerate(texts)
        ],
        dtype=bool,
    )
    preds = er.predict(best_margins, thresholds, two)
    return preds, best_margins


def segmented_timing(whole_times_s: np.ndarray, pieces: list[list[str]], seg_times_s: np.ndarray) -> dict:
    """Per-message wall time summing whole prefill plus all segment prefills."""
    total = np.zeros(len(whole_times_s), dtype=np.float64)
    j = 0
    for i, ps in enumerate(pieces):
        seg_sum = float(seg_times_s[j : j + len(ps)].sum()) if ps else 0.0
        total[i] = whole_times_s[i] + seg_sum
        j += len(ps)
    assert j == len(seg_times_s), f"segment timing mismatch: {j} != {len(seg_times_s)}"
    summary = _timing_summary(total)
    summary["split_n"] = sum(bool(ps) for ps in pieces)
    summary["seg_count"] = int(len(seg_times_s))
    return summary


def apply_rules_overlay(texts: list[str], probe_preds: list[str]) -> list[str]:
    """Apply embed_router.route_with_rules() logic on top of probe predictions."""
    out = []
    for text, pred in zip(texts, probe_preds):
        hit = router.apply_rules(text)
        if hit and (hit.intent == pred or not er.QUESTION.search(er.normalize(text))):
            out.append(hit.intent)
        else:
            out.append(pred)
    return out


def binary_save_metrics(rows: list[dict], routed: list[str]) -> dict:
    """App binary turnToolsFor() view: save_note offered (SAVE/SAVE+ACTION) vs withheld (ACTION/NONE)."""
    n = len(rows)
    gold_save = [router.SAVE in r["intent"].split("+") for r in rows]
    pred_save = [router.SAVE in p.split("+") for p in routed]
    binary_right = sum(g == p for g, p in zip(gold_save, pred_save))
    false_save_none = sum((not g) and p and r["intent"] == router.NONE for r, g, p in zip(rows, gold_save, pred_save))
    false_save_action = sum((not g) and p and r["intent"] == router.ACTION for r, g, p in zip(rows, gold_save, pred_save))
    missed_save = sum(g and (not p) for g, p in zip(gold_save, pred_save))
    same_save_mismatches = sum(
        (g == p) and (r["intent"] != pred)
        for r, g, p, pred in zip(rows, gold_save, pred_save, routed)
    )
    false_save = false_save_none + false_save_action
    return {
        "n": n,
        "binary_right": binary_right,
        "binary_acc": round(binary_right / n, 4) if n else 0.0,
        "binary_errors": false_save + missed_save,
        "false_save": false_save,
        "false_save_on_none": false_save_none,
        "false_save_on_action": false_save_action,
        "missed_save": missed_save,
        "save_n": sum(gold_save),
        "non_save_n": n - sum(gold_save),
        "same_save_mismatches": same_save_mismatches,
    }


def select_probe_config(
    x_by_key: dict[tuple, np.ndarray],
    pool_rows: list[dict],
    c_grid: tuple[float, ...] | None = None,
    threshold_grid: np.ndarray | None = None,
    use_two_regex: bool = False,
) -> tuple[dict, list[dict]]:
    """Select (key, C, thresholds) strictly by 5-fold OOF cost on pool_rows."""
    if c_grid is None:
        c_grid = C_GRID
    if threshold_grid is None:
        threshold_grid = THRESHOLD_GRID
    intents = [r["intent"] for r in pool_rows]
    gold = np.array(intents)
    if use_two_regex:
        two = np.array([bool(er.TWO_REQUESTS.search(r["text"])) for r in pool_rows], dtype=bool)
    else:
        two = np.ones(len(pool_rows), dtype=bool)

    best_rank = None
    best_cfg = None
    sweep_rows = []
    for key, x in x_by_key.items():
        key_best = None
        for c_val in c_grid:
            margins = oof_probe_margins(x, intents, c_val)
            thresholds, cost = er.best_thresholds(margins, two, gold, threshold_grid, none_cost=er.NONE_COST)
            preds = er.predict(margins, thresholds, two)
            acc = float((preds == gold).mean())
            bin_m = binary_save_metrics(pool_rows, [str(p) for p in preds])
            rank = (cost, -acc, c_val)
            entry = {
                "key": list(key) if isinstance(key, tuple) else key,
                "C": c_val,
                "oof_cost": round(float(cost), 2),
                "oof_acc": round(acc, 4),
                "oof_right": int((preds == gold).sum()),
                "oof_n": len(pool_rows),
                "oof_bin_right": bin_m["binary_right"],
                "oof_bin_err": bin_m["binary_errors"],
                "thresholds": thresholds,
            }
            if key_best is None or rank < key_best[0]:
                key_best = (rank, entry)
            if best_rank is None or rank < best_rank:
                best_rank = rank
                best_cfg = entry
        sweep_rows.append(key_best[1])
    return best_cfg, sweep_rows


def _eval_split(rows: list[dict], preds: list[str]) -> dict:
    s = rh.score(rows, preds)
    s["binary"] = binary_save_metrics(rows, preds)
    return s


def _timing_summary(times_s: np.ndarray) -> dict:
    ms = 1000.0 * times_s
    return {
        "n": int(len(ms)),
        "median_ms": round(float(np.median(ms)), 2),
        "p90_ms": round(float(np.percentile(ms, 90)), 2),
        "mean_ms": round(float(np.mean(ms)), 2),
        "max_ms": round(float(np.max(ms)), 2),
    }


def _shipped_scores(r1_rows: list[dict], r5_rows: list[dict]) -> dict:
    # Requires pre-revert eval helpers; use --skip-shipped on current main.
    out = {}
    for label, model_file in (
        ("shipped_fp32_v062", "model.onnx"),
        ("shipped_int8_main", er.APP_MODEL_FILE),
    ):
        encoder = er.CachedEncoder(er.make_encoder(er.DEFAULT_MODEL_DIR, model_file))
        rtr = er.load_router(er.DEFAULT_MODEL_DIR, model_file, er.APP_SCORER, encoder)
        p1 = [rtr.decide(r["text"]).intent for r in r1_rows]
        p5 = [rtr.decide(r["text"]).intent for r in r5_rows]
        t_r1 = rh.time_messages([r["text"] for r in r1_rows], er.DEFAULT_MODEL_DIR, model_file, passes=1)
        t_r5 = rh.time_messages([r["text"] for r in r5_rows], er.DEFAULT_MODEL_DIR, model_file, passes=1)
        out[label] = {
            "thresholds": rtr.thresholds,
            "r1_test": _eval_split(r1_rows, p1),
            "r5_test": _eval_split(r5_rows, p5),
            "timing": {"r1_test": t_r1, "r5_test": t_r5},
        }
    return out


def run_eval(args, *, c_grid=None, threshold_grid=None) -> dict:
    cache_dir = Path(args.cache_dir).expanduser()
    out_dir = Path(args.out_dir).expanduser()
    out_dir.mkdir(parents=True, exist_ok=True)

    pool_rows = er.load_pool()
    r1_rows = rh.load_heldout(er.ROUTER_DIR / "heldout.jsonl", split="test")
    r5_rows = rh.load_heldout(LONG_PATH, split="test")
    pool_texts = {r["text"] for r in pool_rows}
    assert pool_texts.isdisjoint(r["text"] for r in r1_rows), "leakage between pool and R1 test"
    assert pool_texts.isdisjoint(r["text"] for r in r5_rows), "leakage between pool and R5 test"

    e2b_pool = np.load(cache_dir / "e2b_pool.npz")
    e2b_r1 = np.load(cache_dir / "e2b_r1_test.npz")
    e2b_r5 = np.load(cache_dir / "e2b_r5_test.npz")
    layers = [int(v) for v in e2b_pool["layers"]]

    x_by_key = {}
    for li, layer in enumerate(layers):
        for pooling in POOLINGS:
            x_by_key[(layer, pooling)] = e2b_pool[pooling][:, li, :]

    best_e2b, e2b_sweep = select_probe_config(
        x_by_key, pool_rows, c_grid=c_grid, threshold_grid=threshold_grid, use_two_regex=False
    )
    best_e2b_regex, _ = select_probe_config(
        x_by_key, pool_rows, c_grid=c_grid, threshold_grid=threshold_grid, use_two_regex=True
    )

    win_layer, win_pool = best_e2b["key"]
    win_li = layers.index(win_layer)
    train_intents = [r["intent"] for r in pool_rows]
    clfs_e2b = fit_probe(e2b_pool[win_pool][:, win_li, :], train_intents, best_e2b["C"])
    m1_e2b = probe_margins(clfs_e2b, e2b_r1[win_pool][:, win_li, :])
    m5_e2b = probe_margins(clfs_e2b, e2b_r5[win_pool][:, win_li, :])
    p1_e2b = er.predict(m1_e2b, best_e2b["thresholds"], np.ones(len(r1_rows), dtype=bool))
    p5_e2b = er.predict(m5_e2b, best_e2b["thresholds"], np.ones(len(r5_rows), dtype=bool))

    r1_segs_path = cache_dir / "e2b_r1_test_segs.npz"
    r5_segs_path = cache_dir / "e2b_r5_test_segs.npz"
    missing_segs = [p.name for p in (r1_segs_path, r5_segs_path) if not p.is_file()]
    segmented_results = {}
    if missing_segs:
        print(f"WARNING: missing segment cache ({', '.join(missing_segs)}); skipping segmented probe sections")
    else:
        e2b_r1_segs = np.load(r1_segs_path)
        e2b_r5_segs = np.load(r5_segs_path)
        r1_seg_li = [int(v) for v in e2b_r1_segs["layers"]].index(win_layer)
        r5_seg_li = [int(v) for v in e2b_r5_segs["layers"]].index(win_layer)
        r1_texts = [r["text"] for r in r1_rows]
        r5_texts = [r["text"] for r in r5_rows]
        r1_pieces, _ = split_segments(r1_rows)
        r5_pieces, _ = split_segments(r5_rows)
        m1_seg = probe_margins(clfs_e2b, e2b_r1_segs[win_pool][:, r1_seg_li, :])
        m5_seg = probe_margins(clfs_e2b, e2b_r5_segs[win_pool][:, r5_seg_li, :])
        p1_e2b_seg, _ = predict_segmented_probe(r1_texts, m1_e2b, r1_pieces, m1_seg, best_e2b["thresholds"])
        p5_e2b_seg, _ = predict_segmented_probe(r5_texts, m5_e2b, r5_pieces, m5_seg, best_e2b["thresholds"])
        p1_e2b_seg_rules = apply_rules_overlay(r1_texts, [str(p) for p in p1_e2b_seg])
        p5_e2b_seg_rules = apply_rules_overlay(r5_texts, [str(p) for p in p5_e2b_seg])
        segmented_results = {
            "gemma_e2b_probe_segmented": {
                "selected": best_e2b,
                "r1_test": _eval_split(r1_rows, [str(p) for p in p1_e2b_seg]),
                "r5_test": _eval_split(r5_rows, [str(p) for p in p5_e2b_seg]),
                "timing": {
                    "r1_test": segmented_timing(e2b_r1["times_s"], r1_pieces, e2b_r1_segs["times_s"]),
                    "r5_test": segmented_timing(e2b_r5["times_s"], r5_pieces, e2b_r5_segs["times_s"]),
                },
            },
            "gemma_e2b_probe_segmented_with_rules": {
                "selected": best_e2b,
                "r1_test": _eval_split(r1_rows, p1_e2b_seg_rules),
                "r5_test": _eval_split(r5_rows, p5_e2b_seg_rules),
            },
        }

    # Frozen stock MiniLM anchor using identical 2-binary-logreg probe procedure
    minilm = np.load(cache_dir / "minilm_stock.npz")
    best_minilm, _ = select_probe_config(
        {("minilm_stock",): minilm["pool_x"]},
        pool_rows,
        c_grid=c_grid,
        threshold_grid=threshold_grid,
        use_two_regex=False,
    )
    p1_minilm, _ = fit_and_predict_probe(
        minilm["pool_x"], train_intents, minilm["r1_test_x"], best_minilm["C"], best_minilm["thresholds"]
    )
    p5_minilm, _ = fit_and_predict_probe(
        minilm["pool_x"], train_intents, minilm["r5_test_x"], best_minilm["C"], best_minilm["thresholds"]
    )

    results = {
        "gemma_e2b_probe": {
            "selected": best_e2b,
            "oof_with_two_regex_ablation": best_e2b_regex,
            "oof_sweep": e2b_sweep,
            "r1_test": _eval_split(r1_rows, [str(p) for p in p1_e2b]),
            "r5_test": _eval_split(r5_rows, [str(p) for p in p5_e2b]),
            "timing": {
                "pool": _timing_summary(e2b_pool["times_s"]),
                "r1_test": _timing_summary(e2b_r1["times_s"]),
                "r5_test": _timing_summary(e2b_r5["times_s"]),
                "r1_median_tokens": int(np.median(e2b_r1["token_lens"])),
                "r5_median_tokens": int(np.median(e2b_r5["token_lens"])),
            },
        },
        **segmented_results,
        "minilm_stock_probe": {
            "selected": best_minilm,
            "r1_test": _eval_split(r1_rows, [str(p) for p in p1_minilm]),
            "r5_test": _eval_split(r5_rows, [str(p) for p in p5_minilm]),
            "timing": {
                "pool": _timing_summary(minilm["pool_t"]),
                "r1_test": _timing_summary(minilm["r1_test_t"]),
                "r5_test": _timing_summary(minilm["r5_test_t"]),
            },
        },
    }
    if not args.skip_shipped:
        results["shipped"] = _shipped_scores(r1_rows, r5_rows)
    elif (cache_dir / "shipped_baselines.json").is_file():
        results["shipped"] = json.loads((cache_dir / "shipped_baselines.json").read_text())
    if (cache_dir / "litert_proxy_summary.json").is_file():
        results["litert_proxy"] = json.loads((cache_dir / "litert_proxy_summary.json").read_text())

    out_path = out_dir / "results.json"
    out_path.write_text(json.dumps(results, indent=2) + "\n")
    print(f"Wrote {out_path}")

    print("\n=== Summary ===")
    print(
        f"Gemma E2B probe (layer={win_layer}, pool={win_pool}, C={best_e2b['C']}, "
        f"thr={best_e2b['thresholds']}): "
        f"OOF {best_e2b['oof_right']}/{best_e2b['oof_n']} (cost {best_e2b['oof_cost']}); "
        f"R1 {results['gemma_e2b_probe']['r1_test']['right']}/304, "
        f"R5 {results['gemma_e2b_probe']['r5_test']['right']}/105"
    )
    if "gemma_e2b_probe_segmented" in results:
        print(
            f"Gemma E2B probe (segmented): "
            f"R1 {results['gemma_e2b_probe_segmented']['r1_test']['right']}/304 "
            f"(bin {results['gemma_e2b_probe_segmented']['r1_test']['binary']['binary_right']}/304), "
            f"R5 {results['gemma_e2b_probe_segmented']['r5_test']['right']}/105 "
            f"(bin {results['gemma_e2b_probe_segmented']['r5_test']['binary']['binary_right']}/105)"
        )
        print(
            f"Gemma E2B probe (segmented + apply_rules): "
            f"R1 {results['gemma_e2b_probe_segmented_with_rules']['r1_test']['right']}/304 "
            f"(bin {results['gemma_e2b_probe_segmented_with_rules']['r1_test']['binary']['binary_right']}/304), "
            f"R5 {results['gemma_e2b_probe_segmented_with_rules']['r5_test']['right']}/105 "
            f"(bin {results['gemma_e2b_probe_segmented_with_rules']['r5_test']['binary']['binary_right']}/105)"
        )
    print(
        f"Stock MiniLM anchor (C={best_minilm['C']}, thr={best_minilm['thresholds']}): "
        f"OOF {best_minilm['oof_right']}/{best_minilm['oof_n']} (cost {best_minilm['oof_cost']}); "
        f"R1 {results['minilm_stock_probe']['r1_test']['right']}/304, "
        f"R5 {results['minilm_stock_probe']['r5_test']['right']}/105"
    )
    return results


def run_merge(args) -> dict:
    """Merge cached shipped_baselines.json and litert_proxy_summary.json into results.json."""
    cache_dir = Path(args.cache_dir).expanduser()
    out_dir = Path(args.out_dir).expanduser()
    out_path = out_dir / "results.json"
    results = json.loads(out_path.read_text())
    if (cache_dir / "shipped_baselines.json").is_file():
        results["shipped"] = json.loads((cache_dir / "shipped_baselines.json").read_text())
    if (cache_dir / "litert_proxy_summary.json").is_file():
        results["litert_proxy"] = json.loads((cache_dir / "litert_proxy_summary.json").read_text())
    out_path.write_text(json.dumps(results, indent=2) + "\n")
    print(f"Merged cached summaries into {out_path}")
    return results


def main(argv=None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["extract", "eval", "all", "merge"])
    parser.add_argument("--model-dir", default=str(DEFAULT_GEMMA_DIR))
    parser.add_argument("--cache-dir", default=str(DEFAULT_CACHE_DIR))
    parser.add_argument("--out-dir", default=str(DEFAULT_OUT_DIR))
    parser.add_argument("--device", default="auto", choices=["auto", "mps", "cpu"])
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--skip-shipped", action="store_true")
    args = parser.parse_args(argv)

    if args.command in ("extract", "all"):
        run_extract(args)
    if args.command in ("eval", "all"):
        run_eval(args)
    if args.command == "merge":
        run_merge(args)


if __name__ == "__main__":
    main()
