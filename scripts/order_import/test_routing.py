"""Synthetic checks for the import adapter. No external workbook or database required."""

import itertools
import re
import sqlite3
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import openpyxl

from . import current

WORKSHOPS = [
    {"workshop_id": n, "workshop_code": f"FORGEFLOW-N{n:03d}", "workshop_name": f"车间{n}"}
    for n in (1, 2, 5, 8, 9, 11, 13, 14, 15, 16, 17, 20, 21, 25, 26)
]
SOURCE = {"craft": "烤漆", "material": "铁", "needs_print": 0, "quantity": 12}
TEMPLATE = {"id": 7, "version": 3, "extras": "[]"}


class ImportRoutingTest(unittest.TestCase):
    def setUp(self):
        self.read = self.enter_patch("fetch")
        self.write = self.enter_patch("execute")
        self.write.return_value = 42

    def enter_patch(self, name):
        mock = patch.object(current, name)
        self.addCleanup(mock.stop)
        return mock.start()

    def writes(self, table):
        return [
            call.args[2]
            for call in self.write.call_args_list
            if f"INSERT INTO {table}(" in call.args[1]
        ]

    def test_fresh_and_upgrade_views_match_the_print_intent_examples(self):
        sql = Path(__file__).resolve().parents[2] / "backend" / "sql"
        migration = (sql / "migrations" / "20261226_05_history_print_intent.sql").read_text(encoding="utf-8")
        start = "CREATE OR REPLACE SQL SECURITY INVOKER VIEW"
        view = migration[migration.index(start):].strip()
        self.assertIn(view, (sql / "forgeflow_schema.sql").read_text(encoding="utf-8"))
        # Exercise the view's branches without a MySQL connection. Emulate only the functions it uses.
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        def pattern(expr):
            return re.compile(expr.replace("[[:space:]]", r"\s"), re.I)
        db.create_function("regexp", 2, lambda expr, value: bool(pattern(expr).search(value)))
        db.create_function("regexp_like", 3, lambda value, expr, _: bool(pattern(expr).search(value)))
        db.create_function("regexp_replace", 6, lambda value, expr, sub, *_: pattern(expr).sub(sub, value))
        db.create_function("if", 3, lambda condition, yes, no: yes if condition else no)
        db.create_function("concat_ws", -1, lambda sep, *values: sep.join(v for v in values if v is not None))
        db.create_function("floor", 1, int)
        db.execute("CREATE TABLE pro_workorder(workorder_id,process_requirements,material_description,"
                   "quantity_specified,quantity,production_instructions,remark)")
        db.execute(view.replace(start, "CREATE VIEW"))
        cases = [("不印刷", None, 0), ("无需 UV 印刷", None, 0), ("取消数码印刷", None, 0),
                 ("胶印", None, 1), ("Offset Print", None, 1), ("需要 uv 印刷", None, 1),
                 ("仅印样", None, None), ("印刷样品待确认", None, None), ("丝网印刷", "取消印刷", None),
                 ("待图稿", None, 0), ("不印刷，改做胶印", None, None)]
        for i, (note, remark, expected) in enumerate(cases):
            db.execute("INSERT INTO pro_workorder VALUES(?,'烤漆','铁',1,12,?,?)", (i, note, remark))
            actual, = db.execute("SELECT needs_print FROM mes_route_source_v WHERE workorder_id=?", (i,)).fetchone()
            self.assertEqual(actual, expected, note)

    def test_workbook_fields_are_persisted_before_route_selection(self):
        with TemporaryDirectory() as folder:
            source = Path(folder) / "synthetic.xlsx"
            book = openpyxl.Workbook()
            sheet = book.active
            sheet.append(current.workbook.MAIN_HEADERS)
            fields = {
                "产品": "样单",
                "工艺": "仿珐琅",
                "材料": "锌合金",
                "备注": "丝印",
                "数量": 12,
                "单价": 2,
            }
            sheet.append([fields.get(name) for name in current.workbook.MAIN_HEADERS])
            book.save(source)
            plan = current.workbook.build_plan(source, sheet.title, Path(folder))
            sheet["J2"] = None
            book.save(source)
            book.close()
            with self.assertRaisesRegex(ValueError, "Quantity"):
                current.workbook.build_plan(source, sheet.title, Path(folder))

        def read(_, sql, args=()):
            if "mes_route_source_v" in sql:
                self.assertEqual(args, (42,))
                insert = self.write.call_args_list[0].args
                self.assertIn("INSERT INTO pro_workorder (", insert[1])
                columns = insert[1].split("(", 1)[1].split(")", 1)[0].split(",")
                saved = dict(zip(columns, insert[2]))
                self.assertEqual(saved["process_requirements"], "仿珐琅")
                self.assertEqual(saved["material_description"], "锌合金")
                self.assertEqual(saved["remark"], "丝印")
                self.assertEqual(
                    (saved["quantity"], saved["quantity_specified"]), (12, 1)
                )
                return [dict(SOURCE, craft="仿珐琅", material="锌合金", needs_print=1)]
            return [TEMPLATE] if "mes_route_template" in sql else WORKSHOPS

        self.read.side_effect = read
        current._insert_order(
            None, plan, plan["rows"][0], 100001, True, "https://example.invalid", True
        )
        stages = self.writes("badge_order_stage")
        self.assertEqual(stages[0][-2:], ("WAIT_RECEIVE", True))
        self.assertTrue(all(row[-2:] == ("BLOCKED", False) for row in stages[1:]))
        self.assertEqual(
            [e[3] for e in self.writes("badge_order_flow_event")],
            ["ORDER_CREATED", "FLOW_STARTED", "HANDOFF_READY"],
        )

    def test_target_combinations_and_stamping(self):
        for craft, material, printing in itertools.product(
            ("烤漆", "仿珐琅"), ("铁", "铜", "铝", "锌合金", "压合金"), (0, 1)
        ):
            with self.subTest(craft=craft, material=material, printing=printing):
                self.write.reset_mock()
                self.read.reset_mock()
                source = dict(
                    SOURCE, craft=craft, material=material, needs_print=printing
                )
                self.read.side_effect = [[source], [TEMPLATE], WORKSHOPS]
                stages, version = current.import_route(None, 31, True)
                self.assertEqual(version, "multi-v1")
                alloy = material in ("锌合金", "压合金")
                method = "合金模" if alloy else "压模"
                self.assertEqual(
                    self.read.call_args_list[1].args[2], (craft, method, printing)
                )
                expected = [1, 2, 25 if alloy else 5]
                expected += (
                    [8, 9, 11, 13, 14, 26]
                    if craft == "烤漆"
                    else [11, 13, 14, 26, 8, 9]
                )
                expected += [15, 16, 17] if printing else []
                self.assertEqual(
                    [s["workshop_id"] for s in stages], expected + [20, 21]
                )
                self.assertEqual(
                    self.writes("mes_order_route"),
                    [(31, craft, material, printing, 7, 3)],
                )
                group = "IRON" if material == "铁" else "OTHER"
                self.assertEqual(
                    self.writes("mes_stamping_order"),
                    [] if alloy else [(31, 12, group)],
                )

    def test_extras_are_ordered_and_cannot_follow_packaging(self):
        codes = current.route_codes("烤漆", "压模", 1)
        one = {"afterCode": "FORGEFLOW-N001", "name": "复核", "workshopId": 2}
        two = dict(one, name="确认")
        stages = current.route_departments(WORKSHOPS, codes, [one, two])
        self.assertEqual(
            [s["workshop_name"] for s in stages[:4]], ["车间1", "复核", "确认", "车间2"]
        )
        self.assertEqual(stages[1]["workshop_code"], "FORGEFLOW-EXTRA")
        after_qc = current.route_departments(
            WORKSHOPS, codes, [dict(one, afterCode="FORGEFLOW-N026")]
        )
        self.assertEqual(after_qc[9]["workshop_name"], "复核")
        with self.assertRaises(ValueError):
            current.route_departments(WORKSHOPS, codes, [one] * 31)
        for bad in (
            *(
                dict(one, afterCode=f"FORGEFLOW-N{n:03d}")
                for n in (8, 11, 13, 14, 15, 16, 20, 21)
            ),
            dict(one, name="字" * 41),
            dict(one, name="印刷"),
            dict(one, name="包装品检"),
            dict(one, workshopId=999),
            dict(one, name=" "),
        ):
            with self.assertRaises(ValueError):
                current.route_departments(WORKSHOPS, codes, [bad])

    def test_ambiguous_or_unconfigured_holds_without_handoff(self):
        for fields in (
            {"material": None},
            {"needs_print": None},
            {"craft": "待核对"},
            {"quantity": None},
            {"quantity": 0},
            {"quantity": 1.5},
            {},
        ):
            with self.subTest(fields=fields):
                self.write.reset_mock()
                self.read.side_effect = [
                    [dict(SOURCE, **fields)],
                    *([] if fields else [[]]),
                    WORKSHOPS,
                ]
                current.initialize_flow(
                    None, 31, "mock", "hash", 2, "https://example.invalid", True
                )
                (flow,) = self.writes("badge_order_flow")
                self.assertEqual(
                    (flow[1], flow[-2], flow[-1]), ("ON_HOLD", True, "route-review")
                )
                (stage,) = self.writes("badge_order_stage")
                self.assertEqual(
                    (stage[4], stage[6], stage[7]), ("FORGEFLOW-N001", "ROUTE_HOLD", False)
                )
                self.assertEqual(
                    [e[3] for e in self.writes("badge_order_flow_event")],
                    ["ORDER_CREATED", "ROUTE_REVIEW_REQUIRED"],
                )
                self.assertFalse(self.writes("mes_stamping_order"))
                self.assertEqual(
                    self.writes("mes_order_route"), [(31, None, None, None, None, None)]
                )

    def test_old_schema_and_unknown_craft_keep_legacy_route(self):
        for upgraded in (False, True):
            self.read.side_effect = (
                [[dict(SOURCE, craft=None)]] if upgraded else []
            ) + [WORKSHOPS[:-2]]
            stages, version = current.import_route(None, 31, upgraded)
            self.assertEqual(version, "artwork-first")
            self.assertEqual(stages, WORKSHOPS[:-2])
            self.assertIn("ROUTE_ONLY", self.read.call_args.args[1])
            self.write.assert_not_called()

    def test_incomplete_migration_and_query_errors_never_fall_back(self):
        self.read.side_effect = [[], []]
        self.assertFalse(current.routing_enabled(None))
        self.read.side_effect = [[], [{"marker": 1}]]
        with self.assertRaises(ValueError):
            current.routing_enabled(None)
        self.read.side_effect = [[{"name": "mes_route_source_v", "engine": None}]]
        with self.assertRaises(ValueError):
            current.routing_enabled(None)
        self.read.side_effect = RuntimeError("view unavailable")
        with self.assertRaises(RuntimeError):
            current.import_route(None, 31, True)
        self.write.assert_not_called()

    def test_verify_held_active_and_legacy_orders_in_one_batch(self):
        first = {"first_code": "FORGEFLOW-N001"}
        held = dict(
            first,
            template_version="route-review",
            stage_status="ROUTE_HOLD",
            flow_status="ON_HOLD",
            at_first=1,
            handed_off_at=None,
            total=1,
        )
        self.read.return_value = [
            held,
            dict(first, template_version="multi-v1", tail_count=2),
            dict(first, template_version="artwork-first", second_code="FORGEFLOW-N002"),
        ]
        current.verify_flows(None, "hash")
        held["handed_off_at"] = "unexpected"
        with self.assertRaises(ValueError):
            current.verify_flows(None, "hash")
