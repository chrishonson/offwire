#!/usr/bin/env python3
"""Print, or submit, one SageMaker job for the Offwire pipeline.

Default is a dry run: it validates the request against botocore's SageMaker model, prints it with
the cost estimate, and calls nothing. --submit creates the job, which starts billing.

  python3 aws/submit.py train  --config aws/config.json --run-id smoke-1 --smoke
  python3 aws/submit.py train  --config aws/config.json --run-id r1
  python3 aws/submit.py gate   --config aws/config.json --run-id r1   # ml.t3.medium, reads model.tar.gz
  python3 aws/submit.py export --config aws/config.json --run-id r1   # after the gate passes

config.json (from `terraform output -json`, see README): account, region, bucket, role_arn, tag.
"""
import argparse, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, ".."))
import sagemaker_specs as specs  # noqa: E402

OPERATION = {"train": "CreateTrainingJob", "gate": "CreateProcessingJob", "export": "CreateProcessingJob"}


def load_cfg(path):
    cfg = json.load(open(path))
    missing = [k for k in ("account", "region", "bucket", "role_arn", "tag") if not cfg.get(k)]
    if missing:
        raise SystemExit(f"{path} is missing {missing}")
    return cfg


def validate(operation, request):
    """Offline check of field names and types against the SageMaker API model shipped in botocore."""
    import botocore.session
    from botocore.validate import ParamValidator
    model = botocore.session.get_session().get_service_model("sagemaker")
    report = ParamValidator().validate(request, model.operation_model(operation).input_shape)
    if report.has_errors():
        raise SystemExit(report.generate_report())


def baseline_cached(cfg, smoke):
    import boto3
    key = specs.recipe_key() + ("-smoke" if smoke else "")
    s3 = boto3.client("s3", region_name=cfg["region"])
    return s3.list_objects_v2(Bucket=cfg["bucket"], Prefix=f"cache/baseline/{key}/", MaxKeys=1).get("KeyCount", 0) > 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("stage", choices=["train", "gate", "export"])
    ap.add_argument("--config", required=True)
    ap.add_argument("--run-id", required=True)
    ap.add_argument("--smoke", action="store_true", help="2 training steps, 4 eval cases per set")
    ap.add_argument("--litert-recipes", default="dynamic_wi8_afp32")
    ap.add_argument("--submit", action="store_true", help="create the job (billable)")
    a = ap.parse_args(argv)
    cfg = load_cfg(a.config)
    if a.stage == "train":
        req = specs.training_job(cfg, a.run_id, a.smoke, baseline_cached(cfg, a.smoke) if a.submit else False)
    elif a.stage == "gate":
        req = specs.gate_job(cfg, a.run_id, a.smoke)
    else:
        req = specs.export_job(cfg, a.run_id, a.litert_recipes)
    validate(OPERATION[a.stage], req)
    print(json.dumps(req, indent=2))
    lines, _ = specs.estimate(a.smoke)
    lines = [l for l in lines if l[0].startswith(a.stage)]
    for desc, cost in lines:
        print(f"  {desc}: ${cost:.2f}")
    if not a.submit:
        print("dry run: request is valid and nothing was created. Add --submit to start the job.")
        return 0
    import boto3
    sm = boto3.client("sagemaker", region_name=cfg["region"])
    resp = sm.create_training_job(**req) if a.stage == "train" else sm.create_processing_job(**req)
    print("created", resp.get("TrainingJobArn") or resp.get("ProcessingJobArn"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
