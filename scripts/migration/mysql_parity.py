#!/usr/bin/env python3
import argparse
import hashlib
import ipaddress
import json
import os
import struct
import sys
from datetime import datetime, timezone

try:
    import mysql.connector
    from mysql.connector import Error, errorcode
except ImportError:
    CONNECTOR_AVAILABLE = False
else:
    CONNECTOR_AVAILABLE = True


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


def connect(prefix):
    host = os.environ.get(f"{prefix}_HOST", "127.0.0.1")
    ca = os.environ.get(f"{prefix}_SSL_CA")
    if not ca and not is_loopback(host) and os.environ.get(f"{prefix}_ALLOW_INSECURE") != "1":
        raise ValueError(f"{prefix}_SSL_CA is required for a non-loopback host "
                         f"unless {prefix}_ALLOW_INSECURE=1")
    return mysql.connector.connect(
        host=host,
        port=int(os.environ.get(f"{prefix}_PORT", "3306")),
        database=os.environ.get(f"{prefix}_DATABASE", "snowman"),
        user=os.environ[f"{prefix}_USER"],
        password=os.environ[f"{prefix}_PASSWORD"],
        charset="utf8mb4",
        time_zone="+00:00",
        connection_timeout=10,
        read_timeout=60,
        ssl_ca=ca,
        ssl_verify_cert=bool(ca),
        ssl_verify_identity=bool(ca),
    )


def replica_lag(target):
    with target.cursor(dictionary=True) as cursor:
        try:
            try:
                cursor.execute("SHOW REPLICA STATUS")
            except Error as exc:
                if exc.errno != errorcode.ER_PARSE_ERROR:
                    raise
                cursor.execute("SHOW SLAVE STATUS")
            channels = cursor.fetchall()
        except Error as exc:
            if exc.errno != errorcode.ER_SPECIFIC_ACCESS_DENIED_ERROR:
                raise
            return {"state": "permission_denied", "seconds": None}

    if not channels:
        return {"state": "not_a_replica", "seconds": None}
    lag = []
    for channel in channels:
        seconds = channel.get("Seconds_Behind_Source", channel.get("Seconds_Behind_Master"))
        io = channel.get("Replica_IO_Running", channel.get("Slave_IO_Running"))
        sql = channel.get("Replica_SQL_Running", channel.get("Slave_SQL_Running"))
        if io != "Yes" or sql != "Yes" or seconds is None:
            return {"state": "unhealthy_or_unknown", "seconds": None}
        lag.append(seconds)
    return {"state": "available", "seconds": max(lag)}


def sample_lag(target):
    try:
        lag = replica_lag(target)
    except Error as exc:
        lag = {"state": "query_failed", "seconds": None, "mysql_errno": exc.errno}
    return {**lag, "sampled_at": datetime.now(timezone.utc).isoformat()}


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


def compare(source, target, excluded, max_lag):
    if database_identity(source) == database_identity(target):
        raise ValueError("Source and target resolve to the same MySQL server and schema")
    before = sample_lag(target)
    for connection in (source, target):
        connection.start_transaction(
            consistent_snapshot=True, isolation_level="REPEATABLE READ", readonly=True
        )
    source_tables, target_tables = tables(source), tables(target)
    names = source_tables | target_tables
    unknown = excluded - names
    if unknown:
        raise ValueError(f"Excluded tables not found: {', '.join(sorted(unknown))}")
    if not names - excluded:
        raise ValueError("No base tables to compare")

    results = []
    for name in sorted(names - excluded):
        left = table_summary(source, name) if name in source_tables else None
        right = table_summary(target, name) if name in target_tables else None
        results.append({
            "table": name, "status": "MATCH" if left == right else "DRIFT",
            "source": left, "target": right,
        })
    after = sample_lag(target)
    lag_ok = max_lag is None or all(
        sample["seconds"] is not None and sample["seconds"] <= max_lag
        for sample in (before, after)
    )
    drift = any(table["status"] == "DRIFT" for table in results)
    return {
        "status": "DRIFT" if drift else "MATCH" if lag_ok else "LAG_FAILED",
        "tables": results, "excluded_tables": sorted(excluded),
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
            report = compare(source, target, set(args.exclude_table), args.max_lag_seconds)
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
