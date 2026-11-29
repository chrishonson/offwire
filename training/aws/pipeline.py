#!/usr/bin/env python3
"""SageMaker Pipelines version of the Offwire run: train -> gate -> (if passed) export -> register.

  python3 aws/pipeline.py --config aws/config.json                       # writes aws/pipeline.json, no AWS calls
  python3 aws/pipeline.py --config aws/config.json --upsert              # creates/updates the pipeline (free)
  python3 aws/pipeline.py --config aws/config.json --upsert --start r1   # starts an execution (billable)

Train is a Managed Spot training job on ml.g6.2xlarge with S3 checkpoints, so an interrupted
run resumes. Gate is a processing job on ml.t3.medium; its gate_result.json is a PropertyFile
that the ConditionStep reads. Export (ml.r5.2xlarge) and RegisterModel run only when it passes.
The model package goes to the offwire-e2b-qlora group as PendingManualApproval. Its "inference
image" is the export image because SageMaker requires one; nothing is deployed.
"""
import argparse, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import sagemaker_specs as specs  # noqa: E402

GROUP = "offwire-e2b-qlora"


def build(cfg):
    import boto3
    from sagemaker.estimator import Estimator
    from sagemaker.processing import ProcessingInput, ProcessingOutput, Processor
    from sagemaker.workflow.condition_step import ConditionStep
    from sagemaker.workflow.conditions import ConditionEquals
    from sagemaker.workflow.functions import Join, JsonGet
    from sagemaker.workflow.parameters import ParameterString
    from sagemaker.workflow.pipeline import Pipeline
    from sagemaker.workflow.pipeline_context import PipelineSession
    from sagemaker.workflow.properties import PropertyFile
    from sagemaker.workflow.step_collections import RegisterModel
    from sagemaker.workflow.steps import ProcessingStep, TrainingStep
    from sagemaker.workflow.execution_variables import ExecutionVariables

    sess = PipelineSession(boto_session=boto3.Session(region_name=cfg["region"]), default_bucket=cfg["bucket"])
    b, role = cfg["bucket"], cfg["role_arn"]
    train_image = specs.image(cfg["account"], cfg["region"], "offwire-train", cfg["tag"])
    export_image = specs.image(cfg["account"], cfg["region"], "offwire-export", cfg["tag"])
    smoke = ParameterString("Smoke", default_value="false")
    recipes = ParameterString("LitertRecipes", default_value="dynamic_wi8_afp32")
    run = ExecutionVariables.PIPELINE_EXECUTION_ID

    est = Estimator(
        image_uri=train_image, role=role, instance_count=1, instance_type=specs.TRAIN_TYPE,
        volume_size=100, max_run=specs.MAX_RUN_S, use_spot_instances=True, max_wait=specs.MAX_WAIT_S,
        checkpoint_s3_uri=Join(on="/", values=[f"s3://{b}/pipeline-runs", run, "checkpoints"]),
        checkpoint_local_path="/opt/ml/checkpoints",
        output_path=f"s3://{b}/pipeline-runs/output",
        hyperparameters={"smoke": smoke, "baseline": "cache"},
        metric_definitions=[{"Name": "train:loss", "Regex": r"'loss': '?([0-9.]+)"}],
        sagemaker_session=sess, tags=[{"Key": "app", "Value": "offwire"}])
    train = TrainingStep(name="Train", step_args=est.fit())
    model_tar = train.properties.ModelArtifacts.S3ModelArtifacts

    def proc(instance):
        return Processor(image_uri=export_image, role=role, instance_count=1, instance_type=instance,
                         volume_size_in_gb=100, entrypoint=["python3", "/opt/offwire/run.py"],
                         sagemaker_session=sess)

    gate_file = PropertyFile(name="GateResult", output_name="gate", path="gate_result.json")
    gate = ProcessingStep(
        name="Gate", property_files=[gate_file],
        step_args=proc(specs.GATE_TYPE).run(
            inputs=[ProcessingInput(source=model_tar, destination="/opt/ml/processing/input/model")],
            outputs=[ProcessingOutput(output_name="gate", source="/opt/ml/processing/output/gate",
                                      destination=Join(on="/", values=[f"s3://{b}/pipeline-runs", run, "gate"])),
                     ProcessingOutput(output_name="baseline", source="/opt/ml/processing/output/baseline",
                                      destination=f"s3://{b}/cache/baseline/{specs.recipe_key()}")],
            arguments=["gate", "--model-tar", "/opt/ml/processing/input/model/model.tar.gz",
                       "--result", "/opt/ml/processing/output/gate/gate_result.json",
                       "--baseline-out", "/opt/ml/processing/output/baseline"]))
    export = ProcessingStep(
        name="Export",
        step_args=proc(specs.EXPORT_TYPE).run(
            inputs=[ProcessingInput(source=model_tar, destination="/opt/ml/processing/input/model")],
            outputs=[ProcessingOutput(output_name="export", source="/opt/ml/processing/output/export",
                                      destination=Join(on="/", values=[f"s3://{b}/pipeline-runs", run, "export"]))],
            arguments=["export", "--adapter", "/opt/ml/processing/input/model/model.tar.gz",
                       "--out", "/opt/ml/processing/output/export", "--litert-recipes", recipes]))
    register = RegisterModel(
        name="Register", estimator=est, model_data=model_tar, image_uri=export_image,
        content_types=["application/json"], response_types=["application/json"],
        inference_instances=[specs.EXPORT_TYPE], transform_instances=[specs.EXPORT_TYPE],
        model_package_group_name=GROUP, approval_status="PendingManualApproval",
        description="Offwire QLoRA adapter for Gemma 4 E2B; exports are in the Export step's output")
    register_after_export = [export] + list(register.steps)
    for s in register.steps:
        s.add_depends_on([export])
    cond = ConditionStep(
        name="GatePassed",
        conditions=[ConditionEquals(left=JsonGet(step_name=gate.name, property_file=gate_file, json_path="passed"),
                                    right=True)],
        if_steps=register_after_export, else_steps=[])
    return Pipeline(name="offwire-e2b-qlora", parameters=[smoke, recipes], steps=[train, gate, cond],
                    sagemaker_session=sess)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", required=True)
    ap.add_argument("--out", default=os.path.join(HERE, "pipeline.json"))
    ap.add_argument("--upsert", action="store_true", help="create or update the pipeline definition (free)")
    ap.add_argument("--start", metavar="LABEL", help="start an execution (billable); needs --upsert")
    ap.add_argument("--smoke", action="store_true")
    a = ap.parse_args(argv)
    cfg = json.load(open(a.config))
    pipe = build(cfg)
    definition = json.loads(pipe.definition())
    with open(a.out, "w") as fh:
        json.dump(definition, fh, indent=2)
    print("wrote", a.out, "with steps", [s["Name"] for s in definition["Steps"]])
    lines, total = specs.estimate(a.smoke)
    for desc, cost in lines:
        print(f"  {desc}: ${cost:.2f}")
    print(f"  estimate per run: ${total:.2f} (compute only, on-demand ceiling)")
    if a.upsert:
        pipe.upsert(role_arn=cfg["role_arn"])
        print("pipeline upserted")
        if a.start:
            ex = pipe.start(execution_display_name=f"offwire-{a.start}",
                            parameters={"Smoke": "true" if a.smoke else "false"})
            print("started", ex.arn)
    elif a.start:
        raise SystemExit("--start needs --upsert")
    else:
        print("dry run: nothing was created.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
