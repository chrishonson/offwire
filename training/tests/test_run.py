import json, os, tarfile

import pytest

import run


def test_parser_accepts_every_stage(tmp_path):
    with pytest.raises(SystemExit):
        run.main(["train"])  # no --work/--out and not on SageMaker


def test_sagemaker_hparams_are_coerced(tmp_path, monkeypatch):
    cfg = tmp_path / "hp.json"
    cfg.write_text(json.dumps({"smoke": "true", "lr": "0.0001", "max_steps": "5", "unknown": "x"}))
    monkeypatch.setattr(run, "SM_CONFIG", str(cfg))
    assert run.sagemaker_hparams() == {"smoke": True, "lr": 0.0001, "max_steps": 5}


def test_sagemaker_paths(tmp_path, monkeypatch):
    cfg = tmp_path / "hp.json"
    cfg.write_text("{}")
    monkeypatch.setattr(run, "SM_CONFIG", str(cfg))
    monkeypatch.setattr(run, "SM_BASELINE", str(tmp_path / "missing"))
    args = run.argparse.Namespace(work=None, out=None, cache=None)
    p = run.resolve_train_paths(args)
    assert p["work"] == run.SM_CHECKPOINTS and p["out"] == run.SM_MODEL and p["cache"] is None


def test_recipe_key_is_stable():
    assert run.recipe_key() == run.recipe_key()
    assert run.recipe_key().startswith("e2b-it-nf4-")


def test_baseline_complete(tmp_path):
    cases = {"bfcl_irr": [{"id": "a"}, {"id": "b"}]}
    (tmp_path / "base_bfcl_irr.jsonl").write_text(json.dumps({"id": "a"}) + "\n")
    assert not run.baseline_complete(str(tmp_path), cases)
    with open(tmp_path / "base_bfcl_irr.jsonl", "a") as fh:
        fh.write(json.dumps({"id": "b"}) + "\n")
    assert run.baseline_complete(str(tmp_path), cases)


def test_gate_stage_from_sagemaker_tarball(tmp_path):
    metrics = {"base": {"when2call": {"false_calls": 38, "right_calls": 79}, "bfcl_irr": {"no_call": 204},
                        "bfcl_live": {"no_call": 219}},
               "tuned": {"when2call": {"false_calls": 12, "right_calls": 80}, "bfcl_irr": {"no_call": 230},
                         "bfcl_live": {"no_call": 240}}}
    src = tmp_path / "model"
    (src / "results").mkdir(parents=True)
    (src / "results" / "metrics.json").write_text(json.dumps(metrics))
    (src / "results" / "base_when2call.jsonl").write_text("{}\n")
    tar = tmp_path / "model.tar.gz"
    with tarfile.open(tar, "w:gz") as tf:
        tf.add(src / "results", arcname="results")
    out = tmp_path / "out"
    run.main(["gate", "--model-tar", str(tar), "--result", str(out / "gate_result.json"),
              "--passed-file", str(out / "passed"), "--baseline-out", str(out / "baseline"),
              "--scratch", str(tmp_path / "scratch")])
    assert json.load(open(out / "gate_result.json"))["passed"] is True
    assert (out / "passed").read_text() == "true"
    assert (out / "baseline" / "base_when2call.jsonl").exists()
