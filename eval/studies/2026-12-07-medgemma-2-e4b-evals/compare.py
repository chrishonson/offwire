"""MedGemma 2 E4B release scores next to Gemma 4 E4B at v0.6.0.

Usage: python3 eval/studies/2026-12-07-medgemma-2-e4b-evals/compare.py > release.md
Reads results/ in this folder. tool-eval.json is the first attempt's rows plus tool-eval-rest.json's, scored as one.
"""
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent
sys.path.insert(0, str(HERE.parents[2] / "scripts" / "eval"))
import router_eval as re_  # noqa: E402

RES = HERE / "results"
OLD = HERE / "v0.6.0-gemma-4-E4B"
MED = "hosted-medgemma2_e4b"


def jsonl(pattern: str, folder: Path = RES) -> list[dict]:
    rows = []
    for path in sorted(folder.glob(pattern)):
        rows += [json.loads(line) for line in path.open()]
    return rows


def router_row(name: str, rows: list[dict], old_summary: str) -> list[str]:
    o = next(iter(json.loads((OLD / old_summary).read_text()).values()))
    if not rows:
        return [f"| {name} | pass | not run | {o['pass_rate']} ({o['rows'] // o['runs']} cases x {o['runs']}) |"]
    s = re_.summarize(rows)
    cases = len({r["id"] for r in rows})

    def pair(label, key, sub=None):
        mv = s[key][sub] if sub else s[key]
        ov = o[key][sub] if sub else o[key]
        return f"| {name} | {label} | {mv} | {ov} |"
    return [f"| {name} | cases, rows | {cases}, {len(rows)} | {o['rows'] // o['runs']}, {o['rows']} |",
            pair("pass", "pass_rate"), pair("call recall", "call_recall"), pair("call precision", "call_precision"),
            pair("over-call", "over_call", "rate"), pair("false claim", "false_claim", "rate"),
            f"| {name} | by category | {s['by_category']} | {o['by_category']} |"]


def notes_rate(rows: list[dict]) -> str:
    return f"{sum(not r['failures'] for r in rows)}/{len(rows)}" if rows else "not run"


def main() -> None:
    lines = ["| Eval | Measure | MedGemma 2 E4B (Ollama) | Gemma 4 E4B v0.6.0 (phone .litertlm) |", "|---|---|---|---|"]
    main_rows = jsonl(f"*-router-eval-medgemma2-{MED}-embed_mlp.jsonl") + jsonl(
        f"*-router-eval-medgemma2r1-{MED}-tool-eval-rest-embed_mlp.jsonl")  # the 13 cases the first run missed
    lines += router_row("R2 tool-eval", main_rows, "2026-12-05-router-eval-v0.6.0-gemma-4-E4B-it.summary.json")
    lines += router_row("R3 holdout", jsonl(f"*-router-eval-medgemma2-{MED}-tool-eval-holdout-embed_mlp.jsonl"),
                        "2026-12-05-router-eval-v0.6.0-gemma-4-E4B-it-tool-eval-holdout.summary.json")
    lines += router_row("R6 long", jsonl(f"*-router-eval-medgemma2-{MED}-tool-eval-long-embed_mlp.jsonl"),
                        "2026-12-05-router-eval-v0.6.0-gemma-4-E4B-it-tool-eval-long.summary.json")
    lines.append(f"| R4 notes no-tools | pass | {notes_rate(jsonl('*-notes-no-tools*.jsonl'))} | "
                 f"{notes_rate(jsonl('*-notes-no-tools-gemma-4-E4B-it.jsonl', OLD))} |")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
