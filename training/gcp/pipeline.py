#!/usr/bin/env python3
"""Vertex AI Pipelines (KFP v2) version of the Offwire run: train -> gate -> export -> register.

  python3 gcp/pipeline.py --config gcp/config.json                       # compile only, writes gcp/pipeline.yaml
  python3 gcp/pipeline.py --config gcp/config.json --run-id r1 --submit  # starts a PipelineJob (billable)

Train runs as a Spot custom job on g2-standard-8 + L4. Gate is a small CPU step that reads
metrics.json over GCS FUSE. Export (e2-highmem-8) and the Model Registry upload run only when
the gate passes. Model Registry keeps each passing run as a new version of one model; the
"serving image" it records is the export image, because Vertex requires one, but nothing is
ever deployed to an endpoint.
"""
import argparse, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import vertex_specs as specs  # noqa: E402

from kfp import compiler, dsl  # noqa: E402

CFG = {}


def build(cfg):
    from google_cloud_pipeline_components.types import artifact_types
    from google_cloud_pipeline_components.v1.custom_job import create_custom_training_job_from_component
    from google_cloud_pipeline_components.v1.model import ModelUploadOp

    train_image = specs.image(cfg["project"], cfg["region"], cfg["repo"], "offwire-train", cfg["tag"])
    export_image = specs.image(cfg["project"], cfg["region"], cfg["repo"], "offwire-export", cfg["tag"])
    bucket = cfg["bucket"]

    @dsl.container_component
    def train(run_id: str, smoke: str):
        root = f"/gcs/{bucket}/runs/"
        return dsl.ContainerSpec(
            image=train_image,
            command=["sh", "-c"],
            args=[f'exec python3 /opt/offwire/run.py train --work {root}"$0"/work --out {root}"$0"/out '
                  f'--cache /gcs/{bucket}/cache $( [ "$1" = true ] && echo --smoke )', run_id, smoke])

    @dsl.container_component
    def gate(run_id: str, passed: dsl.OutputPath(str)):
        root = f"/gcs/{bucket}/runs/"
        return dsl.ContainerSpec(
            image=export_image,
            command=["sh", "-c"],
            args=[f'exec python3 /opt/offwire/run.py gate --metrics {root}"$0"/out/results/metrics.json '
                  f'--result {root}"$0"/gate_result.json --passed-file "$1"', run_id, passed])

    @dsl.container_component
    def export(run_id: str, litert_recipes: str):
        root = f"/gcs/{bucket}/runs/"
        return dsl.ContainerSpec(
            image=export_image,
            command=["sh", "-c"],
            args=[f'exec python3 /opt/offwire/run.py export --adapter {root}"$0"/out/adapter '
                  f'--out {root}"$0"/export --litert-recipes "$1"', run_id, litert_recipes])

    train_job = create_custom_training_job_from_component(
        train, display_name="offwire-train", machine_type=specs.TRAIN_MACHINE,
        accelerator_type=specs.TRAIN_GPU, accelerator_count=1, boot_disk_type="pd-ssd",
        boot_disk_size_gb=100, timeout="21600s", strategy="SPOT",
        service_account=cfg["service_account"], labels={"app": "offwire", "stage": "train"})
    export_job = create_custom_training_job_from_component(
        export, display_name="offwire-export", machine_type=specs.EXPORT_MACHINE,
        boot_disk_type="pd-ssd", boot_disk_size_gb=100, timeout="10800s",
        service_account=cfg["service_account"], labels={"app": "offwire", "stage": "export"})

    @dsl.pipeline(name="offwire-e2b-qlora", description="Offwire QLoRA on Gemma 4 E2B: train, gate, export, register")
    def pipeline(run_id: str, export_uri: str, smoke: str = "false", litert_recipes: str = "dynamic_wi8_afp32"):
        t = train_job(run_id=run_id, smoke=smoke, project=cfg["project"], location=cfg["region"])
        g = gate(run_id=run_id).after(t)
        g.set_cpu_limit("1").set_memory_limit("2G")
        with dsl.If(g.outputs["passed"] == "true", name="gate-passed"):
            e = export_job(run_id=run_id, litert_recipes=litert_recipes,
                           project=cfg["project"], location=cfg["region"])
            artifact = dsl.importer(
                artifact_uri=export_uri,
                artifact_class=artifact_types.UnmanagedContainerModel,
                metadata={"containerSpec": {"imageUri": export_image}}).after(e)
            ModelUploadOp(project=cfg["project"], location=cfg["region"], display_name="offwire-e2b-qlora",
                          unmanaged_container_model=artifact.outputs["artifact"],
                          labels={"app": "offwire"})

    return pipeline


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", required=True)
    ap.add_argument("--out", default=os.path.join(HERE, "pipeline.yaml"))
    ap.add_argument("--run-id")
    ap.add_argument("--smoke", action="store_true")
    ap.add_argument("--submit", action="store_true", help="start the PipelineJob (billable)")
    a = ap.parse_args(argv)
    cfg = json.load(open(a.config))
    compiler.Compiler().compile(build(cfg), a.out)
    print("compiled", a.out)
    lines, total = specs.estimate(a.smoke)
    for desc, cost in lines:
        print(f"  {desc}: ${cost:.2f}")
    print(f"  estimate per run: ${total:.2f} (compute only)")
    if not a.submit:
        print("dry run: nothing was created. Add --run-id ID --submit to start it.")
        return 0
    if not a.run_id:
        raise SystemExit("--submit needs --run-id")
    from google.cloud import aiplatform
    aiplatform.init(project=cfg["project"], location=cfg["region"], staging_bucket=f"gs://{cfg['bucket']}/pipeline-root")
    job = aiplatform.PipelineJob(display_name=f"offwire-{a.run_id}", template_path=a.out,
                                 pipeline_root=f"gs://{cfg['bucket']}/pipeline-root",
                                 parameter_values={"run_id": a.run_id, "smoke": "true" if a.smoke else "false",
                                                   "export_uri": f"gs://{cfg['bucket']}/runs/{a.run_id}/export"},
                                 enable_caching=False, labels={"app": "offwire"})
    job.submit(service_account=cfg["service_account"])
    print("submitted", job.resource_name)
    return 0


if __name__ == "__main__":
    sys.exit(main())
