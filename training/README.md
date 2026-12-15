# Cloud training pipeline

This folder runs the Offwire QLoRA recipe on Gemma 4 E2B in the cloud, either on Google Cloud (Vertex AI) or on AWS (SageMaker AI). Both clouds run the same container, the same recipe (`offwire_qlora.py`, the file the Colab notebook uses) and the same five stages:

1. **Fetch:** download the data and the 10 GB Gemma 4 E2B-it weights from Google's public bucket.
2. **Train:** fit the QLoRA adapter (nf4, r16/alpha 32, lr 2e-4, 1 epoch, 2,400 balanced When2Call rows).
3. **Eval:** score stock and tuned E2B on When2Call 300, BFCL irrelevance 240 and BFCL live irrelevance 250 (seed 42).
4. **Gate:** compare the tuned scores to the stock scores from the same run, using the rules in `gate.json`.
5. **Export and register:** only when the gate passes, export LiteRT-LM and GGUF Q4_K_M files and register the run in the cloud's model registry.

Nothing in this folder has been run in a cloud. No resource has been created and nothing has been spent.

## Cost per run

| | Google Cloud (us-central1) | AWS (us-east-1) |
|---|---|---|
| Train + eval, 3 h est. | g2-standard-8 + L4, Spot, $0.510832/h = **$1.53** | ml.g6.2xlarge, Managed Spot, $1.222/h ceiling = **$3.67** |
| Gate | runs in the pipeline's small step, cents | ml.t3.medium, $0.05/h × 0.1 h = **$0.01** |
| Export, 1 h est. | e2-highmem-8, $0.415838472/h = **$0.42** | ml.r5.2xlarge, $0.605/h = **$0.60** |
| **Full run** | **$1.95** | **$4.28** (on-demand ceiling; Managed Spot bills less) |
| Smoke run (2 steps, 4 cases per set, 0.5 h est.) | **$0.26** | **$0.62** |

Sources, read 2026-11-29:
- Google Cloud: the Compute Engine accelerator-optimized pricing page (g2-standard-8 Spot) and the Vertex AI pricing page (e2-highmem-8 training; Spot custom training is billed at the Compute Engine Spot price).
- AWS: the AWS price list for SageMaker, us-east-1, published 2026-11-28.

The 3 h and 1 h are estimates: the Colab T4 run was never timed. Every run writes measured times to `results/run.json`, so the first real run replaces the estimate. Later runs on an unchanged recipe skip the stock eval (`--baseline cache`), which cuts the train stage.

Standing costs once the Terraform is applied:
- Image storage: about 9 GB for the two images, at about $0.10/GB-month in Artifact Registry or ECR.
- Bucket storage: a few GB, so cents.
- Image builds: Cloud Build's default machine is inside its free monthly minutes. CodeBuild bills per build minute.

The budget alerts in both Terraform folders are optional and free.

## Layout

```
run.py              stage runner: train | gate | export (the container entrypoint)
offwire_qlora.py    the recipe, unchanged from the Colab notebook
gate.py, gate.json  promotion rules
merge_adapter.py    folds the adapter into the original safetensors for export
container/          Dockerfile.train (CUDA, PyTorch 2.14.1), Dockerfile.export (CPU, llama.cpp b12846, litert-torch 0.10.0)
gcp/                vertex_specs.py, submit.py (one job), pipeline.py (Vertex AI Pipelines), cloudbuild.images.yaml, terraform/
aws/                sagemaker_specs.py, submit.py (one job), pipeline.py (SageMaker Pipelines), buildspec.images.yml, terraform/
tests/              offline checks; no network or credentials
```

Every `submit.py` and `pipeline.py` defaults to a dry run. A dry run prints the request and the price and calls nothing. Only `--submit` (or `--upsert --start` on AWS) starts anything that bills.

## Default gate

The tuned run must:
- make fewer When2Call false calls than stock,
- make no fewer When2Call right calls than stock,
- not regress on either BFCL set.

All four comparisons are against stock E2B scored in the same run, on the same GPU harness. The earlier llama.cpp CPU numbers (38/200 false calls, 79/100 right calls) used a different runtime, so they are not used as fixed thresholds. Edit `gate.json` to change the rules; it also accepts fixed `value` limits and `slack`.

## Google Cloud: standing it up

1. **Infrastructure:** `cd gcp/terraform && terraform init && terraform apply -var project_id=PROJECT -var 'submitters=["user:YOU"]'`.
   This creates:
   - the bucket,
   - the Artifact Registry repository,
   - the `offwire-trainer` and `offwire-builder` service accounts and their IAM bindings,
   - the API enablements.

   Write the config file with `terraform output -json config > ../config.json`.
2. **GPU quota:** request Spot L4 quota for Vertex AI custom training in us-central1. The on-demand "L4 GPUs for training, per region" quota read 0 on 2026-11-29. The Spot quota's exact name was not confirmed, so search Quotas for L4 and Vertex AI.
3. **Images:** see the command at the top of `gcp/cloudbuild.images.yaml`.
4. **Smoke run:** `python3 gcp/submit.py train --config gcp/config.json --run-id smoke-1 --smoke --submit`.
5. **Full run:** `python3 gcp/pipeline.py --config gcp/config.json --run-id r1 --submit`, or run the stages one at a time with `submit.py train`, then `submit.py gate`, then `submit.py export`.

## AWS: standing it up

1. **Infrastructure:** `cd aws/terraform && terraform init && terraform apply`.
   This creates:
   - the bucket,
   - the two ECR repositories,
   - the `offwire-sagemaker` and `offwire-codebuild` roles,
   - the `offwire-e2b-qlora` model package group,
   - the `offwire-images` CodeBuild project.

   Write the config file with `terraform output -json config > ../config.json`.
2. **Instance quota:** check the SageMaker quotas for ml.g6.2xlarge Spot training jobs and ml.r5.2xlarge processing jobs in Service Quotas. Raise them if they are 0.
3. **Images:** `aws codebuild start-build --project-name offwire-images --source-version <branch>`.
4. **Smoke run:** `python3 aws/submit.py train --config aws/config.json --run-id smoke-1 --smoke --submit`.
5. **Full run:** `python3 aws/pipeline.py --config aws/config.json --upsert --start r1`.

## Resuming after a Spot interruption

- **Vertex AI:** checkpoints and eval progress live in `gs://BUCKET/runs/RUN_ID/work`. Submitting the same run id again resumes from the newest checkpoint and skips eval cases that are already scored. GCS FUSE uploads a file when it is closed, so an interruption in the middle of an eval set loses that set's progress, not the run's.
- **SageMaker:** Managed Spot restarts the job by itself and restores `/opt/ml/checkpoints` from S3.

## Checked offline, and not yet checked

Checked offline, with no network or credentials (`pip install -r requirements-dev.txt`, then `pytest tests`):
- The Vertex job specs build as `aiplatform_v1.CustomJob` protos, and their fields match the Vertex AI v1 discovery document. That includes `scheduling.strategy = SPOT`.
- The SageMaker requests validate against botocore's SageMaker API model.
- The Vertex pipeline compiles with KFP 2.18.2 and Google Cloud Pipeline Components 2.23.0.
- The SageMaker pipeline definition builds with SDK 2.257.7.
- The Terraform parses.
- The gate, the adapter merge math and the SageMaker tarball handling pass unit tests.
- Both images' pip requirements resolve.

Not yet checked:
- Neither image has been built.
- No job has run.
- `terraform validate` and `plan` have not run.
- litert-torch's export of a merged E2B and llama.cpp's conversion of it are untested; the first export run is the check.
- Whether CodeBuild can clone this public repo without a GitHub connection is unconfirmed.
