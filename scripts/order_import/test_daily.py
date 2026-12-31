"""Synthetic daily Excel tests. No service, database or external workbook is opened."""

from contextlib import contextmanager
import copy
import datetime
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
from queue import Queue
from tempfile import TemporaryDirectory
from threading import Event, Thread
from time import monotonic
import unittest
from unittest.mock import patch

from openpyxl import Workbook, load_workbook
from openpyxl.drawing.image import Image
from openpyxl.utils import get_column_letter

from scripts.business_regressions.delivery import IMAGE
from .daily import DailyImporter, write_template


ROW = {
    "流水号": "000027", "图号": "SAME", "图稿": None, "产品": "合成测试", "数量": 12,
    "材料": "铁", "工艺": "烤漆", "交期": datetime.date(2027, 1, 8), "是否制胚": "是",
    "是否电镀": "否", "是否上色": False, "是否印刷": "否", "是否打样": "否",
    "刻模人员": "测试刻模", "模具套数": 1, "业务员": "测试业务", "备注": "敏感合成备注",
}


class Api:
    """Simulate only the server's identity, version and replay boundaries."""

    def __init__(self):
        self.orders = {}
        self.batches = {}
        self.errors = {}
        self.receipts = {}
        self.uploads = {}
        self.upload_attempts = []
        self.upload_errors = []
        self.bind_attempts = 0
        self.submits = []
        self.changes = []
        self.interrupt = None
        self.options = {
            "sales": [{"name": "测试业务", "userId": 13}],
            "mould": [{"name": "测试刻模", "userId": 19}],
        }

    def call(self, path, method="GET", body=None, form=None):
        def reject(code):
            raise AssertionError(f"{method} {path} returned code {code}: 合成错误")

        if path == "/mes/orders/intake/batches":
            key = form["sha256"], form["sheet"]
            data = form["file"][2]
            assert form["part"] == form["parts"] == 1 and sha256(data).hexdigest() == key[0]
            batch = self.batches.setdefault(key, len(self.batches) + 1)
            return {"data": {"sha256": key[0], "sizeBytes": len(data), "batchId": batch}}
        if path == "/mes/orders/intake/parse-errors":
            receipt = self.errors.setdefault(body["operationId"], dict(body, receiptId=len(self.errors) + 1,
                                                                        outcome="PARSE_ERROR"))
            return {"data": receipt}
        if path == "/mes/orders/execution/options":
            return {"data": self.options}
        if path.startswith("/mes/orders/resolve?serialNo="):
            key = path.split("=")[-1]
            if key not in self.orders:
                reject(404)
            return {"data": copy.deepcopy(self.orders[key])}
        if method == "POST" and path == "/mes/orders":
            self.submits.append(copy.deepcopy(body))
            key = body["serialNo"]
            if key not in self.orders:
                order = self.orders[key] = copy.deepcopy(body)
                order.update(workorderId=10 + len(self.orders), dataVersion=0)
                missing = "sample" not in order["execution"]
                order["execution"].update(version=1, revision=1, state="PENDING" if missing else "WAIT_ARTWORK",
                                          artworkId=None, issues=["请明确是否打样"] if missing else [])
            order = self.orders[key]
            # The API replays the original create operation before checking business uniqueness.
            if body["createOperationId"] != order["createOperationId"] and (
                    body.get("orderInfo") != order.get("orderInfo")
                    or body["productionSheet"] != order["productionSheet"]
                    or any(order["execution"].get(k) != v for k, v in body["execution"].items()
                           if k != "artworkSha256")
                    or (order["execution"].get("artworkSha256") and body["execution"].get("artworkSha256")
                        and order["execution"]["artworkSha256"] != body["execution"]["artworkSha256"])):
                reject(409)
            receipt = self.receipts.setdefault(body["createOperationId"], {
                "operationId": body["createOperationId"], "batchId": body["batchId"], "rowNo": body["rowNo"],
                "workorderId": order["workorderId"], "outcome": "CREATED" if body["createOperationId"] == order["createOperationId"] else "MATCHED",
                "receiptId": len(self.receipts) + 1,
            })
            data = dict(order, intakeReceipt=receipt)
        else:
            oid = int(path.split("/")[3])
            order = next(item for item in self.orders.values() if item["workorderId"] == oid)
            spec = order["execution"]
            if method == "PATCH" or path.endswith("/execution/change"):
                for saved_path, saved in self.changes:
                    if saved["operationId"] == body["operationId"]:
                        if saved_path != path or saved != body:
                            reject(409)
                        return {"data": copy.deepcopy(order if method == "PATCH" else spec)}
            if path.endswith("/artworks"):
                self.upload_attempts.append((oid, form["operationId"], form["file"]))
                if self.upload_errors:
                    reject(self.upload_errors.pop(0))
                file = form["file"]
                data = self.uploads.setdefault((oid, form["operationId"]), {
                    "artworkId": 100 + len(self.uploads), "file": file,
                })
            elif path.endswith("/execution/bind"):
                self.bind_attempts += 1
                assert body["serialNo"] == order["serialNo"]
                assert body["designNo"] == order["productionSheet"]["designNo"]
                assert spec["version"] == body["expectedVersion"] and not spec["artworkId"]
                spec.update(artworkId=body["artworkId"], state="ACTIVE", version=spec["version"] + 1,
                            artworkSha256=sha256(IMAGE).hexdigest())
                data = spec
            elif method == "PATCH":
                assert body["expectedDataVersion"] == order["dataVersion"]
                self.changes.append((path, body))
                order.update(orderInfo=body["orderInfo"], dataVersion=order["dataVersion"] + 1)
                data = order
            elif path.endswith("/execution/change"):
                assert spec["version"] == body["expectedVersion"]
                self.changes.append((path, body))
                if spec.get("artworkId"):
                    pending = {"changeId": len(self.changes), "status": "PENDING", "reason": body["reason"],
                               "draft": copy.deepcopy(body["draft"]), "revision": spec["revision"]}
                    spec.setdefault("changes", []).insert(0, pending)
                    spec.update(state="CHANGE_PENDING", version=spec["version"] + 1, pendingChange=pending)
                else:
                    spec.update(body["draft"]["execution"])
                    spec.update(state="WAIT_ARTWORK", version=2, revision=2, issues=[])
                    order["dataVersion"] += 1
                data = spec
            else:
                raise AssertionError("unexpected request")
        if self.interrupt and path.endswith(self.interrupt):
            self.interrupt = None
            raise TimeoutError("response lost")
        return {"data": copy.deepcopy(data)}

    def decide(self, approve):
        order = self.orders["000027"]
        spec = order["execution"]
        change = spec.pop("pendingChange")
        change["status"] = "APPROVED" if approve else "REJECTED"
        if approve:
            order["productionSheet"].update(change["draft"]["productionSheet"])
            spec.update(change["draft"]["execution"])
            spec["revision"] += 1
            order["dataVersion"] += 1
        spec.update(state="ACTIVE", version=spec["version"] + 1)


class DailyTest(unittest.TestCase):
    def setUp(self):
        root = TemporaryDirectory(dir=".")
        self.addCleanup(root.cleanup)
        self.folder = Path(root.name)
        self.file = self.folder / "合成.xlsx"
        self.state = self.folder / "state"
        self.api = Api()
        self.restart()

    def restart(self, mapping=None):
        self.reader = DailyImporter(self.api, self.state, sheet="开单", mapping=mapping, delay=0)

    def save(self, *rows, photos=(), file=None):
        book = Workbook()
        sheet = book.active
        sheet.title = "开单"
        headers = list(dict.fromkeys(key for row in rows for key in row))
        sheet.append(headers)
        for row in rows:
            sheet.append([row.get(key) for key in headers])
        for number in photos:
            column = get_column_letter(headers.index("图稿") + 1)
            sheet.add_image(Image(BytesIO(IMAGE)), column + str(number))
        book.save(file or self.file)
        book.close()

    def scan(self):
        return self.reader.scan(self.folder)

    def statuses(self):
        return [row["status"] for row in self.scan()]

    def test_archives_original_and_correlates_success_and_parse_failure(self):
        self.save(ROW, dict(ROW, 流水号=None), photos=(2, 3))
        data = self.file.read_bytes()
        accepted, refused = self.scan()
        digest = sha256(data).hexdigest()
        original = self.state / "originals" / (digest + ".xlsx")
        self.assertEqual(original.read_bytes(), data)
        self.assertEqual(accepted["batchId"], refused["batchId"])
        self.assertEqual(accepted["outcome"], "CREATED")
        self.assertEqual(accepted["sha256"], digest)
        self.assertEqual(self.api.submits[0]["rowNo"], accepted["row"])
        self.assertEqual(len(self.api.errors), 1)
        error, = self.api.errors.values()
        self.assertEqual(error["issue"], "SERIAL")
        self.assertEqual(error["receiptId"], refused["receiptId"])
        self.assertEqual(error["rowNo"], 3)
        self.restart()
        self.assertEqual(self.statuses(), ["无变化", "待补"])
        self.assertEqual(len(self.api.errors), 1)
        self.assertEqual(list(original.parent.iterdir()), [original])
        original.write_bytes(b"damaged synthetic file")
        self.restart()
        self.assertEqual(self.statuses(), ["失败"])
        self.assertEqual(original.read_bytes(), b"damaged synthetic file")
        self.assertEqual(len(self.api.orders), 1)

    def test_bad_or_missing_receipt_never_starts_artwork_upload(self):
        self.save(ROW, photos=(2,))
        call = self.api.call

        def wrong_receipt(path, *args, **kwargs):
            result = call(path, *args, **kwargs)
            if path == "/mes/orders":
                result["data"]["intakeReceipt"]["rowNo"] = 999
            return result

        with patch.object(self.api, "call", side_effect=wrong_receipt):
            self.assertEqual(self.statuses(), ["失败"])
        self.assertFalse(self.api.uploads)
        self.assertEqual(self.statuses(), ["已更新"])
        self.assertEqual(len(self.api.orders), 1)
        self.assertEqual(len(self.api.receipts), 1)
        self.assertEqual(len(self.api.uploads), 1)

    def test_unbound_artwork_does_not_allow_an_automatic_quantity_change(self):
        self.save(ROW)
        self.assertEqual(self.statuses(), ["待补"])
        self.save(dict(ROW, 数量=100, 变更说明="核对数量"))
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertFalse(self.api.changes)
        self.assertEqual(self.api.orders["000027"]["productionSheet"]["quantity"], 12)

    def test_bad_chunk_acknowledgement_stops_before_order_creation(self):
        self.save(ROW, photos=(2,))
        with patch("scripts.order_import.daily.CHUNK", 2048), patch.object(
                self.api, "call", side_effect=lambda path, *a, **kw:
                {"data": {"part": 7}} if path.endswith("/batches") else {"data": self.api.options}):
            self.assertEqual(self.statuses(), ["失败"])
            self.assertFalse(self.api.orders)
        self.assertEqual(self.statuses(), ["新增"])

    def test_first_copy_restart_append_delete_and_report(self):
        second = dict(ROW, 流水号=28)
        self.save(ROW, second, photos=(2, 3))
        report = self.scan()
        self.assertEqual([r["status"] for r in report], ["新增", "新增"])
        self.assertEqual([(r["serialNo"], r["row"]) for r in report], [("000027", 2), ("000028", 3)])
        self.assertEqual(self.scan(), [])
        (self.folder / "副本.xlsx").write_bytes(self.file.read_bytes())
        self.assertEqual(self.statuses(), ["无变化", "无变化"])
        self.restart()
        self.save(ROW, second, dict(ROW, 流水号=29), photos=(2, 3, 4))
        self.assertCountEqual(self.statuses(), ["无变化"] * 4 + ["新增"])
        self.save(second, photos=(2,))
        self.assertEqual(self.statuses(), ["无变化"])
        self.assertEqual(len(self.api.orders), 3)
        self.assertEqual(len(self.api.uploads), 3)
        saved = (self.state / "daily-report.jsonl").read_text(encoding="utf-8")
        self.assertNotIn("敏感合成备注", saved)
        self.assertTrue(any(json.loads(line)["serialNo"] == "000029" for line in saved.splitlines()))

    def test_mould_count_defaults_only_for_new_blank_orders_and_preserves_upstream(self):
        single = dict(ROW, 模具套数=None)
        multiple = dict(ROW, 流水号=28, 模具套数=3)
        no_blank = dict(ROW, 流水号=29, 是否制胚="否", 模具套数=None, 刻模人员=None)
        unknown = dict(no_blank, 流水号=30, 是否制胚=None)
        self.save(single, multiple, no_blank, unknown, photos=(2, 3, 4, 5))
        self.scan()
        self.assertEqual(self.api.orders["000027"]["execution"]["mouldCount"], 1)
        self.assertEqual(self.api.orders["000028"]["execution"]["mouldCount"], 3)
        for number in ("000029", "000030"):
            self.assertNotIn("mouldCount", self.api.orders[number]["execution"])
        self.restart()
        reused = dict(single, 流水号=31, 续单来源流水号="28", 复用模具="是")
        self.save(dict(multiple, 模具套数=None), reused, photos=(2, 3))
        self.assertEqual(self.statuses(), ["无变化", "新增"])
        self.assertEqual(self.api.orders["000031"]["execution"]["mouldCount"], 3)

    def test_invalid_mould_count_is_not_replaced_by_default(self):
        self.save(dict(ROW, 模具套数=0), photos=(2,))
        report = self.scan()
        self.assertIn("正整数", report[0]["reason"])
        self.assertFalse(self.api.orders)

    def test_missing_and_ambiguous_inputs_and_late_art(self):
        self.save(dict(ROW, 流水号=None), ROW, dict(ROW, 流水号=29), photos=(2, 4, 4))
        reports = self.scan()
        self.assertIn("流水号", reports[0]["reason"])
        self.assertIn("图稿", reports[1]["reason"])
        self.assertIn("图稿", reports[2]["reason"])
        self.assertEqual([r["status"] for r in reports], ["待补"] * 3)
        self.assertEqual(list(self.api.orders), ["000027"])
        self.assertFalse(self.api.uploads)
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["已更新"])
        self.assertEqual(self.api.orders["000027"]["execution"]["state"], "ACTIVE")

    def test_busy_upload_recovers_without_repeating_create_or_bind(self):
        self.save(ROW, photos=(2,))
        self.api.upload_errors = [503]
        self.assertEqual(self.statuses(), ["新增"])
        self.assertEqual(len(self.api.upload_attempts), 2)
        self.assertEqual(len(set(self.api.upload_attempts)), 1)
        self.assertEqual(self.api.upload_attempts[0][2][2], IMAGE)
        self.assertEqual((len(self.api.submits), self.api.bind_attempts, len(self.api.uploads)), (1, 1, 1))
        self.assertEqual(self.api.orders["000027"]["execution"]["state"], "ACTIVE")

    def test_busy_upload_stops_then_next_scan_can_finish(self):
        self.save(ROW, photos=(2,))
        self.api.upload_errors = [503] * 10
        with patch("scripts.order_import.daily.time.sleep") as pause:
            report, = self.scan()
        waits = [call.args[0] for call in pause.call_args_list if call.args[0] > 0]
        self.assertEqual(waits, [0.25, 0.75])
        self.assertEqual(report["status"], "失败")
        self.assertIn("503", report["reason"])
        self.assertEqual(len(self.api.upload_attempts), 3)
        self.assertEqual((len(self.api.submits), self.api.bind_attempts, len(self.api.uploads)), (1, 0, 0))
        self.assertEqual(self.api.orders["000027"]["execution"]["state"], "WAIT_ARTWORK")
        self.api.upload_errors.clear()
        self.assertEqual(self.statuses(), ["已更新"])
        self.assertEqual(len(set(self.api.upload_attempts)), 1)
        self.assertEqual((len(self.api.orders), self.api.bind_attempts, len(self.api.uploads)), (1, 1, 1))
        self.assertEqual(self.api.orders["000027"]["execution"]["state"], "ACTIVE")

    def test_upload_rejections_skip_retry(self):
        cases = [(401, "失败"), (403, "失败"), (409, "冲突"), (400, "待补"), (415, "待补"), (500, "失败")]
        self.save(*(dict(ROW, 流水号=number) for number in range(1, len(cases) + 1)),
                  photos=range(2, len(cases) + 2))
        self.api.upload_errors = [code for code, _ in cases]
        self.assertEqual(self.statuses(), [status for _, status in cases])
        self.assertEqual(len(self.api.upload_attempts), len(cases))
        self.assertEqual((len(self.api.submits), self.api.bind_attempts, len(self.api.uploads)), (len(cases), 0, 0))

    def test_lost_create_and_upload_and_bind_replies(self):
        self.save(ROW, photos=(2,))
        for endpoint in ("/mes/orders", "/artworks", "/execution/bind"):
            self.api.interrupt = endpoint
            self.assertEqual(self.statuses(), ["失败"])
            self.restart()
        self.assertEqual(self.statuses(), ["无变化"])
        self.assertEqual(len(self.api.orders), 1)
        self.assertEqual(len(self.api.uploads), 1)
        self.assertEqual(next(iter(self.api.uploads.values()))["file"][2], IMAGE)
        self.assertEqual(len({r["createOperationId"] for r in self.api.submits}), 1)

    def test_lock_temporary_changing_partial_and_retry(self):
        (self.folder / "~$合成.xlsx").write_bytes(b"temporary")
        self.assertEqual(self.scan(), [])
        self.file.write_bytes(b"PK")
        self.assertEqual(self.statuses(), ["失败"])
        self.save(ROW, photos=(2,))
        with patch("scripts.order_import.daily.time.sleep", side_effect=lambda _: self.file.write_bytes(b"partial")):
            self.assertEqual(self.statuses(), ["失败"])
        self.assertFalse(self.api.orders)
        self.save(ROW, photos=(2,))
        with patch.object(Path, "read_bytes", side_effect=PermissionError()):
            self.assertEqual(self.statuses(), ["失败"])
        self.assertEqual(self.statuses(), ["新增"])

    def test_same_serial_conflicts_and_explicit_changes(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        self.save(dict(ROW, 备注="新备注"), photos=(2,))
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertFalse(self.api.changes)
        changed = dict(ROW, 备注="新备注", 变更说明="备注修正")
        self.save(changed, photos=(2,))
        self.assertEqual(self.statuses(), ["已更新"])
        self.assertEqual(self.api.changes[0][1]["orderInfo"], {"remark": "新备注"})
        self.save(dict(changed, 数量=20, 变更说明="数量修正"), photos=(2,))
        self.assertEqual(self.statuses(), ["待审批"])
        self.assertEqual(self.api.changes[1][1]["draft"]["productionSheet"]["quantity"], 20)
        self.restart()
        self.assertEqual(self.statuses(), ["待审批"])
        self.assertEqual(len(self.api.changes), 2)
        self.assertEqual(self.api.orders["000027"]["productionSheet"]["quantity"], 12)

    def test_revisit_remark_uses_the_current_data_version(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        for text in ("第一种备注", "第二种备注", "第一种备注"):
            self.save(dict(ROW, 备注=text, 变更说明="复核普通资料"), photos=(2,))
            self.assertEqual(self.statuses(), ["已更新"])
            self.assertEqual(self.api.orders["000027"]["orderInfo"]["remark"], text)
        self.restart()
        self.assertEqual(self.statuses(), ["无变化"])
        self.assertEqual([body["expectedDataVersion"] for _, body in self.api.changes], [0, 1, 2])
        self.assertEqual(len({body["operationId"] for _, body in self.api.changes}), 3)

    def test_another_edit_during_review_is_never_reported_as_submitted_or_retried(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        pending = dict(ROW, 数量=20, 变更说明="客户确认调整")
        self.save(pending, photos=(2,))
        self.assertEqual(self.statuses(), ["待审批"])
        for other in (dict(pending, 数量=21), dict(pending, 备注="另一项修改"),
                      dict(pending, 变更说明="另一次申请"), dict(pending, 数量=22)):
            self.save(other, photos=(2,))
            report, = self.scan()
            self.assertEqual(report["status"], "冲突")
            self.assertIn("未提交", report["reason"])
        self.api.decide(approve=True)
        self.restart()
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(self.api.orders["000027"]["productionSheet"]["quantity"], 20)
        self.assertEqual(len(self.api.changes), 1)
        self.save(dict(pending, 数量=22, 变更说明="再次复核剩余数量"), photos=(2,))
        self.assertEqual(self.statuses(), ["待审批"])
        self.assertEqual(len(self.api.changes), 2)
        log = self.reader.report.read_text(encoding="utf-8")
        self.assertNotIn("客户确认调整", log)
        self.assertNotIn("另一项修改", log)

    def test_deleted_column_cannot_confirm_another_pending_value(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        edit = dict(ROW, 数量=20, 产品="合成新产品", 变更说明="核对新品")
        self.save(edit, photos=(2,))
        self.assertEqual(self.statuses(), ["待审批"])
        self.save(dict(edit, 产品=None), photos=(2,))
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(len(self.api.changes), 1)

    def test_reopened_ordinary_edit_preserves_a_later_web_update(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        edit = dict(ROW, 备注="第一版", 变更说明="核对后修改")
        self.save(edit, photos=(2,))
        self.assertEqual(self.statuses(), ["已更新"])
        order = self.api.orders["000027"]
        order["orderInfo"]["remark"] = "网页复核"
        order["dataVersion"] += 1
        self.restart()
        self.save(edit, photos=(2,), file=self.folder / "复制.xlsx")
        self.assertEqual(self.statuses(), ["冲突", "冲突"])
        self.assertEqual(order["orderInfo"]["remark"], "网页复核")
        self.assertEqual(len(self.api.changes), 1)

    def test_lost_remark_reply_then_manual_update_never_advances_the_expected_version(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        edit = dict(ROW, 备注="表中旧备注", 变更说明="修订合成备注")
        self.save(edit, photos=(2,))
        self.api.interrupt = f"/mes/orders/{self.api.orders['000027']['workorderId']}"
        self.assertEqual(self.statuses(), ["失败"])
        order = self.api.orders["000027"]
        order["orderInfo"]["remark"] = "后续人工备注"
        order["dataVersion"] += 1
        self.restart()
        self.reader.actor_id = 98
        self.save(edit, photos=(2,), file=self.folder / "复制.xlsx")
        self.assertEqual(self.statuses(), ["冲突", "冲突"])
        self.assertEqual(order["dataVersion"], 2)
        self.assertEqual(order["orderInfo"]["remark"], "后续人工备注")
        self.assertEqual(len(self.api.changes), 1)
        log = self.reader.report.read_text(encoding="utf-8")
        for text in ("表中旧备注", "后续人工备注", "修订合成备注"):
            self.assertNotIn(text, log)

    def test_lost_remark_reply_reads_the_saved_value_and_retries_only_an_unsent_request(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        self.save(dict(ROW, 备注="合成备注修订", 变更说明="更新"), photos=(2,))
        original = self.api.call
        attempts = []

        def fail_once(path, method, **kwargs):
            if method == "PATCH":
                attempts.append(kwargs["body"])
                journal = json.loads(self.reader.report.read_bytes().splitlines()[-1])
                if len(attempts) == 1:
                    self.assertEqual(journal["operationId"], attempts[0]["operationId"])
                    self.assertEqual(journal["expectedDataVersion"], 0)
                    raise TimeoutError("not sent")
            return original(path, method, **kwargs)

        with patch.object(self.api, "call", side_effect=fail_once):
            self.assertEqual(self.statuses(), ["失败"])
            self.restart()
            self.api.interrupt = f"/mes/orders/{self.api.orders['000027']['workorderId']}"
            self.assertEqual(self.statuses(), ["失败"])
            self.restart()
            self.assertEqual(self.statuses(), ["无变化"])
        self.assertEqual(len(attempts), 2)
        self.assertEqual(attempts[0], attempts[1])
        self.assertEqual(len(self.api.changes), 1)
        self.assertEqual(self.api.orders["000027"]["dataVersion"], 1)

    def test_unset_mould_count_cannot_turn_a_pending_remark_into_a_new_request(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        self.save(dict(ROW, 模具套数=None, 备注="调整合成备注", 变更说明="表格更正"), photos=(2,))
        order = self.api.orders["000027"]
        self.api.interrupt = f"/mes/orders/{order['workorderId']}"
        self.assertEqual(self.statuses(), ["失败"])
        order["execution"]["mouldCount"] = 2
        order["orderInfo"]["remark"] = "人工核实"
        order["dataVersion"] += 1
        self.restart()
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(order["orderInfo"]["remark"], "人工核实")
        self.assertEqual(len(self.api.changes), 1)

    def test_reconciled_remark_stays_processed_after_an_inherited_mould_count_changes(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        edit = dict(ROW, 模具套数=None, 备注="调整合成备注", 变更说明="表格更正")
        self.save(edit, photos=(2,))
        order = self.api.orders["000027"]
        self.api.interrupt = f"/mes/orders/{order['workorderId']}"
        self.assertEqual(self.statuses(), ["失败"])
        self.restart()
        self.assertEqual(self.statuses(), ["无变化"])
        order["execution"]["mouldCount"] = 2
        order["orderInfo"]["remark"] = "复核后的人工备注"
        order["dataVersion"] += 1
        self.restart()
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(order["orderInfo"]["remark"], "复核后的人工备注")
        self.assertEqual(len(self.api.changes), 1)
        self.save(dict(edit, 变更说明="人工核对过新备注"), photos=(2,))
        self.assertEqual(self.statuses(), ["已更新"])
        self.assertEqual(order["execution"]["mouldCount"], 2)
        self.assertEqual(order["orderInfo"]["remark"], edit["备注"])
        self.assertEqual(len(self.api.changes), 2)

    def test_lost_change_response_then_rejection_requires_fresh_instruction(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        row = dict(ROW, 数量=20, 变更说明="尺寸调整后改量")
        self.api.interrupt = "/execution/change"
        self.save(row, photos=(2,))
        self.assertEqual(self.statuses(), ["失败"])
        self.api.decide(approve=False)
        self.restart()
        self.reader.actor_id = 98  # The draft also stays rejected for another watcher login.
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(len(self.api.changes), 1)
        self.save(dict(row, 变更说明="已重新核实客户确认单"), photos=(2,))
        self.assertEqual(self.statuses(), ["待审批"])
        self.assertEqual(len(self.api.changes), 2)

    def test_mapping_names_serial_precision_and_no_implicit_sample(self):
        row = dict(ROW, 打样=88, 外部号="999999999999999999", 工序顺序="先电镀后上色")
        del row["流水号"], row["是否打样"]
        self.save(row, photos=(2,))
        self.assertEqual(self.statuses(), ["失败"])
        self.restart({"流水号": "外部号"})
        self.assertEqual(self.statuses(), ["待补"])
        payload = self.api.submits[0]
        self.assertEqual(payload["productionSheet"]["requestDate"], "2027-01-08")
        self.assertEqual(payload["source"], "EXCEL")
        spec = payload["execution"]
        self.assertEqual(spec["mouldUserId"], 19)
        self.assertEqual(spec["salesUserId"], 13)
        self.assertEqual(spec["sequence"], "PLATE_FIRST")
        self.assertNotIn("sample", spec)
        self.assertEqual(spec["artworkSha256"], sha256(IMAGE).hexdigest())
        self.api.options["sales"].append({"name": "测试业务", "userId": 23})
        self.save(dict(row, 外部号=1234567890123456), dict(row, 外部号=35),
                  dict(row, 外部号=36, 数量="=1+2"))
        reports = self.scan()
        for report, term in zip(reports, ("文本", "业务员", "公式"), strict=True):
            self.assertIn(term, report["reason"])
        self.assertEqual(len(self.api.orders), 1)

    def test_template_is_explicit_and_non_destructive(self):
        write_template(self.file, "开单")
        with self.assertRaises(FileExistsError):
            write_template(self.file, "开单")
        self.assertEqual(self.scan(), [])
        self.assertFalse(self.api.orders)

    def test_conflicting_rows_are_flagged_before_writes(self):
        self.save(ROW, dict(ROW, 流水号=27, 数量=30), photos=(2, 3))
        self.assertEqual(self.statuses(), ["冲突", "冲突"])
        self.assertFalse(self.api.orders)

    def test_checkpoint_revalidates_current_order_before_skip(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        self.restart()
        self.assertEqual(self.statuses(), ["无变化"])
        self.assertEqual(len(self.api.submits), 1)
        order = self.api.orders["000027"]
        order["productionSheet"]["quantity"] = 11
        order["dataVersion"] += 1
        order["execution"]["revision"] += 1
        self.restart()
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(order["productionSheet"]["quantity"], 11)

    def test_pending_correction_finishes_first_binding_in_one_scan(self):
        self.save(dict(ROW, 是否打样=None), photos=(2,))
        self.assertEqual(self.statuses(), ["待补"])
        self.assertFalse(self.api.uploads)
        self.save(dict(ROW, 变更说明="补是否打样"), photos=(2,))
        self.assertEqual(self.statuses(), ["已更新"])
        self.assertEqual(len(self.api.uploads), 1)
        self.assertEqual(self.api.orders["000027"]["execution"]["state"], "ACTIVE")

    def test_original_sheet_cannot_mask_a_subsequent_change(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        self.save(dict(ROW, 备注="确认过的新备注", 变更说明="调整备注"), photos=(2,))
        self.assertEqual(self.statuses(), ["已更新"])
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["冲突"])
        self.assertEqual(len(self.api.changes), 1)

    def test_template_roundtrip_and_reorder_reference(self):
        write_template(self.file, "开单")
        workbook = load_workbook(self.file)
        sheet = workbook.active
        headers = [cell.value for cell in sheet[1]]
        self.assertTrue(sheet.data_validations.count)
        self.assertIsNotNone(sheet.cell(1, headers.index("图稿") + 1).comment)
        for i, row in enumerate([ROW, dict(ROW, 流水号=33, 续单来源流水号="27", 复用模具="是")], 2):
            sheet.append([row.get(key) for key in headers])
            sheet.add_image(Image(BytesIO(IMAGE)), f"{get_column_letter(headers.index('图稿') + 1)}{i}")
        workbook.save(self.file)
        workbook.close()
        self.assertEqual(self.statuses(), ["新增", "新增"])
        source, reordered = self.api.orders.values()
        self.assertEqual(reordered["reorderSourceId"], source["workorderId"])
        self.assertIs(reordered["execution"]["reuse"], True)
        self.assertNotEqual(reordered["execution"]["artworkId"], source["execution"]["artworkId"])

    def test_external_link_is_rejected_before_any_write(self):
        self.save(ROW, photos=(2,))
        workbook = load_workbook(self.file)
        workbook.active["D2"].hyperlink = "https://invalid.example/unused"
        workbook.save(self.file)
        workbook.close()
        self.assertEqual(self.statuses(), ["失败"])
        self.assertFalse(self.api.orders)

    def test_incomplete_report_tail_does_not_hide_recovered_rows(self):
        self.save(ROW, photos=(2,))
        self.assertEqual(self.statuses(), ["新增"])
        report = self.state / "daily-report.jsonl"
        with report.open("ab") as log:
            log.write(b'{"time":')
        self.restart()
        self.assertEqual(self.statuses(), ["无变化"])
        self.assertEqual(json.loads(report.read_bytes().splitlines()[-1])["status"], "无变化")
        self.assertEqual(len(self.api.submits), 1)

    def test_repeated_declined_permissions_do_not_guess_identity(self):
        self.save(ROW, photos=(2,))
        with patch.object(self.api, "call", side_effect=AssertionError("GET /options returned HTTP 403: private")):
            self.assertEqual(self.statuses(), ["失败"])
            self.assertFalse(self.api.orders)
            self.assertNotIn("private", (self.state / "daily-report.jsonl").read_text(encoding="utf-8"))
        self.assertEqual(self.statuses(), ["新增"])

    @contextmanager
    def polling(self):
        reader = DailyImporter(self.api, self.state, sheet="开单", delay=0.02)
        stop, events = Event(), Queue()

        def run():
            try:
                for item in reader.watch(self.folder, stop=stop, interval=0.02):
                    events.put(item)
            except Exception as error:
                events.put(error)

        def wait_for(status, number=None):
            deadline = monotonic() + 5
            while monotonic() < deadline:
                item = events.get(timeout=max(0.01, deadline - monotonic()))
                if isinstance(item, Exception):
                    raise item
                if item["status"] == status and item["serialNo"] == number:
                    return item
            self.fail(f"Timed out waiting for {status} {number}")

        worker = Thread(target=run, daemon=True)
        worker.start()
        try:
            yield wait_for
        finally:
            stop.set()
            worker.join(timeout=5)
            self.assertFalse(worker.is_alive(), "poller did not stop")

    def test_live_poll_save_replacement_and_restart(self):
        rows = [ROW, dict(ROW, 流水号=28), dict(ROW, 流水号=29)]
        staging = self.folder / "~$编辑中.xlsx"
        with self.polling() as wait_for:
            self.file.write_bytes(b"PK")
            wait_for("失败")
            self.save(rows[0], photos=(2,), file=staging)
            staging.replace(self.file)
            wait_for("新增", "000027")
            self.save(*rows[:2], photos=(2, 3))
            wait_for("新增", "000028")
        with self.polling() as wait_for:
            wait_for("无变化", "000028")
            self.save(*rows, photos=(2, 3, 4), file=staging)
            staging.replace(self.file)
            wait_for("新增", "000029")
            self.save(dict(rows[0], 数量=77), photos=(2,))
            wait_for("冲突", "000027")
        self.assertEqual(len(self.api.orders), 3)
        self.assertEqual(len(self.api.uploads), 3)
        self.assertEqual(self.api.orders["000027"]["productionSheet"]["quantity"], 12)
