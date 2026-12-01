import json
import re
import subprocess
import sys


def normalize_hostname(hostname):
    return hostname.removesuffix(".").lower()


def matches_primary(certificate, domain):
    result = subprocess.run(
        ["openssl", "x509", "-noout", "-subject", "-nameopt", "multiline",
         "-ext", "subjectAltName"],
        input=certificate,
        text=True,
        capture_output=True,
        check=False,
    )
    subject, separator, names = result.stdout.partition("X509v3 Subject Alternative Name:")
    common_names = [
        normalize_hostname(name)
        for name in re.findall(r"^\s*commonName\s*=\s*(.*?)\s*$", subject, re.MULTILINE)
    ]
    san = re.fullmatch(r"DNS:([^,\s]+)", names.removeprefix(" critical").strip())
    primary = normalize_hostname(domain)
    return (
        result.returncode == 0
        and bool(separator)
        and common_names in ([], [primary])
        and san is not None
        and normalize_hostname(san[1]) == primary
    )


if __name__ == "__main__":
    inputs = json.load(sys.stdin)
    json.dump({"valid": str(matches_primary(inputs["certificate"], inputs["domain"])).lower()}, sys.stdout)
