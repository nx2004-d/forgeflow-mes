"""Only synthetic file inventories and static text are used. Deployment scripts are never invoked."""

from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from scripts import migration_diff


class MigrationDiffTest(TestCase):
    @staticmethod
    def merged_fixture():
        files = dict(list(migration_diff.manifest(migration_diff.MIGRATIONS).items())[:98])
        rows = [f"{name}\t{checksum}\t{'baseline' if i < 68 else 'applied'}"
                for i, (name, checksum) in enumerate(files.items())]
        return files, rows[:94], rows[94:]

    def test_known_backfills_remain_visible_as_unmatched(self):
        files, common, tail = self.merged_fixture()
        session, templates, history, legacy = list(files)[94:]
        for suffix, missing, backfill in (
            ([0], [templates, history, legacy], []),       # 46032be
            ([1], [session, history, legacy], [session]),
            ([1, 3], [session, history], [session, history]),  # d90685a
            ([0, 2], [templates, legacy], [templates]),  # 8a28abb
            ([0, 1, 3], [history], [history]),
            ([0, 1, 2], [legacy], []),
            ([0, 1, 2, 3], [], []),
        ):
            with self.subTest(suffix=suffix):
                report = migration_diff.compare(files, common + [tail[i] for i in suffix])
                self.assertEqual(not missing, report["matched"])
                self.assertEqual(missing, report["unrecorded"])
                self.assertEqual(backfill, report["historicalGaps"])
                self.assertEqual(backfill, report["knownBackfill"])

    def test_unverified_gaps_are_never_recognized(self):
        files, common, (session, templates, history, legacy) = self.merged_fixture()
        for rows in (
            common + [history], common + [templates, history], common + [session, legacy],
            common[:-1] + [templates, legacy], common + [templates.replace("applied", "baseline"), legacy],
            common + [templates, legacy, session.replace("applied", "failed")],
            common + [session, history, templates.replace("applied", "running")],
            common + [session, history.replace(history.split("\t")[1], "0" * 64)],
        ):
            with self.subTest(tail=rows[93:]):
                report = migration_diff.compare(files, rows)
                self.assertFalse(report["matched"])
                self.assertEqual([], report["knownBackfill"])
        future = {**files, "20261230_01_future.sql": "a" * 64}
        ledger = common + [templates, legacy]
        self.assertEqual(list(files)[94:97:2], migration_diff.compare(future, ledger)["knownBackfill"])
        future[session.split("\t")[0]] = "b" * 64
        self.assertEqual([], migration_diff.compare(future, ledger)["knownBackfill"])

    def test_repeatable_read_only_diff_and_fail_closed_exit(self):
        with TemporaryDirectory() as folder, patch.object(migration_diff, "MIGRATIONS", Path(folder)):
            root = Path(folder)
            for name in ("20261201_a.sql", "20261201_b.sql", "20261226_c.sql"):
                (root / name).write_bytes(b"SELECT 1;\n")
            files = migration_diff.manifest(root)
            ledger = root / "ledger.tsv"
            rows = [f"{name}\t{digest}\tapplied\n" for name, digest in files.items()]
            ledger.write_text("".join(rows), encoding="utf8")
            before = {f.name: f.read_bytes() for f in root.iterdir()}
            with redirect_stdout(StringIO()):
                for _ in range(2):
                    self.assertEqual(0, migration_diff.main(["--ledger", str(ledger)]))
            self.assertEqual(before, {f.name: f.read_bytes() for f in root.iterdir()})
            self.assertEqual(["20261201_b.sql"], migration_diff.compare(files, rows[::2])["historicalGaps"])
            self.assertEqual(["20261226_c.sql"], migration_diff.compare(files, rows[:2])["unrecorded"])
            (root / "20261201_a.sql").write_bytes(b"SELECT 2;\n")
            with redirect_stdout(StringIO()):
                self.assertEqual(1, migration_diff.main(["--ledger", str(ledger)]))
            self.assertEqual(["20261201_a.sql"], migration_diff.compare(migration_diff.manifest(root), rows)["changed"])
            ledger.write_text("", encoding="utf8")
            with redirect_stderr(StringIO()), self.assertRaises(SystemExit) as error:
                migration_diff.main(["--ledger", str(ledger)])
            self.assertEqual(2, error.exception.code)

    def test_unfinished_unknown_and_malformed_entries(self):
        name = "20261201_a.sql"
        row = f"{name}\t{'a' * 64}\t"
        files = {name: "a" * 64}
        for status in ("failed", "running"):
            report = migration_diff.compare(files, [row + status])
            self.assertFalse(report["matched"])
            self.assertEqual({name: status}, report["unfinished"])
        self.assertTrue(migration_diff.compare(files, [row + "baseline"])["matched"])
        self.assertEqual([name], migration_diff.compare({}, [row + "applied"])["absentFromRepository"])
        for rows in ([], [row + "unknown"], ["untrusted input"], [row + "applied"] * 2):
            with self.assertRaises(ValueError):
                migration_diff.compare(files, rows)

    def test_retired_entry_points_only_throw(self):
        for name in ("deploy-prod.ps1", "deploy-coloring.ps1"):
            lines = (Path(__file__).parent / name).read_text(encoding="utf-8-sig").splitlines()
            code = [line for line in lines if line.strip() and not line.startswith("#")]
            self.assertEqual(1, len(code))
            self.assertTrue(re.fullmatch(r"throw '[^']+已停用[^']+'", code[0]))
