"""Parses the Terraform with python-hcl2 (syntax only; `terraform validate` needs the providers)."""
import glob, os

import pytest

hcl2 = pytest.importorskip("hcl2")
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


@pytest.mark.parametrize("path", sorted(glob.glob(os.path.join(ROOT, "*", "terraform", "*.tf"))))
def test_parses(path):
    with open(path) as fh:
        hcl2.load(fh)


def _resources(cloud):
    found = {}
    with open(os.path.join(ROOT, cloud, "terraform", "main.tf")) as fh:
        for block in hcl2.load(fh).get("resource", []):
            for rtype, named in block.items():
                for name in named:
                    found.setdefault(rtype.strip('"'), []).append(name.strip('"'))
    return found


def test_no_compute_in_gcp_terraform():
    r = _resources("gcp")
    assert "google_storage_bucket" in r and "google_artifact_registry_repository" in r
    assert not any(t.startswith(("google_vertex_ai", "google_compute_instance", "google_cloud_quotas")) for t in r)


def test_no_compute_in_aws_terraform():
    r = _resources("aws")
    assert "aws_s3_bucket" in r and "aws_ecr_repository" in r and "aws_iam_role" in r
    assert not any(t.startswith(("aws_instance", "aws_sagemaker_notebook", "aws_sagemaker_endpoint",
                                 "aws_servicequotas")) for t in r)
