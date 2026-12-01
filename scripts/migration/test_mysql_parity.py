import json
import subprocess
import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

from mysql.connector import Error, errorcode

from mysql_parity import column_expression, compare, is_loopback, replica_lag, summarize


class CliTest(unittest.TestCase):
    def test_missing_connector_returns_execution_error(self):
        script = Path(__file__).with_name("mysql_parity.py")
        result = subprocess.run(
            [sys.executable, "-I", "-S", str(script), "--json"],
            capture_output=True, text=True, check=False,
        )
        self.assertEqual(result.returncode, 3)
        report = json.loads(result.stdout)
        self.assertEqual(report["status"], "ERROR")
        self.assertIn("Cannot import mysql.connector", report["error"])


class ConnectionTest(unittest.TestCase):
    def test_only_literal_loopback_addresses_are_exempt(self):
        for host in ("127.0.0.1", "127.255.255.254", "::1"):
            with self.subTest(host=host):
                self.assertTrue(is_loopback(host))
        for host in ("localhost", "localhost.", "127.0.0.1.example", "128.0.0.1",
                     "::ffff:127.0.0.1"):
            with self.subTest(host=host):
                self.assertFalse(is_loopback(host))


class ChecksumTest(unittest.TestCase):
    def test_float_projection_preserves_stored_precision(self):
        self.assertEqual(column_expression("a`b", "float"), "`a``b` + 0E0")
        self.assertEqual(column_expression("a`b", "double"), "`a``b`")

    def test_order_independent_with_duplicates(self):
        first = (b"abc", b"")
        second = (b"c", None)
        result = summarize([first, second, first])
        self.assertEqual(result["rows"], 3)
        self.assertEqual(result, summarize([second, first, first]))
        self.assertNotEqual(result["checksum"], summarize([first, second])["checksum"])

    def test_null_empty_and_column_boundaries_are_distinct(self):
        checksums = {
            summarize([row])["checksum"]
            for row in [(b"a", None), (b"a", b""), (b"", b"a")]
        }
        self.assertEqual(len(checksums), 3)


class ReplicaLagTest(unittest.TestCase):
    def setUp(self):
        self.target = MagicMock()
        self.cursor = self.target.cursor.return_value.__enter__.return_value

    def test_uses_slowest_healthy_channel(self):
        self.cursor.fetchall.return_value = [
            {"Replica_IO_Running": "Yes", "Replica_SQL_Running": "Yes",
             "Seconds_Behind_Source": seconds}
            for seconds in (0, 5)
        ]
        self.assertEqual(replica_lag(self.target), {"state": "available", "seconds": 5})

    def test_stopped_receiver_is_not_reported_as_zero_lag(self):
        self.cursor.fetchall.return_value = [{
            "Replica_IO_Running": "No", "Replica_SQL_Running": "Yes", "Seconds_Behind_Source": 0,
        }]
        self.assertEqual(replica_lag(self.target),
                         {"state": "unhealthy_or_unknown", "seconds": None})

    def test_legacy_mysql_8_syntax(self):
        self.cursor.execute.side_effect = [Error(errno=errorcode.ER_PARSE_ERROR), None]
        self.cursor.fetchall.return_value = [{
            "Slave_IO_Running": "Yes", "Slave_SQL_Running": "Yes", "Seconds_Behind_Master": 0,
        }]
        self.assertEqual(replica_lag(self.target), {"state": "available", "seconds": 0})
        self.cursor.execute.assert_called_with("SHOW SLAVE STATUS")

    def test_select_only_account(self):
        self.cursor.execute.side_effect = Error(errno=errorcode.ER_SPECIFIC_ACCESS_DENIED_ERROR)
        self.assertEqual(replica_lag(self.target), {"state": "permission_denied", "seconds": None})


class LagGateTest(unittest.TestCase):
    def test_failed_sample_on_either_side_of_scan_fails_lag_gate(self):
        available = {"state": "available", "seconds": 0}
        unavailable = Error(errno=errorcode.ER_UNKNOWN_ERROR)
        table = {"rows": 0, "checksum": "0" * 64, "columns": ["id"]}
        for samples in [(available, unavailable), (unavailable, available)]:
            with (
                self.subTest(samples=samples),
                patch("mysql_parity.database_identity", side_effect=[("left", "db"), ("right", "db")]),
                patch("mysql_parity.tables", return_value={"example"}),
                patch("mysql_parity.table_summary", return_value=table),
                patch("mysql_parity.replica_lag", side_effect=samples),
            ):
                report = compare(MagicMock(), MagicMock(), set(), 0)
                self.assertEqual(report["status"], "LAG_FAILED")
                lag = report["replication_lag"]
                self.assertFalse(lag["passes"])
                self.assertLessEqual(lag["before"]["sampled_at"], lag["after"]["sampled_at"])


if __name__ == "__main__":
    unittest.main()
