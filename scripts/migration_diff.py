"""Compare a sanitized migration ledger with this checkout, without opening any database."""

import argparse
import hashlib
import json
from pathlib import Path
import re


MIGRATIONS = Path(__file__).resolve().parents[1] / "backend/sql/migrations"
NAME = re.compile(r"[0-9]{8}_[a-z0-9_]+\.sql")
MERGED_MANIFEST = "693d75c7c9b39f6a215b0aae35b9e75cd59337dafc4912f60e9593d760176591"


def manifest(directory):
    files = {}
    for path in sorted(directory.glob("*.sql")):
        if path.is_symlink() or not path.is_file() or not NAME.fullmatch(path.name) or len(path.name) > 200:
            raise ValueError("Unexpected file in migration directory")
        files[path.name] = hashlib.sha256(path.read_bytes()).hexdigest()
    if not files:
        raise ValueError("No migration files found")
    return files


def known_backfill(files, recorded, gaps):
    """Identify the two merged branches without hiding gaps or approving execution."""
    if not gaps or not 95 <= len(recorded) <= 97 or len(files) < 98:
        return []
    names = sorted(files)[:98]
    ledger = sorted(recorded)
    if ledger[:94] != names[:94] or any(recorded[name][1] != "applied" for name in ledger[94:]):
        return []
    session, templates, history, legacy = names[94:]
    if ledger[94:] not in ([templates], [templates, legacy], [session, history], [session, templates, legacy]):
        return []
    manifest_bytes = "".join(f"{files[name]}  {name}\n" for name in names).encode("ascii")
    return gaps if hashlib.sha256(manifest_bytes).hexdigest() == MERGED_MANIFEST else []


def compare(files, lines):
    recorded = {}
    for number, line in enumerate(lines, 1):
        fields = line.rstrip("\r\n").split("\t")
        if len(fields) != 3:
            raise ValueError(f"Expected filename, checksum and status in TSV row {number}")
        name, checksum, status = fields
        if (not NAME.fullmatch(name) or len(name) > 200 or name in recorded
                or not re.fullmatch("[0-9a-fA-F]{64}", checksum)
                or status not in {"applied", "baseline", "running", "failed"}):
            raise ValueError(f"Invalid or duplicate migration record in TSV row {number}")
        recorded[name] = (checksum.lower(), status)
    if not recorded:
        raise ValueError("Empty ledger. Verify the database baseline before planning migrations")
    missing = sorted(files.keys() - recorded.keys())
    latest = max(recorded)
    changed = sorted(name for name in files.keys() & recorded.keys() if files[name] != recorded[name][0])
    unfinished = {name: status for name, (_, status) in recorded.items() if status in {"running", "failed"}}
    unknown = sorted(recorded.keys() - files.keys())
    gaps = [name for name in missing if name < latest]
    return {
        "matched": not (missing or changed or unfinished or unknown),
        "repositoryCount": len(files),
        "ledgerCount": len(recorded),
        "unrecorded": missing,
        "historicalGaps": gaps,
        "knownBackfill": [] if changed or unfinished or unknown else known_backfill(files, recorded, gaps),
        "changed": changed,
        "unfinished": unfinished,
        "absentFromRepository": unknown,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--manifest", action="store_true", help="List current SQL filenames and SHA-256 digests only")
    mode.add_argument("--ledger", type=Path, help="Offline UTF-8 TSV with filename, checksum and status, no header")
    args = parser.parse_args(argv)
    try:
        files = manifest(MIGRATIONS)
        if args.manifest:
            print(json.dumps(files, indent=2))
            return 0
        with args.ledger.open(encoding="utf-8-sig") as rows:
            report = compare(files, rows)
    except (OSError, ValueError) as error:
        parser.error(str(error))
    print(json.dumps(report, indent=2))
    return int(not report["matched"])


if __name__ == "__main__":
    raise SystemExit(main())
