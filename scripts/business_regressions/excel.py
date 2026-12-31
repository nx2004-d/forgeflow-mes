"""Import a synthetic order workbook twice and compare the committed records."""

import hashlib
import os
import re
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

from .route import check_standard_route

ROOT = Path(__file__).resolve().parents[2]
HEADERS = (
    "类型",
    "产品",
    "包装",
    "工艺",
    "下单日期",
    "交期",
    "客户",
    "PO#",
    "图号",
    "数量",
    "图稿",
    "备注",
    "单价",
    "模费",
    "打样",
    "运费",
    "金额",
    "含样运金额",
    "已付金额",
    "付款交易号",
    "抛光",
    "电镀",
    "配件",
    "背面",
    "尺寸",
    "材料",
    "厚度",
)
SHEET = "Synthetic Orders"


def check_excel(env):
    server_uuid = env.sql("SELECT @@server_uuid")
    if not re.fullmatch(r"[0-9a-f-]{36}", server_uuid):
        raise RuntimeError(
            "Expected a MySQL server UUID for the isolated Compose database"
        )

    image = subprocess.run(
        [
            "docker",
            "build",
            "--quiet",
            "--file",
            "scripts/order_import/regression.Dockerfile",
            "scripts/order_import",
        ],
        cwd=ROOT,
        stdout=subprocess.PIPE,
        encoding="utf-8",
        check=True,
        timeout=600,
    ).stdout.strip()
    result = subprocess.run(
        [
            "docker",
            "run",
            "--rm",
            "--network",
            f"{env.project}_default",
            "--mount",
            f"type=bind,source={ROOT / 'scripts'},target=/source/scripts,readonly",
            "--workdir",
            "/source",
            "-e",
            "FORGEFLOW_TEST_DB_PASSWORD",
            image,
            "python",
            "-m",
            "scripts.business_regressions.excel",
            server_uuid,
            env.run_id,
        ],
        env={**os.environ, "FORGEFLOW_TEST_DB_PASSWORD": env.config["LOCAL_DB_PASSWORD"]},
        stdout=subprocess.PIPE,
        encoding="utf-8",
        check=True,
        timeout=120,
    )
    return result.stdout.strip()


def _workbook(path, run_id):
    from openpyxl import Workbook

    book = Workbook()
    try:
        sheet = book.active
        sheet.title = SHEET
        sheet.append(HEADERS)
        sheet.append(
            (
                "Badge",
                "Synthetic order A",
                None,
                None,
                None,
                None,
                "Test",
                None,
                f"CI-EXCEL-{run_id}-A",
                10,
                None,
                None,
                2.35,
                5.50,
                2.25,
                4.50,
                "=J2*M2+N2",
                "=SUM(Q2,O2:P2)",
                None,
            )
        )
        sheet.append(
            (
                "Badge",
                "Synthetic order B",
                None,
                None,
                None,
                None,
                "Test",
                None,
                f"CI-EXCEL-{run_id}-B",
                3,
                None,
                None,
                1.15,
                None,
                None,
                None,
                "=J3*M3+N3",
                "=SUM(Q3,O3:P3)",
                3.00,
            )
        )
        book.save(path)
    finally:
        book.close()


def _orders(cursor, source_hash):
    cursor.execute(
        """
        SELECT h.source_row, w.workorder_id, w.serial_no, w.design_no, w.quantity,
            f.unit_price, f.mold_fee, f.sample_amount, f.freight,
            f.amount, f.amount_with_sample_freight, f.paid_amount,
            w.status AS order_status, g.flow_id, g.flow_status, g.current_stage_id,
            current_stage.seq_no, current_stage.workshop_code_snapshot AS current_code,
            current_stage.stage_status AS current_status,
            next_stage.workshop_code_snapshot AS next_code, next_stage.stage_status AS next_status,
            current_stage.handed_off_at, g.started_at,
            (SELECT GROUP_CONCAT(s.workshop_code_snapshot ORDER BY s.seq_no)
             FROM badge_order_stage s WHERE s.flow_id = g.flow_id AND s.seq_no > 0) AS route
        FROM history_order_source h
        JOIN pro_workorder w ON w.workorder_id = h.workorder_id
        JOIN pro_workorder_finance f ON f.workorder_id = w.workorder_id
        JOIN badge_order_flow g ON g.workorder_id = w.workorder_id
        JOIN badge_order_stage current_stage ON current_stage.stage_id = g.current_stage_id
        JOIN badge_order_stage next_stage ON next_stage.flow_id = g.flow_id AND next_stage.seq_no = 2
        WHERE h.source_sha256 = %s ORDER BY h.source_row
    """,
        (source_hash,),
    )
    return cursor.fetchall()


def _counts(cursor, source_hash):
    cursor.execute(
        """
        SELECT
            (SELECT COUNT(*) FROM history_order_source WHERE source_sha256=%s),
            (SELECT COUNT(*) FROM pro_workorder),
            (SELECT COUNT(*) FROM history_import_batch WHERE source_sha256=%s AND state='COMPLETE'),
            (SELECT COUNT(*) FROM history_import_audit WHERE source_sha256=%s AND action='COMPLETE'),
            (SELECT COUNT(*) FROM badge_order_flow_event e
                JOIN history_order_source h ON h.workorder_id=e.workorder_id WHERE source_sha256=%s),
            (SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER')
    """,
        (source_hash,) * 4,
    )
    return tuple(cursor.fetchone().values())


def _exercise(server_uuid, run_id):
    from decimal import Decimal

    from pymysql import connect
    from pymysql.cursors import DictCursor

    from scripts.order_import.current import import_current_workbook

    if not __debug__:
        raise RuntimeError("Business regression tests require Python assertions")

    def connection():
        return connect(
            host="mysql",
            user="forgeflow_local",
            password=os.environ["FORGEFLOW_TEST_DB_PASSWORD"],
            database="forgeflow_test",
            charset="utf8mb4",
            cursorclass=DictCursor,
            connect_timeout=10,
        )

    with TemporaryDirectory(prefix="forgeflow-excel-regression-") as directory:
        root = Path(directory)
        source = root / "synthetic-orders.xlsx"
        _workbook(source, run_id)
        source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
        with (
            connection() as importer,
            connection() as reader,
            reader.cursor() as cursor,
        ):
            reader.autocommit(True)
            cursor.execute(
                "SELECT @@server_uuid AS server_uuid, DATABASE() AS database_name"
            )
            assert cursor.fetchone() == {
                "server_uuid": server_uuid,
                "database_name": "forgeflow_test",
            }
            cursor.execute("""
                INSERT IGNORE INTO history_import_authority(db_principal,actor_user_id,enabled)
                VALUES (CURRENT_USER(),1,1)
            """)
            added_authority = cursor.rowcount
            try:
                before = _counts(cursor, source_hash)
                assert before[:1] == (0,) and before[2:5] == (0, 0, 0), before
                # Explicit intake serials need not advance the internal sequence. The historical
                # importer must allocate immediately above both high-water marks.
                cursor.execute("SELECT COALESCE(MAX(serial_no),0) AS highest FROM pro_workorder")
                start = max(before[5], cursor.fetchone()["highest"])
                args = (importer, source, SHEET, root / "artwork", root / "archive")
                identity = {
                    "expected_server_uuid": server_uuid,
                    "expected_database": "forgeflow_test",
                    "scan_base_url": "https://forgeflow-test.invalid",
                }
                first = import_current_workbook(*args, **identity)
                assert first["orders"] == 2 and first["already_imported"] is False, (
                    first
                )
                counts = _counts(cursor, source_hash)
                assert counts == (2, before[1] + 2, 1, 1, 6, start + 2), counts
                orders = _orders(cursor, source_hash)
                assert len(orders) == 2, orders

                expected_finance = (
                    ("10", "2.35", "5.50", "2.25", "4.50", "29.00", "35.75", None),
                    ("3", "1.15", None, None, None, "3.45", "3.45", "3.00"),
                )
                money_fields = (
                    "quantity",
                    "unit_price",
                    "mold_fee",
                    "sample_amount",
                    "freight",
                    "amount",
                    "amount_with_sample_freight",
                    "paid_amount",
                )
                for index, (order, money) in enumerate(zip(orders, expected_finance)):
                    suffix = ("A", "B")[index]
                    assert order["source_row"] == index + 2, order
                    assert order["serial_no"] == start + index + 1, order
                    assert order["design_no"] == f"CI-EXCEL-{run_id}-{suffix}", order
                    assert tuple(order[key] for key in money_fields) == tuple(
                        Decimal(value) if value is not None else None for value in money
                    ), order
                    assert (order["order_status"], order["flow_status"]) == (
                        "CONFIRMED",
                        "ACTIVE",
                    ), order
                    assert (
                        order["seq_no"],
                        order["current_code"],
                        order["current_status"],
                        order["next_code"],
                        order["next_status"],
                    ) == (1, "FORGEFLOW-N001", "WAIT_RECEIVE", "FORGEFLOW-N002", "BLOCKED"), (
                        order
                    )
                    assert order["handed_off_at"] and order["started_at"], order
                    check_standard_route(order["route"])
                assert len({order["workorder_id"] for order in orders}) == 2, orders
                archived = root / "archive" / source_hash / "source.xlsx"
                assert archived.read_bytes() == source.read_bytes()

                second = import_current_workbook(*args, **identity)
                assert second == {**first, "already_imported": True}, second
                assert _counts(cursor, source_hash) == counts
                assert _orders(cursor, source_hash) == orders
            finally:
                if added_authority:
                    cursor.execute(
                        "DELETE FROM history_import_authority WHERE db_principal=CURRENT_USER()"
                    )
    print(
        "2 first-import orders, 0 duplicate orders, amounts 29.00/35.75 and 3.45/3.45, FORGEFLOW-N001 WAIT_RECEIVE"
    )


if __name__ == "__main__":
    import sys

    _exercise(*sys.argv[1:])
