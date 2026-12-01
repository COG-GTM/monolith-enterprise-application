import argparse
import re
import uuid


def gtid_ranges(gtid_set):
    for group in gtid_set.strip().split(",") if gtid_set.strip() else ():
        sid, *intervals = group.strip().split(":")
        if not re.fullmatch(r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}", sid) or not intervals:
            raise ValueError("Invalid MySQL 8.0 GTID set")
        for interval in intervals:
            match = re.fullmatch(r"([1-9][0-9]*)(?:-([1-9][0-9]*))?", interval)
            if not match:
                raise ValueError("Invalid MySQL 8.0 GTID interval")
            first = int(match[1])
            last = int(match[2]) if match[2] else first
            if first > last or last >= 2**63 - 1:
                raise ValueError("Invalid MySQL 8.0 GTID interval bounds")
            yield uuid.UUID(sid), first, last


def verify(delta, revokes):
    approved = set()
    for revoke in revokes:
        parsed = list(gtid_ranges(revoke))
        if not re.fullmatch(r"[0-9a-fA-F-]+:[0-9]+", revoke) or len(parsed) != 1:
            raise ValueError("Supply one individual GTID per audited REVOKE transaction")
        sid, first, _ = parsed[0]
        if (sid, first) in approved:
            raise ValueError("Duplicate audited REVOKE GTID")
        approved.add((sid, first))

    ranges = list(gtid_ranges(delta))
    if not approved or sum(last - first + 1 for _, first, last in ranges) != len(approved) or not all(
        any(sid == source and first <= gno <= last for source, first, last in ranges)
        for sid, gno in approved
    ):
        raise ValueError("Cloud SQL GTID delta is not exactly the audited REVOKE transactions; do not promote DC")


def main():
    parser = argparse.ArgumentParser(description="Check the Cloud SQL fence GTID delta against audited REVOKE GTIDs")
    parser.add_argument("--delta", required=True, help="GTID_SUBTRACT(post-revoke executed GTIDs, caught-up boundary)")
    parser.add_argument("--revoke", action="append", required=True, help="Individual binlog-audited REVOKE GTID; repeat per transaction")
    args = parser.parse_args()
    try:
        verify(args.delta, args.revoke)
    except ValueError as error:
        parser.exit(1, f"{error}\n")
    print("Cloud SQL GTID delta contains only the audited REVOKE transactions.")


if __name__ == "__main__":
    main()
