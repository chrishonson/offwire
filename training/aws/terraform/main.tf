# Offwire training on SageMaker AI: bucket, ECR repositories, the SageMaker execution role, a
# model package group, a CodeBuild project that builds the images, optional GitHub OIDC and an
# optional budget alert. Nothing here starts a training or processing job.
# Standing cost once applied: ECR storage for the two images (about 9 GB at $0.10/GB-month) and a
# few GB of S3. CodeBuild bills per build minute only when a build runs.

terraform {
  required_version = ">= 1.6"
  required_providers {
    aws = { source = "hashicorp/aws", version = "~> 6.0" }
  }
}

provider "aws" {
  region = var.region
  default_tags { tags = { app = "offwire" } }
}

data "aws_caller_identity" "me" {}

locals {
  account = data.aws_caller_identity.me.account_id
  bucket  = coalesce(var.bucket_name, "offwire-training-${local.account}")
}

# ---------------------------------------------------------------- storage
resource "aws_s3_bucket" "training" {
  bucket = local.bucket
}

resource "aws_s3_bucket_public_access_block" "training" {
  bucket                  = aws_s3_bucket.training.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "training" {
  bucket = aws_s3_bucket.training.id
  rule {
    apply_server_side_encryption_by_default { sse_algorithm = "AES256" }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "training" {
  bucket = aws_s3_bucket.training.id
  # Spot checkpoints are only needed to resume an interrupted run.
  rule {
    id     = "expire-checkpoints"
    status = "Enabled"
    filter { prefix = "runs/" }
    expiration { days = 30 }
  }
  rule {
    id     = "expire-pipeline-checkpoints"
    status = "Enabled"
    filter { prefix = "pipeline-runs/" }
    expiration { days = 30 }
  }
}

resource "aws_ecr_repository" "images" {
  for_each             = toset(["offwire-train", "offwire-export"])
  name                 = each.value
  image_tag_mutability = "MUTABLE"
  image_scanning_configuration { scan_on_push = true }
}

resource "aws_ecr_lifecycle_policy" "images" {
  for_each   = aws_ecr_repository.images
  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "keep the 3 newest images"
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 3 }
      action       = { type = "expire" }
    }]
  })
}

resource "aws_sagemaker_model_package_group" "offwire" {
  model_package_group_name        = "offwire-e2b-qlora"
  model_package_group_description = "Offwire QLoRA adapters for Gemma 4 E2B that passed the gate"
}

# ---------------------------------------------------------------- SageMaker execution role
data "aws_iam_policy_document" "sagemaker_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["sagemaker.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "sagemaker" {
  name               = "offwire-sagemaker"
  assume_role_policy = data.aws_iam_policy_document.sagemaker_trust.json
}

data "aws_iam_policy_document" "sagemaker" {
  statement {
    sid       = "Bucket"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject", "s3:ListBucket", "s3:GetBucketLocation"]
    resources = [aws_s3_bucket.training.arn, "${aws_s3_bucket.training.arn}/*"]
  }
  statement {
    sid       = "PullImages"
    actions   = ["ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:BatchCheckLayerAvailability"]
    resources = [for r in aws_ecr_repository.images : r.arn]
  }
  statement {
    sid       = "EcrAuth"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    sid       = "Logs"
    actions   = ["logs:CreateLogGroup", "logs:CreateLogStream", "logs:PutLogEvents", "logs:DescribeLogStreams", "cloudwatch:PutMetricData"]
    resources = ["*"]
  }
  # The pipeline runs as this role and starts its own steps.
  statement {
    sid = "PipelineSteps"
    actions = [
      "sagemaker:CreateTrainingJob", "sagemaker:DescribeTrainingJob", "sagemaker:StopTrainingJob",
      "sagemaker:CreateProcessingJob", "sagemaker:DescribeProcessingJob", "sagemaker:StopProcessingJob",
      "sagemaker:CreateModelPackage", "sagemaker:DescribeModelPackage", "sagemaker:AddTags",
    ]
    resources = ["arn:aws:sagemaker:${var.region}:${local.account}:*"]
  }
  statement {
    sid       = "PassSelf"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.sagemaker.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["sagemaker.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "sagemaker" {
  name   = "offwire-sagemaker"
  role   = aws_iam_role.sagemaker.id
  policy = data.aws_iam_policy_document.sagemaker.json
}

# ---------------------------------------------------------------- image builds
data "aws_iam_policy_document" "codebuild_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["codebuild.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "codebuild" {
  name               = "offwire-codebuild"
  assume_role_policy = data.aws_iam_policy_document.codebuild_trust.json
}

data "aws_iam_policy_document" "codebuild" {
  statement {
    actions = ["ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload", "ecr:PutImage", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"]
    resources = [for r in aws_ecr_repository.images : r.arn]
  }
  statement {
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    actions   = ["logs:CreateLogGroup", "logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["arn:aws:logs:${var.region}:${local.account}:log-group:/aws/codebuild/offwire-images*"]
  }
}

resource "aws_iam_role_policy" "codebuild" {
  name   = "offwire-codebuild"
  role   = aws_iam_role.codebuild.id
  policy = data.aws_iam_policy_document.codebuild.json
}

# Builds from the public GitHub repository; started by hand (no webhook).
resource "aws_codebuild_project" "images" {
  name          = "offwire-images"
  service_role  = aws_iam_role.codebuild.arn
  build_timeout = 90
  source {
    type            = "GITHUB"
    location        = "https://github.com/${var.github_repository_public}.git"
    git_clone_depth = 1
    buildspec       = "training/aws/buildspec.images.yml"
  }
  source_version = "main"
  artifacts { type = "NO_ARTIFACTS" }
  environment {
    compute_type    = "BUILD_GENERAL1_MEDIUM"
    image           = "aws/codebuild/amazonlinux-x86_64-standard:5.0"
    type            = "LINUX_CONTAINER"
    privileged_mode = true
    environment_variable {
      name  = "ECR_REGISTRY"
      value = "${local.account}.dkr.ecr.${var.region}.amazonaws.com"
    }
  }
  logs_config {
    cloudwatch_logs { group_name = "/aws/codebuild/offwire-images" }
  }
}

# ---------------------------------------------------------------- CI (off by default)
resource "aws_iam_openid_connect_provider" "github" {
  count          = var.github_repository_ci == "" ? 0 : 1
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

data "aws_iam_policy_document" "github_trust" {
  count = var.github_repository_ci == "" ? 0 : 1
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github[0].arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:${var.github_repository_ci}:ref:refs/heads/main"]
    }
  }
}

resource "aws_iam_role" "github" {
  count              = var.github_repository_ci == "" ? 0 : 1
  name               = "offwire-github-actions"
  assume_role_policy = data.aws_iam_policy_document.github_trust[0].json
}

data "aws_iam_policy_document" "github" {
  count = var.github_repository_ci == "" ? 0 : 1
  statement {
    actions   = ["sagemaker:StartPipelineExecution", "sagemaker:DescribePipelineExecution", "sagemaker:ListPipelineExecutionSteps"]
    resources = ["arn:aws:sagemaker:${var.region}:${local.account}:pipeline/offwire-e2b-qlora*"]
  }
}

resource "aws_iam_role_policy" "github" {
  count  = var.github_repository_ci == "" ? 0 : 1
  name   = "offwire-github-actions"
  role   = aws_iam_role.github[0].id
  policy = data.aws_iam_policy_document.github[0].json
}

# ---------------------------------------------------------------- budget alert (optional, free)
resource "aws_budgets_budget" "offwire" {
  count        = var.budget_email == "" ? 0 : 1
  name         = "offwire-training"
  budget_type  = "COST"
  limit_amount = tostring(var.monthly_budget_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"
  cost_filter {
    name   = "Service"
    values = ["Amazon SageMaker"]
  }
  dynamic "notification" {
    for_each = [50, 90, 100]
    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      notification_type          = "ACTUAL"
      subscriber_email_addresses = [var.budget_email]
    }
  }
}
