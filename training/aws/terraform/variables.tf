variable "region" {
  description = "Region for jobs, bucket and registry"
  type        = string
  default     = "us-east-1"
}

variable "bucket_name" {
  description = "Training bucket; defaults to offwire-training-<account id>"
  type        = string
  default     = ""
}

variable "github_repository_public" {
  description = "Public owner/repo CodeBuild clones to build the images"
  type        = string
  default     = "chrishonson/offwire"
}

variable "github_repository_ci" {
  description = "owner/repo allowed to start the pipeline from GitHub Actions on main; empty turns CI access off"
  type        = string
  default     = ""
}

variable "budget_email" {
  description = "Address for the budget alert; empty skips it"
  type        = string
  default     = ""
}

variable "monthly_budget_usd" {
  description = "Alert at 50, 90 and 100 percent of this"
  type        = number
  default     = 25
}
