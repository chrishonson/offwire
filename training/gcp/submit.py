#!/usr/bin/env python3
"""Print, or submit, one Vertex AI custom job for the Offwire pipeline.

Default is a dry run: it prints the job spec and the cost estimate and calls nothing.
--submit creates the job, which starts billing.

  python3 gcp/submit.py train  --config gcp/config.json --run-id smoke-1 --smoke
  python3 gcp/submit.py train  --config gcp/config.json --run-id r1
  python3 gcp/submit.py export --config gcp/config.json --run-id r1     # after the gate passes
  python3 gcp/submit.py gate   --config gcp/config.json --run-id r1     # reads metrics from GCS, free

config.json (from `terraform output -json`, see README): project, region, bucket, repo, tag,
service_account.
"""
import argparse, json, os, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, ".."))
import vertex_specs as specs  # noqa: E402


def load_cfg(path):
    cfg = json.load(open(path))
    missing = [k for k in ("project", "region", "bucket", "repo", "tag", "service_account") if not cfg.get(k)]
    if missing:
        raise SystemExit(f"{path} is missing {missing}")
    return cfg


def submit(cfg, job):
    from google.cloud import aiplatform_v1
    client = aiplatform_v1.JobServiceClient(
        client_options={"api_endpoint": f"{cfg['region']}-aiplatform.googleapis.com"})
    created = client.create_custom_job(parent=f"projects/{cfg['project']}/locations/{cfg['region']}",
                                       custom_job=job)
    print("created", created.name)
    print(f"https://console.cloud.google.com/vertex-ai/training/custom-jobs?project={cfg['project']}")


def gate(cfg, run_id):
    import gate as g
    base = f"gs://{cfg['bucket']}/runs/{run_id}"
    metrics = json.loads(subprocess.run(["gcloud", "storage", "cat", f"{base}/out/results/metrics.json"],
                                        check=True, capture_output=True, text=True).stdout)
    rules = json.load(open(os.path.join(HERE, "..", "gate.json")))
    result = g.evaluate(metrics, rules)
    for c in result["checks"]:
        print("PASS" if c["ok"] else "FAIL", c["desc"])
    print("gate", "passed" if result["passed"] else "failed")
    return 0 if result["passed"] else 3


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("stage", choices=["train", "export", "gate"])
    ap.add_argument("--config", required=True)
    ap.add_argument("--run-id", required=True)
    ap.add_argument("--smoke", action="store_true", help="2 training steps, 4 eval cases per set")
    ap.add_argument("--litert-recipes", default="dynamic_wi8_afp32")
    ap.add_argument("--submit", action="store_true", help="create the job (billable)")
    a = ap.parse_args(argv)
    cfg = load_cfg(a.config)
    if a.stage == "gate":
        return gate(cfg, a.run_id)
    job = specs.train_job(cfg, a.run_id, a.smoke) if a.stage == "train" else \
        specs.export_job(cfg, a.run_id, a.litert_recipes)
    print(json.dumps(specs.to_camel(job), indent=2))
    lines, total = specs.estimate(a.smoke, export=(a.stage == "export"))
    if a.stage == "export":
        lines = [l for l in lines if l[0].startswith("export")]
        total = sum(c for _, c in lines)
    for desc, cost in lines:
        print(f"  {desc}: ${cost:.2f}")
    print(f"  estimate: ${total:.2f} (compute only; storage is cents)")
    if a.submit:
        submit(cfg, job)
    else:
        print("dry run: nothing was created. Add --submit to start the job.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
