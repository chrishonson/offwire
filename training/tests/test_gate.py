import json, os

import gate

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RULES = json.load(open(os.path.join(ROOT, "gate.json")))
BASE = {"when2call": {"false_calls": 38, "right_calls": 79}, "bfcl_irr": {"no_call": 204},
        "bfcl_live": {"no_call": 219}}


def tuned(**over):
    t = json.loads(json.dumps(BASE))
    for k, v in over.items():
        s, f = k.split("__")
        t[s][f] = v
    return t


def test_better_on_false_calls_and_no_regressions_passes():
    assert gate.evaluate({"base": BASE, "tuned": tuned(when2call__false_calls=20)}, RULES)["passed"]


def test_same_false_calls_fails():
    assert not gate.evaluate({"base": BASE, "tuned": tuned()}, RULES)["passed"]


def test_losing_right_calls_fails():
    r = gate.evaluate({"base": BASE, "tuned": tuned(when2call__false_calls=10, when2call__right_calls=70)}, RULES)
    assert not r["passed"]
    assert [c["metric"] for c in r["checks"] if not c["ok"]] == ["when2call.right_calls"]


def test_missing_metric_fails():
    t = tuned(when2call__false_calls=10)
    del t["bfcl_live"]
    assert not gate.evaluate({"base": BASE, "tuned": t}, RULES)["passed"]


def test_fixed_value_and_slack():
    rules = {"rules": [{"metric": "when2call.false_calls", "op": "<", "value": 38},
                       {"metric": "when2call.right_calls", "op": ">=", "ref": "base", "slack": -2}]}
    assert gate.evaluate({"base": BASE, "tuned": tuned(when2call__false_calls=30, when2call__right_calls=77)},
                         rules)["passed"]


def test_no_rules_never_passes():
    assert not gate.evaluate({"base": BASE, "tuned": BASE}, {"rules": []})["passed"]
