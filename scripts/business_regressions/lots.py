"""T07–T17, T34 and T35 on isolated test orders. All business mutations use ordinary accounts."""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, replace
from hashlib import sha256
import json
import re
from threading import Barrier
from types import SimpleNamespace
from urllib.parse import quote

from . import mould
from .delivery import IMAGE, PACK, SHIP, operation, operator, read_photo, submit_once
from .execution import create_bound
from .intake import actor, body_for, intake_users


ROOT = "/mes/routes"
PRIVATE_FIELDS = {"recipient", "address", "phone", "mobile", "customerAddress", "customerName",
                  "clientName", "clientCode", "finance", "bankAccount", "storageKey", "storagePath",
                  "sourceOwner", "ownStampRepair"}


def production_only(data):
    """Check all nested queue, batch and issue objects, including disabled actions."""
    if isinstance(data, dict):
        assert not PRIVATE_FIELDS.intersection(data), "A lot view exposes private fields"
        for item in data.values():
            production_only(item)
    elif isinstance(data, list):
        for item in data:
            production_only(item)


def rejection(error, allowed):
    if 404 in allowed and re.fullmatch(r"[A-Z]+ /\S* returned HTTP 404: ", str(error)):
        return
    match = re.fullmatch(r".+ returned (?:HTTP|code) (\d+): .+", str(error), re.S)
    if not match or int(match[1]) not in allowed:
        raise error


def denied(snapshot, attempt, *codes):
    before = snapshot()
    try:
        attempt()
    except AssertionError as error:
        rejection(error, codes)
    else:
        raise AssertionError("Unexpected success for a forbidden lot operation")
    assert snapshot() == before, "A rejected operation changed the production record"


def parallel(first, second):
    gate = Barrier(2, timeout=15)

    def run(task):
        gate.wait()
        return task()

    with ThreadPoolExecutor(max_workers=2) as pool:
        jobs = [pool.submit(run, task) for task in (first, second)]
        return [job.result() for job in jobs]


def race(first, second):
    def compete(task):
        try:
            return task()
        except AssertionError as error:
            rejection(error, (403, 409))
            return None

    outcomes = parallel(lambda: compete(first), lambda: compete(second))
    wins = [(index, data) for index, data in enumerate(outcomes) if data is not None]
    assert len(wins) == 1, f"Expected exactly one successful action, got {len(wins)}"
    return wins[0]


def lot_users(env):
    if not re.fullmatch(r"[0-9a-f]{10}", env.run_id) or env.sql("SELECT DATABASE()") != "forgeflow_test":
        raise RuntimeError("Requires the isolated TestEnvironment")
    if not hasattr(env, "_lot_users"):
        clerk, sales, maker = intake_users(env)
        env._lot_users = SimpleNamespace(
            clerk=clerk, sales=sales, maker=maker,
            iron=operator(env, "liron", "mes:stamping:produce:iron", workshop="005"),
            peer=operator(env, "lpeer", "mes:stamping:produce:iron", workshop="005"),
            copper=operator(env, "lcu", "mes:stamping:produce:other", workshop="005"),
            inspect=operator(env, "lqc", "mes:stamping:work", "stamping_operator", "005"),
            pack=operator(env, "lpack", "mes:packaging-qc:work", "packaging_qc_operator", "020"),
            boss=operator(env, "lboss", "mes:route:manage"),
            alloy=operator(env, "laq", "mes:stamping:work", "stamping_alloy_operator", "025"),
            other=operator(env, "loqc", "mes:stamping:work", "stamping_other_operator", "005"),
            supervisor=operator(env, "lsup", "badge:flow:rework:approve", workshop="005"),
            board=operator(env, "lview", "badge:progress:board"),
        )
    return env._lot_users


def lot_draft(env, people, index, material="铁", quantity=1000, *, plate=False, color=False, printing=False):
    assert 0 < index < 100
    number = 92_000_000_000_000 + int(env.run_id[:8], 16) * 100 + index
    if index in (10, 11):
        # The two identity_scenario orders fall between the same adjacent JavaScript Numbers (128 apart).
        number = 900_000_000_000_000_000 + int(env.run_id, 16) * 128 + index
    draft = body_for(number, f"LOT-{env.run_id}-{index}", people.sales, people.maker,
                     material=material, plate=plate, color=color, printing=printing)
    draft["productionSheet"]["quantity"] = quantity
    draft["execution"]["mouldCount"] = 1
    return draft


def open_lot_order(env, people, index, material="铁", quantity=1000):
    return open_draft(env, people, lot_draft(env, people, index, material, quantity))


def open_draft(env, people, draft):
    """Create, verify and finish one mould through the actual intake and mould APIs."""
    spec = draft["execution"]
    quantity = int(draft["productionSheet"]["quantity"])
    material = spec["material"]
    sample = int(spec["sampleQuantity"]) if spec["sample"] else 0
    phase = "SAMPLE" if sample else "BULK"
    path, state = create_bound(env, draft)
    serial = draft["serialNo"]
    row = mould.lookup(people.maker, serial)
    oid = int(path.split("/")[-1])
    assert row["workorderId"] == oid and row["artworkId"] == state["artworkId"]
    saved = mould.upload(people.maker, mould.photo_form(row, "front"))
    photo = int(saved["slots"][0]["photoId"])
    ready = mould.lookup(people.maker, serial)
    assert mould.report(people.maker, ready, (1, photo))["completed"]
    expected = "FORGEFLOW-N025" if material.endswith("合金") else "FORGEFLOW-N005"
    assert env.sql(f"""
        SELECT s.workshop_code_snapshot, s.stage_status, w.quantity={quantity}, e.mould_count
        FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id)
        JOIN mes_order_execution e USING(workorder_id)
        JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.workorder_id=w.workorder_id
        WHERE w.workorder_id={oid} AND w.serial_no={int(serial)} AND e.phase='{phase}'
    """) == f"{expected}\tWAIT_RECEIVE\t1\t1"
    return LotOrder(env, oid, serial, material, quantity, sample)


def lot(view, state, quantity=None, *, code=None, lot_id=None, action=None):
    found = [row for row in view["lots"] if row["state"] == state
             and (quantity is None or row["quantity"] == quantity)
             and (code is None or row["code"] == code)
             and (lot_id is None or row["lotId"] == lot_id)
             and (action is None or action in row["actions"])]
    assert len(found) == 1, (view["serialNo"], state, quantity, code, lot_id, action,
                             [(r["lotId"], r["code"], r["state"], r["quantity"], r["actions"]) for r in view["lots"]])
    return found[0]


def issue(view, batch, action):
    records = [entry for entry in view["issues"]
               if entry["lotId"] == batch["lotId"] and action in entry["actions"]]
    assert len(records) == 1, (batch["lotId"], action, [i["kind"] for i in view["issues"]])
    return records[0]


def by_id(view, receipt):
    (item,) = [row for row in view["lots"] if row["lotId"] == receipt["lotId"]]
    return item


def stage_id(view, code):
    (step,) = [row for row in view["steps"] if row["code"] == code]
    return step["stageId"]


def sum_state(view, state, code=None):
    return sum(item["quantity"] for item in view["lots"] if item["state"] == state
               and (code is None or item["code"] == code))


@dataclass(frozen=True)
class LotOrder:
    env: object
    id: int
    serial: str
    material: str
    quantity: int
    sample: int = 0

    @property
    def path(self):
        return f"{ROOT}/orders/{self.id}/lots"

    def state(self):
        # Hash only this synthetic order. Rejected actions may not leak into events or inspection history.
        queries = [
            f"SELECT * FROM {table} WHERE workorder_id={self.id} ORDER BY 1,2"
            for table in ("badge_order_flow", "badge_order_stage", "badge_order_flow_event",
                          "badge_order_flow_operation", "mes_order_execution", "pro_workorder",
                          "mes_route_lot", "mes_route_movement", "mes_route_issue", "mes_route_photo",
                          "mes_mould_report", "mes_quality_policy", "mes_sample_checkpoint",
                          "mes_stamping_batch", "mes_stamping_mould_receipt", "mes_packaging_qc_batch",
                          "mes_commerce_photo", "mes_box_revision", "mes_shipping_dispatch")
        ]
        queries += [
            f"SELECT q.* FROM mes_quality_check q JOIN badge_order_stage s ON s.stage_id=q.stage_id "
            f"WHERE s.workorder_id={self.id} ORDER BY q.id",
            f"SELECT a.* FROM mes_quality_action a JOIN mes_quality_check q ON a.check_id=q.id "
            f"JOIN badge_order_stage s ON s.stage_id=q.stage_id WHERE s.workorder_id={self.id} ORDER BY 1",
            f"SELECT m.* FROM mes_route_merge m JOIN mes_route_lot r USING(lot_id) "
            f"WHERE r.workorder_id={self.id} ORDER BY 1,2",
            f"SELECT p.* FROM mes_packaging_route_lot p JOIN mes_route_lot r USING(lot_id) "
            f"WHERE r.workorder_id={self.id} ORDER BY 1",
            f"SELECT p.* FROM mes_box_source p JOIN mes_box_revision b USING(revision_id) "
            f"WHERE b.workorder_id={self.id} ORDER BY revision_id,line_no",
            f"SELECT e.* FROM mes_sample_evidence e JOIN mes_sample_checkpoint c ON e.checkpoint_id=c.id "
            f"WHERE c.workorder_id={self.id} ORDER BY e.photo_id",
        ]
        return sha256(self.env.sql(";\n".join(queries) + ";").encode()).digest()

    def history(self, *actions):
        rows = self.env.sql(f"""
            SELECT action,actor,operation_id,request_json,result_json,created_at
            FROM mes_route_movement WHERE workorder_id={self.id} ORDER BY id
        """)
        result = []
        operations = set()
        for row in rows.splitlines():
            action, actor, op, request, receipt, time = row.split("\t")
            assert op not in operations and time and time != "NULL"
            operations.add(op)
            if action in actions:
                result.append((action, int(actor), json.loads(request), json.loads(receipt)))
        assert [item[0] for item in result] == list(actions), (self.serial, actions)
        return result

    def view(self, who):
        row = who.client.call(self.path)["data"]
        assert row["workorderId"] == self.id and str(row["serialNo"]) == self.serial
        assert row["quantity"] == self.quantity and row["required"] == (self.sample or self.quantity)
        if self.sample:
            assert row["phase"] == "SAMPLE" and row["sampleRound"] > 0
        else:
            assert row["phase"] == "BULK" and row["sampleRound"] == 0
        production_only(row)
        return row

    def queue(self, who):
        rows = who.client.call(f"{ROOT}/lots?search={self.serial}")["data"]
        production_only(rows)
        return rows

    def body(self, view, action, batch=None, **fields):
        assert view["workorderId"] == self.id and str(view["serialNo"]) == self.serial
        source = batch if batch is not None else view
        payload = dict(operationId=operation(), expectedVersion=view["version"], revision=view["revision"],
                       stageId=source["stageId"], attemptNo=source["attemptNo"], action=action, **fields)
        if batch is not None:
            payload["lotId"] = batch["lotId"]
        return payload

    def request(self, who, payload):
        return who.client.call(self.path, "POST", payload)["data"]

    def receipt(self, who, op):
        return who.client.call(f"{self.path}/receipts/{op}")["data"]

    def submit(self, who, payload):
        receipt = self.request(who, payload)
        assert receipt["operationId"] == payload["operationId"] and receipt["action"] == payload["action"]
        assert receipt["workorderId"] == self.id and str(receipt["serialNo"]) == self.serial
        assert receipt["version"] == payload["expectedVersion"] + 1 and receipt["time"]
        assert self.receipt(who, payload["operationId"]) == receipt
        return receipt

    def act(self, who, action, batch=None, **fields):
        return self.submit(who, self.body(self.view(who), action, batch, **fields))

    def reject(self, who, payload, *codes):
        denied(self.state, lambda: self.request(who, payload), *(codes or (400, 409)))

    def photo(self, who, batch, *, replay=False):
        form = self.body(self.view(who), "CHECK", batch, purpose="INSPECT", file=("proof.png", "image/png", IMAGE))
        form.pop("action")
        path = self.path + "/photos"
        result = who.client.call(path, "POST", form=form)["data"]
        photo_id = result["photoId"]
        assert result["contentUrl"] == f"{path}/{photo_id}"
        if replay:
            assert who.client.call(path, "POST", form=form)["data"] == result
            read_photo(who, result["contentUrl"])
        return photo_id

    def inspect(self, who, batch, passed, rejected=0, **extra):
        if rejected:
            extra.setdefault("reason", "合成品检发现缺陷")
        proof = self.sample or batch["code"] in ("FORGEFLOW-N005", "FORGEFLOW-N025", "FORGEFLOW-N017")
        if (proof or rejected and batch["code"] != "FORGEFLOW-N020") and "photoId" not in extra:
            extra["photoId"] = self.photo(who, batch)
        return self.act(who, "CHECK", batch, quantity=passed + rejected, passed=passed, rejected=rejected, **extra)

    def dispose(self, who, batch, mode, reason, *, responsible=None, handling=None):
        return self.act(who, "DISPOSE", batch, mode=mode, reason=reason,
                        responsibleStageId=responsible or batch["stageId"],
                        handlingStageId=handling or batch["stageId"])

    def verify(self, who, state, quantity, receipt, action=None):
        return lot(self.view(who), state, quantity, lot_id=receipt["lotId"], action=action)


def iron_scenario(env, users):
    """T07/T10/T14/T17/T34. One winner, one production report, counted handoff and supplemental receipt."""
    order = open_lot_order(env, users, 1)
    print(f"Lots {order.serial} iron claim, produce and count", flush=True)
    first, second = users.iron, users.peer
    qc, pack = users.inspect, users.pack
    (queued,) = order.queue(first)
    assert queued["workorderId"] == order.id and "CLAIM" in queued["actions"]
    initial = order.view(first)
    assert initial["code"] == "FORGEFLOW-N005" and "CLAIM" in initial["actions"] and not initial["lots"]
    assert initial["mouldCount"] == 1
    requests = [order.body(initial, "CLAIM", quantity=1100, receivedSets=1) for _ in range(2)]
    order.reject(first, dict(requests[0], receivedSets=0), 400)
    order.reject(users.copper, requests[0], 403, 404)
    winner, receipt = race(lambda: order.submit(first, requests[0]), lambda: order.submit(second, requests[1]))
    assert receipt["receivedSets"] == 1 and receipt["quantity"] == 1100
    worker, loser = (first, second) if winner == 0 else (second, first)
    view = order.view(worker)
    working = lot(view, "WORKING", 1100, lot_id=receipt["lotId"], action="REPORT")
    assert working["ownerId"] == worker.id and view["totals"]["planned"] == 1100
    assert order.request(worker, requests[winner]) == receipt
    report = order.body(view, "REPORT", working, quantity=1100, final=True)
    order.reject(worker, dict(report, receivedSets=1), 400)
    order.reject(loser, report, 403, 404, 409)
    order.reject(worker, dict(report, revision=0))
    order.reject(worker, dict(report, quantity=1101))
    a, b = parallel(lambda: order.request(worker, report), lambda: order.request(worker, report))
    assert a == b and a["version"] == view["version"] + 1
    worker = replace(worker, client=worker.relogin())
    assert order.receipt(worker, report["operationId"]) == a
    assert order.request(worker, report) == a
    order.reject(worker, dict(report, quantity=1099), 409)
    denied(order.state, lambda: order.receipt(loser, report["operationId"]), 403, 404)
    current = order.view(qc)
    assert current["totals"]["produced"] == 1100
    waiting = lot(current, "WAIT_CHECK", 1100, lot_id=a["lotId"], action="CHECK")
    check = order.body(current, "CHECK", waiting, quantity=1100, passed=1100, rejected=0)
    order.reject(worker, check, 403, 404)
    order.reject(users.boss, check, 403, 404)
    order.reject(qc, check)
    photo = order.photo(qc, waiting, replay=True)
    order.reject(qc, dict(check, photoId=photo, passed=1099))
    checked = order.submit(qc, dict(check, photoId=photo))
    passed = lot(order.view(qc), "PASS", 1100, lot_id=checked["lotId"], action="RELEASE")
    delivery = order.act(qc, "RELEASE", passed, quantity=600)
    handover = lot(order.view(pack), "HANDOVER", 600, code="FORGEFLOW-N020", lot_id=delivery["lotId"])
    status = f"""SELECT stage_status,received_by,received_at IS NOT NULL FROM badge_order_stage
                 WHERE workorder_id={order.id} AND stage_id={int(handover['stageId'])}"""
    assert env.sql(status) == "WAIT_RECEIVE\tNULL\t0", "An unaccepted handover already records a receipt"
    withdrawal = order.body(order.view(qc), "WITHDRAW", handover, reason="交接前核对批号")
    rolled_back = order.submit(qc, withdrawal)
    assert order.request(qc, withdrawal) == rolled_back
    assert env.sql(status) == "BLOCKED\tNULL\t0", "The withdrawn handover still shows a pending receipt"
    current = order.view(qc)
    assert sum(r["quantity"] for r in current["lots"] if r["state"] == "PASS") == 1100
    restored = next(r for r in current["lots"] if r["state"] == "PASS" and r["quantity"] >= 600)
    delivery = order.act(qc, "RELEASE", restored, quantity=600)
    handover = lot(order.view(pack), "HANDOVER", 600, lot_id=delivery["lotId"], action="RECEIVE")
    received = order.act(pack, "RECEIVE", handover, quantity=580)
    assert env.sql(status) == f"IN_PROGRESS\t{pack.id}\t1"
    current = order.view(pack)
    lot(current, "WAIT_CHECK", 580, lot_id=received["lotId"])
    diff = lot(current, "DIFFERENCE", 20, action="SUPPLY")
    difference = issue(current, diff, "SUPPLY")
    order.reject(qc, order.body(current, "WITHDRAW", handover, reason="下游已接收"), 403, 404, 409)
    supply = order.body(current, "SUPPLY", diff, quantity=20, issueId=difference["issueId"])
    order.reject(pack, dict(supply, quantity=21))
    settled = order.submit(pack, supply)
    assert order.request(pack, supply) == settled
    current = order.view(pack)
    assert sum(r["quantity"] for r in current["lots"] if r["state"] == "WAIT_CHECK") == 600
    assert not any(r["state"] == "DIFFERENCE" for r in current["lots"])
    order.reject(pack, dict(supply, operationId=operation(), expectedVersion=current["version"]), 400, 404, 409)
    moves = order.history("CLAIM", "REPORT", "CHECK", "RELEASE", "WITHDRAW", "RELEASE", "RECEIVE", "SUPPLY")
    assert [m[1] for m in moves] == [worker.id] * 2 + [qc.id] * 4 + [pack.id] * 2
    assert moves[1][3] == a and moves[-1][3] == settled
    assert env.sql(f"""
        SELECT COUNT(*),SUM(q.quantity),SUM(q.rejected)
        FROM mes_quality_check q JOIN mes_route_lot r ON r.check_id=q.id
        JOIN mes_route_photo p ON p.workorder_id=r.workorder_id AND p.stage_id=r.stage_id
        WHERE r.workorder_id={order.id} AND q.actor={qc.id} AND p.actor=q.actor
          AND p.photo_id={int(photo)} AND p.used_by='{check["operationId"]}'
          AND p.sha256='{sha256(IMAGE).hexdigest()}' AND r.lot_id={int(checked["lotId"])}
    """) == "1\t1100\t0"
    return order


def start_iron(env, users, index, quantity=1000):
    order = open_lot_order(env, users, index, quantity=quantity)
    claim = order.act(users.iron, "CLAIM", quantity=quantity)
    return order, order.verify(users.iron, "WORKING", quantity, claim, "REPORT")


def produce(env, users, index, quantity=1000):
    order, working = start_iron(env, users, index, quantity)
    made = order.act(users.iron, "REPORT", working, quantity=quantity, final=True)
    return order, order.verify(users.inspect, "WAIT_CHECK", quantity, made, "CHECK")


def alloy_scenario(env, users):
    """T08/T12/T14. Account for both returns, repair and supplier rework without extra output."""
    order = open_lot_order(env, users, 2, "锌合金")
    print(f"Lots {order.serial} alloy send 1100, receive 700 + 400, repair, return, merge", flush=True)
    maker, qc = users.maker, users.alloy
    supplier = "合成压铸一厂"
    current = order.view(maker)
    assert current["code"] == "FORGEFLOW-N025" and "SEND" in current["actions"]
    send = order.body(current, "SEND", quantity=1100, supplier=supplier)
    order.reject(qc, send, 403, 404)
    order.reject(maker, dict(send, supplier=""))
    dispatched = order.submit(maker, send)
    in_transit = order.verify(qc, "OUTSIDE", 1100, dispatched, "RECEIVE")
    assert in_transit["supplier"] == supplier
    order.reject(maker, order.body(order.view(qc), "RECEIVE", in_transit, quantity=700), 403, 404)
    one = order.act(qc, "RECEIVE", in_transit, quantity=700)
    first = order.verify(qc, "WAIT_CHECK", 700, one, "CHECK")
    remainder = lot(order.view(qc), "OUTSIDE", 400, action="RECEIVE")
    order.reject(qc, order.body(order.view(qc), "RECEIVE", remainder, quantity=401))
    two = order.act(qc, "RECEIVE", remainder, quantity=400)
    second = order.verify(qc, "WAIT_CHECK", 400, two, "CHECK")
    current = order.view(qc)
    assert sum_state(current, "OUTSIDE") == 0 and current["totals"]["produced"] == 1100
    assert first["lotId"] != second["lotId"]
    check = order.body(current, "CHECK", first, quantity=700, passed=680, rejected=20, reason="毛边")
    order.reject(qc, check)
    proof = order.photo(qc, first)
    order.reject(qc, dict(check, photoId=proof, reason=""))
    order.reject(qc, dict(check, photoId=proof, lotId=second["lotId"], quantity=400, passed=380))
    passed = order.submit(qc, dict(check, photoId=proof))
    inspected = order.verify(qc, "PASS", 680, passed)
    defect = lot(order.view(qc), "DEFECT", 20)
    restart = order.body(order.view(users.boss), "RESTART", inspected,
                         reason="整单退回前仍有未检和不良", targetStageId=first["stageId"])
    order.reject(users.boss, restart)
    order.dispose(qc, defect, "REPAIR", "厂内去毛边")
    repair = lot(order.view(qc), "REPAIRING", 20, action="REPAIR")
    repaired = order.act(qc, "REPAIR", repair, quantity=20, reason="毛边已处理，申请复检")
    again = order.verify(qc, "WAIT_CHECK", 20, repaired, "CHECK")
    assert again["roundNo"] > first["roundNo"]
    order.inspect(qc, again, 20)
    order.inspect(qc, second, 390, 10, reason="压铸缺角")
    defect = lot(order.view(qc), "DEFECT", 10)
    order.dispose(qc, defect, "RETURN", "退回原压铸厂重做")
    returned = lot(order.view(qc), "OUTSIDE", 10, action="RECEIVE")
    assert returned["supplier"] == supplier
    received = order.act(qc, "RECEIVE", returned, quantity=10)
    again = order.verify(qc, "WAIT_CHECK", 10, received, "CHECK")
    assert again["roundNo"] > second["roundNo"]
    order.inspect(qc, again, 10)
    current = order.view(qc)
    assert current["totals"]["produced"] == 1100
    assert sum_state(current, "PASS") == 1100 and not sum_state(current, "DEFECT")
    mergeable = [r for r in current["lots"] if r["state"] == "PASS"]
    assert sorted(r["quantity"] for r in mergeable) == [10, 20, 390, 680]
    ids = [r["lotId"] for r in mergeable]
    merge = order.body(current, "MERGE", mergeable[0], lotIds=ids)
    order.reject(qc, dict(merge, lotIds=[ids[0], ids[0]]))
    combined = order.submit(qc, merge)
    assert order.request(qc, merge) == combined
    order.verify(qc, "PASS", 1100, combined)
    order.reject(qc, dict(merge, operationId=operation(), expectedVersion=combined["version"]), 400, 404, 409)
    assert order.view(qc)["totals"]["produced"] == 1100
    assert env.sql(f"""
        SELECT m.source_id,m.quantity FROM mes_route_merge m
        JOIN mes_route_lot r ON r.lot_id=m.source_id
        WHERE m.lot_id={int(combined["lotId"])} AND r.workorder_id={order.id}
          AND r.quantity=0 AND r.state='PASS' ORDER BY m.source_id
    """).splitlines() == [f"{r['lotId']}\t{r['quantity']}" for r in sorted(mergeable, key=lambda r: r["lotId"])]
    assert env.sql(f"""
        SELECT q.quantity,q.rejected FROM mes_quality_check q
        JOIN badge_order_stage s ON s.stage_id=q.stage_id
        WHERE s.workorder_id={order.id} AND q.actor={qc.id} ORDER BY q.id
    """).splitlines() == ["700\t20", "20\t0", "400\t10", "10\t0"]
    return order


def partial_scenario(env, users):
    """T13. An approval is for exactly the checked good quantity on one physical lot."""
    order, batch = produce(env, users, 3)
    print(f"Lots {order.serial} partial: 580 passed, 20 rejected, 400 uninspected", flush=True)
    qc, boss = users.inspect, users.boss
    checked = order.inspect(qc, batch, 580, 20)
    view = order.view(qc)
    passed = lot(view, "PASS", 580, lot_id=checked["lotId"])
    lot(view, "DEFECT", 20)
    lot(view, "WAIT_CHECK", 400)
    for amount in (1000, 580):
        order.reject(qc, order.body(view, "RELEASE", passed, quantity=amount))
    request = order.body(view, "PARTIAL", passed, quantity=580, reason="已检批次须先独立交接")
    order.reject(qc, dict(request, quantity=581))
    order.reject(qc, dict(request, reason=""))
    proposal = order.submit(qc, request)
    current = order.view(boss)
    pending = issue(current, passed, "APPROVE")
    assert pending["issueId"] == proposal["issueId"] and pending["quantity"] == 580
    approval = order.body(current, "APPROVE", passed, issueId=pending["issueId"], reason="只交已检合格件")
    order.reject(qc, approval, 403, 404, 409)
    order.reject(boss, dict(approval, issueId=pending["issueId"] + 1), 400, 404, 409)
    order.submit(boss, approval)
    authorized = order.view(qc)
    order.reject(qc, order.body(authorized, "RELEASE", passed, quantity=581))
    release = order.body(authorized, "RELEASE", passed, quantity=580)
    sent = order.submit(qc, release)
    assert order.request(qc, release) == sent
    order.reject(qc, dict(release, operationId=operation(), expectedVersion=sent["version"]), 400, 404, 409)
    position = order.view(boss)
    lot(position, "HANDOVER", 580, code="FORGEFLOW-N020")
    lot(position, "DEFECT", 20)
    lot(position, "WAIT_CHECK", 400)
    assert sum(i["quantity"] for i in position["lots"]) == 1000
    return order


def limited_approval(env, users):
    order, batch = produce(env, users, 15)
    qc, boss = users.inspect, users.boss
    checked = order.inspect(qc, batch, 580, 20)
    passed = lot(order.view(qc), "PASS", 580, lot_id=checked["lotId"])
    for decision in ("REJECT", "APPROVE"):
        pending = order.act(qc, "PARTIAL", passed, quantity=300, reason="仅先交本批中的300件")
        result = order.act(boss, decision, passed, issueId=pending["issueId"], reason="复核分批交接数量")
        assert result["quantity"] == 300, (order.serial, decision, result["quantity"])
        assert env.sql(f"SELECT quantity FROM mes_route_movement WHERE workorder_id={order.id} "
                       f"AND action='{decision}'") == "300"
        assert env.sql(f"SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id={order.id} "
                       f"AND event_type='LOT_{decision}' AND remark LIKE '%· 300 件 %'") == "1"
    current = order.view(qc)
    order.reject(qc, order.body(current, "RELEASE", passed, quantity=301), 409)
    order.act(qc, "RELEASE", passed, quantity=300)
    after = order.view(qc)
    lot(after, "HANDOVER", 300, code="FORGEFLOW-N020")
    assert "RELEASE" not in lot(after, "PASS", 280, lot_id=passed["lotId"])["actions"]
    print(f"Lots {order.serial} limited approval 300 of 580, remaining 280", flush=True)


def correction_scenario(env, users):
    """T10/T11. Three concurrent destinations, then an approved correction instead of supplement."""
    order, working = start_iron(env, users, 4)
    print(f"Lots {order.serial} parallel 600/300/100, correction 600 to 580", flush=True)
    qc, pack, boss = users.inspect, users.pack, users.boss
    prepared = order.act(users.iron, "REPORT", working, quantity=700, final=False)
    waiting = order.verify(qc, "WAIT_CHECK", 700, prepared)
    order.inspect(qc, waiting, 600, 100)
    defect = lot(order.view(qc), "DEFECT", 100)
    order.dispose(qc, defect, "REPAIR", "本厂返修 100 件")
    passed = lot(order.view(qc), "PASS", 600)
    if "RELEASE" not in passed["actions"]:
        request = order.act(qc, "PARTIAL", passed, quantity=600, reason="合格批次单独交出")
        order.act(boss, "APPROVE", passed, issueId=request["issueId"], reason="批准合格批次独立交出")
    handoff = order.act(qc, "RELEASE", passed, quantity=600)
    moved = order.verify(pack, "HANDOVER", 600, handoff)
    positions = order.view(boss)
    lot(positions, "HANDOVER", 600, code="FORGEFLOW-N020")
    lot(positions, "WORKING", 300, code="FORGEFLOW-N005")
    lot(positions, "REPAIRING", 100, code="FORGEFLOW-N005")
    assert sum(r["quantity"] for r in positions["lots"]) == 1000
    order.act(pack, "RECEIVE", moved, quantity=580)
    view = order.view(pack)
    diff = lot(view, "DIFFERENCE", 20, action="CORRECT")
    discrepancy = issue(view, diff, "CORRECT")
    correction = order.body(view, "CORRECT", diff, issueId=discrepancy["issueId"], quantity=580,
                            reason="双方复核，原交接误填 600，实际交接 580")
    order.reject(pack, dict(correction, quantity=601))
    order.submit(pack, correction)
    current = order.view(boss)
    request = issue(current, diff, "APPROVE")
    approved = order.body(current, "APPROVE", diff, issueId=request["issueId"], reason="双方清点一致")
    order.reject(pack, approved, 403, 404, 409)
    result = order.submit(boss, approved)
    assert order.request(boss, approved) == result
    resolved = order.view(boss)
    assert sum_state(resolved, "DIFFERENCE") == 0
    assert sum_state(resolved, "PASS", "FORGEFLOW-N005") == 20
    assert sum_state(resolved, "WAIT_CHECK", "FORGEFLOW-N020") == 580
    assert sum(r["quantity"] for r in resolved["lots"]) == 1000
    stale = order.body(resolved, "SUPPLY", diff, issueId=discrepancy["issueId"], quantity=20)
    order.reject(pack, stale, 400, 404, 409)
    original, got, corrected = order.history("RELEASE", "RECEIVE", "CORRECT")
    assert [(row[1], row[2]["quantity"]) for row in (original, got, corrected)] == [
        (qc.id, 600), (pack.id, 580), (pack.id, 580)]
    assert corrected[2]["reason"] == correction["reason"]
    assert env.sql(f"""
        SELECT decided_by,decision,decided_at IS NOT NULL FROM mes_route_issue
        WHERE workorder_id={order.id} AND issue_id={int(request["issueId"])}
    """) == f"{boss.id}\t{approved['reason']}\t1"
    return order


def short_scenario(env, users):
    """T08/T15. Final inspection disputes a shortage. Only a supervisor can decide and order makeup."""
    order, waiting = produce(env, users, 5)
    print(f"Lots {order.serial} packaging 980 + disputed 20, supervisor makeup", flush=True)
    qc, pack, boss = users.inspect, users.pack, users.boss
    inspected = order.inspect(qc, waiting, 1000)
    passed = order.verify(qc, "PASS", 1000, inspected)
    sent = order.act(qc, "RELEASE", passed, quantity=1000)
    handover = order.verify(pack, "HANDOVER", 1000, sent)
    received = order.act(pack, "RECEIVE", handover, quantity=1000)
    final = order.verify(pack, "WAIT_CHECK", 1000, received)
    photo = order.photo(pack, final, replay=True)
    order.inspect(pack, final, 980, 20, photoId=photo, reason="包装核对发现胚子缺角")
    view = order.view(pack)
    good = lot(view, "PASS", 980)
    defect = lot(view, "DEFECT", 20)
    upstream = stage_id(view, "FORGEFLOW-N005")
    assert upstream != defect["stageId"]
    order.reject(pack, order.body(view, "DISPOSE", defect, mode="LOSS", reason="不足不能自行登记损耗",
                                  responsibleStageId=upstream, handlingStageId=upstream))
    dispute = order.dispose(pack, defect, "DISPUTE", "责任工序待主管核实",
                            responsible=upstream, handling=upstream)
    current = order.view(boss)
    case = issue(current, defect, "JUDGE")
    assert case["issueId"] == dispute["issueId"]
    judgement = order.body(current, "JUDGE", defect, issueId=case["issueId"], mode="LOSS",
                           reason="确认为冲压造成，包装岗位核销损耗", responsibleStageId=upstream, handlingStageId=defect["stageId"])
    order.reject(pack, judgement, 403, 404, 409)
    order.submit(boss, judgement)
    shortage = order.view(boss)
    assert shortage["totals"]["qualified"] == 980 and shortage["totals"]["loss"] == 20
    assert shortage["totals"]["shortage"] == 20
    assert "MAKEUP" in by_id(shortage, {"lotId": good["lotId"]})["actions"]
    assert not any(item["code"] == "FORGEFLOW-N021" for item in shortage["lots"])
    from . import delivery
    shipper = operator(env, "lsend", "mes:shipping:work", "shipping_operator", "021")
    art = int(env.sql(f"SELECT artwork_id FROM mes_order_execution WHERE workorder_id={order.id}"))
    delivery_order = delivery.Order(env, order.id, int(order.serial), view["designNo"], art, 0, 0)
    for amount in (980, 1000):
        delivery_order.reject(shipper, f"{SHIP}/{order.id}/ship", dict(
            operationId=operation(), expectedVersion=shortage["version"], attemptNo=1, artworkId=art,
            carrier="UPS", trackingNo=f"CI{order.serial}", recipient="合成测试", address="合成地址",
            shippedQuantity=amount, photoId=photo), (404,))  # Shipping is invisible until packing finishes.
    makeup = order.body(shortage, "MAKEUP", good, quantity=20, reason="补齐客户交付缺口", targetStageId=upstream)
    order.reject(qc, makeup, 403, 404)
    order.reject(boss, dict(makeup, reason=""))
    created = order.submit(boss, makeup)
    assert order.request(boss, makeup) == created
    extra = order.verify(users.iron, "MAKEUP", 20, created, "CLAIM")
    claim = order.act(users.iron, "CLAIM", extra, quantity=20)
    producing = order.verify(users.iron, "WORKING", 20, claim)
    produced = order.act(users.iron, "REPORT", producing, quantity=20, final=True)
    first_check = order.verify(qc, "WAIT_CHECK", 20, produced)
    pass_extra = order.inspect(qc, first_check, 20)
    ready = order.verify(qc, "PASS", 20, pass_extra)
    moved = order.act(qc, "RELEASE", ready, quantity=20)
    received = order.act(pack, "RECEIVE", order.verify(pack, "HANDOVER", 20, moved), quantity=20)
    order.inspect(pack, order.verify(pack, "WAIT_CHECK", 20, received), 20)
    summary = order.view(boss)["totals"]
    assert summary["produced"] == 1020 and summary["loss"] == 20 and summary["qualified"] == 1000, summary
    assert env.sql(f"SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id={order.id}") == "0"
    opinion, decision, supplement = order.history("DISPOSE", "JUDGE", "MAKEUP")
    assert opinion[1] == pack.id and opinion[2]["mode"] == "DISPUTE" and opinion[2]["reason"]
    assert decision[1] == boss.id and decision[2]["mode"] == "LOSS" and decision[2]["reason"] == judgement["reason"]
    assert (decision[2]["stageId"], decision[2]["responsibleStageId"], decision[2]["handlingStageId"]) == (
        defect["stageId"], upstream, defect["stageId"])
    trace = boss.client.call(f"/mes/workshop/orders/{order.id}")["data"]
    (check,) = [item for item in trace["checks"] if item["rejected"] == 20]
    names = {item["stageId"]: item["name"] for item in trace["stages"]}
    assert check["targetName"] == names[upstream] and check["handlingName"] == names[defect["stageId"]]
    assert check["targetName"] != check["handlingName"]
    assert supplement[1] == boss.id and supplement[2]["targetStageId"] == upstream
    assert supplement[2]["quantity"] == 20 and supplement[2]["reason"] == makeup["reason"]
    read_photo(pack, f"{order.path}/photos/{photo}")
    lock_box(order, users, handover)
    delivery.dispatch(delivery_order, shipper, pack, None, None, False)
    return order


def lock_box(order, users, handover):
    """T17. Once boxed, neither the original handoff nor the packaging balances may be withdrawn."""
    pack, qc = users.pack, users.inspect
    (preview,) = pack.client.call(f"{PACK}?search={order.serial}")["data"]
    assert preview["lotBased"] and preview["canAddFinalPhoto"] and not preview["canReview"]
    assert preview["qualifiedQuantity"] == 1000
    path = f"{PACK}/{order.id}"
    proof = pack.client.call(f"{SHIP}/{order.id}/photos", "POST", form={
        "operationId": operation(), "expectedVersion": preview["version"], "purpose": "PACKAGING",
        "file": ("synthetic-final.png", "image/png", IMAGE),
    })["data"]
    ready = submit_once(order, pack, path + "/final-photo", {
        "attemptNo": preview["attemptNo"], "version": preview["version"], "photoId": proof["photoId"],
    })
    packed = submit_once(order, pack, path + "/boxes", {
        "attemptNo": ready["attemptNo"], "version": ready["version"], "operationId": operation(),
    })
    assert packed["boxedQuantity"] == 1000 and packed["spareQuantity"] == 0
    assert order.env.sql(f"""
        SELECT l.quantity,s.quantity FROM mes_box_revision b JOIN mes_box_source s USING(revision_id)
        JOIN mes_packaging_route_lot p USING(batch_id) JOIN mes_route_lot l USING(lot_id)
        WHERE b.workorder_id={order.id} AND l.workorder_id=b.workorder_id AND l.state='PACKED'
        ORDER BY l.quantity
    """).splitlines() == ["20\t20", "980\t980"]
    current = order.view(users.boss)
    occupied = lot(current, "PACKED", 980)
    for who, batch in ((qc, handover), (users.boss, occupied)):
        order.reject(who, order.body(current, "WITHDRAW", batch, reason="已装箱不能撤回"), 403, 404, 409)


def backfill_scenarios(env, users):
    """T16. Physical arrival is visible while the unreported production and its check remain blocked."""
    completed = []
    for index, who in enumerate((users.iron, users.supervisor, users.boss), 6):
        order, working = start_iron(env, users, index, 100)
        print(f"Lots {order.serial} provisional, backfill by {who.id} for worker {users.iron.id}", flush=True)
        pack, qc = users.pack, users.inspect
        provisional = order.act(pack, "PROVISIONAL", working, quantity=100, reason="实物已到，等待冲压补报")
        held = order.verify(pack, "PROVISIONAL", 100, provisional)
        assert held["code"] == "FORGEFLOW-N020" and held.get("reason")
        assert not set(held["actions"]) & {"RELEASE", "REPORT", "CHECK"}
        current = order.view(pack)
        order.reject(pack, order.body(current, "CHECK", held, quantity=100, passed=100, rejected=0), 400, 403, 409)
        fill = order.body(order.view(who), "BACKFILL", held, quantity=100, reason="核实原生产人及实物后补报")
        order.reject(users.peer, fill, 403, 404, 409)
        if who.id != users.iron.id:
            order.reject(who, dict(fill, reason=""))
        saved = order.submit(who, fill)
        assert order.request(who, fill) == saved
        waiting = order.verify(qc, "WAIT_CHECK", 100, saved, "CHECK")
        assert waiting["code"] == "FORGEFLOW-N005"
        order.reject(who, order.body(order.view(qc), "RELEASE", waiting, quantity=100), 400, 403, 404, 409)
        passed = order.inspect(qc, waiting, 100)
        order.verify(qc, "PASS", 100, passed, "RELEASE")
        assert order.view(users.boss)["totals"]["produced"] == 100
        claim, arrival, backfill = order.history("CLAIM", "PROVISIONAL", "BACKFILL")
        assert (claim[1], arrival[1], backfill[1]) == (users.iron.id, pack.id, who.id)
        assert arrival[2]["lotId"] == claim[3]["lotId"] and backfill[2]["lotId"] == arrival[3]["lotId"]
        assert backfill[2]["reason"] == fill["reason"] and backfill[2]["quantity"] == 100
        completed.append(order)
    return completed


def withdrawal_scenario(env, users):
    """T17/T34. Roll back the production receipt once, then race withdrawal against acceptance."""
    order, batch = produce(env, users, 9, 10)
    print(f"Lots {order.serial} withdrawal vs acceptance", flush=True)
    qc, pack, supervisor = users.inspect, users.pack, users.supervisor
    own = order.body(order.view(users.iron), "WITHDRAW", batch, reason="本人核实未检验，撤回再报")
    receipt = order.submit(users.iron, own)
    assert order.request(users.iron, own) == receipt
    active = order.view(users.iron)
    assert active["totals"]["produced"] == 0
    restored = lot(active, "WORKING", 10, action="REPORT")
    made = order.act(users.iron, "REPORT", restored, quantity=10, final=True)
    batch = order.verify(qc, "WAIT_CHECK", 10, made)
    withdraw = order.body(order.view(supervisor), "WITHDRAW", batch, reason="主管核实当前批次尚未检验")
    order.reject(users.peer, withdraw, 403, 404, 409)
    receipt = order.submit(supervisor, withdraw)
    assert order.request(supervisor, withdraw) == receipt
    active = order.view(users.iron)
    assert active["totals"]["produced"] == 0
    restored = lot(active, "WORKING", 10, action="REPORT")
    order.reject(supervisor, dict(withdraw, operationId=operation(), expectedVersion=active["version"]), 400, 404, 409)
    reported = order.act(users.iron, "REPORT", restored, quantity=10, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 10, reported)
    verified = order.inspect(qc, waiting, 10)
    order.reject(users.iron, order.body(order.view(qc), "WITHDRAW", waiting, reason="已使用不可撤回"), 400, 403, 404, 409)
    passed = order.verify(qc, "PASS", 10, verified)
    handoff = order.act(qc, "RELEASE", passed, quantity=10)
    current = order.view(pack)
    moved = lot(current, "HANDOVER", 10, lot_id=handoff["lotId"])
    cancel = order.body(current, "WITHDRAW", moved, reason="双方正在确认批次")
    receive = order.body(current, "RECEIVE", moved, quantity=10)
    winner, _ = race(lambda: order.submit(qc, cancel), lambda: order.submit(pack, receive))
    view = order.view(users.boss)
    assert sum_state(view, "HANDOVER") == 0 and sum(i["quantity"] for i in view["lots"]) == 10
    lot(view, "PASS" if winner == 0 else "WAIT_CHECK", 10,
        code="FORGEFLOW-N005" if winner == 0 else "FORGEFLOW-N020")
    return order


def scan_read_only(order, users, worker):
    """T09. Actual QR resolver and queue lookups, including a stale code and the old public-era API."""
    number = order.env.sql(f"SELECT workorder_code FROM pro_workorder WHERE workorder_id={order.id}")
    assert number
    lookup = "/badge/flow/resolve?orderNo=" + quote(number, safe="")
    before = order.state()
    for uri in (lookup, f"/badge/flow/orders/{order.id}", f"/badge/flow/orders/{order.id}/timeline"):
        denied(order.state, lambda: users.copper.client.call(uri), 403, 404)
    queue = users.copper.client.call("/badge/flow/my/queue?pageSize=100")["data"]
    assert all(row["workorderId"] != order.id for row in queue["rows"])
    result = users.board.client.call(lookup)["data"]
    production_only(result)
    assert result["order"]["workorderId"] == order.id and not result["allowedActions"]
    assert result["order"]["currentStage"]["workshopCodeSnapshot"] == "FORGEFLOW-N005"
    current_code = f"{ROOT}/lots?orderNo=" + quote(number, safe="")
    assert not users.copper.client.call(current_code)["data"]
    for user in (worker, users.pack):
        (located,) = user.client.call(current_code)["data"]
        production_only(located)
        assert located["workorderId"] == order.id
        assert user.client.call(current_code + "-OLD")["data"] == []
        (found,) = order.queue(user)
        assert found["workorderId"] == order.id and found["reason"]
        assert not any("RECEIVE" in row["actions"] for row in found["lots"])
    unknown = "UNMATCHED-" + order.env.run_id
    assert not worker.client.call(f"{ROOT}/lots?search={unknown}")["data"]
    denied(order.state, lambda: users.board.client.call(f"/badge/flow/resolve?orderNo={unknown}"), 404)
    denied(order.state, lambda: users.board.client.call(lookup + "-OLD"), 404)
    denied(order.state, lambda: users.board.client.call("/badge/admin/scan/order?orderNo=" + quote(number, safe="")), 403)
    assert order.state() == before, "A lookup changed the order or accepted a handover"


def check_adjacent_serials(order, twin, users):
    """Both orders are waiting for the same inspector and round to one JS Number."""
    assert order.id != twin.id and int(twin.serial) == int(order.serial) + 1
    assert len(order.serial) == len(twin.serial) == 18 and float(order.serial) == float(twin.serial)
    inbox = users.inspect.client.call(f"{ROOT}/lots")["data"]
    for target in (order, twin):
        (listed,) = [row for row in inbox if row["workorderId"] == target.id]
        assert listed["serialNo"] == target.serial
        (found,) = target.queue(users.inspect)
        assert found["workorderId"] == target.id and found["serialNo"] == target.serial
        code = target.env.sql(f"SELECT workorder_code FROM pro_workorder WHERE workorder_id={target.id} "
                              f"AND serial_no={int(target.serial)}")
        assert code
        scan = f"{ROOT}/lots?orderNo=" + quote(code, safe="")
        (scanned,) = users.inspect.client.call(scan)["data"]
        assert scanned == found == target.view(users.inspect)
        assert target.queue(users.copper) == [] and users.copper.client.call(scan)["data"] == []
        denied(target.state, lambda: users.copper.client.call(target.path), 403, 404)
    assert users.inspect.client.call(f"{ROOT}/lots?search={int(twin.serial) + 1}")["data"] == []


def identity_scenario(env, users):
    """T09/T11/T34/T35. Two phones, one remaining lot, stale context and swapped batches or photos."""
    draft = lot_draft(env, users, 10, quantity=10)
    draft["productionSheet"]["orderDate"] = "2026-12-22"
    order = open_draft(env, users, draft)
    print(f"Lots {order.serial} two phones, pause, lookup and scope checks", flush=True)
    first, second, qc = users.iron, users.peer, users.inspect
    view = order.view(first)
    assert any(row["workorderId"] == order.id for row in first.client.call(f"{ROOT}/lots")["data"])
    claims = [order.body(view, "CLAIM", quantity=10) for _ in range(2)]
    for account in (users.copper, users.other, users.alloy, users.board):
        denied(order.state, lambda: account.client.call(order.path), 403, 404)
        denied(order.state, lambda: account.client.call(order.path + "/artwork"), 403, 404)
        order.reject(account, claims[0], 403, 404)
    assert not order.queue(users.copper) and not order.queue(users.alloy)
    read_photo(first, view["artworkUrl"])
    winner, received = race(lambda: order.submit(first, claims[0]), lambda: order.submit(second, claims[1]))
    worker, other = (first, second) if winner == 0 else (second, first)
    view = order.view(worker)
    working = lot(view, "WORKING", 10, lot_id=received["lotId"], action="REPORT")
    assert view["totals"]["planned"] == 10 and working["ownerId"] == worker.id
    assert "REPORT" not in by_id(order.view(other), received)["actions"]
    stale = order.body(view, "REPORT", working, quantity=10, final=True)
    pause = order.body(view, "PAUSE", working, reason="合成暂时停工")
    order.reject(other, pause, 403, 404, 409)
    order.submit(worker, pause)
    paused = order.view(worker)
    held = lot(paused, "WORKING", 10, action="RESUME")
    assert held["pausedAt"] and held["reason"] and "REPORT" not in held["actions"]
    order.reject(worker, stale, 409)
    order.reject(worker, dict(stale, expectedVersion=paused["version"]), 403, 409)
    scan_read_only(order, users, worker)
    order.act(worker, "RESUME", held, reason="已重新核实实物")
    view = order.view(worker)
    report = order.body(view, "REPORT", working, quantity=10, final=True)
    order.reject(worker, dict(report, attemptNo=working["attemptNo"] + 1), 400, 404, 409)
    done = order.submit(worker, report)
    waiting = order.verify(qc, "WAIT_CHECK", 10, done)
    old_route = dict(operationId=operation(), action="PASS", stageId=waiting["stageId"], expectedVersion=done["version"])
    legacy_path = f"{ROOT}/orders/{order.id}/action"
    # The specialist filter and the route service must each enforce their own boundary.
    denied(order.state, lambda: qc.client.call(legacy_path, "POST", old_route), 403)
    denied(order.state, lambda: users.boss.client.call(legacy_path, "POST", old_route), 409)
    old_review = dict(batchNo="B1", attemptNo=waiting["attemptNo"], photoPass=True, quantityPass=True,
                      expected=10, actual=10, reason="")
    denied(order.state, lambda: qc.client.call(f"/mes/stamping/orders/{order.id}/reviews", "POST", old_review), 403, 404, 409)
    twin, other_batch = produce(env, users, 11, 10)
    check_adjacent_serials(order, twin, users)
    assert done["serialNo"] == order.serial and order.request(worker, report) == done
    image = order.photo(qc, waiting)
    other_image = twin.photo(qc, other_batch)
    assert image != other_image and waiting["lotId"] != other_batch["lotId"]
    check = order.body(order.view(qc), "CHECK", waiting, quantity=10, passed=10, rejected=0, photoId=image)

    def both():
        return order.state(), twin.state()

    for mixed in (dict(check, lotId=other_batch["lotId"]), dict(check, stageId=other_batch["stageId"]),
                  dict(check, photoId=other_image), dict(check, stageId=other_batch["stageId"],
                                                      lotId=other_batch["lotId"], photoId=other_image)):
        denied(both, lambda: order.request(qc, mixed), 400, 403, 404, 409)
    denied(both, lambda: qc.client.call(f"{order.path}/photos/{other_image}"), 403, 404)
    denied(both, lambda: twin.receipt(worker, report["operationId"]), 403, 404)
    for account in (users.board, users.other, users.alloy, users.copper, users.pack):
        denied(order.state, lambda: account.client.call(f"{order.path}/photos/{image}"), 403, 404)
        order.reject(account, check, 403, 404)
    approved = order.submit(qc, check)
    order.verify(qc, "PASS", 10, approved)
    twin.verify(qc, "WAIT_CHECK", 10, {"lotId": other_batch["lotId"]})
    result = twin.inspect(qc, other_batch, 10, photoId=other_image)
    twin.verify(qc, "PASS", 10, result)
    original_moves = order.history("CLAIM", "PAUSE", "RESUME", "REPORT", "CHECK")
    twin_moves = twin.history("CLAIM", "REPORT", "CHECK")
    assert original_moves[-2][3] == done and twin_moves[-2][3]["serialNo"] == twin.serial
    return twin


def copper_rework(env, users):
    """T12/T35. The copper group can work its own order. A whole-order return resets good balances."""
    order = open_lot_order(env, users, 12, "铜", 10)
    print(f"Lots {order.serial} copper group, whole-order rework and reinspection", flush=True)
    worker, qc, boss = users.copper, users.other, users.boss
    claim = order.body(order.view(worker), "CLAIM", quantity=10)
    order.reject(users.iron, claim, 403, 404)
    claimed = order.submit(worker, claim)
    batch = order.verify(worker, "WORKING", 10, claimed)
    reported = order.act(worker, "REPORT", batch, quantity=10, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 10, reported)
    order.reject(users.inspect, order.body(order.view(qc), "CHECK", waiting, quantity=10, passed=10, rejected=0),
                 403, 404)
    first = order.inspect(qc, waiting, 9, 1)
    current = order.view(qc)
    accepted = lot(current, "PASS", 9, lot_id=first["lotId"])
    bad = lot(current, "DEFECT", 1)
    restart = order.body(order.view(boss), "RESTART", accepted, reason="整批复核", targetStageId=waiting["stageId"])
    order.reject(boss, restart, 409)
    order.dispose(qc, bad, "REPAIR", "整批退回前先结清一件不良")
    repair = lot(order.view(worker), "REPAIRING", 1)
    repaired = order.act(worker, "REPAIR", repair, quantity=1, reason="已修")
    order.inspect(qc, order.verify(qc, "WAIT_CHECK", 1, repaired), 1)
    current = order.view(boss)
    assert current["totals"]["qualified"] == 10 and not current["issues"]
    restart = order.body(current, "RESTART", accepted, reason="主管批准整批复核", targetStageId=waiting["stageId"])
    order.reject(qc, restart, 403, 409)
    receipt = order.submit(boss, restart)
    assert order.request(boss, restart) == receipt and receipt["quantity"] == 10
    returned = order.verify(worker, "REPAIRING", 10, receipt, "REPAIR")
    assert order.view(boss)["totals"]["qualified"] == 0
    order.reject(qc, order.body(order.view(qc), "RELEASE", accepted, quantity=9), 409)
    fixed = order.act(worker, "REPAIR", returned, quantity=10, reason="整批完成返工")
    retest = order.verify(qc, "WAIT_CHECK", 10, fixed)
    assert retest["roundNo"] > waiting["roundNo"]
    order.inspect(qc, retest, 10)
    totals = order.view(boss)["totals"]
    assert totals["qualified"] == totals["produced"] == 10
    order.history("CHECK", "REPAIR", "CHECK", "RESTART", "REPAIR", "CHECK")
    return order


def reject_own_stamp(order, who, receipt):
    current = order.view(who)
    batch = by_id(current, receipt)
    assert batch["state"] == "WAIT_CHECK" and "CHECK" not in batch["actions"]
    assert "不能自检" in batch["reason"] and "另一名" in batch["reason"]
    qty = batch["quantity"]
    order.reject(who, order.body(current, "CHECK", batch, quantity=qty, passed=qty, rejected=0), 403)
    denied(order.state, lambda: order.photo(who, batch), 403)
    return batch


def stamp_return_after_coloring(env, maker, repairer):
    """Follow the original maker past N011's WORKING balance when N026 returns pieces to N005."""
    from .processing import paint, processing_users, stamp

    users = processing_users(env)
    order = open_draft(env, users, lot_draft(env, users, 17, quantity=4, color=True))
    passed = stamp(order, SimpleNamespace(iron=maker, inspect=users.inspect), 4)
    sent = order.act(users.inspect, "RELEASE", passed, quantity=4)
    incoming = order.verify(users.lead, "HANDOVER", 4, sent, "ASSIGN")
    order.act(users.lead, "ASSIGN", incoming, ownerId=users.painter.id, reason="整批上色")
    coloring = paint(order, users.painter, incoming)
    report = order.act(users.painter, "REPORT", coloring, quantity=4, final=True)
    waiting = order.verify(users.color_qc, "WAIT_CHECK", 4, report, "CHECK")
    assert waiting["code"] == "FORGEFLOW-N026"
    order.inspect(users.color_qc, waiting, 3, 1, reason="复核发现一件制胚毛边")
    defect = lot(order.view(users.color_qc), "DEFECT", 1, code="FORGEFLOW-N026")
    order.dispose(users.color_qc, defect, "REPAIR", "退制胚返修", responsible=passed["stageId"], handling=passed["stageId"])
    repair = lot(order.view(repairer), "REPAIRING", 1, code="FORGEFLOW-N005", action="REPAIR")
    fixed = order.act(repairer, "REPAIR", repair, quantity=1, reason="制胚已返修")
    reject_own_stamp(order, maker, fixed)
    reject_own_stamp(order, repairer, fixed)
    checked = order.inspect(users.inspect, order.verify(users.inspect, "WAIT_CHECK", 1, fixed, "CHECK"), 1)
    good = order.verify(users.inspect, "PASS", 1, checked, "RELEASE")
    assert good["code"] == "FORGEFLOW-N005"
    after = order.view(users.boss)
    assert sum_state(after, "PASS", "FORGEFLOW-N026") == 3
    assert after["totals"]["produced"] == after["totals"]["qualified"] == 4
    return order


def independent_stamp_inspection(env, users):
    """A production role plus an inspection role do not permit inspecting one's own pieces."""
    maker = actor(env, "lmake", ["mes:stamping:produce:iron", "mes:route:inspect"], "005")
    repairer = actor(env, "lfix", ["mes:stamping:produce:iron", "mes:route:inspect"], "005")
    lead = actor(env, "llead", ["mes:route:manage", "mes:route:inspect"], "005")
    qc = users.inspect
    order = open_lot_order(env, users, 16, quantity=10)

    claim = order.act(maker, "CLAIM", quantity=10)
    working = order.verify(maker, "WORKING", 10, claim, "REPORT")
    made = order.act(maker, "REPORT", working, quantity=6, final=False)
    assert "WITHDRAW" in reject_own_stamp(order, maker, made)["actions"]
    rest = order.verify(maker, "WORKING", 4, claim, "REPORT")
    held = order.act(users.pack, "PROVISIONAL", rest, quantity=4, reason="制胚余量实物先到")
    receipt = order.act(lead, "BACKFILL", order.verify(lead, "PROVISIONAL", 4, held, "BACKFILL"),
                        quantity=4, reason="主管核对原制胚人后代报")
    reject_own_stamp(order, maker, receipt)
    order.inspect(lead, order.verify(lead, "WAIT_CHECK", 4, receipt, "CHECK"), 4)

    waiting = order.verify(qc, "WAIT_CHECK", 6, made, "CHECK")
    order.inspect(qc, waiting, 4, 2)
    order.dispose(qc, lot(order.view(qc), "DEFECT", 2), "REPAIR", "分两人返修")
    for remaining, who in [(2, maker), (1, repairer)]:
        repair = lot(order.view(who), "REPAIRING", remaining, action="REPAIR")
        repaired = order.act(who, "REPAIR", repair, quantity=1, reason="本件修复完成")
        reject_own_stamp(order, maker, repaired)
        if who.id != maker.id:
            reject_own_stamp(order, who, repaired)
        order.inspect(qc, order.verify(qc, "WAIT_CHECK", 1, repaired, "CHECK"), 1)

    first = next(row for row in order.view(lead)["lots"] if row["state"] == "PASS")
    restarted = order.act(lead, "RESTART", first, reason="整批合并复核", targetStageId=first["stageId"])
    batch = order.verify(repairer, "REPAIRING", 10, restarted, "REPAIR")
    rechecked = order.act(repairer, "REPAIR", batch, quantity=10, reason="整批返修后交专检")
    reject_own_stamp(order, maker, rechecked)
    reject_own_stamp(order, repairer, rechecked)
    passed = order.inspect(qc, order.verify(qc, "WAIT_CHECK", 10, rechecked, "CHECK"), 10)
    qualified = order.verify(qc, "PASS", 10, passed, "RELEASE")
    totals = order.view(qc)["totals"]
    assert totals["produced"] == totals["qualified"] == 10
    sent = order.act(qc, "RELEASE", qualified, quantity=10)
    order.verify(users.pack, "HANDOVER", 10, sent, "RECEIVE")
    return order, stamp_return_after_coloring(env, maker, repairer)


def check_lots(env):
    users = lot_users(env)
    order = iron_scenario(env, users)
    alloy = alloy_scenario(env, users)
    partial = partial_scenario(env, users)
    limited_approval(env, users)
    correction_scenario(env, users)
    short_scenario(env, users)
    backfill_scenarios(env, users)
    withdrawal_scenario(env, users)
    identity_scenario(env, users)
    last = copper_rework(env, users)
    independent, cross_stage = independent_stamp_inspection(env, users)
    return (f"T07–T17/T34/T35 {order.serial}–{last.serial}, alloy {alloy.serial}, partial {partial.serial}, "
            f"independent stamping inspection {independent.serial}, return after coloring {cross_stage.serial}")
