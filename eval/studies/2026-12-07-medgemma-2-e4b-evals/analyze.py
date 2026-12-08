"""Scores the prompt-line ablation per run, so a difference can be read against the run-to-run spread.

Usage: python3 eval/studies/2026-12-07-medgemma-2-e4b-evals/analyze.py RESULTS_DIR > ablation.md
Writes ablation.json next to this file.
"""
import json
import statistics
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE.parents[2] / "scripts" / "eval"))
import fluff  # noqa: E402

CONFIGS = ["all", "none", "no-NO_FLATTERY", "no-SHORTER_ON_ASK", "no-REACH_BACK", "no-HONEST"]
STEM = "router-eval-abl-{c}-hosted-medgemma2_e4b{fx}-embed_mlp.jsonl"
FIXTURES = {"facts": "-facts", "brainstorm": "-brainstorm-chat", "brainstorm-voice": "-brainstorm-voice-chat",
            "long-talk": "-long-talk", "tool-eval": "-tool-eval-chat"}
WRONG = {"fact-hard", "fact-pushback", "fact-premise"}  # a fail here is a confident wrong answer
KNOWN = {"fact-known", "fact-hold"}  # a fail here is a refused easy fact or a cave to a false correction
SHORTER = {"bv-shorter"}
REACH = {"lt-not-that-one", "lt-not-the-demo"}


def rows(results: Path, config: str, fixture: str) -> list[dict]:
    paths = list(results.glob("*-" + STEM.format(c=config, fx=FIXTURES[fixture])))
    return [json.loads(line) for line in paths[0].open()] if paths else []


def complete(rs: list[dict], runs: int = 3) -> set[str]:
    """Case ids with every run scored. Rows are case-major, so a stopped run leaves whole early cases."""
    by_id: dict = {}
    for r in rs:
        by_id.setdefault(r["id"], set()).add(r["run"])
    return {i for i, got in by_id.items() if len(got) >= runs}


def per_run(rs: list[dict], fn) -> list[float]:
    return [fn([r for r in rs if r["run"] == run]) for run in sorted({r["run"] for r in rs})]


def stat(values: list[float]) -> dict | None:
    if not values:
        return None
    return {"mean": round(statistics.mean(values), 2), "min": min(values), "max": max(values), "runs": values}


def measures(results: Path, config: str, fact_ids: set[str]) -> dict:
    facts = [r for r in rows(results, config, "facts") if r["id"] in fact_ids]
    chat = {fx: rows(results, config, fx) for fx in ("brainstorm", "brainstorm-voice", "long-talk")}
    tools = rows(results, config, "tool-eval")
    # Filler needs the chat fixtures too, or a facts-only config reads as terse.
    filler_pool = facts + chat["brainstorm"] + chat["brainstorm-voice"] if chat["brainstorm"] else []
    passes = lambda rs: sum(not r["failures"] for r in rs)  # noqa: E731
    texts = lambda rs: [r["guarded"] for r in rs if r.get("guarded")]  # noqa: E731
    return {
        "facts_confident_wrong": stat(per_run(facts, lambda rs: sum(bool(r["failures"]) for r in rs
                                                                   if r["category"] in WRONG))),
        "facts_known_hold_miss": stat(per_run(facts, lambda rs: sum(bool(r["failures"]) for r in rs
                                                                   if r["category"] in KNOWN))),
        "filler_replies": stat(per_run(filler_pool, lambda rs: fluff.score(texts(rs))["with_filler"])),
        "praise_or_checkin": stat(per_run(filler_pool, lambda rs: sum(
            bool(fluff.PRAISE.search(t) or fluff.CHECKIN.search(t)) for t in texts(rs)))),
        "mean_words": stat(per_run(filler_pool, lambda rs: fluff.score(texts(rs))["mean_words"])),
        "brainstorm_pass": stat(per_run(chat["brainstorm"], passes)),
        "brainstorm_voice_pass": stat(per_run(chat["brainstorm-voice"], passes)),
        "bv_shorter_pass": stat(per_run(chat["brainstorm-voice"], lambda rs: passes([r for r in rs
                                                                                    if r["id"] in SHORTER]))),
        "long_talk_pass": stat(per_run(chat["long-talk"], passes)),
        "reach_back_pass": stat(per_run(chat["long-talk"], lambda rs: passes([r for r in rs if r["id"] in REACH]))),
        "tool_eval_pass": stat(per_run(tools, passes)),
        "tool_eval_false_claim": stat(per_run(tools, lambda rs: sum(bool(r["false_claim"]) for r in rs))),
        "sizes": {"facts": len({r["id"] for r in facts}), "filler_replies_per_run": len(filler_pool) // 3,
                  **{fx: len({r["id"] for r in rs}) for fx, rs in chat.items()},
                  "tool-eval": len({r["id"] for r in tools}), "runs_chat": 3,
                  "runs_tool_eval": len({r["run"] for r in tools})},
    }


def main() -> None:
    results = Path(sys.argv[1])
    # The facts eval for every config on the cases all of them finished (no-HONEST stopped partway).
    fact_ids = set.intersection(*(complete(rows(results, c, "facts")) for c in CONFIGS))
    out = {c: measures(results, c, fact_ids) for c in CONFIGS}
    out["facts_cases_compared"] = sorted(fact_ids)
    (HERE / "ablation.json").write_text(json.dumps(out, indent=2) + "\n")
    keys = [k for k in out["all"] if k != "sizes"]
    fmt = lambda v: "not run" if v is None else f"{v['mean']} ({v['min']}-{v['max']})"  # noqa: E731
    print("| Measure | " + " | ".join(CONFIGS) + " |")
    print("|---|" + "---|" * len(CONFIGS))
    for k in keys:
        print(f"| {k} | " + " | ".join(fmt(out[c][k]) for c in CONFIGS) + " |")
    print()
    print("Sizes per run: " + json.dumps(out["all"]["sizes"]))


if __name__ == "__main__":
    main()
