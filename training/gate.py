"""Promotion gate: does the tuned adapter beat stock E2B on the same harness?

metrics.json (written by run.py train) looks like
  {"base":  {"when2call": {"false_calls": 38, "right_calls": 79, ...}, "bfcl_irr": {"no_call": 204}, ...},
   "tuned": {...}}
gate.json holds rules. Each rule names a metric as "<set>.<field>", an operator and either a
fixed value ("value") or the stock score from the same run ("ref": "base", plus optional "slack").
A rule whose numbers are missing fails, so a partial run never passes.
"""
import operator

OPS = {"<": operator.lt, "<=": operator.le, ">": operator.gt, ">=": operator.ge, "==": operator.eq}


def _get(scores, metric):
    s, field = metric.split(".", 1)
    return (scores.get(s) or {}).get(field)


def evaluate(metrics, rules):
    checks = []
    for r in rules["rules"]:
        tuned = _get(metrics.get("tuned", {}), r["metric"])
        if "value" in r:
            ref, ref_desc = r["value"], str(r["value"])
        else:
            base = _get(metrics.get("base", {}), r["metric"])
            ref = None if base is None else base + r.get("slack", 0)
            ref_desc = f"stock {base}" + (f" {r['slack']:+d}" if r.get("slack") else "")
        ok = tuned is not None and ref is not None and OPS[r["op"]](tuned, ref)
        checks.append({"metric": r["metric"], "tuned": tuned, "op": r["op"], "ref": ref, "ok": bool(ok),
                       "desc": f"{r.get('label', r['metric'])}: tuned {tuned} {r['op']} {ref_desc}"})
    return {"passed": all(c["ok"] for c in checks) and bool(checks), "checks": checks}
