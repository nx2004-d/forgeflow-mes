"""Historical 27-column intake against synthetic workbooks and an in-memory journal."""

import datetime
from decimal import Decimal
from io import BytesIO
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
import zipfile

from openpyxl import Workbook
from openpyxl.drawing.image import Image as Embedded
from PIL import Image

from . import current, workbook


class WorkbookTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def plan(self, *rows, pictures=(), width=12, cached=None):
        book = Workbook()
        sheet = book.active
        sheet.append(workbook.MAIN_HEADERS)
        sheet.column_dimensions["B"].width = width
        for changes in rows:
            row = {"产品": "合成样单", "数量": 10, "单价": 2, "模费": 1, "打样": 2, "运费": 3, **changes}
            sheet.append([row.get(name) for name in workbook.MAIN_HEADERS])
        for index, image in enumerate(pictures, 2):
            sheet.add_image(Embedded(BytesIO(image)), f"K{index}")
        path = self.root / f"source-{width}.xlsx"
        book.save(path)
        book.close()
        if cached is not None:
            with zipfile.ZipFile(path) as reader:
                contents = {name: reader.read(name) for name in reader.namelist()}
            part = "xl/worksheets/sheet1.xml"
            contents[part], changed = re.subn(b"</f><v></v>", f"</f><v>{cached}</v>".encode(), contents[part], count=1)
            self.assertEqual(changed, 1)
            with zipfile.ZipFile(path, "w") as writer:
                for name, data in contents.items():
                    writer.writestr(name, data)
        return workbook.build_plan(path, sheet.title, self.root / "images")

    def test_source_manual_formula_surcharge_blanks_and_half_cent_stay_separate(self):
        plan = self.plan(
            {"金额": 19, "含样运金额": 24},
            {"金额": "=J3*M3+N3+7", "含样运金额": "=Q3+O3+P3"},
            {},
            {"数量": 1, "单价": 1.005, "金额": "=J5*M5+N5", "含样运金额": "=SUM(Q5,O5:P5)"},
        )
        for row, pair in zip(plan["rows"], [(19, 24), (28, 33), (None, None), (Decimal("2.01"), Decimal("7.01"))]):
            finance = row["finance"]
            self.assertEqual((finance["amount"], finance["amount_with_sample_freight"]), pair)
        manual, formula, blank, rounded = (row["raw"] for row in plan["rows"])
        self.assertEqual((manual["fields"]["金额"], manual["fields"]["含样运金额"]), (19, 24))
        self.assertEqual(formula["cell_metadata"]["金额"]["formula"], "=J3*M3+N3+7")
        self.assertIsNone(formula["fields"]["金额"])
        self.assertEqual(formula["derived_history"]["amounts"]["金额"]["formulaResult"], "28")
        self.assertEqual(manual["derived_history"]["amounts"]["金额"]["estimate"], "21.00")
        self.assertEqual(blank["derived_history"]["amounts"]["金额"]["source"], "blank")
        self.assertFalse(rounded["derived_history"]["amounts"]["金额"]["review"])
        with patch.object(current, "fetch", return_value=[]):
            with self.assertRaises(current.ReviewRequired) as blocked:
                current._review(None, plan, None)
            self.assertEqual([item["row"] for item in blocked.exception.rows], [2, 3])
            accepted = current._review(None, plan, blocked.exception.token)
            self.assertEqual(accepted["rows"], blocked.exception.rows)

    def test_pre_upgrade_exact_retry_accepts_equivalent_old_formula_metadata_only(self):
        row = self.plan({"金额": "=J2*M2+N2", "含样运金额": "=SUM(Q2,O2:P2)"})["rows"][0]
        stored = current.decode(current.canonical(row["raw"]))
        stored["derived_history"].pop("amounts")
        for header, amount in (("金额", 21), ("含样运金额", 26)):
            stored["fields"][header] = amount
            stored["cell_metadata"][header]["cached_value_recomputed"] = amount
        self.assertTrue(current.same_source(stored, row))
        stored["fields"]["图号"] = "DIFFERENT"
        self.assertFalse(current.same_source(stored, row))
        stored["fields"]["图号"] = None
        stored["fields"]["金额"] = stored["cell_metadata"]["金额"]["cached_value_recomputed"] = 20
        self.assertFalse(current.same_source(stored, row))

    def test_unverified_formula_without_cache_stops_and_stale_cache_needs_review(self):
        with self.assertRaisesRegex(ValueError, "第 2 行.*金额公式"):
            self.plan({"金额": "=J3*M3+N3"})
        plan = self.plan({"金额": "=J2*M2+N2"}, cached=18)
        row = plan["rows"][0]
        self.assertEqual(row["raw"]["fields"]["金额"], 18)
        details = row["raw"]["derived_history"]["amounts"]["金额"]
        self.assertEqual(details["formulaResult"], "21")
        self.assertEqual(details["proposed"], "18.00")
        self.assertTrue(details["review"])

    def test_text_excel_cross_year_empty_invalid_and_ambiguous_dates(self):
        plan = self.plan(
            {"下单日期": "2026-12-01", "交期": "2027/1/2"},
            {"下单日期": datetime.date(2026, 12, 1), "交期": datetime.date(2027, 1, 2)},
            {"下单日期": "  "},
        )
        for row in plan["rows"][:2]:
            self.assertEqual(row["sheet"]["order_date"], "2026-12-01")
            self.assertEqual(row["sheet"]["request_date"], "2027-01-02")
        self.assertIsNone(plan["rows"][2]["sheet"]["order_date"])
        self.assertIsNone(plan["rows"][2]["sheet"]["request_date"])
        self.assertEqual(plan["rows"][0]["raw"]["fields"]["交期"], "2027/1/2")
        for field, value in (("下单日期", "12/1/26"), ("交期", "2026-02-29"), ("交期", "=TODAY()")):
            with self.assertRaisesRegex(ValueError, f"第 3 行.*{field}"):
                self.plan({}, {field: value})

    @staticmethod
    def picture(fmt):
        stream = BytesIO()
        Image.new("RGB", (8, 8), "blue").save(stream, fmt)
        return stream.getvalue()

    def test_original_images_and_content_types_survive_the_write_path(self):
        originals = [self.picture("JPEG"), self.picture("PNG")]
        plan = self.plan({}, {}, pictures=originals)
        root = self.root / "assets"
        for index, anchor in enumerate(plan["anchors"]):
            with patch.object(current, "execute", return_value=91) as write:
                current._insert_artwork(None, plan, anchor, 31 + index, root, [])
            args = write.call_args_list[0].args[2]
            suffix, mime = [(".jpg", "image/jpeg"), (".png", "image/png")][index]
            self.assertTrue(args[2].endswith(suffix))
            self.assertTrue(args[3].endswith(suffix))
            self.assertEqual(args[4], mime)
            saved = root / args[3]
            self.assertEqual(saved.read_bytes(), originals[index])
            self.assertEqual(workbook.digest_file(saved), anchor["sha256"])
            with Image.open(str(saved) + ".thumb.png") as thumbnail:
                self.assertEqual(thumbnail.format, "PNG")
                thumbnail.verify()
        self.assertEqual(len(plan["anchors"]), 2)

    def test_width_only_change_needs_specific_acceptance_but_a_different_order_or_photo_does_not(self):
        jpg, png = self.picture("JPEG"), self.picture("PNG")
        prior = self.plan({}, pictures=[jpg])
        new = self.plan({}, width=38, pictures=[jpg])
        self.assertNotEqual(prior["sha"], new["sha"])
        history = {"source_sha256": prior["sha"], "source_row": 2, "serial_no": 100001,
                   "workorder_id": 73, "raw_source": current.canonical(prior["rows"][0]["raw"]),
                   "source_hash": prior["anchors"][0]["sha256"]}
        with patch.object(current, "fetch", return_value=[history]):
            with self.assertRaises(current.ReviewRequired) as blocked:
                current._review(None, new, None)
            decision = current._review(None, new, blocked.exception.token)
            self.assertEqual(decision["rows"][0]["similarOrders"][0]["serialNo"], "100001")
            with self.assertRaises(current.ReviewRequired):
                current._review(None, self.plan({}, width=39, pictures=[jpg]), blocked.exception.token)
            self.assertIsNone(current._review(None, self.plan({"图号": "OTHER"}, pictures=[jpg]), None))
            self.assertIsNone(current._review(None, self.plan({}, pictures=[png]), None))

    def test_review_precedes_order_numbers_and_writes_and_exact_retry_does_not_reinsert(self):
        plan = self.plan({"金额": 19})
        db = Mock(open=True)
        args = (db, plan, {}, self.root / "assets", self.root / "archive", "synthetic", "https://example.invalid")
        start = [[{"acquired": 1}], [{"current_value": 100000}]]
        with patch.object(current, "fetch", side_effect=start + [[{"n": 0}], [], [], []]), \
             patch.object(current, "execute") as write:
            with self.assertRaises(current.ReviewRequired) as blocked:
                current._import_plan(*args)
            write.assert_not_called()
            self.assertFalse(args[4].exists())
            db.rollback.assert_called_once()
        with patch.object(current, "fetch", side_effect=start + [[{"n": 0}], [], [], [{"n": 100000}], []]), \
             patch.object(current, "execute") as write, patch.object(current, "_insert_order", return_value=31), \
             patch.object(current, "routing_enabled", return_value=False), patch.object(current, "verify", return_value={}):
            self.assertFalse(current._import_plan(*args, review_token=blocked.exception.token)["already_imported"])
            audit, = [call.args[2] for call in write.call_args_list if "history_import_audit" in call.args[1]]
            self.assertEqual(current.decode(audit[1])["review"]["token"], blocked.exception.token)
        with patch.object(current, "fetch", side_effect=start + [[{"n": 1}], [{"source_sha256": plan["sha"]}], []]), \
             patch.object(current, "execute") as write, patch.object(current, "verify", return_value={}) as verify:
            self.assertTrue(current._import_plan(*args)["already_imported"])
            verify.assert_called_once()
            write.assert_not_called()
