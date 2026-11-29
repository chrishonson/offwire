"""Offline checks of the cloud job specs. No network, no credentials."""
import json, os

import pytest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GCP = json.load(open(os.path.join(ROOT, "gcp", "config.example.json")))
AWS = json.load(open(os.path.join(ROOT, "aws", "config.example.json")))


def test_vertex_train_job_is_spot_l4_with_resumable_paths():
    import importlib.util
    spec = importlib.util.spec_from_file_location("gspecs", os.path.join(ROOT, "gcp", "vertex_specs.py"))
    g = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(g)
    job = g.train_job(GCP, "r1")
    pool = job["job_spec"]["worker_pool_specs"][0]
    assert pool["machine_spec"] == {"machine_type": "g2-standard-8", "accelerator_type": "NVIDIA_L4",
                                    "accelerator_count": 1}
    assert job["job_spec"]["scheduling"]["strategy"] == "SPOT"
    args = pool["container_spec"]["args"]
    assert args[0] == "train" and f"/gcs/{GCP['bucket']}/runs/r1/work" in args
    camel = g.to_camel(job)
    assert "workerPoolSpecs" in camel["jobSpec"] and "acceleratorType" in camel["jobSpec"]["workerPoolSpecs"][0]["machineSpec"]
    assert camel["labels"]["stage"] == "train"
    _, total = g.estimate()
    assert round(total, 2) == 1.95


def _aws_specs():
    import importlib.util
    spec = importlib.util.spec_from_file_location("aspecs", os.path.join(ROOT, "aws", "sagemaker_specs.py"))
    a = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(a)
    return a


@pytest.mark.parametrize("stage", ["train", "train_cached", "gate", "export"])
def test_sagemaker_requests_validate_against_botocore(stage):
    pytest.importorskip("botocore")
    import botocore.session
    from botocore.validate import ParamValidator
    a = _aws_specs()
    req, op = {
        "train": (lambda: a.training_job(AWS, "r1"), "CreateTrainingJob"),
        "train_cached": (lambda: a.training_job(AWS, "r1", baseline_cached=True), "CreateTrainingJob"),
        "gate": (lambda: a.gate_job(AWS, "r1"), "CreateProcessingJob"),
        "export": (lambda: a.export_job(AWS, "r1"), "CreateProcessingJob"),
    }[stage]
    req = req()
    shape = botocore.session.get_session().get_service_model("sagemaker").operation_model(op).input_shape
    report = ParamValidator().validate(req, shape)
    assert not report.has_errors(), report.generate_report()


def test_sagemaker_spot_settings():
    a = _aws_specs()
    req = a.training_job(AWS, "r1")
    assert req["EnableManagedSpotTraining"] is True
    assert req["StoppingCondition"]["MaxWaitTimeInSeconds"] > req["StoppingCondition"]["MaxRuntimeInSeconds"]
    assert req["CheckpointConfig"]["LocalPath"] == "/opt/ml/checkpoints"
    assert all(isinstance(v, str) for v in req["HyperParameters"].values())
    _, total = a.estimate()
    assert round(total, 2) == 4.28


def test_vertex_pipeline_compiles(tmp_path):
    pytest.importorskip("google_cloud_pipeline_components")
    import importlib.util
    spec = importlib.util.spec_from_file_location("gpipe", os.path.join(ROOT, "gcp", "pipeline.py"))
    p = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(p)
    out = tmp_path / "pipeline.yaml"
    cfg = tmp_path / "cfg.json"
    cfg.write_text(json.dumps(GCP))
    assert p.main(["--config", str(cfg), "--out", str(out)]) == 0
    text = out.read_text()
    assert "defaultValue: SPOT" in text and "NVIDIA_L4" in text and "gate-passed" in text


def test_sagemaker_pipeline_definition_builds_offline(tmp_path, monkeypatch):
    pytest.importorskip("sagemaker")
    monkeypatch.setenv("AWS_EC2_METADATA_DISABLED", "true")
    import importlib.util
    spec = importlib.util.spec_from_file_location("apipe", os.path.join(ROOT, "aws", "pipeline.py"))
    p = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(p)
    out = tmp_path / "pipeline.json"
    cfg = tmp_path / "cfg.json"
    cfg.write_text(json.dumps(AWS))
    assert p.main(["--config", str(cfg), "--out", str(out)]) == 0
    d = json.load(open(out))
    assert [s["Name"] for s in d["Steps"]] == ["Train", "Gate", "GatePassed"]
    assert d["Steps"][0]["Arguments"]["EnableManagedSpotTraining"] is True
