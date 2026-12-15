variable "project_id" {
  description = "GCP project that runs the jobs and pays for them"
  type        = string
}

variable "region" {
  description = "Region for jobs, bucket and registry. us-central1 has L4s for Vertex custom training."
  type        = string
  default     = "us-central1"
}

variable "bucket_name" {
  description = "Training bucket; defaults to <project_id>-offwire-training"
  type        = string
  default     = ""
}

variable "repo" {
  description = "Artifact Registry repository for the images"
  type        = string
  default     = "offwire"
}

variable "submitters" {
  description = "Principals allowed to submit jobs as the trainer, e.g. [\"user:you@example.com\"]"
  type        = list(string)
  default     = []
}

variable "github_repository" {
  description = "owner/repo allowed to submit from GitHub Actions on main; empty turns CI access off"
  type        = string
  default     = ""
}

variable "billing_account" {
  description = "Billing account id for the budget alert; empty skips it"
  type        = string
  default     = ""
}

variable "monthly_budget_usd" {
  description = "Alert at 50, 90 and 100 percent of this"
  type        = number
  default     = 25
}
