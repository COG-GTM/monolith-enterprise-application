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
  starting the app. Bootstrap and run the Liquibase job before starting the first
  application revision if the application validates the schema at startup. The
  application image must consume `JDBC_URL`, `JDBC_USERNAME`, `JMS_USERNAME`, and
  `JMS_PASSWORD` from its environment.
- Point the hostname's DNS A record at `load_balancer_ip` and verify the certificate
  and IAP access before admitting traffic. The load balancer uses Google's managed
  OAuth client for internal users. Cloud Run retains its invoker IAM check, restricts
  external ingress to the load balancer, and disables the default service URL.
- The HA VPN module is a placeholder with no live resources. The VPN, DC endpoint
  wiring, DMS, and Workload Identity Federation release automation are separate tickets.
