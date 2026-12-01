import json
import re
import subprocess
import sys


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
        name.lower()
        for name in re.findall(r"^\s*commonName\s*=\s*(.*?)\s*$", subject, re.MULTILINE)
    ]
    critical_prefix = " critical"
    if names.startswith(critical_prefix):
        names = names[len(critical_prefix):]
    san = re.fullmatch(r"DNS:([^,\s]+)", names.strip())
    primary = domain.lower()
    return (
        result.returncode == 0
        and bool(separator)
        and common_names in ([], [primary])
        and san is not None
        and san[1].lower() == primary
    )


if __name__ == "__main__":
    inputs = json.load(sys.stdin)
    json.dump({"valid": str(matches_primary(inputs["certificate"], inputs["domain"])).lower()}, sys.stdout)
