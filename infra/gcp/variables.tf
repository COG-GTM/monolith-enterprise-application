variable "project_id" {
  description = "ID of the existing GCP project for this environment."
  type        = string
  nullable    = false

  validation {
    condition = var.project_id != null && (var.deployment_environment != "production" || (
      length(var.notification_channels) > 0 &&
      alltrue([for channel in var.notification_channels : try(trimspace(channel) != "", false)])
    ))
    error_message = "Set notification_channels to at least one non-empty on-call Cloud Monitoring channel for production."
  }
}

variable "deployment_environment" {
  description = "Environment for production cutover safeguards. Set staging or local only in the corresponding non-production project."
  type        = string
  default     = "production"
  nullable    = false

  validation {
    condition     = contains(["production", "staging", "local"], var.deployment_environment)
    error_message = "Set deployment_environment to production, staging, or local."
  }
}

variable "region" {
  description = "Region for the VPC subnets, artifacts, database, and Cloud Run workloads."
  type        = string
  default     = "us-central1"
}

variable "audit_log_exempted_members" {
  description = "Existing project IAM audit-log exemptions for the managed services, keyed by service and audit log type."
  type        = map(map(set(string)))
  default     = {}
  nullable    = false

  validation {
    condition = try(alltrue([
      for service, log_types in var.audit_log_exempted_members :
      contains(local.audit_log_services, service) &&
      alltrue([
        for log_type, members in log_types :
        contains(local.audit_log_types, log_type) &&
        alltrue([for member in members : trimspace(member) != ""])
      ])
    ]), false)
    error_message = "Use Secret Manager or Cloud SQL service names, ADMIN_READ/DATA_READ/DATA_WRITE log types, and non-empty IAM member strings."
  }
}

variable "manage_cloud_run_ingress_policy" {
  description = "Manage the project-wide run.allowedIngress organization policy. Enable only with approval from the project policy owner."
  type        = bool
  default     = false
  nullable    = false
}

variable "register_iam_db_users" {
  description = "Register both runtime service accounts as Cloud SQL IAM database users. Set false for a fresh DMS destination until promotion."
  type        = bool
  default     = true
  nullable    = false
}

variable "rollback_window_open" {
  description = "Keep true until the migration rollback window is formally closed, even before DC failback or reverse replication is configured."
  type        = bool
  default     = true
  nullable    = false
}

variable "cloud_sql_instance_name" {
  description = "Name of the active Cloud SQL instance managed by this foundation. Change it only as part of the reviewed return state handoff."
  type        = string
  default     = "snowman-mysql"
  nullable    = false

  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{0,97}$", var.cloud_sql_instance_name))
    error_message = "Use a Cloud SQL instance name of 1–98 lowercase letters, digits, and hyphens, starting with a letter."
  }
}

variable "cloud_sql_database_version" {
  description = "Cloud SQL MySQL version. Stay on the DC's MySQL 8.0 line until the rollback window is closed and DC failback and reverse replication are removed."
  type        = string
  default     = "MYSQL_8_0"
  nullable    = false

  validation {
    condition     = contains(["MYSQL_8_0", "MYSQL_8_4"], var.cloud_sql_database_version)
    error_message = "Set cloud_sql_database_version to MYSQL_8_0 or MYSQL_8_4."
  }

  validation {
    condition = var.cloud_sql_database_version == "MYSQL_8_0" || (
      !var.rollback_window_open &&
      var.dc_failback == null &&
      var.reverse_replication_host == null
    )
    error_message = "Cloud SQL must stay on MYSQL_8_0 while the rollback window is open or DC failback or reverse replication is configured."
  }
}

variable "deny_maintenance_period" {
  description = "Optional Cloud SQL maintenance blackout using UTC dates and time. Cover the cutover and rollback window."
  type = object({
    start_date = string
    end_date   = string
    time       = string
  })
  default = null

  validation {
    condition = var.deny_maintenance_period == null ? true : try(
      can(regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$", var.deny_maintenance_period.start_date)) &&
      can(regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$", var.deny_maintenance_period.end_date)) &&
      can(regex("^([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]$", var.deny_maintenance_period.time)) &&
      timecmp("${var.deny_maintenance_period.start_date}T00:00:00Z", "${var.deny_maintenance_period.end_date}T00:00:00Z") < 0 &&
      timecmp("${var.deny_maintenance_period.end_date}T00:00:00Z", timeadd("${var.deny_maintenance_period.start_date}T00:00:00Z", "2160h")) <= 0,
      false
    )
    error_message = "Use valid YYYY-MM-DD dates and an HH:MM:SS UTC time, with the end date after the start and no more than 90 days later."
  }
}

variable "require_cloud_sql_connector" {
  description = "Require Cloud SQL connectors. Disable only while the DC MySQL external replica needs a direct TLS connection during the failback window."
  type        = bool
  default     = true
  nullable    = false

  validation {
    condition     = var.require_cloud_sql_connector || (var.register_iam_db_users && var.reverse_replication_host != null)
    error_message = "Require Cloud SQL connectors unless a post-promotion DC reverse-replication account is configured."
  }

  validation {
    condition = var.require_cloud_sql_connector || try(
      var.reverse_replication_grants_verified.host == var.reverse_replication_host &&
      var.reverse_replication_grants_verified.password_version == var.reverse_replication_password_version,
      false
    )
    error_message = "Before disabling connector enforcement, record the DBA's verification of replication-only grants for the configured host and password version."
  }
}

variable "forced_failback_fence" {
  description = "Block Cloud Run API traffic and remove Cloud SQL access for the app and Liquibase service accounts during outage-forced failback or PITR."
  type        = bool
  default     = false
  nullable    = false
}

variable "cloud_sql_failback_fence" {
  description = "Remove Cloud SQL access for app and Liquibase during planned failback without enabling the forced API deny."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition     = !var.cloud_sql_failback_fence || !(var.pitr_cloud_run_only || var.pitr_healthy_dc)
    error_message = "Do not apply the Cloud SQL failback fence during PITR recovery."
  }

  validation {
    condition     = !var.cloud_sql_failback_fence || local.production_iap_probe_handoff_ready
    error_message = "Set iap_synthetic_probe_dns_handoff_verified before applying the production database fence when the signed-in IAP probe is configured."
  }

  validation {
    condition     = !var.cloud_sql_failback_fence || !var.reverse_replica_retired
    error_message = "Do not apply the Cloud SQL failback fence after retiring the reverse replica."
  }
}

variable "restore_workload_iam_under_forced_deny" {
  description = "Restore workload Cloud SQL IAM for a verified maintenance return while keeping the forced API deny active."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition     = !var.restore_workload_iam_under_forced_deny || (var.forced_failback_fence && !var.cloud_sql_failback_fence && var.maintenance_mode && !var.quartz_enabled)
    error_message = "Restore workload IAM under the forced deny only with the forced API fence active, the SQL-only fence cleared, and Cloud Run in maintenance with Quartz off."
  }
}

variable "return_api_read_only" {
  description = "Deny non-GET/HEAD requests and legacy project deletes on both Cloud Run API backends during a return from DC or Cloud SQL PITR."
  type        = bool
  default     = false
  nullable    = false
}

variable "cutover_api_read_only" {
  description = "Deny non-GET/HEAD requests and legacy project deletes on the primary Cloud Run API backend only during initial cutover canaries."
  type        = bool
  default     = false
  nullable    = false
}

variable "browser_writer_canary_members" {
  description = "Individual IAP users approved for the isolated final-hostname browser canary listener."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition     = alltrue([for member in var.browser_writer_canary_members : can(regex("^user:[^@[:space:]]+@[^@[:space:]]+$", member))])
    error_message = "Use only individually approved user: principals for browser writer canaries."
  }
}

variable "browser_writer_canary_enabled" {
  description = "Open the isolated final-hostname browser canary listener while the public API write fence remains active."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition = !var.browser_writer_canary_enabled || (
      length(var.browser_writer_canary_members) > 0 &&
      (var.cutover_api_read_only || var.return_api_read_only) &&
      !var.forced_failback_fence && !var.cloud_sql_failback_fence &&
      !var.maintenance_mode && var.return_tag_access == "disabled" &&
      !try(var.dc_failback.route_api, false) && !try(var.dc_failback.route_health, false)
    )
    error_message = "Enable the browser canary listener only with named users, writable Cloud Run serving both routes, private tag access disabled, and a public priority-10 fence without a forced or SQL fence."
  }
}

variable "browser_writer_canary_iap_audience" {
  description = "Numeric IAP JWT audience of the provisioned browser canary backend, added to the app before opening the listener."
  type        = string
  default     = null

  validation {
    condition = var.browser_writer_canary_iap_audience == null ? !var.browser_writer_canary_enabled : (
      length(var.browser_writer_canary_members) > 0 &&
      can(regex("^/projects/[0-9]+/global/backendServices/[0-9]+$", var.browser_writer_canary_iap_audience)) &&
      var.browser_writer_canary_iap_audience != var.iap_audience &&
      var.browser_writer_canary_iap_audience != var.predns_iap_audience
    )
    error_message = "Before opening the browser canary listener, set its distinct numeric IAP audience and configure its approved users."
  }
}

locals {
  api_cutover_controls_enabled = (
    var.cutover_reverse_replication_verified || var.cutover_api_read_only ||
    var.return_api_read_only || var.forced_failback_fence ||
    var.cloud_sql_failback_fence || try(var.dc_failback.route_api, false)
  )
}

variable "api_rate_limit" {
  description = "Optional Cloud Armor API throttle per source IP, sized from staging traffic. Null disables it."
  type = object({
    count        = number
    interval_sec = number
  })
  default = null

  validation {
    condition = var.api_rate_limit == null ? true : try(
      var.api_rate_limit.count >= 1 && var.api_rate_limit.count <= 1000000 &&
      floor(var.api_rate_limit.count) == var.api_rate_limit.count &&
      contains([10, 30, 60, 120, 180, 240, 300, 600, 900, 1200, 1800, 2700, 3600], var.api_rate_limit.interval_sec),
      false
    )
    error_message = "Set the API rate limit to a whole request count from 1 to 1000000 and a Cloud Armor interval of 10, 30, 60, 120, 180, 240, 300, 600, 900, 1200, 1800, 2700, or 3600 seconds."
  }

  validation {
    condition = var.api_rate_limit != null || !(
      local.api_cutover_controls_enabled ||
      (var.deployment_environment == "production" && var.reverse_replica_retired)
    )
    error_message = "Configure and verify the environment's API rate limit before attesting cutover readiness, applying a cutover, failback or return fence, routing the API to DC, or retiring reverse replication in production."
  }
}

variable "return_verification_image" {
  description = "A digest-pinned Python 3 image with trusted CA certificates for the optional in-VPC Cloud Run return verifier."
  type        = string
  default     = null

  validation {
    condition     = var.return_verification_image == null || can(regex("^[^[:space:]@]+@sha256:[0-9a-f]{64}$", var.return_verification_image))
    error_message = "The return verification image must be pinned by its sha256 digest."
  }
}

variable "return_tag_access" {
  description = "Temporary tag verification phase: disabled (normal public health), prepared (public invoker removed), or private (enable the run.app URL for internal verification only)."
  type        = string
  default     = "disabled"
  nullable    = false

  validation {
    condition     = contains(["disabled", "prepared", "private"], var.return_tag_access)
    error_message = "Set return_tag_access to disabled, prepared, or private."
  }

  validation {
    condition     = var.return_tag_access == "disabled" || var.return_verification_image != null
    error_message = "Configure the return verification image before opening tag access."
  }

  validation {
    condition     = var.return_tag_access == "disabled" || try(var.dc_failback.route_health, false)
    error_message = "Route public health to DC before preparing or enabling private return tag access."
  }
}

variable "return_verification_target" {
  description = "Temporary verifier inputs and single approved job invoker. Clear after checking the tagged revision."
  type = object({
    tag_url           = string
    service_url       = string
    expected_revision = string
    invoker_member    = string
  })
  default = null

  validation {
    condition = var.return_verification_target == null ? true : (
      var.return_tag_access == "private" &&
      can(regex("^https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.run\\.app$", var.return_verification_target.service_url)) &&
      try(var.return_verification_target.tag_url == "https://return-check---${trimprefix(var.return_verification_target.service_url, "https://")}", false) &&
      can(regex("^snowman-[a-z0-9]+(-[a-z0-9]+)*$", var.return_verification_target.expected_revision)) &&
      can(regex("^(user|serviceAccount):[^@[:space:]]+@[^@[:space:]]+$", var.return_verification_target.invoker_member))
    )
    error_message = "Set a verifier target only in private tag access, with the exact run.app origins, a Snowman revision, and one named user or service account."
  }

  validation {
    condition     = var.return_verification_target == null ? true : lower(var.return_verification_target.invoker_member) != local.return_verifier_member
    error_message = "Do not reuse the dedicated return verifier as the job operator."
  }
}

variable "reverse_replication_grants_verified" {
  description = "DBA attestation after revoking cloudsqlsuperuser and verifying replication-only grants. Clear after closing the direct replication window or before changing the account."
  type = object({
    host             = string
    password_version = number
  })
  default = null
}

variable "reverse_replication_host" {
  description = "Exact DC MySQL replica source IPv4 address as seen by Cloud SQL. Set only after DMS promotion or for a staging rehearsal; null disables the replication account and secret."
  type        = string
  default     = null

  validation {
    condition     = var.reverse_replication_host == null || can(cidrnetmask("${var.reverse_replication_host}/32"))
    error_message = "Set reverse_replication_host to a single IPv4 address without a wildcard or network mask."
  }
}

variable "reverse_replication_password_version" {
  description = "Increment to regenerate the reverse-replication password and update both the SQL account and Secret Manager in the same apply."
  type        = number
  default     = 1
  nullable    = false

  validation {
    condition     = var.reverse_replication_password_version > 0 && floor(var.reverse_replication_password_version) == var.reverse_replication_password_version
    error_message = "Set reverse_replication_password_version to a positive integer."
  }
}

variable "app_image" {
  description = "Optional digest-pinned Snowman image to use on service creation instead of the placeholder. CI owns image updates."
  type        = string
  default     = null

  validation {
    condition     = var.app_image == null || can(regex("^[^[:space:]@]+@sha256:[0-9a-f]{64}$", var.app_image))
    error_message = "The app image must be pinned by its sha256 digest; mutable tags are not allowed."
  }
}

variable "cloud_run_bootstrap_image" {
  description = "Digest-pinned placeholder used when a Cloud Run workload is created before CI publishes its image."
  type        = string
  default     = "us-docker.pkg.dev/cloudrun/container/hello@sha256:3507f639ad4691c681838df21d75ddc440eac855f0c3cb599b733a2fa2073e63"
  nullable    = false

  validation {
    condition     = can(regex("^[^[:space:]@]+@sha256:[0-9a-f]{64}$", var.cloud_run_bootstrap_image))
    error_message = "The Cloud Run bootstrap image must be pinned by its sha256 digest."
  }
}

variable "liquibase_image" {
  description = "Digest-pinned Liquibase image. Terraform manages it on the status job and uses it to seed the update job; the guarded executor owns subsequent update job image changes."
  type        = string
  default     = null

  validation {
    condition     = var.liquibase_image == null || can(regex("^[^[:space:]@]+@sha256:[0-9a-f]{64}$", var.liquibase_image))
    error_message = "The Liquibase image must be pinned by its sha256 digest; mutable tags are not allowed."
  }
}

variable "jms_broker_url" {
  description = "ActiveMQ broker URL without credentials. Required to deploy the Cloud Run service."
  type        = string
  default     = null
  sensitive   = true

  validation {
    condition = var.jms_broker_url == null ? true : (
      trimspace(var.jms_broker_url) != "" &&
      !strcontains(var.jms_broker_url, "@") &&
      length(regexall("(?i)[?&;]([a-z0-9_.-]*\\.)?(user(name)?|password)([=&#;),]|$)", var.jms_broker_url)) == 0 &&
      length(regexall("[?&;][^=&#;),]*%", var.jms_broker_url)) == 0
    )
    error_message = "Use a non-empty broker URL without userinfo, username or password parameters, or percent-encoded parameter names. Supply credentials through the broker secrets."
  }

  validation {
    condition = var.jms_broker_url == null ? true : (
      length(regexall("[?&]updateURIsURL(?:[=&)]|$)", var.jms_broker_url)) == 0 &&
      alltrue([
        for url in try(
          split(",", regex("^failover:\\(([^()]*)\\)(?:\\?[^[:space:]]*)?$", var.jms_broker_url)[0]),
          [var.jms_broker_url]
          ) : try(one([
            for endpoint in [regex(
              "^(?P<scheme>[a-z+]+)://(?P<host>\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9.-]+)(?::[0-9]+)?(?:[/?#][^,()[:space:]]*)?$",
              trimspace(url)
            )] :
            endpoint.scheme == "ssl" || (
              contains(["tcp", "nio", "nio+ssl", "http"], endpoint.scheme) &&
              (
                contains(["localhost", "localhost."], lower(endpoint.host)) ||
                try(cidrhost("${trim(endpoint.host, "[]")}/128", 0) == "::1", false) ||
                can(regex("^127\\.", cidrhost("${endpoint.host}/32", 0)))
              )
            )
        ]), false)
      ])
    )
    error_message = "Use lowercase broker URL schemes and ssl:// for each remote endpoint. Non-TLS transports are allowed only on loopback, and failover must use a fixed endpoint list."
  }

  validation {
    condition = var.jms_broker_url == null ? true : (
      !startswith(var.jms_broker_url, "failover:") || try(one([
        for options in [split("&", regex("^failover:\\([^()]*\\)\\?([^#]*)(?:#.*)?$", var.jms_broker_url)[0])] : (
          one([for option in options : option if split("=", option)[0] == "updateURIsSupported"]) == "updateURIsSupported=false" &&
          one([for option in options : option if split("=", option)[0] == "reconnectSupported"]) == "reconnectSupported=false" &&
          alltrue([
            for option in options : option == "rebalanceUpdateURIs=false"
            if split("=", option)[0] == "rebalanceUpdateURIs"
          ])
        )
      ]), false)
    )
    error_message = "Failover URLs must set updateURIsSupported=false and reconnectSupported=false once each in the outer query, and must omit rebalanceUpdateURIs or set it to false."
  }

  validation {
    condition = var.jms_broker_url == null ? true : alltrue([
      for option in regexall("(?i)[?&](?:nested\\.)?(?:(?:socket|transport)\\.)?verifyHostName=([^&#),]*)", var.jms_broker_url) :
      option[0] == "true"
    ])
    error_message = "Broker TLS hostname verification must stay enabled. Omit verifyHostName, socket.verifyHostName, and transport.verifyHostName options or set them to exactly true, including nested failover options."
  }
}

variable "broker_secret_versions" {
  description = "Numeric Secret Manager versions for a matching broker username and password, pinned together per revision."
  type = object({
    JMS_USERNAME = string
    JMS_PASSWORD = string
  })
  default = null

  validation {
    condition     = var.broker_secret_versions == null ? true : alltrue([for version in values(var.broker_secret_versions) : can(regex("^[1-9][0-9]*$", version))])
    error_message = "Pin both broker secrets to numeric versions; aliases such as latest are not supported."
  }
}

locals {
  client_system_uri_path_unit      = "(?:[-a-zA-Z0-9_.!~*'();/:@&=+$,]|%[0-9a-fA-F]{2}|[^\\x00-\\x9f\\p{Z}])"
  client_system_uri_query_fragment = "(?:${local.client_system_uri_path_unit}|[?\\[\\]])*"
}

variable "client_system_projects_url" {
  description = "Credential-free client-system projects URL template. Required to deploy the Cloud Run service."
  type        = string
  default     = null
  sensitive   = true

  validation {
    condition = var.client_system_projects_url == null ? true : (
      !can(regex("^[^:/?#]+://[^/?#]*@", var.client_system_projects_url)) &&
      alltrue([
        for parameter in regexall("[^&;]+", try(regex("^[^?#]*\\?([^#]*)", var.client_system_projects_url)[0], "")) :
        !strcontains(split("=", parameter)[0], "%") &&
        alltrue([
          for part in regexall("[^_.-]+", trimspace(split("=", parameter)[0])) :
          length(setintersection(
            concat([lower(part)], split(".", lower(replace(
              replace(part, "/([A-Z]+)([A-Z][a-z])/", "$1.$2"),
              "/([a-z0-9])([A-Z])/", "$1.$2"
            )))),
            ["token", "secret", "password", "passwd", "pwd", "apikey", "key", "auth", "credential", "signature", "sig", "user", "username"]
          )) == 0
        ])
      ])
    )
    error_message = "CLIENT_SYSTEM_PROJECTS_URL must not contain userinfo, credential query parameters, or percent-encoded parameter names."
  }

  validation {
    condition = var.client_system_projects_url == null ? true : (
      can(regex("^[^:/?#]+://[^/?#]*[/?][^#]*\\{clientId\\}", var.client_system_projects_url)) &&
      can(regex("^[^{}]*\\{clientId\\}[^{}]*$", var.client_system_projects_url)) &&
      try(one([
        for url in [regex(
          "^(?P<scheme>[Hh][Tt][Tt][Pp][Ss]?)://(?P<host>\\[[0-9a-fA-F:]+\\]|[a-zA-Z0-9.-]+)(?::(?P<port>[0-9]*))?(?:/${local.client_system_uri_path_unit}*)?(?:[?]${local.client_system_uri_query_fragment})?(?:#${local.client_system_uri_query_fragment})?$",
          replace(var.client_system_projects_url, "{clientId}", "1")
          )] : (
          tonumber(coalesce(url.port, "0")) <= 65535 &&
          (lower(url.scheme) == "https" ? (
            can(cidrhost("${trim(url.host, "[]")}/128", 0)) ||
            can(cidrhost("${url.host}/32", 0)) ||
            can(regex("^([a-z0-9][a-z0-9-]*[a-z0-9]\\.|[a-z0-9]\\.)*([a-z][a-z0-9-]*[a-z0-9]|[a-z])\\.?$|^[a-z0-9]([a-z0-9-]*[a-z0-9])?\\.?$", lower(url.host)))
            ) : (
            contains(["localhost", "localhost."], lower(url.host)) ||
            try(cidrhost("${trim(url.host, "[]")}/128", 0) == "::1", false) ||
            can(regex("^127\\.", cidrhost("${url.host}/32", 0)))
          ))
        )
      ]), false)
    )
    error_message = "CLIENT_SYSTEM_PROJECTS_URL must be an absolute HTTPS URL or an HTTP URL on loopback, with a valid port and exactly one literal {clientId} in its path or query and no other braces. Percent-encode characters not allowed in their URI component, using two hexadecimal digits per escape."
  }
}

variable "iap_audience" {
  description = "IAP assertion audience for the Cloud Run API backend. Required to deploy the Cloud Run service."
  type        = string
  default     = null

  validation {
    condition     = var.iap_audience == null || can(regex("^/projects/[0-9]+/global/backendServices/[0-9]+$", var.iap_audience))
    error_message = "iap_audience must be /projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID with numeric IDs."
  }
}

locals {
  write_origin_trim = "/^[\\x00-\\x20]+|[\\x00-\\x20]+$/"
  allowed_write_origins = [
    for origin in var.allowed_write_origins : try(replace(origin, local.write_origin_trim, ""), "")
  ]
  write_origin_ipv4 = "[0-9]+(?:\\.[0-9]+){3}"
  write_origin_dns  = "[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"
}

variable "allowed_write_origins" {
  description = "Additional exact HTTPS origins for IAP writes carrying Origin or Referer, used only when Sec-Fetch-Site is absent. With Sec-Fetch-Site set to same-site or cross-site, the app returns HTTP 403 even for allowlisted origins."
  type        = list(string)
  default     = []
  nullable    = false

  validation {
    condition = alltrue([
      for origin in var.allowed_write_origins : try(one([
        for parsed in [regex(
          "^[Hh][Tt][Tt][Pp][Ss]://(?:(?P<host>[A-Za-z0-9.-]+)|\\[(?P<ipv6>[0-9A-Fa-f:.]+)(?:%[A-Za-z0-9_.]+)?\\])(?::(?P<port>[0-9]*))?$",
          replace(origin, local.write_origin_trim, "")
          )] : (
          tonumber(coalesce(parsed.port, "443")) >= 1 &&
          tonumber(coalesce(parsed.port, "443")) <= 65535 &&
          (parsed.host != null ? (
            can(regex("^(?:${local.write_origin_dns}\\.)*[a-z](?:[a-z0-9-]*[a-z0-9])?\\.?$|^${local.write_origin_dns}\\.?$", lower(parsed.host))) ||
            (can(regex("^${local.write_origin_ipv4}$", parsed.host)) && alltrue([
              for part in split(".", parsed.host) : try(tonumber(part) <= 255, false)
            ]))
            ) : (
            strcontains(parsed.ipv6, ":") &&
            can(cidrhost("${replace(parsed.ipv6, "/:${local.write_origin_ipv4}$/", ":0:0")}/128", 0)) &&
            (!strcontains(parsed.ipv6, ".") ? true : alltrue([
              for part in split(".", regex("${local.write_origin_ipv4}$", parsed.ipv6)) : tonumber(part) <= 255
            ]))
          ))
        )
      ]), false)
    ])
    error_message = "Set allowed_write_origins to exact HTTPS origins (https://host or https://host:port with port 1–65535), without userinfo, paths, queries, or fragments."
  }
}

variable "domain" {
  description = "Public DNS hostname for the HTTPS load balancer's Google-managed certificate."
  type        = string
}

variable "primary_cutover_certificate_name" {
  description = "Optional name of a pre-created global Compute SSL certificate in this project, issued only for the primary hostname."
  type        = string
  default     = null

  validation {
    condition     = var.primary_cutover_certificate_name == null ? true : can(regex("^[a-z]([a-z0-9-]{0,61}[a-z0-9])?$", var.primary_cutover_certificate_name))
    error_message = "Use a valid global Compute SSL certificate name."
  }
}

variable "notification_channels" {
  description = "Cloud Monitoring notification channel resource names for Snowman uptime, API backend 5xx, Liquibase job, SLO burn-rate, latency, Pub/Sub dual publish, and optional signed-in probe alerts."
  type        = list(string)
  default     = []
  nullable    = false
}

variable "app_backend_5xx_ratio_threshold" {
  description = "Fraction of API backend requests returning 5xx above which the alert can fire (0.05 is 5%)."
  type        = number
  default     = 0.05
  nullable    = false

  validation {
    condition     = var.app_backend_5xx_ratio_threshold > 0 && var.app_backend_5xx_ratio_threshold < 1
    error_message = "The API backend 5xx ratio threshold must be greater than 0 and less than 1."
  }
}

variable "app_backend_5xx_duration_seconds" {
  description = "Seconds the API backend 5xx ratio must stay above the threshold before the alert fires."
  type        = number
  default     = 300
  nullable    = false

  validation {
    condition = (
      var.app_backend_5xx_duration_seconds >= 60 &&
      var.app_backend_5xx_duration_seconds % 60 == 0 &&
      var.app_backend_5xx_duration_seconds + local.app_backend_5xx_alignment_seconds <= 25 * 60 * 60
    )
    error_message = "The API backend 5xx alert duration must be a positive multiple of 60 seconds, and the duration plus the alignment period cannot exceed 25 hours."
  }
}

variable "additional_certificate_domains" {
  description = "Extra hostnames to keep attached to the HTTPS proxy while preparing or draining a hostname cutover."
  type        = set(string)
  default     = []
}

variable "predns_hostname" {
  description = "Optional dedicated HTTPS hostname for the isolated pre-DNS Cloud Run IAP backend."
  type        = string
  default     = null

  validation {
    condition = var.predns_hostname == null ? true : (
      length(var.predns_hostname) <= 253 &&
      can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$", lower(var.predns_hostname))) &&
      !contains([for domain in concat(
        [var.domain],
        tolist(var.additional_certificate_domains),
        tolist(var.detached_certificate_domains),
        try(var.dc_failback.verification_domain, null)[*]
      ) : lower(domain)], lower(var.predns_hostname))
    )
    error_message = "Set predns_hostname to a distinct DNS hostname, not the primary, retained, detached, or DC verification hostname."
  }
}

variable "predns_iap_access_members" {
  description = "Approved programmatic pre-DNS read-probe principals only; never include ordinary readers or inherit iap_access_members."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition = (
      (var.predns_hostname == null ? length(var.predns_iap_access_members) == 0 : length(var.predns_iap_access_members) > 0) &&
      alltrue([for member in var.predns_iap_access_members : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$|^serviceAccount:[^@[:space:]]+@[a-z0-9.-]+\\.gserviceaccount\\.com$", member))])
    )
    error_message = "Set explicit user:, group:, or serviceAccount: read-probe principals only when the pre-DNS hostname is enabled."
  }

  validation {
    condition     = !contains([for member in var.predns_iap_access_members : lower(member)], local.return_verifier_member)
    error_message = "Do not grant the dedicated return verifier pre-DNS access."
  }
}

variable "predns_read_probe_paths" {
  description = "Exact /client/{id} and /user/{id} fixture paths permitted by pre-DNS IAP."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition = (
      (var.predns_hostname == null || length(var.predns_read_probe_paths) > 0) &&
      alltrue([for path in var.predns_read_probe_paths : can(regex("^/(client|user)/[0-9]+$", path))])
    )
    error_message = "An enabled pre-DNS hostname requires exact numeric /client/{id} or /user/{id} probe paths."
  }
}

variable "predns_iap_audience" {
  description = "IAP JWT audience of the pre-DNS backend, used in addition to the main Cloud Run IAP audience."
  type        = string
  default     = null

  validation {
    condition = var.predns_hostname == null ? var.predns_iap_audience == null : (
      can(regex("^/projects/[0-9]+/global/backendServices/[0-9]+$", var.predns_iap_audience)) &&
      var.predns_iap_audience != var.iap_audience
    )
    error_message = "The pre-DNS hostname requires its own numeric IAP backend audience, distinct from the main API audience. Omit it when pre-DNS is disabled."
  }
}

variable "detached_certificate_domains" {
  description = "Keep drained hostname certificates during the apply that detaches them from the HTTPS proxy. Remove them in a later apply."
  type        = set(string)
  default     = []
}

variable "iap_admin_subjects" {
  description = "Verified IAP sub claims explicitly approved for Snowman application admin privileges."
  type        = list(string)
  default     = []
  nullable    = false

  validation {
    condition     = alltrue([for subject in var.iap_admin_subjects : can(regex("^[^,[:space:]]+$", subject))])
    error_message = "Each IAP admin subject must be nonempty and contain neither whitespace nor commas."
  }
}

variable "iap_access_members" {
  description = "Approved Google Workspace users or groups and service accounts, including production writer identities, allowed on the primary Snowman IAP backend and the DC API backend when configured."
  type        = set(string)

  validation {
    condition     = length(var.iap_access_members) > 0 && alltrue([for member in var.iap_access_members : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$|^serviceAccount:[^@[:space:]]+@[a-z0-9.-]+\\.gserviceaccount\\.com$", member))])
    error_message = "At least one IAP principal is required; use user:, group:, or serviceAccount: followed by the corresponding email address."
  }

  validation {
    condition     = !contains([for member in var.iap_access_members : lower(member)], local.return_verifier_member)
    error_message = "Do not grant the dedicated return verifier main API IAP access."
  }
}

variable "iap_synthetic_probe_service_account_email" {
  description = "Existing dedicated service account email in this project used by the authenticated synthetic probe on the main API and optional DC verification backends."
  type        = string
  default     = null

  validation {
    condition     = var.iap_synthetic_probe_service_account_email == null || can(regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]@[a-z][a-z0-9-]{4,28}[a-z0-9]\\.iam\\.gserviceaccount\\.com$", var.iap_synthetic_probe_service_account_email))
    error_message = "Set iap_synthetic_probe_service_account_email to a user-managed Google service account email, without an IAM member prefix."
  }

  validation {
    condition     = var.iap_synthetic_probe_service_account_email == null ? true : endswith(var.iap_synthetic_probe_service_account_email, "@${var.project_id}.iam.gserviceaccount.com")
    error_message = "The synthetic probe service account must belong to project_id."
  }

  validation {
    condition = var.iap_synthetic_probe_service_account_email == null ? true : !contains(
      [for member in setunion(var.iap_access_members, var.predns_iap_access_members) : lower(member)],
      "serviceaccount:${lower(var.iap_synthetic_probe_service_account_email)}"
    )
    error_message = "Keep the synthetic probe out of the primary and pre-DNS caller lists; Terraform grants it access separately."
  }

  validation {
    condition     = try(var.dc_failback.verification_domain, null) == null || var.iap_synthetic_probe_service_account_email != null
    error_message = "Set iap_synthetic_probe_service_account_email when enabling the DC verification hostname."
  }

  validation {
    condition     = var.iap_synthetic_probe_service_account_email == null ? true : lower(var.iap_synthetic_probe_service_account_email) != local.return_verifier_email
    error_message = "Do not reuse the dedicated return verifier as the synthetic probe."
  }

  validation {
    condition = var.iap_synthetic_probe_service_account_email == null ? true : !contains(concat(
      [for workload in keys(local.workload_service_accounts) : "snowman-${workload}@${var.project_id}.iam.gserviceaccount.com"],
      var.ci_deploy_service_account_email[*]
    ), var.iap_synthetic_probe_service_account_email)
    error_message = "Use a dedicated synthetic probe service account, not a Snowman workload or CI deploy service account."
  }

  validation {
    condition = var.iap_synthetic_probe_service_account_email == null ? true : !contains(
      [for member in setunion(var.liquibase_executor_impersonators, toset([
        "serviceAccount:${local.liquibase_executor_account_id}@${var.project_id}.iam.gserviceaccount.com",
        coalesce(var.liquibase_status_operator_member, "-"),
      ])) : try(lower(member), "")],
      "serviceaccount:${var.iap_synthetic_probe_service_account_email}"
    )
    error_message = "Do not reuse the Liquibase executor, an executor impersonator, or a status operator service account as the synthetic probe."
  }
}

variable "iap_synthetic_probe_paging_enabled" {
  description = "Attach notification channels to the main signed-in IAP probe policy. Defaults off; enable after a passing probe on the normal serving API (and DNS handoff in production), or during the staging paging drill."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition = var.deployment_environment != "production" || length(local.iap_probe) == 0 || !(var.iap_synthetic_probe_dns_handoff_verified || local.iap_probe_post_handoff) || (
      var.iap_synthetic_probe_paging_enabled && length(var.notification_channels) > 0 &&
      alltrue([for channel in var.notification_channels : try(trimspace(channel) != "", false)])
    )
    error_message = "Enable paging with non-empty on-call channels for the production signed-in IAP probe after DNS handoff and during failback, return, or recovery."
  }

  validation {
    condition     = !var.iap_synthetic_probe_bootstrap || !var.iap_synthetic_probe_paging_enabled
    error_message = "Leave probe paging disabled during first-probe bootstrap."
  }
}

variable "iap_synthetic_probe_dns_handoff_verified" {
  description = "Attest that primary DNS points to the IAP load balancer and the signed-in probe passes. Persist true in production tfvars after first cutover, including during DC failback and return."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition     = var.deployment_environment != "production" || length(local.iap_probe) == 0 || !local.iap_probe_post_handoff || var.iap_synthetic_probe_dns_handoff_verified
    error_message = "Keep the signed-in IAP probe DNS handoff attestation true in production tfvars when routing the API to DC, returning it to Cloud Run, or after closing the rollback window outside first-probe bootstrap."
  }

  validation {
    condition     = !var.iap_synthetic_probe_bootstrap || !var.iap_synthetic_probe_dns_handoff_verified
    error_message = "Clear first-probe bootstrap when attesting to a passing probe."
  }
}

variable "iap_synthetic_probe_bootstrap" {
  description = "Temporarily allow first deployment of an unattested, non-paging production probe after the rollback window has closed. Clear after the first passing result."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition = !var.iap_synthetic_probe_bootstrap || (
      var.deployment_environment == "production" && !var.rollback_window_open && length(local.iap_probe) > 0 &&
      !local.iap_probe_dc_transition && !var.forced_failback_fence &&
      (!var.return_api_read_only || local.iap_probe_retired_pitr_fence)
    )
    error_message = "Use first-probe bootstrap only for a configured production probe after the rollback window closes, with no active transition fences except the post-retirement PITR write deny."
  }
}

locals {
  production_iap_probe_handoff_ready = var.deployment_environment != "production" || length(local.iap_probe) == 0 || var.iap_synthetic_probe_dns_handoff_verified

  iap_probe_retired_pitr_fence = !var.rollback_window_open && var.reverse_replica_retired && var.return_api_read_only
  iap_probe_dc_transition = try(var.dc_failback.route_api, false) || (
    var.return_api_read_only && !var.pitr_cloud_run_only && !var.pitr_healthy_dc && !local.iap_probe_retired_pitr_fence
  )
  iap_probe_post_handoff = local.iap_probe_dc_transition || (!var.rollback_window_open && !var.iap_synthetic_probe_bootstrap && !local.iap_probe_retired_pitr_fence)
}

variable "manage_app_iap_settings" {
  description = "Explicitly take full ownership of the main API backend's IAP settings when a programmatic OAuth client is configured."
  type        = bool
  default     = false
  nullable    = false
}

variable "iap_programmatic_client_id" {
  description = "Pre-created Google OAuth client ID for programmatic IAP access to the main API and optional DC verification backends."
  type        = string
  default     = null

  validation {
    condition     = var.iap_programmatic_client_id == null || can(regex("^[a-z0-9-]+\\.apps\\.googleusercontent\\.com$", var.iap_programmatic_client_id))
    error_message = "The IAP programmatic client ID must be a Google OAuth client ID ending in .apps.googleusercontent.com."
  }

  validation {
    condition     = var.iap_programmatic_client_id == null || var.manage_app_iap_settings
    error_message = "Set manage_app_iap_settings to true only after reviewing the existing backend settings and accepting full Terraform ownership."
  }

  validation {
    condition     = var.iap_programmatic_client_id == null || try(var.dc_failback.verification_domain, null) == null || var.manage_dc_iap_settings
    error_message = "Set manage_dc_iap_settings to true only after reviewing the DC verification backend settings and accepting full Terraform ownership."
  }

  validation {
    condition     = var.iap_programmatic_client_id != null || (try(var.dc_failback.verification_domain, null) == null && var.iap_synthetic_probe_service_account_email == null)
    error_message = "Set iap_programmatic_client_id for the synthetic probe or DC verification hostname."
  }
}

variable "subnet_cidrs" {
  description = "Subnet ranges for Direct VPC egress, which must not overlap DC routes."
  type = object({
    app       = string
    liquibase = string
  })
  default = {
    app       = "10.72.0.0/24"
    liquibase = "10.72.1.0/24"
  }

  validation {
    condition = alltrue([
      for cidr in values(var.subnet_cidrs) : try(
        can(cidrnetmask(cidr)) && tonumber(split("/", cidr)[1]) <= 26 && anytrue([
          for supported in ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "240.0.0.0/4"] :
          tonumber(split("/", cidr)[1]) >= tonumber(split("/", supported)[1]) &&
          cidrhost("${cidrhost(cidr, 0)}/${split("/", supported)[1]}", 0) == cidrhost(supported, 0)
        ]),
        false
      )
    ])
    error_message = "Each workload subnet must be an IPv4 CIDR of /26 or larger within an RFC 1918, RFC 6598, or Class E range supported by Cloud Run Direct VPC egress."
  }
}

variable "private_services_range" {
  description = "Optional IPv4 block for private services access. If unset, Google allocates a /16."
  type = object({
    address       = string
    prefix_length = number
  })
  default = null

  validation {
    condition = var.private_services_range == null ? true : try(
      var.private_services_range.prefix_length > 0 &&
      var.private_services_range.prefix_length <= 24 &&
      can(cidrnetmask("${var.private_services_range.address}/${var.private_services_range.prefix_length}")) &&
      var.private_services_range.address == cidrhost("${var.private_services_range.address}/${var.private_services_range.prefix_length}", 0),
      false
    )
    error_message = "Set private_services_range to an IPv4 network address with a prefix length from /1 through /24."
  }

  validation {
    condition = var.private_services_range == null ? true : alltrue([
      for cidr in concat(tolist(var.dc_vpn.route_cidrs), values(var.subnet_cidrs)) : try(
        cidrhost("${cidrhost(cidr, 0)}/${var.private_services_range.prefix_length}", 0) != var.private_services_range.address &&
        cidrhost("${var.private_services_range.address}/${split("/", cidr)[1]}", 0) != cidrhost(cidr, 0),
        true
      )
    ])
    error_message = "The private services range must not overlap DC routes in dc_vpn.route_cidrs or workload subnets in subnet_cidrs."
  }
}

variable "dc_vpn" {
  description = "Two DC gateway IPv4 addresses, paired link-local BGP /30 networks, both ASNs, the exact DC service prefixes to accept, and the verified DC ActiveMQ Classic broker release."
  nullable    = false
  type = object({
    gateway_ips    = tuple([string, string])
    bgp_cidrs      = tuple([string, string])
    peer_asn       = number
    router_asn     = optional(number, 64514)
    route_cidrs    = set(string)
    broker_version = string
  })

  validation {
    condition = try(one([
      for parts in [regex("^([56])\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$", var.dc_vpn.broker_version)] : (
        parts[0] == "5" ? (
          tonumber(parts[1]) > 19 || (parts[1] == "19" && tonumber(parts[2]) >= 11)
          ) : (
          tonumber(parts[1]) > 3 || (parts[1] == "3" && tonumber(parts[2]) >= 2)
        )
      )
    ]), false)
    error_message = "Set dc_vpn.broker_version to a final ActiveMQ Classic release at least 5.19.11 in 5.x or 6.3.2 in 6.x, including the fix for CVE-2026-74761."
  }

  validation {
    condition = (
      length(distinct(var.dc_vpn.gateway_ips)) == 2 &&
      alltrue([for ip in var.dc_vpn.gateway_ips : can(cidrnetmask("${ip}/32"))]) &&
      length(distinct(var.dc_vpn.bgp_cidrs)) == 2 &&
      alltrue([for cidr in var.dc_vpn.bgp_cidrs : can(regex("^169\\.254\\.[0-9]+\\.[0-9]+/30$", cidr)) && try(split("/", cidr)[0] == cidrhost(cidr, 0), false)]) &&
      var.dc_vpn.peer_asn != var.dc_vpn.router_asn
    )
    error_message = "Use two distinct DC IPv4 addresses, two distinct canonical 169.254.x.y/30 BGP ranges, and a peer ASN different from the GCP Cloud Router ASN."
  }

  validation {
    condition = length(var.dc_vpn.route_cidrs) > 0 && alltrue([
      for cidr in var.dc_vpn.route_cidrs : can(cidrnetmask(cidr)) && cidr != "0.0.0.0/0" && try(split("/", cidr)[0] == cidrhost(cidr, 0), false)
    ])
    error_message = "Supply explicit canonical IPv4 prefixes covering DC MySQL, ActiveMQ and client-system; the default route is not allowed."
  }

  validation {
    condition = alltrue(flatten([
      for route in var.dc_vpn.route_cidrs : [
        for subnet in values(var.subnet_cidrs) : try(
          tonumber(split("/", route)[1]) < tonumber(split("/", subnet)[1]) ||
          cidrhost("${cidrhost(route, 0)}/${split("/", subnet)[1]}", 0) != cidrhost(subnet, 0),
          true
        )
      ]
    ]))
    error_message = "DC VPN routes must not equal or fall inside a workload subnet."
  }
}

variable "dc_failback" {
  description = "Optional private DC app endpoint for failback. Set route_health after DC verification, then route_api after confirming public health reaches DC. Set verification_domain to provision the IAP-protected DC backend."
  type = object({
    ip_address              = string
    port                    = number
    tls_port                = optional(number, 443)
    zone                    = string
    route_health            = optional(bool, false)
    route_api               = optional(bool, false)
    api_read_only           = optional(bool, false)
    write_canary_verified   = optional(bool, false)
    verification_domain     = optional(string)
    configured_iap_audience = optional(string)
  })
  default = null

  validation {
    condition = !var.pitr_cloud_run_only || (
      !try(var.dc_failback.route_health, false) && !try(var.dc_failback.route_api, false)
    )
    error_message = "Keep public health and API on Cloud Run during Cloud Run-only PITR recovery."
  }

  validation {
    condition     = !try(var.dc_failback.route_api, false) || try(var.dc_failback.verification_domain, null) != null
    error_message = "Set a verification domain for authenticated backend TLS before routing API traffic to DC."
  }

  validation {
    condition = try(var.dc_failback.route_api, false) ? (
      var.dc_failback.api_read_only != var.dc_failback.write_canary_verified
    ) : !try(var.dc_failback.write_canary_verified, false)
    error_message = "Route the DC API read-only until the write canary and cleanup pass. Set write_canary_verified only when lifting the DC write deny."
  }

  validation {
    condition = var.dc_failback == null ? true : (
      can(cidrnetmask("${var.dc_failback.ip_address}/32")) &&
      var.dc_failback.port >= 1 && var.dc_failback.port <= 65535 &&
      floor(var.dc_failback.port) == var.dc_failback.port &&
      var.dc_failback.tls_port >= 1 && var.dc_failback.tls_port <= 65535 &&
      floor(var.dc_failback.tls_port) == var.dc_failback.tls_port &&
      startswith(var.dc_failback.zone, "${var.region}-")
    )
    error_message = "The DC endpoint needs an IPv4 address, valid HTTP and TLS TCP ports, and a NEG zone in the selected region."
  }

  validation {
    condition = try(var.dc_failback.verification_domain, null) == null ? true : (
      can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$", lower(var.dc_failback.verification_domain))) &&
      length(var.dc_failback.verification_domain) <= 253 &&
      lower(var.dc_failback.verification_domain) != lower(var.domain) &&
      !contains([for domain in var.additional_certificate_domains : lower(domain)], lower(var.dc_failback.verification_domain))
    )
    error_message = "The DC verification domain must be a DNS hostname distinct from the primary and retained API hostnames."
  }

  validation {
    condition = try(var.dc_failback.configured_iap_audience, null) == null ? true : (
      try(var.dc_failback.verification_domain, null) != null &&
      alltrue([
        for audience in split(",", var.dc_failback.configured_iap_audience) :
        can(regex("^/projects/[0-9]+/global/backendServices/[0-9]+$", audience))
      ])
    )
    error_message = "A configured DC IAP audience requires a verification hostname and each audience must be a numeric global backend audience path."
  }
}

variable "dc_writer_replacement" {
  description = "Temporary DC IAP hostname for pre-cutover writer replacements or a single failback write canary."
  type = object({
    hostname        = string
    iap_members     = set(string)
    failback_canary = optional(bool, false)
  })
  default = null

  validation {
    condition = var.dc_writer_replacement == null ? true : try(
      length(var.dc_writer_replacement.hostname) <= 253 &&
      can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$", lower(var.dc_writer_replacement.hostname))) &&
      !contains([for domain in concat(
        [var.domain],
        tolist(var.additional_certificate_domains),
        tolist(var.detached_certificate_domains),
        var.predns_hostname[*],
        try(var.dc_failback.verification_domain, null)[*]
      ) : lower(domain)], lower(var.dc_writer_replacement.hostname)), false
    )
    error_message = "Use a distinct DNS hostname for DC writer replacements, with DC verification configured."
  }

  validation {
    condition = var.dc_writer_replacement == null ? true : try(
      length(var.dc_writer_replacement.iap_members) > 0 &&
      alltrue([
        for member in var.dc_writer_replacement.iap_members :
        can(regex("^user:[^@[:space:]]+@[^@[:space:]]+$|^serviceAccount:[^@[:space:]]+@[a-z0-9.-]+\\.gserviceaccount\\.com$", member)) &&
        !contains([local.return_verifier_member, "serviceaccount:${lower(coalesce(var.iap_synthetic_probe_service_account_email, "-"))}"], lower(member))
      ]), false
    )
    error_message = "Set explicit user or service account principals from the writer inventory, excluding the verifier and synthetic probe."
  }

  validation {
    condition = !try(var.dc_writer_replacement.failback_canary, false) || try(
      length(var.dc_writer_replacement.iap_members) == 1 && var.dc_failback.api_read_only &&
      var.rollback_window_open && !var.reverse_replica_retired && !var.pitr_cloud_run_only, false
    )
    error_message = "Use a single dedicated IAP principal for the DC failback canary and keep the DC API read-only."
  }

  validation {
    condition = var.dc_writer_replacement == null ? true : try(
      var.dc_failback.verification_domain != null && var.iap_programmatic_client_id != null &&
      var.manage_dc_iap_settings && (var.dc_writer_replacement.failback_canary || (
        var.maintenance_mode && !var.pitr_cloud_run_only &&
        !var.cutover_reverse_replication_verified && !var.reverse_replica_retired &&
        !var.return_api_read_only && !var.cloud_sql_failback_fence && !var.forced_failback_fence &&
        !var.dc_failback.route_api && !var.dc_failback.route_health
      )), false
    )
    error_message = "Configure DC verification and programmatic IAP. Outside the failback canary, use the DC writer replacement only during pre-cutover Cloud Run maintenance."
  }
}

variable "manage_dc_iap_settings" {
  description = "Explicitly take full ownership of the DC verification backend's IAP settings when a programmatic OAuth client is configured."
  type        = bool
  default     = false
  nullable    = false
}

variable "dc_verification_iap_members" {
  description = "Migration operators and verification service accounts authorized for the DC verification backend."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition = (
      (try(var.dc_failback.verification_domain, null) == null || length(var.dc_verification_iap_members) > 0) &&
      alltrue([for member in var.dc_verification_iap_members : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$|^serviceAccount:[^@[:space:]]+@[a-z0-9.-]+\\.gserviceaccount\\.com$", member))])
    )
    error_message = "Set at least one migration principal with a user:, group:, or serviceAccount: email when enabling the DC verification hostname."
  }

  validation {
    condition     = var.iap_synthetic_probe_service_account_email == null ? true : !contains(var.dc_verification_iap_members, "serviceAccount:${var.iap_synthetic_probe_service_account_email}")
    error_message = "Do not also include the synthetic probe service account in dc_verification_iap_members; Terraform grants it access separately."
  }

  validation {
    condition     = !contains([for member in var.dc_verification_iap_members : lower(member)], local.return_verifier_member)
    error_message = "Do not grant the dedicated return verifier DC verification operator access."
  }
}

variable "dc_verification_reader_iap_members" {
  description = "Temporary IAP principals for migrated direct readers on the read-only DC verification backend."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition = alltrue([
      for member in var.dc_verification_reader_iap_members : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$|^serviceAccount:[^@[:space:]]+@[a-z0-9.-]+\\.gserviceaccount\\.com$", member))
    ])
    error_message = "Use user:, group:, or serviceAccount: emails for DC verification readers."
  }

  validation {
    condition     = length(var.dc_verification_reader_iap_members) == 0 || try(var.dc_failback.verification_domain, null) != null
    error_message = "DC verification readers require a verification hostname."
  }

  validation {
    condition = (
      length(setintersection(var.dc_verification_reader_iap_members, var.dc_verification_iap_members)) == 0 &&
      (var.iap_synthetic_probe_service_account_email == null ? true : !contains(var.dc_verification_reader_iap_members, "serviceAccount:${var.iap_synthetic_probe_service_account_email}"))
    )
    error_message = "Do not include migration operators or the synthetic probe in the temporary DC verification reader grants."
  }

  validation {
    condition     = !contains([for member in var.dc_verification_reader_iap_members : lower(member)], local.return_verifier_member)
    error_message = "Do not grant the dedicated return verifier DC verification reader access."
  }
}

variable "dc_vpn_shared_secrets" {
  description = "IKEv2 preshared keys for tunnels 0 and 1, injected at plan/apply time and never persisted to Terraform state."
  type        = tuple([string, string])
  sensitive   = true
  ephemeral   = true
}

variable "dc_vpn_secret_versions" {
  description = "Write-only key revision for each tunnel. Increment one at a time to rotate while the other tunnel remains available."
  type        = tuple([number, number])
  default     = [1, 1]
}

variable "app_max_instances" {
  description = "Maximum app instances per revision. Increase only once the shipped image uses clustered Quartz JDBC JobStore and has disabled the per-instance client cache."
  type        = number
  default     = 1

  validation {
    condition     = var.app_max_instances >= 1 && floor(var.app_max_instances) == var.app_max_instances
    error_message = "The app instance cap must be a positive integer."
  }
}

variable "quartz_enabled" {
  description = "Whether to start Quartz on the Snowman Cloud Run revision. Disable it during DC failback."
  type        = bool
  default     = false
  nullable    = false
}

variable "maintenance_mode" {
  description = "Whether to serve only health checks and drain the Snowman Cloud Run API during cutover or failback."
  type        = bool
  default     = true
  nullable    = false
  validation {
    condition     = var.cutover_reverse_replication_verified || var.reverse_replica_retired || var.pitr_cloud_run_only || (var.maintenance_mode && !var.quartz_enabled)
    error_message = "Keep Cloud Run in maintenance with Quartz disabled until reverse replication and Quartz shutdown are verified, unless using Cloud Run-only PITR recovery or the reverse replica is retired."
  }
}

variable "pitr_cloud_run_only" {
  description = "Allow GCP-only recovery during the rollback window when DC cannot serve health. Keep DC unavailable for failback until reverse replication is rebuilt and re-attested."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition     = !var.pitr_cloud_run_only || var.rollback_window_open
    error_message = "Use Cloud Run-only PITR only during the open rollback window."
  }
}

variable "pitr_healthy_dc" {
  description = "Identify rollback-window PITR with healthy DC through recovery canary verification, including while the shared Cloud Run write fence is temporarily lifted."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition = !var.pitr_healthy_dc || (
      var.rollback_window_open && !var.pitr_cloud_run_only &&
      try(var.dc_failback.verification_domain != null && !var.dc_failback.route_api, false)
    )
    error_message = "Use healthy-DC PITR only during the open rollback window with a DC verification hostname and no DC API routing."
  }
}

variable "cutover_reverse_replication_verified" {
  description = "Attest that reverse replication to DC was verified, the DC scheduler stopped, and the active primary had no Quartz check-ins newer than 22.5 seconds. Reset before adopting another instance."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition = var.cutover_reverse_replication_verified ? (
      var.cutover_reverse_replication_instance_name == var.cloud_sql_instance_name
    ) : var.cutover_reverse_replication_instance_name == null
    error_message = "An active reverse-replication attestation must name the active Cloud SQL instance. Clear both attestation inputs before adopting a new instance."
  }
}

variable "cutover_reverse_replication_instance_name" {
  description = "Cloud SQL instance name covered by the active reverse-replication attestation. Leave null while the attestation is false."
  type        = string
  default     = null
}

variable "reverse_replica_retired" {
  description = "Attest that the rollback window is closed and the reverse-replication channel and access are retired. Reset before another migration."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition = !var.reverse_replica_retired || (
      !var.rollback_window_open && !var.cutover_reverse_replication_verified &&
      var.reverse_replication_host == null && var.reverse_replication_grants_verified == null
    )
    error_message = "Set reverse_replica_retired only after closing the rollback window, removing reverse-replication access, and clearing the live reverse-replication attestation."
  }

  validation {
    condition = !var.reverse_replica_retired || (
      !var.forced_failback_fence &&
      !var.cutover_api_read_only &&
      var.return_tag_access == "disabled" &&
      !try(var.dc_failback.route_api, false) && !try(var.dc_failback.route_health, false)
    )
    error_message = "Do not combine reverse_replica_retired with cutover or failback fences, temporary tag access, or live DC routes."
  }
}

variable "enable_liquibase_job" {
  description = "Provision the on-demand Liquibase status and update jobs. Enable only for staging or once the separate DMS destination has been promoted."
  type        = bool
  default     = false
}

variable "liquibase_terraform_deployer_email" {
  description = "Optional Terraform apply principal to exclude from Liquibase job change alerts. Leave unset to alert on every writer, including Terraform."
  type        = string
  default     = null

  validation {
    condition = var.liquibase_terraform_deployer_email == null ? true : (
      can(regex("^[A-Za-z0-9._+-]+@[A-Za-z0-9.-]+$", var.liquibase_terraform_deployer_email)) &&
      !contains([
        lower(coalesce(var.ci_deploy_service_account_email, "-")),
        lower(coalesce(var.ci_liquibase_publisher_service_account_email, "-")),
      ], lower(var.liquibase_terraform_deployer_email))
    )
    error_message = "Use an email address for the Terraform apply principal, distinct from the CI deployer."
  }
}

variable "liquibase_executor_impersonators" {
  description = "Named users or service accounts allowed to impersonate the guarded Liquibase executor. Do not grant access to CI or to identities it can control."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition = length(var.liquibase_executor_impersonators) == 0 || (
      var.enable_liquibase_job && alltrue([
        for member in var.liquibase_executor_impersonators : try(
          can(regex("^(user|serviceAccount):[^@[:space:]]+@[^@[:space:]]+$", member)) &&
          !contains([
            lower(coalesce(var.ci_deploy_service_account_email, "-")),
            lower(coalesce(var.ci_liquibase_publisher_service_account_email, "-")),
            "snowman-app@${lower(var.project_id)}.iam.gserviceaccount.com",
            "snowman-liquibase@${lower(var.project_id)}.iam.gserviceaccount.com",
          ], lower(split(":", member)[1])), false
        )
      ])
    )
    error_message = "Use named users or service accounts to impersonate the executor only when Liquibase is enabled; CI and the app and Liquibase runtime accounts are not allowed."
  }
}

variable "liquibase_status_operator_member" {
  description = "Optional named user or service account allowed to run the fixed Liquibase status job without overrides."
  type        = string
  default     = null

  validation {
    condition = var.liquibase_status_operator_member == null ? true : (
      var.enable_liquibase_job && var.liquibase_image != null &&
      can(regex("^(user|serviceAccount):[^@[:space:]]+@[^@[:space:]]+$", var.liquibase_status_operator_member)) &&
      !contains([
        "serviceaccount:${lower(coalesce(var.ci_deploy_service_account_email, "-"))}",
        "serviceaccount:${lower(coalesce(var.ci_liquibase_publisher_service_account_email, "-"))}",
      ], lower(var.liquibase_status_operator_member))
    )
    error_message = "Configure a named Liquibase status operator distinct from CI only when the jobs are enabled and the Liquibase image is pinned."
  }
}

variable "liquibase_status_log_bucket_location" {
  description = "Location of the existing Cloud Logging _Default bucket for the Liquibase status view (not necessarily the Cloud Run region)."
  type        = string
  default     = "global"
  nullable    = false

  validation {
    condition     = can(regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$", var.liquibase_status_log_bucket_location))
    error_message = "Set the Liquibase status log bucket location to a Cloud Logging location ID, for example global or us-central1."
  }
}

variable "ci_deploy_service_account_email" {
  description = "Existing ticket 0 CI app deploy service account email. Grants image repository write access, backend reads, and access to the Snowman service and its app runtime identity only."
  type        = string
  default     = null

  validation {
    condition     = var.ci_deploy_service_account_email == null || can(regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]@[a-z][a-z0-9-]{4,28}[a-z0-9]\\.iam\\.gserviceaccount\\.com$", var.ci_deploy_service_account_email))
    error_message = "Set ci_deploy_service_account_email to a user-managed Google service account email, without an IAM member prefix."
  }

  validation {
    condition     = var.ci_deploy_service_account_email == null ? true : lower(var.ci_deploy_service_account_email) != local.return_verifier_email
    error_message = "Do not reuse the dedicated return verifier as the CI deployer."
  }

  validation {
    condition     = var.ci_deploy_service_account_email != "${local.liquibase_executor_account_id}@${var.project_id}.iam.gserviceaccount.com"
    error_message = "Do not reuse the dedicated Liquibase executor as the CI deployer."
  }
}

variable "ci_liquibase_publisher_service_account_email" {
  description = "Existing dedicated CI Liquibase publisher service account email. Grants only execution reads on both jobs when enabled, without job updates, execution, or Liquibase runtime actAs."
  type        = string
  default     = null

  validation {
    condition = var.ci_liquibase_publisher_service_account_email == null ? true : (
      can(regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]@[a-z][a-z0-9-]{4,28}[a-z0-9]\\.iam\\.gserviceaccount\\.com$", var.ci_liquibase_publisher_service_account_email)) &&
      !contains([
        coalesce(var.ci_deploy_service_account_email, "-"),
        local.return_verifier_email,
        "${local.liquibase_executor_account_id}@${var.project_id}.iam.gserviceaccount.com",
        "snowman-app@${var.project_id}.iam.gserviceaccount.com",
        "snowman-liquibase@${var.project_id}.iam.gserviceaccount.com",
      ], var.ci_liquibase_publisher_service_account_email)
    )
    error_message = "Use a dedicated user-managed service account for the Liquibase publisher, distinct from the app deployer, executor, verifier, and runtime accounts."
  }
}

variable "liquibase_task_timeout_seconds" {
  description = "Cloud Run task timeout in seconds for the Liquibase job."
  type        = number
  default     = 1080
  nullable    = false

  validation {
    condition     = var.liquibase_task_timeout_seconds >= 1 && var.liquibase_task_timeout_seconds <= 25 * 60 - 320 && floor(var.liquibase_task_timeout_seconds) == var.liquibase_task_timeout_seconds
    error_message = "The Liquibase task timeout must be a whole number from 1 to 1180 seconds. CI also checks the elapsed deploy time and the reserve for the release mode."
  }
}

variable "liquibase_socket_timeout_ms" {
  description = "Connector/J socket read timeout in milliseconds for the Liquibase job. Zero disables the read timeout."
  type        = number
  default     = 0
  nullable    = false

  validation {
    condition     = var.liquibase_socket_timeout_ms >= 0 && var.liquibase_socket_timeout_ms <= 2147483647 && floor(var.liquibase_socket_timeout_ms) == var.liquibase_socket_timeout_ms
    error_message = "The Liquibase socket timeout must be a whole number between 0 and 2147483647 milliseconds."
  }
}
