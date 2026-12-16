# AWS resources owned by svc-of-consent-authorization: its own Aurora
# PostgreSQL cluster (db_of_consent_authorization_<env>, schema
# sc_of_consent_authorization), encryption key, credential containers and the
# IRSA role its pods use (database credential, MSK write to evt.of.consent.v1).
# Shared platform pieces (log group, SSM parameters, runtime secret) come from
# the platform microservice-base module.

locals {
  service_id   = "svc-of-consent-authorization"
  service_slug = "consent-authorization-service"
  name         = "${var.environment}-${local.service_slug}"
  database     = "db_of_consent_authorization_${var.environment}"
  # Secrets Manager paths from the platform contract: <env>/<service-slug>/<name>.
  secret_prefix = "${var.environment}/${local.service_slug}"

  # MSK IAM resources: topic and cluster ARNs share the cluster name/uuid suffix.
  msk_topic_arn_prefix = replace(var.msk_cluster_arn, ":cluster/", ":topic/")

  tags = merge({
    Service            = local.service_id
    BoundedContext     = "open-finance"
    Capability         = "consent_authorization"
    Environment        = var.environment
    DataClassification = "confidential"
    ManagedBy          = "terraform"
  }, var.tags)
}

module "service_base" {
  source = "git::https://github.com/COPUR/fintechbankx-platform-delivery-iac-terraform-modules.git//modules/microservice-base?ref=main"

  service_name           = "Consent and Authorization Service"
  service_slug           = local.service_slug
  environment            = var.environment
  database_engine        = "aurora-postgresql"
  cache_engine           = "none"
  identity_provider_url  = var.identity_provider_url
  observability_endpoint = var.observability_endpoint
  parameter_prefix       = "/fintechbankx"
  log_retention_days     = var.environment == "prod" ? 365 : 30
  tags                   = local.tags
}

# --- Encryption -------------------------------------------------------------

resource "aws_kms_key" "database" {
  description             = "Encrypts ${local.database} storage, snapshots, logs and credentials"
  enable_key_rotation     = true
  deletion_window_in_days = 30

  # Lets External Secrets Operator decrypt the Secrets Manager secrets below
  # (provider default_tags do not add it).
  tags = {
    "fintechbankx.io/secrets" = "true"
  }
}

resource "aws_kms_alias" "database" {
  name          = "alias/${local.name}-db"
  target_key_id = aws_kms_key.database.key_id
}

# --- Network ----------------------------------------------------------------

resource "aws_db_subnet_group" "database" {
  name       = "${local.name}-db"
  subnet_ids = var.private_subnet_ids
}

resource "aws_security_group" "database" {
  name        = "${local.name}-db"
  description = "PostgreSQL access for ${local.service_id} only"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "postgres_from_workload" {
  security_group_id            = aws_security_group.database.id
  referenced_security_group_id = var.workload_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
  description                  = "PostgreSQL from ${local.service_id} pods"
}

# --- Aurora PostgreSQL (Serverless v2, Multi-AZ) ---------------------------

resource "aws_rds_cluster_parameter_group" "database" {
  name   = "${local.name}-aurora-pg16"
  family = "aurora-postgresql16"

  parameter {
    name  = "rds.force_ssl"
    value = "1"
  }

  parameter {
    name  = "log_min_duration_statement"
    value = "500"
  }
}

resource "aws_rds_cluster" "database" {
  cluster_identifier                  = "${local.name}-aurora"
  engine                              = "aurora-postgresql"
  engine_mode                         = "provisioned"
  engine_version                      = var.aurora_engine_version
  database_name                       = local.database
  master_username                     = "consent_admin"
  manage_master_user_password         = true
  master_user_secret_kms_key_id       = aws_kms_key.database.key_id
  db_subnet_group_name                = aws_db_subnet_group.database.name
  vpc_security_group_ids              = [aws_security_group.database.id]
  db_cluster_parameter_group_name     = aws_rds_cluster_parameter_group.database.name
  storage_encrypted                   = true
  kms_key_id                          = aws_kms_key.database.arn
  iam_database_authentication_enabled = true
  backup_retention_period             = var.backup_retention_days
  preferred_backup_window             = "01:00-02:00"
  preferred_maintenance_window        = "sun:03:00-sun:04:00"
  copy_tags_to_snapshot               = true
  deletion_protection                 = var.deletion_protection
  skip_final_snapshot                 = false
  final_snapshot_identifier           = "${local.name}-aurora-final"
  enabled_cloudwatch_logs_exports     = ["postgresql"]

  serverlessv2_scaling_configuration {
    min_capacity = var.aurora_min_capacity
    max_capacity = var.aurora_max_capacity
  }
}

resource "aws_rds_cluster_instance" "database" {
  count                                 = var.aurora_instance_count
  identifier                            = "${local.name}-aurora-${count.index + 1}"
  cluster_identifier                    = aws_rds_cluster.database.id
  instance_class                        = "db.serverless"
  engine                                = aws_rds_cluster.database.engine
  engine_version                        = aws_rds_cluster.database.engine_version
  db_subnet_group_name                  = aws_db_subnet_group.database.name
  publicly_accessible                   = false
  auto_minor_version_upgrade            = true
  performance_insights_enabled          = true
  performance_insights_kms_key_id       = aws_kms_key.database.arn
  performance_insights_retention_period = 7
  promotion_tier                        = count.index
}

# Credential containers. Values are written out of band so Terraform state
# never holds them:
#   db-app         {"username", "password"} of role consent_authorization_app,
#                  the RUNTIME role: DML on the service's tables only (granted by
#                  Flyway R__runtime_role_grants.sql), no DDL
#   db-migration   {"username", "password"} of role consent_authorization_owner,
#                  owner of schema sc_of_consent_authorization; used only by the
#                  Helm pre-install/pre-upgrade migration Job (Flyway). DBA
#                  bootstrap: db/bootstrap/01_roles_and_schema.sql
#                  (The platform's aurora-postgresql module creates this container
#                  for services built on it; this service owns its cluster here and
#                  microservice-base at ref main does not, so it is declared below.)
#   oidc-client    {"client_id", "client_secret"} of Keycloak realm fintechbankx
#                  client svc-of-consent-authorization (identity team)
#   internal-auth  {"jwt_hmac_secret", "username", "password"} of the internal
#                  JWT lifecycle endpoints (/internal/v1/**)
#   db-backfill    {"username", "password"} of role consent_backfill, used only by
#                  db/backfill/run-backfill.sh, never by the running service
resource "aws_secretsmanager_secret" "app_database" {
  name                    = "${local.secret_prefix}/db-app"
  description             = "Application database credential for ${local.service_id}"
  kms_key_id              = aws_kms_key.database.arn
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret" "migration_database" {
  name                    = "${local.secret_prefix}/db-migration"
  description             = "Schema owner (Flyway only) credential of ${local.service_id}; not mounted in the service pods"
  kms_key_id              = aws_kms_key.database.arn
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret" "oidc_client" {
  name                    = "${local.secret_prefix}/oidc-client"
  description             = "Keycloak client credential of ${local.service_id}"
  kms_key_id              = aws_kms_key.database.arn
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret" "internal_auth" {
  name                    = "${local.secret_prefix}/internal-auth"
  description             = "Internal JWT signing key and operator credential of ${local.service_id}"
  kms_key_id              = aws_kms_key.database.arn
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret" "backfill_database" {
  name                    = "${local.secret_prefix}/db-backfill"
  description             = "Data-split backfill credential of ${local.service_id} (not mounted in pods)"
  kms_key_id              = aws_kms_key.database.arn
  recovery_window_in_days = 7
}

# --- IRSA: the pods' AWS identity -------------------------------------------

data "aws_iam_policy_document" "irsa_trust" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = [var.eks_oidc_provider_arn]
    }

    condition {
      test     = "StringEquals"
      variable = "${var.eks_oidc_provider_url}:sub"
      values   = ["system:serviceaccount:${var.kubernetes_namespace}:${var.kubernetes_service_account}"]
    }

    condition {
      test     = "StringEquals"
      variable = "${var.eks_oidc_provider_url}:aud"
      values   = ["sts.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "workload" {
  name               = "${local.name}-irsa"
  assume_role_policy = data.aws_iam_policy_document.irsa_trust.json
}

# No secretsmanager:* or kms:Decrypt here: External Secrets Operator syncs the
# Secrets Manager values into Kubernetes Secrets and the pod reads those.
data "aws_iam_policy_document" "workload" {
  statement {
    sid       = "ReadOwnParameters"
    actions   = ["ssm:GetParameter", "ssm:GetParametersByPath"]
    resources = ["arn:aws:ssm:${var.aws_region}:*:parameter/fintechbankx/${var.environment}/${local.service_slug}/*"]
  }
}

# Kafka: producer only, to its own aggregate topic evt.of.consent.v1 (the outbox
# relay; one topic per aggregate, ADR-019).
# Inline and topic-scoped because the platform msk-client-access module is not
# released yet; switch to that module once it is on main.
data "aws_iam_policy_document" "kafka_producer" {
  statement {
    sid = "ConnectToCluster"
    actions = [
      "kafka-cluster:Connect",
      "kafka-cluster:DescribeCluster",
      "kafka-cluster:WriteDataIdempotently",
    ]
    resources = [var.msk_cluster_arn]
  }

  statement {
    sid = "ProduceOwnConsentTopic"
    actions = [
      "kafka-cluster:WriteData",
      "kafka-cluster:DescribeTopic",
    ]
    resources = ["${local.msk_topic_arn_prefix}/evt.of.consent.v1"]
  }
}

resource "aws_iam_role_policy" "kafka_producer" {
  name   = "${local.name}-msk-producer"
  role   = aws_iam_role.workload.id
  policy = data.aws_iam_policy_document.kafka_producer.json
}

resource "aws_iam_role_policy" "workload" {
  name   = "${local.name}-least-privilege"
  role   = aws_iam_role.workload.id
  policy = data.aws_iam_policy_document.workload.json
}

# --- Alarms -----------------------------------------------------------------

resource "aws_cloudwatch_metric_alarm" "aurora_capacity" {
  alarm_name          = "${local.name}-aurora-acu-high"
  alarm_description   = "Aurora is near its max ACUs; raise aurora_max_capacity or look for a runaway query."
  namespace           = "AWS/RDS"
  metric_name         = "ACUUtilization"
  dimensions          = { DBClusterIdentifier = aws_rds_cluster.database.cluster_identifier }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = 85
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.alarm_topic_arn == "" ? [] : [var.alarm_topic_arn]
  ok_actions          = var.alarm_topic_arn == "" ? [] : [var.alarm_topic_arn]
}

resource "aws_cloudwatch_metric_alarm" "aurora_connections" {
  alarm_name          = "${local.name}-aurora-connections-high"
  alarm_description   = "Connections near the pool budget (HPA max replicas x DB_POOL_MAX)."
  namespace           = "AWS/RDS"
  metric_name         = "DatabaseConnections"
  dimensions          = { DBClusterIdentifier = aws_rds_cluster.database.cluster_identifier }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 2
  threshold           = 100
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = var.alarm_topic_arn == "" ? [] : [var.alarm_topic_arn]
}
