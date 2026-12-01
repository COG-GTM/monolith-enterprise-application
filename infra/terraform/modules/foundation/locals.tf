locals {
  name = "snowman-${var.environment}"

  # Network tags attached by Cloud Run Direct VPC egress; firewall rules key on them.
  runtime_tag   = "snowman-runtime"
  migration_tag = "snowman-migration"

  restricted_googleapis_cidr = "199.36.153.4/30"

  service_agents = {
    artifact_registry = "service-${var.project_number}@gcp-sa-artifactregistry.iam.gserviceaccount.com"
    secret_manager    = "service-${var.project_number}@gcp-sa-secretmanager.iam.gserviceaccount.com"
    cloud_sql         = "service-${var.project_number}@gcp-sa-cloud-sql.iam.gserviceaccount.com"
  }

  all_secret_ids = setunion(var.runtime_secret_ids, var.migration_secret_ids)

  dns_records = {
    for name, ip in {
      mysql         = var.cloudsql_private_ip
      activemq      = var.broker_private_ip
      client-system = var.client_system_private_ip
    } : name => ip if ip != null
  }
}
