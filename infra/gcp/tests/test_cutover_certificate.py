import importlib.util
import os
from pathlib import Path
import subprocess
import unittest


spec = importlib.util.spec_from_file_location(
    "cutover_certificate", Path(__file__).resolve().parents[1] / "check-cutover-certificate.py"
)
certificate_check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(certificate_check)


class CutoverCertificateTest(unittest.TestCase):
    def test_only_primary_hostname(self):
        domain = "snowman.example.org"
        for common_name, san, expected in [
            (domain, f"DNS:{domain}", True),
            (domain.upper(), f"DNS:{domain.upper()}", True),
            (domain, f"DNS:{domain}.", False),
            (None, f"critical,DNS:{domain}", True),
            (domain, None, False),
            (domain, "DNS:*.example.org", False),
            (domain, f"DNS:{domain},DNS:other.example.org", False),
            (domain, f"DNS:{domain.upper()}.,DNS:{domain}", False),
            (domain, f"DNS:{domain},IP:192.0.2.1", False),
            ("other.example.org", f"DNS:{domain}", False),
        ]:
            with self.subTest(common_name=common_name, san=san):
                subject = f"/CN={common_name}" if common_name else "/O=Snowman"
                certificate = subprocess.run(
                    ["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt",
                     "ec_paramgen_curve:prime256v1", "-nodes", "-keyout", os.devnull,
                     "-days", "1", "-subj", subject]
                    + (["-addext", f"subjectAltName={san}"] if san else []),
                    capture_output=True, text=True, check=True,
                ).stdout
                self.assertEqual(certificate_check.matches_primary(certificate, domain), expected)
