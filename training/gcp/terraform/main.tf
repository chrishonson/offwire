# Offwire training on Vertex AI: bucket, image registry, service accounts, IAM, optional GitHub
# OIDC and an optional budget alert. Nothing here runs a job or requests GPU quota.
# Standing cost once applied: Artifact Registry storage for the two images (about 9 GB at
# $0.10/GB-month after the free 0.5 GB) plus a few GB of GCS objects. Jobs bill only when started.

terraform {
  required_version = ">= 1.6"
  required_providers {
    google = { source = "hashicorp/google", version = "~> 6.0" }
  }
}

provider "google" {
  project = var.project_id
  region  = var.region
}

data "google_project" "this" {}

resource "google_project_service" "apis" {
  for_each = toset([
    "aiplatform.googleapis.com",
    "artifactregistry.googleapis.com",
    "cloudbuild.googleapis.com",
    "storage.googleapis.com",
    "iam.googleapis.com",
    "iamcredentials.googleapis.com",
  ])
  service            = each.value
  disable_on_destroy = false
}

# ---------------------------------------------------------------- storage
resource "google_storage_bucket" "training" {
  name                        = coalesce(var.bucket_name, "${var.project_id}-offwire-training")
  location                    = upper(var.region)
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"
  force_destroy               = false

  # Trainer checkpoints are only needed to resume an interrupted run.
  lifecycle_rule {
    condition {
      age            = 14
      matches_prefix = ["runs/"]
      matches_suffix = ["/optimizer.pt", "/scheduler.pt", "/rng_state.pth"]
    }
    action { type = "Delete" }
  }
  lifecycle_rule {
    condition {
      age            = 7
      matches_prefix = ["pipeline-root/", "cloudbuild-src/"]
    }
    action { type = "Delete" }
  }
  labels     = { app = "offwire" }
  depends_on = [google_project_service.apis]
}

resource "google_artifact_registry_repository" "images" {
  repository_id = var.repo
  location      = var.region
  format        = "DOCKER"
  description   = "Offwire training and export images"
  cleanup_policies {
    id     = "keep-recent"
    action = "KEEP"
    most_recent_versions { keep_count = 3 }
  }
  cleanup_policies {
    id     = "delete-old"
    action = "DELETE"
    condition { older_than = "2592000s" }
  }
  labels     = { app = "offwire" }
  depends_on = [google_project_service.apis]
}

# ---------------------------------------------------------------- identities
# Runs the custom jobs and pipeline steps.
resource "google_service_account" "trainer" {
  account_id   = "offwire-trainer"
  display_name = "Offwire training jobs"
}

# Builds and pushes the two images with Cloud Build.
resource "google_service_account" "builder" {
  account_id   = "offwire-builder"
  display_name = "Offwire image builds"
}

resource "google_storage_bucket_iam_member" "trainer_bucket" {
  bucket = google_storage_bucket.training.name
  role   = "roles/storage.objectAdmin"
  member = "serviceAccount:${google_service_account.trainer.email}"
}

resource "google_storage_bucket_iam_member" "builder_source" {
  bucket = google_storage_bucket.training.name
  role   = "roles/storage.objectViewer"
  member = "serviceAccount:${google_service_account.builder.email}"
}

resource "google_artifact_registry_repository_iam_member" "trainer_pull" {
  location   = google_artifact_registry_repository.images.location
  repository = google_artifact_registry_repository.images.name
  role       = "roles/artifactregistry.reader"
  member     = "serviceAccount:${google_service_account.trainer.email}"
}

resource "google_artifact_registry_repository_iam_member" "builder_push" {
  location   = google_artifact_registry_repository.images.location
  repository = google_artifact_registry_repository.images.name
  role       = "roles/artifactregistry.writer"
  member     = "serviceAccount:${google_service_account.builder.email}"
}

# The pipeline's steps launch custom jobs and upload to Model Registry as the trainer.
resource "google_project_iam_member" "trainer_roles" {
  for_each = toset(["roles/aiplatform.user", "roles/logging.logWriter"])
  project  = var.project_id
  role     = each.value
  member   = "serviceAccount:${google_service_account.trainer.email}"
}

resource "google_project_iam_member" "builder_logs" {
  project = var.project_id
  role    = "roles/logging.logWriter"
  member  = "serviceAccount:${google_service_account.builder.email}"
}

# Vertex AI's own service agent reads images and the bucket on the trainer's behalf;
# whoever submits a job must be allowed to act as the trainer.
resource "google_service_account_iam_member" "submitter_act_as" {
  for_each           = toset(var.submitters)
  service_account_id = google_service_account.trainer.name
  role               = "roles/iam.serviceAccountUser"
  member             = each.value
}

resource "google_service_account_iam_member" "submitter_act_as_builder" {
  for_each           = toset(var.submitters)
  service_account_id = google_service_account.builder.name
  role               = "roles/iam.serviceAccountUser"
  member             = each.value
}

# ---------------------------------------------------------------- CI (off by default)
resource "google_iam_workload_identity_pool" "github" {
  count                     = var.github_repository == "" ? 0 : 1
  workload_identity_pool_id = "offwire-github"
  display_name              = "Offwire GitHub Actions"
}

resource "google_iam_workload_identity_pool_provider" "github" {
  count                              = var.github_repository == "" ? 0 : 1
  workload_identity_pool_id          = google_iam_workload_identity_pool.github[0].workload_identity_pool_id
  workload_identity_pool_provider_id = "github"
  attribute_mapping = {
    "google.subject"       = "assertion.sub"
    "attribute.repository" = "assertion.repository"
    "attribute.ref"        = "assertion.ref"
  }
  attribute_condition = "assertion.repository == \"${var.github_repository}\" && assertion.ref == \"refs/heads/main\""
  oidc { issuer_uri = "https://token.actions.githubusercontent.com" }
}

resource "google_service_account_iam_member" "github_impersonates_trainer" {
  count              = var.github_repository == "" ? 0 : 1
  service_account_id = google_service_account.trainer.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.github[0].name}/attribute.repository/${var.github_repository}"
}

# ---------------------------------------------------------------- budget alert (optional, free)
resource "google_billing_budget" "offwire" {
  count           = var.billing_account == "" ? 0 : 1
  billing_account = var.billing_account
  display_name    = "offwire-training"
  budget_filter {
    projects = ["projects/${data.google_project.this.number}"]
  }
  amount {
    specified_amount {
      currency_code = "USD"
      units         = tostring(var.monthly_budget_usd)
    }
  }
  threshold_rules { threshold_percent = 0.5 }
  threshold_rules { threshold_percent = 0.9 }
  threshold_rules { threshold_percent = 1.0 }
}
