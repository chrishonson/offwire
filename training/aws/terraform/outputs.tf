# `terraform output -json config` gives aws/config.json for submit.py and pipeline.py.
output "config" {
  value = {
    account  = local.account
    region   = var.region
    bucket   = aws_s3_bucket.training.bucket
    role_arn = aws_iam_role.sagemaker.arn
    tag      = "latest"
  }
}

output "github_actions_role_arn" {
  value = var.github_repository_ci == "" ? "" : aws_iam_role.github[0].arn
}
