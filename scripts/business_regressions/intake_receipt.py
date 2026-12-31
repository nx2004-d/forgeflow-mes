"""Synthetic-only HTTP and database checks for source retention, review and replay."""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import re
from tempfile import TemporaryDirectory

from scripts.order_import.daily import DailyImporter, ORDERS
from .delivery import operation
from .intake import CLERK, actor, body_for, detail, excel_row, intake_users, web_entry, write_daily


def denied(client, code, path, body=None, *, form=None):
    method = "POST" if body is not None or form else "GET"
    try:
        client.call(path, method, body, form)
    except AssertionError as error:
        if not re.search(rf" returned (HTTP|code) {code}:", str(error)):
            raise
    else:
        raise AssertionError(f"Unexpected success on {method} {path}")


def check_intake_receipt(env):
    clerk, sales, mould = intake_users(env)
    peer = actor(env, "iralt", CLERK)
    reviewer = actor(env, "irrev", ["mes:order:approve", "mes:pro:workorder:list", "mes:order:artwork:read"])
    serial = 65_000_000_000_000 + int(env.run_id[:8], 16)
    client = clerk.client
    body = body_for(serial, "RECEIPT-" + env.run_id, sales, mould)
    result = client.call(ORDERS, "POST", body)["data"]
    saved = result["intakeReceipt"]
    oid = result["workorderId"]
    assert saved["outcome"] == "CREATED" and saved["workorderId"] == oid
    assert client.call(ORDERS, "POST", body)["data"]["intakeReceipt"] == saved
    denied(peer.client, 409, ORDERS, body)
    denied(client, 409, ORDERS, dict(body, serialNo=str(serial + 1)))
    web_entry(client, body)
    receipts = ORDERS + "/intake/receipts"
    listing = receipts + f"?serialNo={serial}"
    denied(sales.client, 403, listing)
    denied(client, 400, receipts + "?serialNo=bad")
    denied(client, 400, receipts + "?review=unknown")
    denied(peer.client, 400, receipts + f"?actor={clerk.id}")
    assert not peer.client.call(listing)["data"]["rows"]
    assert reviewer.client.call(listing)["data"]["rows"][0]["receiptId"] == saved["receiptId"]
    for field, value, label in [("requestDate", "2027-02-03", "交期"), ("quantity", 1033, "数量"),
                                ("artworkSha256", sha256(b"synthetic-other").hexdigest(), "图稿")]:
        proposal = deepcopy(body)
        proposal["createOperationId"] = operation()
        proposal["execution" if field == "artworkSha256" else "productionSheet"][field] = value
        denied(client, 409, ORDERS, proposal)
        denied(client, 409, ORDERS, proposal)
        latest = client.call(listing)["data"]["rows"][0]
        assert latest["outcome"] == "REVIEW" and label in latest["issue"]
    assert env.sql(f"SELECT COUNT(*) FROM mes_order_intake_receipt WHERE workorder_id={oid}") == "4"
    assert env.sql(f"SELECT COUNT(*) FROM pro_workorder WHERE serial_no IN ({serial},{serial+1})") == "1"

    with TemporaryDirectory(dir=".") as tmp:
        root = Path(tmp)
        source = root / "synthetic.xlsx"
        people = client.call(ORDERS + "/execution/options")["data"]
        row = excel_row(body, people)
        write_daily(source, [row, dict(row, 流水号=None)])
        raw = source.read_bytes()
        digest = sha256(raw).hexdigest()
        reader = DailyImporter(client, root / "state", actor_id=clerk.id, sheet="开单", delay=0)
        report, invalid = reader.scan(root)
        batch = int(report["batchId"])
        assert report["outcome"] == "MATCHED" and report["workorderId"] == oid
        assert invalid["status"] == "待补" and invalid["receiptId"]
        assert (reader.report.parent / "originals" / (digest + ".xlsx")).read_bytes() == raw
        assert reader.scan(root) == []
        form = {"sheet": "开单", "name": source.name, "sha256": digest, "part": 1, "parts": 1,
                "file": ("source.part", "application/octet-stream", raw)}
        upload = ORDERS + "/intake/batches"
        assert client.call(upload, "POST", form=form)["data"]["batchId"] == batch
        original = f"{upload}/{batch}/original"
        headers, retained = client.request(original)
        assert retained == raw and sha256(retained).hexdigest() == digest
        assert "no-store" in headers.get("Cache-Control", "")
        assert headers.get("X-Content-Type-Options") == "nosniff"
        assert headers.get("Content-Type", "").startswith("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        assert "attachment" in headers["Content-Disposition"] and f"intake-{batch}.xlsx" in headers["Content-Disposition"]
        for other in (peer, reviewer, sales):
            denied(other.client, 403, original)
        other_batch = peer.client.call(upload, "POST", form=form)["data"]["batchId"]
        assert other_batch != batch
        denied(client, 403, f"{upload}/{other_batch}/original")
        denied(peer.client, 403, original)
        denied(client, 400, ORDERS, dict(body, source="EXCEL", createOperationId=operation()))
        denied(client, 400, ORDERS, dict(body, source="EXCEL", batchId=batch, createOperationId=operation()))
        denied(sales.client, 403, upload, form=form)
        denied(client, 400, upload, form=dict(form, name="../bad.xlsx"))
        denied(client, 400, upload, form=dict(form, sha256="0" * 64))
        junk = b"synthetic invalid xlsx"
        denied(client, 415, upload, form=dict(form, sha256=sha256(junk).hexdigest(),
                                             file=("source.part", "application/octet-stream", junk)))
        assert env.sql(f"""SELECT COUNT(*) FROM mes_order_intake_batch WHERE batch_id={batch}
            AND actor={clerk.id} AND sha256='{digest}' AND size_bytes={len(raw)}
            AND storage_key='intake/{clerk.id}/{digest}.xlsx'""") == "1"
        parse = ORDERS + "/intake/parse-errors"
        problem = {"batchId": batch, "rowNo": 4, "issue": "FIELDS", "operationId": operation()}
        denied(peer.client, 403, parse, problem)
        denied(client, 400, parse, dict(problem, outcome="APPROVED"))
        denied(client, 400, parse, dict(problem, issue="APPROVED"))
        denied(peer.client, 403, ORDERS, dict(body, source="EXCEL", createOperationId=operation(), batchId=batch, rowNo=2))
        records = client.call(receipts + f"?batchId={batch}")["data"]["rows"]
        assert {r["rowNo"] for r in records} == {2, 3}
        assert all(not {"storageKey", "sha256", "requestHash", "originalName"}.intersection(r) for r in records)
        assert not peer.client.call(receipts + f"?batchId={batch}")["data"]["rows"]

        write_daily(source, [dict(row, 数量=1080, 变更说明="人工核实增量")])
        pending, = reader.scan(root)
        assert pending["status"] == "待审批"
        order = detail(client, serial)
        assert float(order["productionSheet"]["quantity"]) == 1000
        spec = order["execution"]
        decision = {"changeId": spec["pendingChange"]["changeId"], "operationId": operation(),
                    "expectedVersion": spec["version"], "reason": "合成测试保留原单"}
        endpoint = f"{ORDERS}/{oid}/execution/reject"
        denied(client, 403, endpoint, decision)
        reviewer.client.call(endpoint, "POST", decision)
        reviewer.client.call(endpoint, "POST", decision)
        receipt = client.call(receipts + "?batchId=" + str(pending["batchId"]))["data"]["rows"][0]
        assert receipt["reviewStatus"] == "REJECTED" and receipt["decidedBy"] == reviewer.id
        assert receipt["lastAction"] == "reject"
        write_daily(source, [])
        assert reader.scan(root) == []
        assert float(detail(client, serial)["productionSheet"]["quantity"]) == 1000
        assert env.sql(f"SELECT COUNT(*) FROM mes_execution_receipt WHERE workorder_id={oid} AND action='reject'") == "1"
    return "One production serial, immutable original, typed row errors, scoped history, reviewed conflicts and replay"
