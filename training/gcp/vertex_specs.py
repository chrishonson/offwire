"""Vertex AI CustomJob specs for the train and export stages (REST/proto field names, snake_case).

Prices used for the estimate (us-central1, read 2026-11-29):
  g2-standard-8 (1x L4) Spot  $0.510832/h  Compute Engine Spot price; Vertex bills Spot custom
                                           training at the Compute Engine Spot rate
  e2-highmem-8 on-demand      $0.415838472/h  Vertex AI custom training price table
"""
import os, sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))

TRAIN_MACHINE, TRAIN_GPU, TRAIN_PRICE_H = "g2-standard-8", "NVIDIA_L4", 0.510832
EXPORT_MACHINE, EXPORT_PRICE_H = "e2-highmem-8", 0.415838472
TRAIN_HOURS_EST, EXPORT_HOURS_EST, SMOKE_HOURS_EST = 3.0, 1.0, 0.5


def run_root(bucket, run_id):
    return f"/gcs/{bucket}/runs/{run_id}"


def image(project, region, repo, name, tag):
    return f"{region}-docker.pkg.dev/{project}/{repo}/{name}:{tag}"


def train_job(cfg, run_id, smoke=False, extra_args=()):
    root = run_root(cfg["bucket"], run_id)
    args = ["train", "--work", f"{root}/work", "--out", f"{root}/out", "--cache", f"/gcs/{cfg['bucket']}/cache"]
    if smoke:
        args.append("--smoke")
    args += list(extra_args)
    return {
        "display_name": f"offwire-train-{run_id}",
        "labels": {"app": "offwire", "stage": "train", "run": run_id},
        "job_spec": {
            "worker_pool_specs": [{
                "replica_count": 1,
                "machine_spec": {"machine_type": TRAIN_MACHINE, "accelerator_type": TRAIN_GPU,
                                 "accelerator_count": 1},
                "disk_spec": {"boot_disk_type": "pd-ssd", "boot_disk_size_gb": 100},
                "container_spec": {"image_uri": image(cfg["project"], cfg["region"], cfg["repo"],
                                                      "offwire-train", cfg["tag"]),
                                   "args": args},
            }],
            "scheduling": {"strategy": "SPOT", "timeout": "21600s"},
            "service_account": cfg["service_account"],
            "base_output_directory": {"output_uri_prefix": f"gs://{cfg['bucket']}/runs/{run_id}/vertex"},
        },
    }


def export_job(cfg, run_id, litert_recipes="dynamic_wi8_afp32"):
    root = run_root(cfg["bucket"], run_id)
    return {
        "display_name": f"offwire-export-{run_id}",
        "labels": {"app": "offwire", "stage": "export", "run": run_id},
        "job_spec": {
            "worker_pool_specs": [{
                "replica_count": 1,
                "machine_spec": {"machine_type": EXPORT_MACHINE},
                "disk_spec": {"boot_disk_type": "pd-ssd", "boot_disk_size_gb": 100},
                "container_spec": {"image_uri": image(cfg["project"], cfg["region"], cfg["repo"],
                                                      "offwire-export", cfg["tag"]),
                                   "args": ["export", "--adapter", f"{root}/out/adapter",
                                            "--out", f"{root}/export", "--litert-recipes", litert_recipes]},
            }],
            "scheduling": {"timeout": "10800s"},
            "service_account": cfg["service_account"],
            "base_output_directory": {"output_uri_prefix": f"gs://{cfg['bucket']}/runs/{run_id}/vertex"},
        },
    }


def estimate(smoke=False, export=True):
    hours = SMOKE_HOURS_EST if smoke else TRAIN_HOURS_EST
    lines = [(f"train: {TRAIN_MACHINE} + L4, Spot, {hours:g} h est.", hours * TRAIN_PRICE_H)]
    if export and not smoke:
        lines.append((f"export: {EXPORT_MACHINE}, {EXPORT_HOURS_EST:g} h est.", EXPORT_HOURS_EST * EXPORT_PRICE_H))
    return lines, sum(c for _, c in lines)


def to_camel(obj):
    """snake_case dict keys to the camelCase the REST API and its discovery document use."""
    if isinstance(obj, dict):
        out = {}
        for k, v in obj.items():
            head, *rest = k.split("_")
            key = head + "".join(w.title() for w in rest)
            out[key] = v if k == "labels" else to_camel(v)
        return out
    if isinstance(obj, list):
        return [to_camel(x) for x in obj]
    return obj
