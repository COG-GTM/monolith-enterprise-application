from pathlib import Path
import subprocess
import sys
import unittest


GATE = Path(__file__).resolve().parents[1] / "verify-fence-gtids.py"
SOURCE = "2c738818-4e33-11ee-be56-0242ac120002"
OTHER = "9a247aac-4e33-11ee-be56-0242ac120003"


class FenceGtidTest(unittest.TestCase):
    def check(self, delta, *audited):
        return subprocess.run(
            [sys.executable, str(GATE), "--delta", delta, *[
                arg for gtid in audited for arg in ("--revoke", gtid)
            ]],
            capture_output=True, text=True,
        )

    def test_allows_exact_audited_revokes(self):
        result = self.check(f"{SOURCE}:101-102", f"{SOURCE}:102", f"{SOURCE.upper()}:101")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_rejects_late_application_transaction(self):
        for delta in (f"{SOURCE}:100-102", f"{SOURCE}:101-102,{OTHER}:1"):
            with self.subTest(delta=delta):
                result = self.check(delta, f"{SOURCE}:101", f"{SOURCE}:102")
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertIn("do not promote DC", result.stderr)

    def test_rejects_missing_or_different_transaction(self):
        for delta in ("", f"{SOURCE}:102"):
            with self.subTest(delta=delta):
                self.assertEqual(self.check(delta, f"{SOURCE}:101").returncode, 1)

    def test_rejects_ranges_and_duplicates_as_audit_evidence(self):
        for audited in ((f"{SOURCE}:101-102",), (f"{SOURCE}:101", f"{SOURCE}:101")):
            with self.subTest(audited=audited):
                self.assertEqual(self.check(f"{SOURCE}:101-102", *audited).returncode, 1)
