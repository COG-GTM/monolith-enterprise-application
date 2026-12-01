import json
import socket
import ssl
import subprocess
import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

from mysql.connector import Error, MySQLConnection, errorcode
from mysql.connector.errors import ReadTimeoutError
from mysql.connector.network import MySQLTCPSocket
from mysql.connector.protocol import MySQLProtocol

from mysql_parity import BundleOnlySocket, column_expression, compare, is_loopback, replica_lag, summarize
from mysql_parity import EXIT_CODES, read_metadata, wait_for_position


def mock_metadata(prefix, expected_uuid, reader, *args, **kwargs):
    return reader(MagicMock(), *args, **kwargs)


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
    def test_configured_ca_is_the_only_trust_source(self):
        socket = BundleOnlySocket("127.0.0.1", 3306)
        with (
            patch.object(ssl.SSLContext, "load_verify_locations", autospec=True) as load_bundle,
            patch.object(ssl.SSLContext, "load_default_certs", autospec=True) as load_default,
        ):
            context = socket.build_ssl_context(ssl_ca="configured.pem")
        load_bundle.assert_called_once_with(cafile="configured.pem")
        load_default.assert_not_called()
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)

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

    def test_unrelated_replication_does_not_supply_lag(self):
        self.cursor.fetchall.return_value = [{
            "Source_UUID": "different", "Replica_IO_Running": "Yes",
            "Replica_SQL_Running": "Yes", "Seconds_Behind_Source": 0,
        }]
        self.assertEqual(replica_lag(self.target, "source"),
                         {"state": "unexpected_source", "seconds": None})

    def test_lag_accepts_decimal_text_but_rejects_terminal_sequences(self):
        channel = {"Replica_IO_Running": "Yes", "Replica_SQL_Running": "Yes"}
        self.cursor.fetchall.return_value = [channel]
        channel["Seconds_Behind_Source"] = "12"
        self.assertEqual(replica_lag(self.target), {"state": "available", "seconds": 12})
        channel["Seconds_Behind_Source"] = "\x1b[2J"
        self.assertEqual(replica_lag(self.target),
                         {"state": "unhealthy_or_unknown", "seconds": None})


class LagGateTest(unittest.TestCase):
    def test_lag_from_another_replica_does_not_pass(self):
        table = {"rows": 0, "checksum": "0" * 64, "columns": ["id"]}
        with (
            patch("mysql_parity.connect"),
            patch("mysql_parity.database_identity", side_effect=[
                ("left", "db"), ("right", "db"), ("another", "db"),
                ("left", "db"), ("right", "db"),
            ]),
            patch("mysql_parity.source_position", return_value=("binlog.000001", 42)),
            patch("mysql_parity.tables", return_value={"example"}),
            patch("mysql_parity.table_summary", return_value=table),
            patch("mysql_parity.replica_lag", return_value={"state": "available", "seconds": 0}) as lag,
        ):
            report = compare(MagicMock(), MagicMock(), set(), 0)
        lag.assert_called_once()
        self.assertEqual(report["tables"][0]["status"], "MATCH")
        self.assertEqual(report["replication_lag"]["before"]["state"], "wrong_server")
        self.assertEqual(report["status"], "LAG_FAILED")

    def test_failed_sample_on_either_side_of_scan_fails_lag_gate(self):
        available = {"state": "available", "seconds": 0}
        unavailable = ReadTimeoutError()
        table = {"rows": 0, "checksum": "0" * 64, "columns": ["id"]}
        for samples in [(available, unavailable), (unavailable, available)]:
            with (
                self.subTest(samples=samples),
                patch("mysql_parity.database_identity", side_effect=[("left", "db"), ("right", "db")]),
                patch("mysql_parity.source_position", return_value=("binlog.000001", 42)),
                patch("mysql_parity.tables", return_value={"example"}),
                patch("mysql_parity.table_summary", return_value=table),
                patch("mysql_parity.replica_lag", side_effect=samples),
            ):
                report = compare(MagicMock(), MagicMock(), set(), 0, metadata=mock_metadata)
                self.assertEqual(report["status"], "LAG_FAILED")
                lag = report["replication_lag"]
                self.assertFalse(lag["passes"])
                self.assertLessEqual(lag["before"]["sampled_at"], lag["after"]["sampled_at"])


class DriftConfirmationTest(unittest.TestCase):
    def test_socket_timeout_during_replica_poll_produces_unconfirmed_report(self):
        source, target = MagicMock(), MagicMock()
        status_connection = MySQLConnection()
        status_connection._protocol = MySQLProtocol()
        status_connection._socket = MySQLTCPSocket()
        table = {"rows": 0, "checksum": "0" * 64, "columns": ["id"]}

        def metadata(prefix, expected_uuid, reader, *args, **kwargs):
            if reader is wait_for_position:
                return reader(status_connection, *args, **kwargs)
            return mock_metadata(prefix, expected_uuid, reader, *args, **kwargs)

        client, server = socket.socketpair()
        with (
            client, server,
            patch.object(status_connection, "is_connected", return_value=True),
            patch("mysql_parity.database_identity", side_effect=[("left", "db"), ("right", "db")]),
            patch("mysql_parity.source_position", return_value=("binlog.000001", 42)),
            patch("mysql_parity.tables", side_effect=[{"example"}, set()]),
            patch("mysql_parity.table_summary", return_value=table),
            patch("mysql_parity.replica_lag", return_value={"state": "available", "seconds": 0}),
        ):
            status_connection._socket.sock = client
            status_connection.read_timeout = 60
            report = compare(source, target, set(), 0, catch_up_timeout=2, metadata=metadata)
            server.settimeout(1)
            self.assertIn(b"SHOW REPLICA STATUS", server.recv(1024))
            self.assertEqual(status_connection.read_timeout, 60)
        self.assertEqual(report["drift_confirmation"]["state"], "timed_out")
        self.assertEqual(report["tables"][0]["status"], "UNCONFIRMED")
        self.assertEqual(EXIT_CODES[report["status"]], 2)

    def compare_replica(self, applied, retry=None, positions=None, source_uuid="left",
                        commits_visible=True):
        source, target = MagicMock(), MagicMock()
        initial = {"rows": 1, "checksum": "left", "columns": ["id"]}
        changed = {**initial, "checksum": "right"}
        counts = [initial, changed]
        if retry:
            counts += [initial, initial if retry == "match" else changed]
        channel = {
            "Source_UUID": source_uuid,
            "Source_Log_File": "binlog.000001",
            "Read_Source_Log_Pos": 100,
            "Relay_Source_Log_File": "binlog.000001",
            "Exec_Source_Log_Pos": applied,
        }
        with (
            patch("mysql_parity.database_identity", side_effect=[("left", "db"), ("right", "db")]),
            patch("mysql_parity.source_position", side_effect=positions or [("binlog.000001", 100)] * 2),
            patch("mysql_parity.source_commits_visible", return_value=commits_visible),
            patch("mysql_parity.tables", return_value={"example"}),
            patch("mysql_parity.table_summary", side_effect=counts) as summarize_table,
            patch("mysql_parity.replica_lag", return_value={"state": "available", "seconds": 0}),
            patch("mysql_parity.replication_status", return_value=[channel]),
        ):
            report = compare(source, target, set(), None, catch_up_timeout=0, metadata=mock_metadata)
        self.assertEqual(summarize_table.call_count, len(counts))
        self.assertEqual(source.start_transaction.call_count, 2 if retry else 1)
        self.assertEqual(target.start_transaction.call_count, 2 if retry else 1)
        return report

    def test_transient_mismatch_clears_after_apply(self):
        report = self.compare_replica(applied=100, retry="match")
        self.assertEqual(report["status"], "MATCH")
        self.assertEqual(report["tables"][0]["status"], "MATCH")
        self.assertEqual(report["drift_confirmation"]["state"], "applied")

    def test_persistent_mismatch_after_apply_is_drift(self):
        report = self.compare_replica(applied=100, retry="drift")
        self.assertEqual(report["status"], "DRIFT")
        self.assertEqual(report["tables"][0]["status"], "DRIFT")

    def test_received_but_not_applied_times_out_without_drift(self):
        report = self.compare_replica(applied=99)
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["tables"][0]["status"], "UNCONFIRMED")
        self.assertEqual(report["drift_confirmation"]["state"], "timed_out")

    def test_unavailable_position_is_not_drift(self):
        report = self.compare_replica(applied=100, positions=[None])
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["drift_confirmation"]["state"], "position_unavailable")

    def test_position_read_timeout_does_not_abort_scan(self):
        report = self.compare_replica(applied=100, positions=[ReadTimeoutError()])
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["drift_confirmation"]["state"], "position_unavailable")

    def test_position_from_other_source_is_not_accepted(self):
        report = self.compare_replica(applied=100, source_uuid="different")
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["drift_confirmation"]["state"], "position_unavailable")

    def test_in_flight_commit_does_not_confirm_drift_at_unchanged_binlog_position(self):
        report = self.compare_replica(applied=100, retry="drift", commits_visible=False)
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["tables"][0]["status"], "UNCONFIRMED")
        self.assertEqual(report["drift_confirmation"]["state"], "source_commit_in_flight")

    def test_source_without_gtids_cannot_confirm_drift(self):
        report = self.compare_replica(applied=100, retry="drift", commits_visible=None)
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["drift_confirmation"]["state"], "commit_visibility_unavailable")

    def test_new_source_writes_make_persistent_mismatch_inconclusive(self):
        report = self.compare_replica(applied=100, retry="drift",
                                      positions=[("binlog.000001", 100), ("binlog.000001", 200)])
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual(report["tables"][0]["status"], "UNCONFIRMED")
        self.assertEqual(report["drift_confirmation"]["state"], "source_advanced")

    def test_retry_does_not_carry_over_a_match_from_first_scan(self):
        with (
            patch("mysql_parity.database_identity", side_effect=[("left", "db"), ("right", "db")]),
            patch("mysql_parity.source_position",
                  side_effect=[("binlog.000001", 100), ("binlog.000001", 200)]),
            patch("mysql_parity.source_commits_visible", return_value=True),
            patch("mysql_parity.tables", return_value={"first", "second"}),
            patch("mysql_parity.table_summary", side_effect=[
                "source", "pending", "same", "same",
                "source", "source", "source", "pending",
            ]),
            patch("mysql_parity.replica_lag", return_value={"state": "available", "seconds": 0}),
            patch("mysql_parity.wait_for_position", return_value="applied"),
        ):
            report = compare(MagicMock(), MagicMock(), set(), None, metadata=mock_metadata)
        self.assertEqual(report["status"], "LAG_FAILED")
        self.assertEqual({entry["table"]: entry["status"] for entry in report["tables"]},
                         {"first": "MATCH", "second": "UNCONFIRMED"})
        self.assertEqual(report["drift_confirmation"]["new_mismatches"], ["second"])

    def test_late_checkpoint_does_not_pass_and_poll_uses_remaining_budget(self):
        channel = {"Source_UUID": "left", "Relay_Source_Log_File": "binlog.000001",
                   "Exec_Source_Log_Pos": 100}
        target = MagicMock()
        with (
            patch("mysql_parity.time.monotonic", side_effect=[0, 2, 6]),
            patch("mysql_parity.replication_status", return_value=[channel]) as status,
        ):
            result = wait_for_position(target, "left", ("binlog.000001", 100), 5, False)
        self.assertEqual(result, "timed_out")
        status.assert_called_once_with(target, timeout=3)

    def test_connection_setup_uses_catch_up_budget(self):
        reader = MagicMock()
        with (
            patch("mysql_parity.connect", return_value=MagicMock()) as connect,
            patch("mysql_parity.time.monotonic", side_effect=[2, 6]),
        ):
            with self.assertRaises(ReadTimeoutError):
                read_metadata("TARGET_MYSQL", "right", reader, deadline=5)
        connect.assert_called_once_with("TARGET_MYSQL", connection_timeout=3, read_timeout=3)
        reader.assert_not_called()


if __name__ == "__main__":
    unittest.main()
