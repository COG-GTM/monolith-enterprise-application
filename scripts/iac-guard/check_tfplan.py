#!/usr/bin/env python3
"""Deterministic policy check for a Terraform plan (`terraform show -json plan.out > plan.json`).

Usage: check_tfplan.py plan.json [--policy approved-infra.yaml] [--stage prod|nonprod]
                       [--format text|json|github] [--json-out report.json] [--no-marker]

Exit codes: 0 = PASS, 2 = BLOCK findings present, 1 = tool error.
Checks (IDs shared with the CloudFormation checker so reports are uniform):
  IAC-SVC resource type approved / not denied      IAC-PUB public exposure (S3, DB, SG 0.0.0.0/0)
  IAC-ENC encryption at rest / KMS CMK             IAC-IAM wildcard actions/resources
  IAC-TAG required tags                            IAC-RET prevent_destroy / deletion protection (prod)
  IAC-DEL destroy of stateful resource (prod)      IAC-LOG log retention
  IAC-SEC secret-looking literals / account ids    IAC-PRV non-AWS or unpinned providers
Stdlib only; PyYAML optional.
"""
from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import sys
from dataclasses import dataclass, asdict
from typing import Any, Dict, List

try:
    import yaml  # type: ignore
except Exception:  # pragma: no cover
    yaml = None

BLOCK, WARN, INFO = "BLOCK", "WARN", "INFO"
ARB_RE = re.compile(r"ARB-\d{3,6}")

STATEFUL_TF = ("aws_db_instance", "aws_rds_cluster", "aws_dynamodb_table", "aws_s3_bucket", "aws_efs_file_system", "aws_kms_key", "aws_elasticache_replication_group", "aws_docdb_cluster", "aws_neptune_cluster")
TF_TO_CFN = {"aws_db_instance": "AWS::RDS::DBInstance", "aws_rds_cluster": "AWS::RDS::DBCluster", "aws_dynamodb_table": "AWS::DynamoDB::Table", "aws_s3_bucket": "AWS::S3::Bucket",
             "aws_sqs_queue": "AWS::SQS::Queue", "aws_sns_topic": "AWS::SNS::Topic", "aws_efs_file_system": "AWS::EFS::FileSystem", "aws_cloudwatch_log_group": "AWS::Logs::LogGroup",
             "aws_secretsmanager_secret": "AWS::SecretsManager::Secret", "aws_ecr_repository": "AWS::ECR::Repository", "aws_lambda_function": "AWS::Lambda::Function"}
SECRET_RE = re.compile(r"(AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----|(?i:password|passwd|secret|api[_-]?key|token)[\"']?\s*[:=]\s*[\"'][^\"'\s]{8,})")
ACCOUNT_RE = re.compile(r"arn:aws[a-z-]*:[a-z0-9-]*:[a-z0-9-]*:(\d{12}):")


@dataclass
class Finding:
    severity: str
    rule: str
    resource: str
    message: str
    fix: str = ""


def load_policy(path: str) -> Dict[str, Any]:
    with open(path, encoding="utf-8") as fh:
        text = fh.read()
    if yaml is None:
        sys.stderr.write("PyYAML not installed; `pip install pyyaml` (policy uses nested maps)\n")
        sys.exit(1)
    return yaml.safe_load(text) or {}


def load_exceptions(policy_path: str) -> List[Dict[str, Any]]:
    """Optional exceptions.yaml next to the policy: list of {ticket, rule, resource, expires, justification}.
    `rule`/`resource` may be "*"; `resource` matches "<Stack>/<LogicalId>", "<LogicalId>", or a resource type.
    Expired entries are ignored."""
    p = os.path.join(os.path.dirname(os.path.abspath(policy_path)), "exceptions.yaml")
    if not os.path.exists(p):
        return []
    data = load_policy(p)
    items = data.get("exceptions") if isinstance(data, dict) else None
    out: List[Dict[str, Any]] = []
    today = datetime.date.today().isoformat()
    for e in items or []:
        if not isinstance(e, dict) or not ARB_RE.search(str(e.get("ticket", ""))):
            continue
        exp = str(e.get("expires", ""))[:10]
        if exp and exp < today:
            sys.stderr.write(f"warning: exception {e.get('ticket')} for {e.get('resource')} expired {exp}; ignored\n")
            continue
        out.append(e)
    return out


def _norm_rule(r: str) -> str:
    """CDK-SVC-002 / IAC-SVC -> SVC(-002): rule families are shared across the CFN and Terraform checkers."""
    return re.sub(r"^(CDK|IAC)-", "", r)


def match_exception(exceptions: List[Dict[str, Any]], rule: str, *resource_keys: str) -> str | None:
    for e in exceptions:
        r = str(e.get("rule", "*"))
        if r != "*" and not _norm_rule(rule).startswith(_norm_rule(r)):
            continue
        res = str(e.get("resource", "*"))
        if res == "*" or res in resource_keys:
            return f"{e.get('ticket')}: {e.get('justification', '')}".strip(": ")
    return None


class Checker:
    def __init__(self, policy: Dict[str, Any], stage: str, exceptions: List[Dict[str, Any]] | None = None):
        self.p = policy
        self.exceptions = exceptions or []
        self.stage = stage
        self.findings: List[Finding] = []
        tf = policy.get("terraform") or {}
        self.allowed_prefixes = tf.get("allowed_resource_prefixes") or []
        self.denied = set(tf.get("denied_resource_types") or [])
        self.required_tags = policy.get("required_tags") or []
        self.allowed_regions = set(policy.get("allowed_regions") or [])
        enc = policy.get("encryption") or {}
        self.cmk_required = set(enc.get("cmk_required") or [])
        net = policy.get("network") or {}
        self.public_ports = set(net.get("allow_public_ingress_ports") or [80, 443])
        logp = policy.get("logging") or {}
        self.retention_required = bool(logp.get("log_group_retention_required", True))
        self.max_retention = int(logp.get("max_retention_days") or 3653)
        self.prod = stage == "prod"
        self.current_type = ""

    def add(self, sev: str, rule: str, res: str, msg: str, fix: str = "") -> None:
        exc = match_exception(self.exceptions, rule, res, self.current_type)
        if exc:
            self.findings.append(Finding(INFO, rule, res, f"suppressed by exception ({exc}): {msg}"))
            return
        self.findings.append(Finding(sev, rule, res, msg, fix))

    # ---- plan traversal -------------------------------------------------
    def check_plan(self, plan: Dict[str, Any]) -> None:
        self.check_providers(plan)
        for rc in plan.get("resource_changes") or []:
            actions = rc.get("change", {}).get("actions") or []
            if actions == ["no-op"] or rc.get("mode") == "data":
                continue
            addr = rc.get("address", "?")
            rtype = rc.get("type", "")
            self.current_type = rtype
            after = rc.get("change", {}).get("after") or {}
            after_unknown = rc.get("change", {}).get("after_unknown") or {}
            self.check_destroy(addr, rtype, actions)
            if "delete" in actions and "create" not in actions:
                continue
            self.check_type(addr, rtype)
            self.check_public(addr, rtype, after)
            self.check_encryption(addr, rtype, after, after_unknown)
            self.check_iam(addr, rtype, after)
            self.check_tags(addr, rtype, after, after_unknown)
            self.check_retention(addr, rtype, after, rc)
            self.check_logs(addr, rtype, after)
            self.check_secrets(addr, after)

    def check_providers(self, plan: Dict[str, Any]) -> None:
        cfg = (plan.get("configuration") or {}).get("provider_config") or {}
        for name, pc in cfg.items():
            full = pc.get("full_name", "")
            if full and not full.startswith("registry.terraform.io/hashicorp/"):
                self.add(WARN, "IAC-PRV", f"provider.{name}", f"non-HashiCorp provider {full}; confirm it is on the approved provider list")
            if not pc.get("version_constraint"):
                self.add(WARN, "IAC-PRV", f"provider.{name}", "provider version not pinned", "add required_providers with a version constraint")
            region = (pc.get("expressions") or {}).get("region", {}).get("constant_value")
            if region and self.allowed_regions and region not in self.allowed_regions:
                self.add(BLOCK, "IAC-REG", f"provider.{name}", f"region {region} not in allowed_regions {sorted(self.allowed_regions)}", "deploy to an approved region or obtain an ARB exception")

    def check_destroy(self, addr: str, rtype: str, actions: List[str]) -> None:
        if "delete" in actions and rtype in STATEFUL_TF:
            sev = BLOCK if self.prod else WARN
            kind = "replace" if "create" in actions else "destroy"
            self.add(sev, "IAC-DEL", addr, f"plan will {kind} stateful resource {rtype}", "confirm data migration/backup and attach ARB ticket; use lifecycle.prevent_destroy")

    def check_type(self, addr: str, rtype: str) -> None:
        if rtype in self.denied:
            self.add(BLOCK, "IAC-SVC", addr, f"resource type {rtype} is explicitly denied by policy", "use an approved alternative or file an ARB exception")
        elif self.allowed_prefixes and not any(rtype.startswith(p) for p in self.allowed_prefixes):
            self.add(BLOCK, "IAC-SVC", addr, f"resource type {rtype} is not in terraform.allowed_resource_prefixes", "request ARB approval to add the service to the policy")

    def check_public(self, addr: str, rtype: str, a: Dict[str, Any]) -> None:
        if rtype == "aws_s3_bucket_public_access_block":
            if not all(a.get(k) is True for k in ("block_public_acls", "block_public_policy", "ignore_public_acls", "restrict_public_buckets")):
                self.add(BLOCK, "IAC-PUB", addr, "S3 public access block not fully enabled")
        if rtype == "aws_s3_bucket" and a.get("acl") in ("public-read", "public-read-write"):
            self.add(BLOCK, "IAC-PUB", addr, f"bucket ACL {a['acl']} is public")
        if rtype == "aws_s3_bucket_acl" and a.get("acl") in ("public-read", "public-read-write"):
            self.add(BLOCK, "IAC-PUB", addr, f"bucket ACL {a['acl']} is public")
        if rtype in ("aws_db_instance", "aws_rds_cluster_instance", "aws_redshift_cluster") and a.get("publicly_accessible") is True:
            self.add(BLOCK, "IAC-PUB", addr, "database is publicly accessible", "set publicly_accessible = false; use private subnets")
        if rtype in ("aws_security_group", "aws_security_group_rule", "aws_vpc_security_group_ingress_rule"):
            rules = a.get("ingress") or ([a] if rtype != "aws_security_group" and a.get("type", "ingress") == "ingress" else [])
            for r in rules:
                cidrs = list(r.get("cidr_blocks") or []) + list(r.get("ipv6_cidr_blocks") or [])
                if r.get("cidr_ipv4"):
                    cidrs.append(r["cidr_ipv4"])
                if r.get("cidr_ipv6"):
                    cidrs.append(r["cidr_ipv6"])
                if any(c in ("0.0.0.0/0", "::/0") for c in cidrs):
                    fp, tp = r.get("from_port"), r.get("to_port")
                    if fp is None or tp is None or fp != tp or int(fp) not in self.public_ports or r.get("protocol") in ("-1", "all"):
                        self.add(BLOCK, "IAC-PUB", addr, f"security group allows 0.0.0.0/0 on ports {fp}-{tp} (only {sorted(self.public_ports)} permitted)", "restrict CIDR or put the service behind an ALB/CloudFront")
        if rtype in ("aws_lb",) and a.get("internal") is False and self.stage == "prod":
            self.add(INFO, "IAC-PUB", addr, "internet-facing load balancer; ensure WAF is attached")
        if rtype == "aws_lambda_function_url" and a.get("authorization_type") == "NONE":
            self.add(BLOCK, "IAC-PUB", addr, "Lambda function URL with no auth")
        if rtype == "aws_sqs_queue_policy" or rtype == "aws_sns_topic_policy" or rtype == "aws_s3_bucket_policy":
            doc = a.get("policy")
            if isinstance(doc, str):
                try:
                    doc = json.loads(doc)
                except Exception:
                    doc = None
            for st in (doc or {}).get("Statement", []) if isinstance(doc, dict) else []:
                if st.get("Effect") == "Allow" and (st.get("Principal") == "*" or st.get("Principal") == {"AWS": "*"}) and not st.get("Condition"):
                    self.add(BLOCK, "IAC-PUB", addr, "resource policy allows Principal * without Condition")

    def check_encryption(self, addr: str, rtype: str, a: Dict[str, Any], unk: Dict[str, Any]) -> None:
        cfn = TF_TO_CFN.get(rtype)
        needs_cmk = cfn in self.cmk_required
        if rtype == "aws_db_instance" or rtype == "aws_rds_cluster":
            if a.get("storage_encrypted") is not True:
                self.add(BLOCK, "IAC-ENC", addr, "storage_encrypted must be true")
            elif needs_cmk and not a.get("kms_key_id") and not unk.get("kms_key_id"):
                self.add(BLOCK, "IAC-ENC", addr, "customer-managed KMS key required (kms_key_id)")
        if rtype == "aws_dynamodb_table":
            sse = (a.get("server_side_encryption") or [{}])[0] if isinstance(a.get("server_side_encryption"), list) else (a.get("server_side_encryption") or {})
            if not sse.get("enabled") or (needs_cmk and not sse.get("kms_key_arn") and not unk.get("server_side_encryption")):
                self.add(BLOCK, "IAC-ENC", addr, "DynamoDB server_side_encryption with a customer-managed kms_key_arn required")
        if rtype == "aws_s3_bucket_server_side_encryption_configuration":
            rules = a.get("rule") or []
            for r in rules:
                for d in r.get("apply_server_side_encryption_by_default") or []:
                    if needs_cmk or "AWS::S3::Bucket" in self.cmk_required:
                        if d.get("sse_algorithm") != "aws:kms" or (not d.get("kms_master_key_id") and not unk.get("rule")):
                            self.add(BLOCK, "IAC-ENC", addr, "S3 must use aws:kms with a customer-managed key")
        if rtype == "aws_sqs_queue" and needs_cmk and not a.get("kms_master_key_id") and not unk.get("kms_master_key_id"):
            self.add(BLOCK, "IAC-ENC", addr, "SQS queue requires kms_master_key_id (CMK)")
        if rtype == "aws_sns_topic" and needs_cmk and not a.get("kms_master_key_id") and not unk.get("kms_master_key_id"):
            self.add(BLOCK, "IAC-ENC", addr, "SNS topic requires kms_master_key_id (CMK)")
        if rtype == "aws_efs_file_system" and (a.get("encrypted") is not True or (needs_cmk and not a.get("kms_key_id") and not unk.get("kms_key_id"))):
            self.add(BLOCK, "IAC-ENC", addr, "EFS must be encrypted with a customer-managed key")
        if rtype == "aws_ebs_volume" and a.get("encrypted") is not True:
            self.add(BLOCK, "IAC-ENC", addr, "EBS volume must be encrypted")
        if rtype == "aws_cloudwatch_log_group" and needs_cmk and not a.get("kms_key_id") and not unk.get("kms_key_id"):
            self.add(BLOCK, "IAC-ENC", addr, "log group requires kms_key_id (CMK)")
        if rtype == "aws_ecr_repository":
            enc = a.get("encryption_configuration") or []
            if needs_cmk and not any(e.get("encryption_type") == "KMS" for e in enc):
                self.add(BLOCK, "IAC-ENC", addr, "ECR repository requires KMS encryption")
        if rtype == "aws_lb_listener" and a.get("protocol") in ("HTTP", "TCP") and a.get("port") not in (80,):
            self.add(WARN, "IAC-TLS", addr, f"listener uses {a.get('protocol')} on port {a.get('port')}; prefer HTTPS/TLS")
        if rtype == "aws_lb_listener" and a.get("protocol") == "HTTPS":
            pol = a.get("ssl_policy") or ""
            if pol and ("TLS-1-0" in pol or "TLS-1-1" in pol or pol == "ELBSecurityPolicy-2016-08"):
                self.add(BLOCK, "IAC-TLS", addr, f"ssl_policy {pol} permits TLS < 1.2", "use ELBSecurityPolicy-TLS13-1-2-2021-06 or newer")

    def check_iam(self, addr: str, rtype: str, a: Dict[str, Any]) -> None:
        if rtype not in ("aws_iam_policy", "aws_iam_role_policy", "aws_iam_role", "aws_iam_group_policy", "aws_iam_policy_document"):
            return
        doc = a.get("policy") or a.get("inline_policy") or a.get("assume_role_policy")
        docs = []
        if isinstance(doc, str):
            try:
                docs.append(json.loads(doc))
            except Exception:
                return
        elif isinstance(doc, list):
            for d in doc:
                p = d.get("policy") if isinstance(d, dict) else None
                if isinstance(p, str):
                    try:
                        docs.append(json.loads(p))
                    except Exception:
                        pass
        for d in docs:
            for st in d.get("Statement", []) if isinstance(d, dict) else []:
                if st.get("Effect") != "Allow":
                    continue
                acts = st.get("Action", [])
                acts = [acts] if isinstance(acts, str) else acts
                res = st.get("Resource", [])
                res = [res] if isinstance(res, str) else res
                if (self.p.get("iam") or {}).get("deny_wildcard_action", True) and any(x == "*" or x.endswith(":*") for x in acts):
                    self.add(BLOCK, "IAC-IAM", addr, f"IAM statement allows wildcard action {[x for x in acts if x == '*' or x.endswith(':*')]}", "enumerate the required actions")
                if (self.p.get("iam") or {}).get("deny_wildcard_resource", True) and any(x == "*" for x in res) and not st.get("Condition") and not all(x.split(":")[0] in {"logs", "xray", "cloudwatch", "ec2"} and ("Describe" in x or "Put" in x or "Create" in x) for x in acts):
                    self.add(BLOCK, "IAC-IAM", addr, "IAM statement allows Resource * without Condition", "scope Resource to the specific ARNs")
        if rtype == "aws_iam_role":
            arp = a.get("assume_role_policy")
            if isinstance(arp, str) and '"AWS": "*"' in arp.replace(" ", "").replace('"AWS":"*"', '"AWS": "*"'):
                self.add(BLOCK, "IAC-IAM", addr, "role trust policy allows any AWS principal")

    def check_tags(self, addr: str, rtype: str, a: Dict[str, Any], unk: Dict[str, Any]) -> None:
        if not self.required_tags or not rtype.startswith("aws_"):
            return
        if rtype in ("aws_iam_role_policy", "aws_iam_policy_attachment", "aws_iam_role_policy_attachment", "aws_s3_bucket_policy", "aws_s3_bucket_public_access_block", "aws_s3_bucket_server_side_encryption_configuration", "aws_s3_bucket_versioning", "aws_s3_bucket_acl", "aws_security_group_rule", "aws_lb_listener", "aws_lb_target_group_attachment", "aws_lambda_permission", "aws_sqs_queue_policy", "aws_sns_topic_policy", "aws_sns_topic_subscription", "aws_route53_record", "aws_kms_alias", "aws_cloudwatch_log_stream", "aws_lambda_event_source_mapping", "aws_iam_openid_connect_provider"):
            return
        if "tags_all" not in a and "tags" not in a and "tags_all" not in unk:
            return
        tags = a.get("tags_all") or a.get("tags") or {}
        if not tags and (unk.get("tags_all") is True or unk.get("tags") is True):
            return
        missing = [t for t in self.required_tags if t not in tags]
        if missing:
            self.add(BLOCK, "IAC-TAG", addr, f"missing required tags {missing}", "set provider default_tags with the required keys")

    def check_retention(self, addr: str, rtype: str, a: Dict[str, Any], rc: Dict[str, Any]) -> None:
        if not self.prod or rtype not in STATEFUL_TF:
            return
        if rtype in ("aws_db_instance", "aws_rds_cluster") and a.get("deletion_protection") is not True:
            self.add(BLOCK, "IAC-RET", addr, "deletion_protection must be true in prod")
        if rtype in ("aws_db_instance", "aws_rds_cluster") and a.get("skip_final_snapshot") is True:
            self.add(BLOCK, "IAC-RET", addr, "skip_final_snapshot must be false in prod")
        if rtype == "aws_dynamodb_table" and a.get("deletion_protection_enabled") is not True:
            self.add(BLOCK, "IAC-RET", addr, "deletion_protection_enabled must be true in prod")
        if rtype == "aws_s3_bucket" and a.get("force_destroy") is True:
            self.add(BLOCK, "IAC-RET", addr, "force_destroy must be false in prod")

    def check_logs(self, addr: str, rtype: str, a: Dict[str, Any]) -> None:
        if rtype == "aws_cloudwatch_log_group":
            ret = a.get("retention_in_days")
            if not ret and self.retention_required:
                self.add(BLOCK, "IAC-LOG", addr, "log group has no retention (never expires)", "set retention_in_days (e.g. 365)")
            elif ret and int(ret) > self.max_retention:
                self.add(WARN, "IAC-LOG", addr, f"retention_in_days {ret} exceeds max_retention_days {self.max_retention}")
        if rtype == "aws_lb" and not any((x or {}).get("enabled") for x in (a.get("access_logs") or [])):
            self.add(WARN, "IAC-LOG", addr, "load balancer access logs disabled")
        if rtype == "aws_cloudtrail" and a.get("enable_log_file_validation") is not True:
            self.add(WARN, "IAC-LOG", addr, "CloudTrail log file validation disabled")

    def check_secrets(self, addr: str, a: Dict[str, Any]) -> None:
        blob = json.dumps(a, default=str)
        if SECRET_RE.search(blob):
            self.add(BLOCK, "IAC-SEC", addr, "secret-looking literal in resource attributes", "reference aws_secretsmanager_secret_version / SSM SecureString instead")
        ids = set(ACCOUNT_RE.findall(blob))
        if ids:
            self.add(WARN, "IAC-SEC", addr, f"hardcoded account id(s) {sorted(ids)} in ARNs", "use data.aws_caller_identity.current.account_id")


def render_text(findings: List[Finding], blocked: bool, policy_path: str, stage: str, n: int) -> str:
    out = [f"Infrastructure policy: {'BLOCKED' if blocked else 'PASS'}", f"Policy: {policy_path}, stage: {stage}", f"Resource changes evaluated: {n}"]
    counts = {s: sum(1 for f in findings if f.severity == s) for s in (BLOCK, WARN, INFO)}
    out.append(f"BLOCK {counts[BLOCK]}   WARN {counts[WARN]}   INFO {counts[INFO]}")
    for f in sorted(findings, key=lambda f: ({BLOCK: 0, WARN: 1, INFO: 2}[f.severity], f.rule, f.resource)):
        out.append(f"  [{f.severity}] {f.rule} {f.resource}: {f.message}" + (f"  -> {f.fix}" if f.fix else ""))
    return "\n".join(out)


def render_github(findings: List[Finding]) -> str:
    lines = []
    for f in findings:
        lvl = "error" if f.severity == BLOCK else "warning" if f.severity == WARN else "notice"
        lines.append(f"::{lvl} title={f.rule} {f.resource}::{f.message}" + (f" -> {f.fix}" if f.fix else ""))
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("plan", help="terraform show -json output")
    ap.add_argument("--policy", default=None)
    ap.add_argument("--stage", default=os.environ.get("IAC_STAGE", "prod"), choices=["prod", "nonprod"])
    ap.add_argument("--format", default="text", choices=["text", "json", "github"])
    ap.add_argument("--json-out", default=None)
    ap.add_argument("--no-marker", action="store_true", help="do not write/remove the .iac-policy-pass marker (CI)")
    args = ap.parse_args()

    policy_path = args.policy or next((p for p in ("policy/approved-infra.yaml", "approved-infra.yaml", os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "policy", "approved-infra.yaml")) if os.path.exists(p)), None)
    if not policy_path:
        sys.stderr.write("policy file not found; pass --policy\n")
        return 1
    try:
        with open(args.plan, encoding="utf-8") as fh:
            plan = json.load(fh)
    except Exception as e:
        sys.stderr.write(f"cannot read plan: {e}\n")
        return 1

    c = Checker(load_policy(policy_path), args.stage, load_exceptions(policy_path))
    c.check_plan(plan)
    blocked = any(f.severity == BLOCK for f in c.findings)
    n = sum(1 for rc in plan.get("resource_changes") or [] if rc.get("change", {}).get("actions") != ["no-op"])
    report = {"status": "BLOCKED" if blocked else "PASS", "policy": policy_path, "stage": args.stage, "resource_changes": n, "findings": [asdict(f) for f in c.findings]}
    if args.format == "json":
        print(json.dumps(report, indent=2))
    elif args.format == "github":
        print(render_github(c.findings))
        print(render_text(c.findings, blocked, policy_path, args.stage, n))
    else:
        print(render_text(c.findings, blocked, policy_path, args.stage, n))
    if args.json_out:
        with open(args.json_out, "w", encoding="utf-8") as f:
            json.dump(report, f, indent=2)
    marker = os.path.join(os.path.dirname(os.path.abspath(args.plan)), ".iac-policy-pass")
    if not args.no_marker:
        if blocked and os.path.exists(marker):
            os.remove(marker)
        elif not blocked:
            with open(marker, "w", encoding="utf-8") as f:
                json.dump({"policy": policy_path, "stage": args.stage, "plan": os.path.abspath(args.plan), "resource_changes": n}, f)
    return 2 if blocked else 0


if __name__ == "__main__":
    sys.exit(main())
