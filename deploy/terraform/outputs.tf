output "workload_role_arn" {
  description = "IRSA role for the Helm value serviceAccount.roleArn."
  value       = aws_iam_role.workload.arn
}

output "jdbc_url" {
  description = "Helm value config.DB_URL (TLS verified against the platform RDS CA bundle the chart mounts)."
  value       = "jdbc:postgresql://${aws_rds_cluster.database.endpoint}:5432/${local.database}?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
}

output "reader_endpoint" {
  description = "Aurora reader endpoint for reporting and reconciliation queries."
  value       = aws_rds_cluster.database.reader_endpoint
}

output "secret_names" {
  description = "Secrets Manager paths read by the Helm ExternalSecrets (<env>/consent-authorization-service/*)."
  value = {
    db_app        = aws_secretsmanager_secret.app_database.name
    db_migration  = aws_secretsmanager_secret.migration_database.name
    oidc_client   = aws_secretsmanager_secret.oidc_client.name
    internal_auth = aws_secretsmanager_secret.internal_auth.name
    db_backfill   = aws_secretsmanager_secret.backfill_database.name
  }
}

output "master_user_secret_arn" {
  description = "RDS-managed admin credential, for the DBA bootstrap only."
  value       = aws_rds_cluster.database.master_user_secret[0].secret_arn
}

output "log_group_name" {
  value = module.service_base.cloudwatch_log_group_name
}
