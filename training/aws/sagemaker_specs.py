"""SageMaker request bodies for the Offwire pipeline (boto3 CreateTrainingJob / CreateProcessingJob shapes).

Prices used for the estimate (us-east-1, AWS price list published 2026-11-28):
  ml.g6.2xlarge training (1x L4, 32 GiB)   $1.222/h on-demand. Managed Spot bills less;
                                           SageMaker reports the saving per job, so the
                                           on-demand rate is the ceiling.
  ml.r5.2xlarge processing (64 GiB)        $0.605/h
  ml.t3.medium processing                  $0.05/h
"""
import os, sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))

TRAIN_TYPE, TRAIN_PRICE_H = "ml.g6.2xlarge", 1.222
EXPORT_TYPE, EXPORT_PRICE_H = "ml.r5.2xlarge", 0.605
GATE_TYPE, GATE_PRICE_H = "ml.t3.medium", 0.05
TRAIN_HOURS_EST, EXPORT_HOURS_EST, GATE_HOURS_EST, SMOKE_HOURS_EST = 3.0, 1.0, 0.1, 0.5
MAX_RUN_S, MAX_WAIT_S = 6 * 3600, 12 * 3600


def recipe_key():
    import run
    return run.recipe_key()


def image(account, region, name, tag):
    return f"{account}.dkr.ecr.{region}.amazonaws.com/{name}:{tag}"


def hyperparameters(smoke=False):
    """SageMaker wants every value as a string; run.py coerces them back."""
    return {"smoke": "true" if smoke else "false", "baseline": "cache"}


def training_job(cfg, run_id, smoke=False, baseline_cached=False):
    b = cfg["bucket"]
    req = {
        "TrainingJobName": f"offwire-train-{run_id}",
        "AlgorithmSpecification": {
            "TrainingImage": image(cfg["account"], cfg["region"], "offwire-train", cfg["tag"]),
            "TrainingInputMode": "File",
            "MetricDefinitions": [{"Name": "train:loss", "Regex": r"'loss': '?([0-9.]+)"}],
        },
        "RoleArn": cfg["role_arn"],
        "HyperParameters": hyperparameters(smoke),
        "OutputDataConfig": {"S3OutputPath": f"s3://{b}/runs/{run_id}/output"},
        "ResourceConfig": {"InstanceType": TRAIN_TYPE, "InstanceCount": 1, "VolumeSizeInGB": 100},
        "StoppingCondition": {"MaxRuntimeInSeconds": MAX_RUN_S, "MaxWaitTimeInSeconds": MAX_WAIT_S},
        "EnableManagedSpotTraining": True,
        "CheckpointConfig": {"S3Uri": f"s3://{b}/runs/{run_id}/checkpoints", "LocalPath": "/opt/ml/checkpoints"},
        "Tags": [{"Key": "app", "Value": "offwire"}, {"Key": "run", "Value": run_id}],
    }
    if baseline_cached:  # only when the prefix has objects: an empty channel fails the job
        key = recipe_key() + ("-smoke" if smoke else "")
        req["InputDataConfig"] = [{
            "ChannelName": "baseline",
            "DataSource": {"S3DataSource": {"S3DataType": "S3Prefix", "S3DataDistributionType": "FullyReplicated",
                                            "S3Uri": f"s3://{b}/cache/baseline/{key}/"}}}]
    return req


def _processing(cfg, name, instance, args, inputs, outputs, max_s):
    return {
        "ProcessingJobName": name,
        "ProcessingResources": {"ClusterConfig": {"InstanceCount": 1, "InstanceType": instance, "VolumeSizeInGB": 100}},
        "StoppingCondition": {"MaxRuntimeInSeconds": max_s},
        "AppSpecification": {"ImageUri": image(cfg["account"], cfg["region"], "offwire-export", cfg["tag"]),
                             "ContainerArguments": args},
        "ProcessingInputs": [{"InputName": n, "S3Input": {
            "S3Uri": uri, "LocalPath": local, "S3DataType": "S3Prefix", "S3InputMode": "File"}}
            for n, uri, local in inputs],
        "ProcessingOutputConfig": {"Outputs": [{"OutputName": n, "S3Output": {
            "S3Uri": uri, "LocalPath": local, "S3UploadMode": "EndOfJob"}} for n, uri, local in outputs]},
        "RoleArn": cfg["role_arn"],
        "Tags": [{"Key": "app", "Value": "offwire"}],
    }


def model_tar_uri(cfg, run_id):
    return f"s3://{cfg['bucket']}/runs/{run_id}/output/offwire-train-{run_id}/output/model.tar.gz"


def gate_job(cfg, run_id, smoke=False):
    key = recipe_key() + ("-smoke" if smoke else "")
    return _processing(
        cfg, f"offwire-gate-{run_id}", GATE_TYPE,
        ["gate", "--model-tar", "/opt/ml/processing/input/model/model.tar.gz",
         "--result", "/opt/ml/processing/output/gate/gate_result.json",
         "--baseline-out", "/opt/ml/processing/output/baseline"],
        [("model", model_tar_uri(cfg, run_id), "/opt/ml/processing/input/model")],
        [("gate", f"s3://{cfg['bucket']}/runs/{run_id}/gate", "/opt/ml/processing/output/gate"),
         ("baseline", f"s3://{cfg['bucket']}/cache/baseline/{key}", "/opt/ml/processing/output/baseline")],
        1800)


def export_job(cfg, run_id, litert_recipes="dynamic_wi8_afp32"):
    return _processing(
        cfg, f"offwire-export-{run_id}", EXPORT_TYPE,
        ["export", "--adapter", "/opt/ml/processing/input/model/model.tar.gz",
         "--out", "/opt/ml/processing/output/export", "--litert-recipes", litert_recipes],
        [("model", model_tar_uri(cfg, run_id), "/opt/ml/processing/input/model")],
        [("export", f"s3://{cfg['bucket']}/runs/{run_id}/export", "/opt/ml/processing/output/export")],
        3 * 3600)


def estimate(smoke=False):
    hours = SMOKE_HOURS_EST if smoke else TRAIN_HOURS_EST
    lines = [(f"train: {TRAIN_TYPE}, Managed Spot, {hours:g} h est., on-demand ceiling", hours * TRAIN_PRICE_H),
             (f"gate: {GATE_TYPE}, {GATE_HOURS_EST:g} h est.", GATE_HOURS_EST * GATE_PRICE_H)]
    if not smoke:
        lines.append((f"export: {EXPORT_TYPE}, {EXPORT_HOURS_EST:g} h est.", EXPORT_HOURS_EST * EXPORT_PRICE_H))
    return lines, sum(c for _, c in lines)
