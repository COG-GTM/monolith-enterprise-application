#!/usr/bin/env python3
import argparse
import hashlib
import ipaddress
import json
import os
import ssl
import struct
import sys
import time
from datetime import datetime, timezone
from math import ceil

try:
    from mysql.connector import Error, MySQLConnection, errorcode
    from mysql.connector.errors import ConnectionTimeoutError, ReadTimeoutError, WriteTimeoutError
    from mysql.connector.network import MySQLTCPSocket
except ImportError:
    CONNECTOR_AVAILABLE = False
else:
    CONNECTOR_AVAILABLE = True

    class MetadataServerMismatch(Error):
        pass

    class BundleOnlySocket(MySQLTCPSocket):
        def build_ssl_context(self, ssl_ca=None, **options):
            if not ssl_ca:
                return super().build_ssl_context(ssl_ca=ssl_ca, **options)
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
            context.minimum_version = ssl.TLSVersion.TLSv1_2
            try:
                context.load_verify_locations(cafile=ssl_ca)
            except OSError as exc:
                raise ValueError(f"Invalid MySQL CA bundle: {exc}") from exc
            return context

    class ParityConnection(MySQLConnection):
        def _get_connection(self):
            connection = BundleOnlySocket(host=self.server_host, port=self.server_port)
            connection.set_connection_timeout(self._connection_timeout)
            return connection


EXIT_CODES = {"MATCH": 0, "DRIFT": 1, "LAG_FAILED": 2, "ERROR": 3}


class ArgumentParser(argparse.ArgumentParser):
    def error(self, message):
        self.print_usage(sys.stderr)
        self.exit(EXIT_CODES["ERROR"], f"error: {message!a}\n")


def is_loopback(host):
    try:
        address = ipaddress.ip_address(host)
    except ValueError:
        return False
    if address.version == 4:
        return address.is_loopback
    return address == ipaddress.IPv6Address("::1")


def connect(prefix, *, connection_timeout=10, read_timeout=60):
    host = os.environ.get(f"{prefix}_HOST", "127.0.0.1")
    ca = os.environ.get(f"{prefix}_SSL_CA")
    if not ca and not is_loopback(host) and os.environ.get(f"{prefix}_ALLOW_INSECURE") != "1":
        raise ValueError(f"{prefix}_SSL_CA is required for a non-loopback host "
                         f"unless {prefix}_ALLOW_INSECURE=1")
    return ParityConnection(
        host=host,
        port=int(os.environ.get(f"{prefix}_PORT", "3306")),
        database=os.environ.get(f"{prefix}_DATABASE", "snowman"),
        user=os.environ[f"{prefix}_USER"],
        password=os.environ[f"{prefix}_PASSWORD"],
        charset="utf8mb4",
        time_zone="+00:00",
        connection_timeout=connection_timeout,
        read_timeout=read_timeout,
        ssl_ca=ca,
        ssl_verify_cert=bool(ca),
        ssl_verify_identity=bool(ca),
    )


def replication_status(target, timeout=None):
    read_timeout, write_timeout = target.read_timeout, target.write_timeout
    if timeout is not None:
        target.read_timeout = target.write_timeout = timeout
    try:
        with target.cursor(dictionary=True) as cursor:
            try:
                cursor.execute("SHOW REPLICA STATUS")
            except Error as exc:
                if exc.errno != errorcode.ER_PARSE_ERROR:
                    raise
                cursor.execute("SHOW SLAVE STATUS")
            return cursor.fetchall()
    finally:
        if timeout is not None:
            target.read_timeout, target.write_timeout = read_timeout, write_timeout


def replica_lag(target, source_uuid=None):
    try:
        channels = replication_status(target)
    except Error as exc:
        if exc.errno != errorcode.ER_SPECIFIC_ACCESS_DENIED_ERROR:
            raise
        return {"state": "permission_denied", "seconds": None}
    if not channels:
        return {"state": "not_a_replica", "seconds": None}
    if source_uuid is not None:
        channels = channels_from_source(channels, source_uuid)
        if not channels:
            return {"state": "unexpected_source", "seconds": None}
    lag = []
    for channel in channels:
        seconds = channel.get("Seconds_Behind_Source", channel.get("Seconds_Behind_Master"))
        io = channel.get("Replica_IO_Running", channel.get("Slave_IO_Running"))
        sql = channel.get("Replica_SQL_Running", channel.get("Slave_SQL_Running"))
        if isinstance(seconds, str) and seconds.isascii() and seconds.isdecimal() and len(seconds) <= 20:
            seconds = int(seconds)
        if io != "Yes" or sql != "Yes" or type(seconds) is not int or seconds < 0:
            return {"state": "unhealthy_or_unknown", "seconds": None}
        lag.append(seconds)
    return {"state": "available", "seconds": max(lag)}


def read_metadata(prefix, expected_uuid, reader, *args, deadline=None):
    options = {}
    if deadline is not None:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise ReadTimeoutError()
        options = {"connection_timeout": min(10, remaining), "read_timeout": ceil(min(60, remaining))}
    with connect(prefix, **options) as connection:
        if deadline is not None:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise ReadTimeoutError()
            connection.read_timeout = connection.write_timeout = ceil(min(60, remaining))
        if database_identity(connection)[0] != expected_uuid:
            raise MetadataServerMismatch()
        if deadline is not None:
            return reader(connection, *args, deadline=deadline)
        return reader(connection, *args)


def sample_lag(metadata, target_uuid, source_uuid):
    try:
        lag = metadata("TARGET_MYSQL", target_uuid, replica_lag, source_uuid)
    except MetadataServerMismatch:
        lag = {"state": "wrong_server", "seconds": None}
    except Error as exc:
        lag = {"state": "query_failed", "seconds": None, "mysql_errno": exc.errno}
    return {**lag, "sampled_at": datetime.now(timezone.utc).isoformat()}


def source_position(source):
    with source.cursor() as cursor:
        try:
            cursor.execute("SHOW BINARY LOG STATUS")
        except Error as exc:
            if exc.errno != errorcode.ER_PARSE_ERROR:
                raise
            cursor.execute("SHOW MASTER STATUS")
        status = cursor.fetchone()
    return (status[0], status[1]) if status else None


def source_commits_visible(source):
    with source.cursor() as cursor:
        cursor.execute("SELECT @@GLOBAL.gtid_mode = 'ON', @@GLOBAL.gtid_owned = ''")
        gtid_enabled, no_owned_gtids = cursor.fetchone()
    return bool(no_owned_gtids) if gtid_enabled else None


def source_metadata(metadata, source_uuid, reader):
    try:
        return metadata("SOURCE_MYSQL", source_uuid, reader)
    except Error:
        return None


def binlog_file(name):
    if not name:
        return None
    prefix, dot, number = name.rpartition(".")
    return (prefix, int(number)) if dot and number.isdecimal() else None


def channels_from_source(channels, source_uuid):
    return [
        channel for channel in channels
        if channel.get("Source_UUID", channel.get("Master_UUID")) == source_uuid
    ]


def wait_for_position(target, source_uuid, position, timeout, standalone, *, deadline=None):
    if deadline is None:
        deadline = time.monotonic() + timeout
    while True:
        remaining = deadline - time.monotonic()
        if timeout and remaining <= 0:
            return "timed_out"
        poll_timeout = max(1, min(60, int(remaining)))
        try:
            channels = replication_status(target, timeout=poll_timeout)
        except (ReadTimeoutError, WriteTimeoutError):
            return "timed_out"
        except Error:
            return "position_unavailable"
        remaining = deadline - time.monotonic()
        if timeout and remaining <= 0:
            return "timed_out"
        if standalone and not channels:
            return "not_a_replica"
        matching = channels_from_source(channels, source_uuid)
        if position is None or len(matching) != 1:
            return "position_unavailable"
        channel = matching[0]
        applied_file = binlog_file(channel.get("Relay_Source_Log_File", channel.get("Relay_Master_Log_File")))
        required_file = binlog_file(position[0])
        applied_pos = channel.get("Exec_Source_Log_Pos", channel.get("Exec_Master_Log_Pos"))
        if applied_file and required_file and applied_file[0] == required_file[0] and applied_pos is not None:
            if (applied_file[1], applied_pos) >= (required_file[1], position[1]):
                return "applied"
        elif applied_file or not required_file:
            return "position_unavailable"
        if remaining <= 0:
            return "timed_out"
        time.sleep(min(1, remaining))


def tables(connection):
    with connection.cursor() as cursor:
        cursor.execute(
            "SELECT TABLE_NAME FROM information_schema.TABLES "
            "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'"
        )
        return {name for (name,) in cursor}


def database_identity(connection):
    with connection.cursor() as cursor:
        cursor.execute(
            "SELECT @@server_uuid, IF(@@lower_case_table_names = 0, DATABASE(), LOWER(DATABASE()))"
        )
        return cursor.fetchone()


def identifier(name):
    return "`" + name.replace("`", "``") + "`"


def column_expression(name, data_type):
    column = identifier(name)
    return f"{column} + 0E0" if data_type == "float" else column


def summarize(rows):
    count = 0
    total = 0
    for row in rows:
        digest = hashlib.sha256()
        for value in row:
            if value is None:
                digest.update(b"\x00")
            else:
                digest.update(b"\x01")
                digest.update(struct.pack(">Q", len(value)))
                digest.update(value)
        total += int.from_bytes(digest.digest(), "big")
        count += 1
    return {"rows": count, "checksum": f"{total % (1 << 256):064x}"}


def table_summary(connection, table):
    with connection.cursor() as cursor:
        cursor.execute(
            "SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS "
            "WHERE TABLE_SCHEMA = DATABASE() AND BINARY TABLE_NAME = %s",
            (table,),
        )
        columns = sorted(cursor)
    if not columns:
        raise ValueError(f"No visible columns for table {table!r}")
    select = ", ".join(column_expression(name, data_type) for name, data_type in columns)
    with connection.cursor(raw=True) as cursor:
        cursor.execute(f"SELECT {select} FROM {identifier(table)}")
        return {**summarize(cursor), "columns": [name for name, _ in columns]}


def start_snapshot(connection):
    connection.start_transaction(
        consistent_snapshot=True, isolation_level="REPEATABLE READ", readonly=True
    )


def scan_tables(source, target, source_tables, target_tables, names):
    results = []
    for name in sorted(names):
        left = table_summary(source, name) if name in source_tables else None
        right = table_summary(target, name) if name in target_tables else None
        results.append({
            "table": name, "status": "MATCH" if left == right else "MISMATCH",
            "source": left, "target": right,
        })
    return results


def compare(source, target, excluded, max_lag, catch_up_timeout=30, *, metadata=read_metadata):
    source_id = database_identity(source)
    target_id = database_identity(target)
    if source_id == target_id:
        raise ValueError("Source and target resolve to the same MySQL server and schema")
    before = sample_lag(metadata, target_id[0], source_id[0])
    standalone = before["state"] == "not_a_replica"
    start_snapshot(source)
    position = None if standalone else source_metadata(metadata, source_id[0], source_position)
    start_snapshot(target)
    source_tables, target_tables = tables(source), tables(target)
    names = source_tables | target_tables
    unknown = excluded - names
    if unknown:
        raise ValueError(f"Excluded tables not found: {', '.join(sorted(unknown))}")
    if not names - excluded:
        raise ValueError("No base tables to compare")

    results = scan_tables(source, target, source_tables, target_tables, names - excluded)
    mismatched = {entry["table"] for entry in results if entry["status"] == "MISMATCH"}
    confirmation = "not_needed"
    new_mismatches = []
    if mismatched:
        source.rollback()
        target.rollback()
        deadline = time.monotonic() + catch_up_timeout if catch_up_timeout else None
        try:
            confirmation = metadata("TARGET_MYSQL", target_id[0], wait_for_position, source_id[0],
                                    position, catch_up_timeout, standalone, deadline=deadline)
        except (ConnectionTimeoutError, ReadTimeoutError, WriteTimeoutError):
            confirmation = "timed_out"
        except Error:
            confirmation = ("timed_out" if deadline is not None and time.monotonic() >= deadline
                            else "position_unavailable")
        if confirmation == "applied":
            commits_visible = source_metadata(metadata, source_id[0], source_commits_visible)
            start_snapshot(source)
            start_snapshot(target)
            retry_position = source_metadata(metadata, source_id[0], source_position)
            source_tables, target_tables = tables(source), tables(target)
            results = scan_tables(source, target, source_tables, target_tables,
                                  (source_tables | target_tables) - excluded)
            if any(entry["status"] == "MISMATCH" for entry in results):
                if retry_position is None:
                    confirmation = "position_unavailable"
                elif retry_position != position:
                    confirmation = "source_advanced"
                elif commits_visible is None:
                    confirmation = "commit_visibility_unavailable"
                elif not commits_visible:
                    confirmation = "source_commit_in_flight"
        for entry in results:
            if entry["status"] == "MISMATCH":
                if entry["table"] not in mismatched:
                    new_mismatches.append(entry["table"])
                    entry["status"] = "UNCONFIRMED"
                else:
                    entry["status"] = ("DRIFT" if confirmation in ("applied", "not_a_replica")
                                       else "UNCONFIRMED")
    after = sample_lag(metadata, target_id[0], source_id[0])
    lag_ok = all(
        sample["state"] != "wrong_server"
        and (max_lag is None or (sample["seconds"] is not None and sample["seconds"] <= max_lag))
        for sample in (before, after)
    )
    drift = any(table["status"] == "DRIFT" for table in results)
    unconfirmed = any(table["status"] == "UNCONFIRMED" for table in results)
    return {
        "status": "DRIFT" if drift else "MATCH" if lag_ok and not unconfirmed else "LAG_FAILED",
        "tables": results, "excluded_tables": sorted(excluded),
        "drift_confirmation": {
            "state": confirmation, "source_position": position, "new_mismatches": new_mismatches,
        },
        "replication_lag": {
            "before": before, "after": after, "maximum_seconds": max_lag,
            "passes": lag_ok if max_lag is not None else None,
        },
    }


def print_report(report, as_json):
    if as_json:
        print(json.dumps(report))
        return
    if report["status"] == "ERROR":
        print(f"ERROR: {report['error']!a}", file=sys.stderr)
        return
    for entry in report["tables"]:
        print(f"{entry['status']} {entry['table']!a}")
        for side in ("source", "target"):
            summary = entry[side]
            values = "missing" if summary is None else (
                f"rows={summary['rows']} checksum={summary['checksum']}"
            )
            print(f"  {side}: {values}")
        if entry["source"] and entry["target"]:
            if entry["source"]["columns"] != entry["target"]["columns"]:
                print("  column names differ")
    if report["excluded_tables"]:
        print("Excluded tables: " + ", ".join(map(ascii, report["excluded_tables"])))
    print(f"Drift confirmation: {report['drift_confirmation']['state']}")
    if report["drift_confirmation"]["new_mismatches"]:
        print("Mismatches first seen on recheck: "
              + ", ".join(map(ascii, report["drift_confirmation"]["new_mismatches"])))
    lag = report["replication_lag"]
    for phase in ("before", "after"):
        sample = lag[phase]
        seconds = sample["seconds"]
        measurement = f"{seconds}s" if seconds is not None else f"n/a ({sample['state']})"
        print(f"Replication lag ({phase}, {sample['sampled_at']}): {measurement}")
    if lag["passes"] is not None:
        print(f"Replication lag limit {lag['maximum_seconds']}s: {'PASS' if lag['passes'] else 'FAIL'}")
    print(f"Overall: {report['status']}")


def nonnegative_seconds(value):
    seconds = int(value)
    if seconds < 0:
        raise argparse.ArgumentTypeError("lag limit must be non-negative")
    return seconds


def main():
    parser = ArgumentParser(description="Compare MySQL 8 source and target data.")
    parser.add_argument("--json", action="store_true", help="emit a JSON report for automation")
    parser.add_argument("--max-lag-seconds", type=nonnegative_seconds,
                        help="fail if lag exceeds this limit or cannot be measured")
    parser.add_argument("--catch-up-timeout-seconds", type=nonnegative_seconds, default=30,
                        help="seconds to wait for replica apply before rechecking a mismatch (default: 30)")
    parser.add_argument("--exclude-table", action="append", default=[], metavar="NAME",
                        help="skip an explicitly approved table (repeatable)")
    args = parser.parse_args()
    if not CONNECTOR_AVAILABLE:
        print_report({
            "status": "ERROR",
            "error": "Cannot import mysql.connector; install scripts/migration/requirements.txt",
        }, args.json)
        return EXIT_CODES["ERROR"]
    try:
        with connect("SOURCE_MYSQL") as source, connect("TARGET_MYSQL") as target:
            report = compare(source, target, set(args.exclude_table), args.max_lag_seconds,
                             args.catch_up_timeout_seconds)
    except KeyError as exc:
        print_report({"status": "ERROR", "error": f"Missing environment variable {exc.args[0]}"},
                     args.json)
        return EXIT_CODES["ERROR"]
    except (Error, ValueError) as exc:
        print_report({"status": "ERROR", "error": str(exc)}, args.json)
        return EXIT_CODES["ERROR"]
    print_report(report, args.json)
    return EXIT_CODES[report["status"]]


if __name__ == "__main__":
    sys.exit(main())
