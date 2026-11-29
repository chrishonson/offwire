# `terraform output -json config` gives gcp/config.json for submit.py and pipeline.py.
output "config" {
  value = {
    project         = var.project_id
    region          = var.region
    bucket          = google_storage_bucket.training.name
    repo            = google_artifact_registry_repository.images.repository_id
    tag             = "latest"
    service_account = google_service_account.trainer.email
    builder         = google_service_account.builder.email
  }
}

output "workload_identity_provider" {
  value = var.github_repository == "" ? "" : google_iam_workload_identity_pool_provider.github[0].name
}
