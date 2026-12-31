"""Stable daily XLSX intake through the order API. No legacy import, SQL or implicit directory.

python -m scripts.order_import.daily template --sheet 开单 --output example.xlsx
python -m scripts.order_import.daily scan --sheet 开单 --directory INPUT --state-dir STATE --test-web-port PORT
Use watch instead of scan to poll, or run scan again after correcting a row. A UTF-8
--mapping file can rename columns, for example {"流水号":"生产流水号","图稿":"黑白稿"}.
"""

import argparse
from datetime import datetime, timezone
from decimal import Decimal
from getpass import getpass
from hashlib import sha256
from http.client import HTTPException
import json
import os
from pathlib import Path
import re
from tempfile import NamedTemporaryFile
from threading import Event
import time
from uuid import NAMESPACE_URL, uuid5

from .daily_workbook import (
    MAX_FILE, InvalidInput, column_names, make_payload, read_rows, serial, write_template,
)


ORDERS = "/mes/orders"
CHUNK = 8 * 1024 * 1024


class Refused(Exception):
    def __init__(self, code):
        self.code = code


def operation(*parts):
    # Stable across copies, row moves and crashes. Never include path, row index or credentials.
    data = json.dumps(parts, sort_keys=True, separators=(",", ":")).encode()
    return str(uuid5(NAMESPACE_URL, "forgeflow:daily:" + sha256(data).hexdigest()))


def stamp(path):
    stat = path.stat(follow_symlinks=False)
    return stat.st_ino, stat.st_size, stat.st_mtime_ns


def snapshot(path, before, delay):
    if before[1] > MAX_FILE:
        raise InvalidInput("文件大于 64MB，请分成较小的日常工作簿")
    data = path.read_bytes()
    time.sleep(delay)
    if (stamp(path) != before or len(data) != before[1] or path.read_bytes() != data
            or stamp(path) != before):
        raise InvalidInput("工作簿仍在写入，保存完成后重试")
    return data


def preserve(state_dir, data):
    """Publish a complete original once. A pre-existing damaged copy is never overwritten."""
    digest = sha256(data).hexdigest()
    folder = state_dir / "originals"
    folder.mkdir(mode=0o700, exist_ok=True)
    if folder.is_symlink() or getattr(folder, "is_junction", lambda: False)():
        raise InvalidInput("原件留存目录不能是链接")
    target = folder / (digest + ".xlsx")
    if not target.exists():
        with NamedTemporaryFile(dir=folder, suffix=".part", delete=False) as tmp:
            try:
                tmp.write(data)
                tmp.flush()
                os.fsync(tmp.fileno())
                tmp.close()
                try:
                    os.link(tmp.name, target)
                except FileExistsError:
                    pass
            finally:
                tmp.close()
                Path(tmp.name).unlink(missing_ok=True)
    if (target.is_symlink() or not target.is_file() or target.stat().st_size != len(data)
            or sha256(target.read_bytes()).hexdigest() != digest):
        raise InvalidInput("留存原件校验失败，请核对本机存储后重试")
    return digest


def error_status(error):
    if isinstance(error, InvalidInput):
        return "待补", str(error)
    if isinstance(error, Refused):
        if error.code == 409:
            return "冲突", "同流水号资料或版本冲突，核对原单后再填写变更说明"
        if error.code in (401, 403):
            return "失败", "请核对登录状态及开单、查单和图稿权限"
        if error.code in (400, 413, 415):
            return "待补", "请核对开单字段、人员及原图格式后重试"
        return "失败", f"开单服务返回 {error.code}，请核对原单后重试"
    return "失败", "未收到完整回执，请检查连接后以相同内容重试"


def same_fields(current, draft):
    for key, value in draft.items():
        old = current.get(key)
        if key == "quantity" and old is not None:
            if Decimal(str(value)) == Decimal(str(old)):
                continue
        if value != old:
            return False
    return True


def same_proposal(change, payload, reason):
    draft = change.get("draft") or {}
    return (change.get("reason") == reason
            and same_fields(draft.get("productionSheet") or {}, payload["productionSheet"])
            and same_fields(draft.get("execution") or {}, payload["execution"]))


def matches_pending(order, payload, reason):
    spec = order["execution"]
    pending = spec.get("pendingChange") or {}
    if not reason or not same_proposal(pending, payload, reason):
        return False
    draft = pending["draft"]
    # The API merges sheet fields, replaces execution options and retains the
    # active artwork when the row has no image. Compare omitted fields as well.
    sheet = {**order["productionSheet"], **payload["productionSheet"]}
    execution = dict(payload["execution"])
    execution.setdefault("artworkSha256", spec.get("artworkSha256"))
    if execution.get("craft") in ("烤漆", "仿珐琅"):
        execution.setdefault("sequence", draft["execution"].get("sequence"))  # server-derived
    remark = payload.get("orderInfo", {}).get("remark")
    return (same_fields(sheet, draft["productionSheet"])
            and same_fields(execution, draft["execution"])
            and (not remark or remark == (order.get("orderInfo") or {}).get("remark"))
            and order.get("reorderSourceId") == payload.get("reorderSourceId"))


def conflicting_rows(rows):
    seen, conflicts = {}, set()
    for row in rows:
        try:
            number = serial(row.values.get("流水号"))
        except InvalidInput:
            continue
        fields = {name: value for name, value in row.values.items() if name != "流水号"}
        key = (fields, row.artwork and row.artwork["sha256"], row.issue)
        if seen.setdefault(number, key) != key:
            conflicts.add(number)
    return conflicts


class DailyImporter:
    def __init__(self, client, state_dir, *, sheet, mapping=None, delay=1, actor_id=None):
        self.client = client
        self.actor_id = actor_id
        self.sheet = sheet
        self.names = column_names(mapping if mapping is not None else {})
        self.delay = delay
        self.seen = {}
        state_dir = Path(state_dir)
        state_dir.mkdir(mode=0o700, exist_ok=True, parents=True)
        self.report = state_dir / "daily-report.jsonl"
        if state_dir.is_symlink() or getattr(state_dir, "is_junction", lambda: False)() or self.report.is_symlink():
            raise ValueError("报告目录或文件不能是符号链接")
        self.completed = {}
        self.blocked_changes = set()
        self.applied_changes = set()
        self.pending_remarks = {}
        self.applied_remarks = set()
        self.last_remark = {}
        self.last_edit = {}
        if self.report.exists():
            line = b""
            with self.report.open("rb") as log:
                for line in log:
                    try:
                        item = json.loads(line)
                    except (UnicodeError, ValueError):
                        continue  # An interrupted log append cannot supersede server state.
                    if isinstance(item, dict):
                        self.remember(item)
            if line and not line.endswith(b"\n"):
                # Preserve an incomplete final record for diagnosis and isolate new receipts.
                with self.report.open("ab") as log:
                    log.write(b"\n")

    def remember(self, item):
        if item.get("serialNo") and item.get("checkpoint"):
            self.completed[item["serialNo"]] = item["checkpoint"]
        if isinstance(item.get("blockedChange"), str):
            self.blocked_changes.add(item["blockedChange"])
        if (item.get("status") == "备注待回执" and isinstance(item.get("remarkIntent"), str)
                and isinstance(item.get("expectedDataVersion"), int)):
            self.pending_remarks[item["remarkIntent"]] = item
        if item.get("status") in ("已更新", "无变化") and isinstance(item.get("changeIntent"), str):
            if isinstance(item.get("remarkIntent"), str):
                self.pending_remarks.pop(item["remarkIntent"], None)
                self.applied_remarks.add(item["remarkIntent"])
                self.last_remark[item["file"], item["sheet"], item["serialNo"]] = item["remarkIntent"]
            self.applied_changes.add(item["changeIntent"])
            self.last_edit[item["file"], item["sheet"], item["serialNo"]] = item["changeIntent"]

    def call(self, path, method="GET", body=None, form=None):
        try:
            return self.client.call(path, method, body=body, form=form)["data"]
        except AssertionError as error:
            match = re.match(r".+ returned (?:HTTP|code) (\d+):", str(error))
            if not match:
                raise
            raise Refused(int(match[1])) from None

    def batch(self, path, data, digest):
        parts = (len(data) + CHUNK - 1) // CHUNK
        for index in range(parts):
            offset = index * CHUNK
            result = self.call(f"{ORDERS}/intake/batches", "POST", form={
                "name": path.name, "sheet": self.sheet, "sha256": digest,
                "part": index + 1, "parts": parts,
                "file": ("workbook.part", "application/octet-stream", data[offset:offset + CHUNK]),
            })
            if index + 1 < parts and result.get("part") != index + 1:
                raise Refused(503)
        if (result.get("sha256") != digest or result.get("sizeBytes") != len(data)
                or not isinstance(result.get("batchId"), int) or result["batchId"] <= 0):
            raise Refused(503)
        return result["batchId"]

    def parse_error(self, details, issue):
        batch, row = details["batchId"], details["row"]
        op = operation(self.actor_id, "parse", batch, row, issue)
        receipt = self.call(f"{ORDERS}/intake/parse-errors", "POST", {
            "operationId": op, "batchId": batch, "rowNo": row, "issue": issue,
        })
        if (receipt.get("operationId") != op or receipt.get("outcome") != "PARSE_ERROR" or
                receipt.get("batchId") != batch or receipt.get("rowNo") != row or not receipt.get("receiptId")):
            raise Refused(503)
        details["receiptId"] = receipt["receiptId"]

    def resolve(self, number):
        try:
            return self.call(f"{ORDERS}/resolve?serialNo={number}")
        except Refused as error:
            if error.code != 404:
                raise
            return None

    def upload(self, oid, image):
        fmt = image["format"]
        form = {
            "operationId": operation(self.actor_id, "upload", oid, image["sha256"]),
            "file": (f"artwork.{fmt}", f"image/{fmt}", image["bytes"]),
            "caption": "开单黑白稿",
        }
        # The artwork service bounds concurrent image decoding and can return 503.
        # Replay only this upload, using the original operation ID and image bytes.
        retry_delays = (0.25, 0.75)
        for attempt in range(len(retry_delays) + 1):
            try:
                return self.call(f"{ORDERS}/{oid}/artworks", "POST", form=form)["artworkId"]
            except Refused as error:
                if error.code != 503 or attempt == len(retry_delays):
                    raise
                time.sleep(retry_delays[attempt])

    def bind(self, oid, spec, payload, image):
        number = payload["serialNo"]
        design = payload["productionSheet"].get("designNo")
        if not design:
            raise InvalidInput("请核对本流水号和图号再绑定图稿")
        artwork_id = self.upload(oid, image)
        return self.call(f"{ORDERS}/{oid}/execution/bind", "POST", {
            "operationId": operation(self.actor_id, "bind", oid, spec["version"], artwork_id, number, design),
            "expectedVersion": spec["version"], "serialNo": number, "designNo": design,
            "artworkId": artwork_id,
        })

    def change(self, current, payload, image, reason, report):
        oid = current["workorderId"]
        spec = current.get("execution") or {}
        if (not spec or spec.get("state") == "CANCELED" or current.get("partialChild")
                or current.get("flowStatus") in ("CANCELED", "SHIPPED", "CLOSED")
                or current.get("reorderSourceId") != payload.get("reorderSourceId")):
            raise Refused(409)
        sheet = payload["productionSheet"]
        execution = payload["execution"]
        same = (same_fields(current["productionSheet"], sheet) and same_fields(spec, execution))
        remark = payload.get("orderInfo", {}).get("remark")
        old_remark = (current.get("orderInfo") or {}).get("remark")
        if same and remark and remark != old_remark:
            intent = report["remarkIntent"]
            previous = self.last_remark.get((report["file"], self.sheet, report["serialNo"]), intent)
            if intent in self.applied_remarks and previous == intent:
                return "冲突", "本行备注已处理过，原单又有更新。请核对后更新变更说明并保存"
            request = {
                "operationId": operation(self.actor_id, "remark", oid, current["dataVersion"], remark, reason),
                "expectedDataVersion": current["dataVersion"],
                "orderInfo": {"remark": remark}, "reason": reason,
            }
            # The workbook supplies the original text. Journal its fingerprint, never the private text.
            identity = {key: request[key] for key in ("operationId", "expectedDataVersion")}
            identity["requestHash"] = operation("remark-request", request)
            pending = self.pending_remarks.get(report["remarkIntent"])
            if pending:
                if not same_fields(pending, identity):
                    raise Refused(409)
            else:
                self.append({**report, **identity, "sheet": self.sheet, "status": "备注待回执",
                             "time": datetime.now(timezone.utc).isoformat()})
            self.call(f"{ORDERS}/{oid}", "PATCH", request)
            return "已更新", "普通备注已留痕"
        if remark and remark != old_remark:
            raise InvalidInput("请将备注和关键字段分开变更，先处理原单备注")
        # A decision can arrive after a lost reply, before a local receipt exists.
        if any(same_proposal(change, payload, reason) for change in spec.get("changes", [])):
            return "冲突", "同一申请已有处理记录，本行未重新提交。请核对审批结果，需要再次申请时更新变更说明"
        artwork_id = spec.get("artworkId")
        if artwork_id and image and image["sha256"] != spec.get("artworkSha256"):
            artwork_id = self.upload(oid, image)
        elif artwork_id and sheet.get("designNo") != current["productionSheet"].get("designNo"):
            raise InvalidInput("变更图号请提供本行对应的新图稿")
        draft = {"productionSheet": sheet, "execution": execution}
        if artwork_id:
            draft["artworkId"] = artwork_id
        result = self.call(f"{ORDERS}/{oid}/execution/change", "POST", {
            "operationId": operation(self.actor_id, "change", oid, spec["version"], draft, reason),
            "expectedVersion": spec["version"], "reason": reason, "draft": draft,
        })
        if image and result["state"] == "WAIT_ARTWORK" and not result.get("artworkId"):
            result = self.bind(oid, result, payload, image)
        return self.outcome(result, "已更新")

    @staticmethod
    def outcome(spec, success):
        if spec["state"] == "CHANGE_PENDING":
            return "待审批", "关键变更已提交，请主管核对在制品后审批"
        if spec["state"] == "CANCELED":
            raise Refused(409)
        if spec["state"] == "PENDING" or spec.get("issues"):
            return "待补", "、".join(spec.get("issues") or ["请开单员核对生产条件"])
        if not spec.get("artworkId") or spec["state"] == "WAIT_ARTWORK":
            return "待补", "请补齐本流水号和图号对应的图稿"
        if spec["state"] != "ACTIVE":
            raise Refused(409)
        return success, ""

    def submit(self, row, options, report):
        payload = make_payload(row, options)
        number = payload["serialNo"]
        source = None
        if "续单来源流水号" in row.values:
            source = self.resolve(serial(row.values["续单来源流水号"]))
            if not source or source["serialNo"] == number:
                raise InvalidInput("请核对续单来源流水号，并使用新的生产流水号")
            payload["reorderSourceId"] = int(source["workorderId"])
        current = self.resolve(number)
        old = current or {}
        spec = old.get("execution") or {}
        execution = payload["execution"]
        if execution.get("blank") and "mouldCount" not in execution:
            # A blank cell on a re-import must retain a confirmed multi-set order.
            if current:
                if spec.get("mouldCount") is not None:
                    execution["mouldCount"] = spec["mouldCount"]
            else:
                reused_spec = (source.get("execution") or {}) if source and execution.get("reuse") else {}
                execution["mouldCount"] = reused_spec.get("mouldCount") or 1
        reason = str(row.values.get("变更说明") or "").strip()
        # Exclude the actor and current version. A blocked row must stay blocked on
        # restart, another login or a copy of the file, even after the approval.
        intent = operation("change-intent", old.get("workorderId"), payload, reason) if reason else None
        if current:
            report["workorderId"] = current["workorderId"]
        if intent:
            report["changeIntent"] = intent
            # Inherited fields such as mouldCount can change between scans of the same sheet.
            report["remarkIntent"] = operation("remark-intent", old.get("workorderId"),
                                                payload.get("orderInfo", {}).get("remark"), reason)
            pending = self.pending_remarks.get(report["remarkIntent"])
            if pending and current and current["dataVersion"] != pending["expectedDataVersion"]:
                if (current["dataVersion"] == pending["expectedDataVersion"] + 1
                        and (current.get("orderInfo") or {}).get("remark") == payload.get("orderInfo", {}).get("remark")
                        and same_fields(current["productionSheet"], payload["productionSheet"])
                        and same_fields(spec, execution) and spec.get("state") not in ("CHANGE_PENDING", "CANCELED")):
                    return "无变化", "已回读核对上次提交的备注"
                return "冲突", "上次备注回执未收到，原单已变更。已保留原单，请对照工作表核对并更新变更说明"
        if spec.get("state") == "CHANGE_PENDING":
            if matches_pending(current, payload, reason):
                return "待审批", "本行与已有变更申请一致，请主管审批"
            if intent:
                report["blockedChange"] = intent
            return "冲突", "原单已有待审变更，本行未提交。请先核对审批结果，再更新变更说明并保存"
        # Replaying the original create UUID after an edit would return the original receipt
        # before checking the revised business content. A new revision needs a new comparison.
        payload.update(batchId=report["batchId"], rowNo=row.number)
        payload["createOperationId"] = operation(
            self.actor_id, "create", payload, old.get("dataVersion", 0), spec.get("revision", 1),
            spec.get("salesUserId", payload["execution"]["salesUserId"]),
        )

        report["createOperationId"] = payload["createOperationId"]

        def checkpoint(order, execution):
            return operation("completed", payload["createOperationId"], order["workorderId"],
                             execution["version"], execution["artworkId"], execution.get("artworkSha256"))

        if current:
            if spec.get("state") == "CANCELED":
                raise Refused(409)
            if spec.get("state") == "ACTIVE" and spec.get("artworkId"):
                key = checkpoint(current, spec)
                if self.completed.get(number) == key:
                    report["checkpoint"] = key
                    return "无变化", ""
        try:
            order = self.call(ORDERS, "POST", payload)
        except Refused as error:
            if error.code != 409 or not current or not reason:
                raise
            if intent in self.blocked_changes:
                return "冲突", "本行曾与待审变更冲突，尚未提交。请核对原单后更新变更说明并保存"
            # Reopening an old workbook must not overwrite a later web edit. A
            # deliberate return to an earlier value in the same sheet is allowed.
            previous = self.last_edit.get((report["file"], self.sheet, number), intent)
            if intent in self.applied_changes and previous == intent:
                return "冲突", "本行已处理过，原单又有更新。请核对后更新变更说明并保存"
            # A reason alone cannot approve a change to an unbound order.
            if not spec.get("artworkId") and (not same_fields(current["productionSheet"],
                    {k: payload["productionSheet"].get(k) for k in ("quantity", "requestDate", "designNo")})
                    or (row.artwork and spec.get("artworkSha256") and row.artwork["sha256"] != spec["artworkSha256"])):
                return "冲突", "原单尚未核定图稿，关键字段不同。请先在原单人工核对"
            return self.change(current, payload, row.artwork, reason, report)
        oid = order["workorderId"]
        receipt = order.get("intakeReceipt") or {}
        if (receipt.get("operationId") != payload["createOperationId"] or receipt.get("workorderId") != oid
                or receipt.get("batchId") != report["batchId"] or receipt.get("rowNo") != row.number
                or not receipt.get("receiptId") or receipt.get("outcome") not in ("CREATED", "MATCHED")):
            raise Refused(503)
        report["receiptId"] = receipt["receiptId"]
        report["outcome"] = receipt["outcome"]
        if order["serialNo"] != number or (current and oid != current["workorderId"]):
            raise Refused(409)
        report["workorderId"] = oid
        spec = order["execution"]
        status = "新增" if not current else "无变化"
        if row.artwork and spec.get("artworkId"):
            digest = spec.get("artworkSha256")
            if not digest:
                _, data = self.client.request(f"{ORDERS}/{oid}/artworks/{spec['artworkId']}/content")
                digest = sha256(data).hexdigest()
            if digest != row.artwork["sha256"]:
                raise Refused(409)
        if row.artwork and spec["state"] == "WAIT_ARTWORK" and not spec.get("artworkId"):
            if payload["productionSheet"].get("designNo") != order["productionSheet"].get("designNo"):
                raise InvalidInput("请核对本流水号和图号再绑定图稿")
            spec = self.bind(oid, spec, payload, row.artwork)
            if current:
                status = "已更新"
        if spec["state"] == "ACTIVE" and spec.get("artworkId"):
            report["checkpoint"] = checkpoint(order, spec)
        return self.outcome(spec, status)

    def record(self, reports, path, status, reason, **details):
        item = {
            "time": datetime.now(timezone.utc).isoformat(), "file": path.name, "sheet": self.sheet,
            "row": None, "serialNo": None, "status": status, "actorId": self.actor_id, "reason": reason, **details,
        }
        self.append(item)
        reports.append(item)

    def append(self, item):
        with self.report.open("a", encoding="utf-8") as log:
            log.write(json.dumps(item, ensure_ascii=False) + "\n")
            log.flush()
            os.fsync(log.fileno())
        self.remember(item)

    def scan(self, directory):
        reports = []
        paths = {p for p in Path(directory).iterdir()
                 if p.suffix.lower() == ".xlsx" and not p.name.startswith(("~", "."))
                 and not p.is_symlink() and p.is_file()}
        self.seen = {p: value for p, value in self.seen.items() if p in paths}
        for path in sorted(paths):
            digest = None
            try:
                before = stamp(path)
                if before == self.seen.get(path):
                    continue
                data = snapshot(path, before, self.delay)
                digest = preserve(self.report.parent, data)
                rows = read_rows(data, self.sheet, self.names)
            except InvalidInput as error:
                self.record(reports, path, "失败", str(error), sha256=digest)
                continue
            except Exception:
                self.record(reports, path, "失败", "工作簿被锁定、未写完或格式无效，检查保存后重试", sha256=digest)
                continue
            try:
                options = self.call(f"{ORDERS}/execution/options") if rows else {}
                batch_id = self.batch(path, data, digest)
            except (Refused, OSError, HTTPException, ValueError, KeyError) as error:
                self.record(reports, path, *error_status(error), sha256=digest)
                continue
            retry = False
            duplicates = conflicting_rows(rows)
            for row in rows:
                details = {"file": path.name, "row": row.number, "batchId": batch_id, "sha256": digest}
                try:
                    details["serialNo"] = serial(row.values.get("流水号"))
                    if row.issue:
                        raise InvalidInput(row.issue)
                    if details["serialNo"] in duplicates:
                        self.parse_error(details, "DUPLICATE")
                        status, reason = "冲突", "同一工作表内流水号重复且资料不一致，请合并核对"
                    else:
                        status, reason = self.submit(row, options, details)
                except (Refused, OSError, HTTPException, ValueError, KeyError) as error:
                    status, reason = error_status(error)
                    if isinstance(error, InvalidInput) and "createOperationId" not in details:
                        try:
                            self.parse_error(details, "SERIAL" if "serialNo" not in details else "ROW" if row.issue else "FIELDS")
                        except (Refused, OSError, HTTPException, ValueError, KeyError):
                            status, reason = "失败", "解析异常回执未确认，请重试"
                self.record(reports, path, status, reason, **details)
                retry |= status == "失败"
            if not retry:
                self.seen[path] = before
        return reports

    def watch(self, directory, *, stop=None, interval=5):
        stop = stop or Event()
        while not stop.is_set():
            yield from self.scan(directory)
            stop.wait(interval)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="mode", required=True)
    template = commands.add_parser("template")
    template.add_argument("--sheet", required=True)
    template.add_argument("--output", required=True, type=Path)
    for mode in ("scan", "watch"):
        command = commands.add_parser(mode)
        command.add_argument("--sheet", required=True)
        command.add_argument("--directory", required=True, type=Path)
        command.add_argument("--state-dir", required=True, type=Path)
        command.add_argument("--test-web-port", required=True, type=int)
        command.add_argument("--mapping", type=Path)
    args = parser.parse_args()
    if args.mode == "template":
        write_template(args.output, args.sheet)
        return
    if not 49082 <= args.test_web_port <= 58082 or not args.directory.is_dir():
        parser.error("请显式指定隔离测试 Web 端口和已有的合成开单目录")
    mapping = json.loads(args.mapping.read_text(encoding="utf-8-sig")) if args.mapping else {}
    from scripts.business_regressions.__main__ import Client
    api = f"http://127.0.0.1:{args.test_web_port}/prod-api"
    client = Client(api, getpass("隔离测试开单员令牌（不保存）: "))
    info = client.call("/getInfo")
    if (int(info["user"]["userId"]) == 1 or "*:*:*" in info["permissions"]
            or not {"mes:pro:workorder:add", "mes:pro:workorder:list"}.issubset(info["permissions"])):
        parser.error("请使用具有开单和订单列表权限的普通测试账号")
    reader = DailyImporter(client, args.state_dir, sheet=args.sheet, mapping=mapping, actor_id=info["user"]["userId"])
    rows = reader.scan(args.directory) if args.mode == "scan" else reader.watch(args.directory)
    try:
        for item in rows:
            print(json.dumps(item, ensure_ascii=False), flush=True)
    except KeyboardInterrupt:
        return 130
    if args.mode == "scan":
        return int(any(row["status"] in ("失败", "冲突", "待补") for row in rows))


if __name__ == "__main__":
    raise SystemExit(main())
