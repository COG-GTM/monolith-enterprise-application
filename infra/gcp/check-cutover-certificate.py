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
    common_names = re.findall(r"^\s*commonName\s*=\s*(.*?)\s*$", subject, re.MULTILINE)
    return (
        result.returncode == 0
        and bool(separator)
        and common_names in ([], [domain])
        and names.removeprefix(" critical").strip() == f"DNS:{domain}"
    )


if __name__ == "__main__":
    inputs = json.load(sys.stdin)
    json.dump({"valid": str(matches_primary(inputs["certificate"], inputs["domain"])).lower()}, sys.stdout)
