# Snowman GCP foundation

This Terraform root implements [ticket 4 and ADR 0001](https://github.com/COG-GTM/monolith-enterprise-application/pull/85).
**The GCP exception to the AWS-only infrastructure policy is pending. Do not merge or
provision this foundation until ARB approves the exception.** No cloud project, services,
images, or secret values are provisioned by the PR checks.

## Credential-free verification

From `infra/gcp`, using Terraform 1.11.4 and TFLint 0.58.1:

```sh
terraform fmt -check -recursive
terraform init -backend=false -lockfile=readonly
terraform validate
terraform test
tflint --init
tflint --recursive
```

The Terraform tests simulate plans with mocked providers; they do not authenticate to GCP
or test real service behavior.

## Before a future staging deployment

- Supply the existing billed `project_id`, `region` (defaults to `us-central1`), app and
  Liquibase image references, the HTTPS `domain`, and at least one internal Workspace IAM
  user or group in `iap_access_members`. Verify the egress subnets and private-service
  address allocation do not overlap DC ranges before connecting the networks.
- Ticket 0 supplies the GCS state bucket and deployment identity. Use a dedicated,
  nonpublic, versioned bucket per environment; pass its name with
  `terraform init -backend-config="bucket=BUCKET_NAME"`. This root enables the project APIs
  it uses and manages the service-level audit logging configuration for Cloud SQL and
  Secret Manager. Review existing settings before using a non-dedicated project.
- Bootstrap the Artifact Registry repository, database and IAM users, and Secret Manager
  secret containers before provisioning Cloud Run. Publish both images and add active
  broker secret versions out of band; do not put secret payloads in Terraform state.
  Both images need MySQL Connector/J and the Cloud SQL Java connector.
  The Liquibase image's entrypoint must support the `update` command with bundled
  changelogs.
- The workloads authenticate to private Cloud SQL with their respective service accounts;
  the Java connector supplies short-lived credentials and TLS. There is no static DB
  password. Grant the two IAM database users only their required SQL permissions on
  the `snowman` schema (runtime DML versus Liquibase DDL and changelog operations) before
  starting the app. Leave the migration destination without user databases for DMS
  to populate in ticket 6; on a separate staging instance that isn't a DMS
  destination, create the empty `snowman` database out of band. Terraform never
  owns or drops the application database. Bootstrap and run the Liquibase job before starting the first
  application revision if the application validates the schema at startup. The
  application image must consume `JDBC_URL`, `JDBC_USERNAME`, `JMS_USERNAME`, and
  `JMS_PASSWORD` from its environment.
- When rotating broker credentials, allow both old and new credentials on the broker
  while publishing both new secret versions. Deploy a fresh Cloud Run revision,
  verify broker connectivity and complete the traffic cutover, and only then revoke
  the old credentials. Existing instances read secret environment variables only
  at startup; publishing a new version does not restart them.
- Point the hostname's DNS A record at `load_balancer_ip` and verify the certificate
  and IAP access before admitting traffic. The load balancer uses Google's managed
  OAuth client for internal users. Cloud Run retains its invoker IAM check, restricts
  external ingress to the load balancer, and disables the default service URL.
  Leave load-balancer request logging disabled until the application rejects
  passwords in URL query strings and request log handling has been reviewed.
- Agree two DC public gateway IPs, the peer ASN, two non-overlapping link-local BGP
  /30 ranges, and the exact BGP route prefixes for DC MySQL, ActiveMQ, and client-system.
  Supply them as `dc_vpn`. Both tunnels advertise only the workload subnets back to
  the DC. Configure the DC side with the two `vpn_gateway_interfaces` outputs, the
  second host IP of each /30, and the matching IKEv2 keys. Inject the keys from your
  approved secret store as `TF_VAR_dc_vpn_shared_secrets` at plan and apply time; do
  not put them in repository files. Rotate one key and its `dc_vpn_secret_versions`
  revision at a time. Verify both tunnels and BGP sessions, all three learned DC routes,
  and reachability with each tunnel disabled in turn. Routing is not a substitute for
  DC firewall rules; allow only the expected source networks and service ports. DMS
  connection profiles and their source connectivity are configured in ticket 6.
- The app is capped at one instance per revision by default. Increase
  `app_max_instances` only after the image uses clustered Quartz JDBC JobStore and
  disables the per-instance client cache (ticket 2). The cap alone does not prevent
  overlapping revisions from running the scheduler during rollouts.
