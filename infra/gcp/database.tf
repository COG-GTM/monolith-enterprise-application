resource "google_sql_database_instance" "snowman" {
  name                = "snowman-mysql"
  database_version    = "MYSQL_8_0"
  region              = var.region
  deletion_protection = true

  lifecycle {
    ignore_changes = [settings[0].disk_size]
  }

  settings {
    tier                        = "db-custom-2-7680"
    edition                     = "ENTERPRISE"
    availability_type           = "REGIONAL"
    disk_size                   = 50
    disk_type                   = "PD_SSD"
    connector_enforcement       = var.require_cloud_sql_connector ? "REQUIRED" : "NOT_REQUIRED"
    deletion_protection_enabled = true

    ip_configuration {
      ipv4_enabled    = false
      private_network = google_compute_network.snowman.id
      ssl_mode        = "ENCRYPTED_ONLY"
    }

    database_flags {
      name  = "cloudsql_iam_authentication"
      value = "on"
    }

    backup_configuration {
      enabled                        = true
      binary_log_enabled             = true
      transaction_log_retention_days = 7
      location                       = var.region

      backup_retention_settings {
        retained_backups = 30
        retention_unit   = "COUNT"
      }
    }
  }

  depends_on = [
    google_project_service.foundation["sqladmin.googleapis.com"],
    google_service_networking_connection.private_services,
  ]
}

resource "google_sql_user" "runtime" {
  for_each = var.register_iam_db_users ? google_service_account.run : {}
  name     = each.value.email
  instance = google_sql_database_instance.snowman.name
  type     = "CLOUD_IAM_SERVICE_ACCOUNT"
}

locals {
  connector_jdbc_url = "jdbc:mysql:///snowman?cloudSqlInstance=${google_sql_database_instance.snowman.connection_name}&socketFactory=com.google.cloud.sql.mysql.SocketFactory&ipTypes=PRIVATE&enableIamAuth=true&sslMode=DISABLED&cloudSqlRefreshStrategy=lazy"
  jdbc_url           = "${local.connector_jdbc_url}&socketTimeout=30000"
  liquibase_jdbc_url = "${local.connector_jdbc_url}&socketTimeout=${var.liquibase_socket_timeout_ms}"
}
