"""T19. Active physical balances must be accounted for when the execution plan changes."""

from dataclasses import replace
from hashlib import sha256

from .delivery import operation
from .execution import ROOT, act
from .intake import actor
from .lots import denied, lot, lot_draft, lot_users, open_draft, open_lot_order, produce, stage_id, start_iron


def path(order):
    return f"{ROOT}/{order.id}"


def execution(order, who):
    return who.client.call(path(order) + "/execution")["data"]


def proposal(order, users, draft):
    initial = execution(order, users.clerk)
    saved = act(users.clerk, path(order), "change", initial["version"], draft=draft, reason="合成客户要求调整生产资料")
    assert saved["state"] == "CHANGE_PENDING" and saved["version"] == initial["version"] + 1
    return saved["pendingChange"]["changeId"]


def review(order, judge, change_id, *affected):
    current = execution(order, judge)
    assert current["state"] == "CHANGE_PENDING" and current["pendingChange"]["changeId"] == change_id
    balances = current["affectedLots"]
    assert all(item["name"] for item in balances)
    assert sorted((r["lotId"], r["quantity"], r["state"]) for r in balances) == sorted(
        (r["lotId"], r["quantity"], r["state"]) for r in affected
    ), balances
    return dict(changeId=change_id, expectedVersion=current["version"], reason="主管已核对当前实物")


def protected(order, attempt, *codes):
    def snapshot():
        queries = [f"SELECT * FROM {table} WHERE workorder_id={order.id} ORDER BY 1,2"
                   for table in ("mes_execution_change", "mes_execution_version", "mes_execution_receipt")]
        return order.state(), sha256(order.env.sql(";\n".join(queries) + ";").encode()).digest()

    denied(snapshot, attempt, *codes)


def decide(order, judge, fields, action="approve"):
    return judge.client.call(path(order) + "/execution/" + action, "POST",
                             dict(operationId=operation(), **fields))["data"]


def change_quantity(env, users, judge):
    order, working = start_iron(env, users, 31)
    print(f"Revision {order.serial} quantity 1000 to 1080, isolate existing stamping lot", flush=True)
    worker = users.iron
    before = order.view(worker)
    stale = order.body(before, "REPORT", working, quantity=1000, final=True)
    change_id = proposal(order, users, {"productionSheet": {"quantity": 1080}})
    fields = review(order, judge, change_id, working)
    order.reject(worker, stale, 409)
    order.reject(worker, dict(stale, expectedVersion=fields["expectedVersion"]), 409)
    protected(order, lambda: decide(order, judge, fields), 409)
    for value in (False, "true"):
        protected(order, lambda: decide(order, judge, dict(fields, isolateLots=value)), 400, 409)
    approval = dict(fields, isolateLots=True, reason="在制一千件已单独隔离，按新数量重制")
    protected(order, lambda: decide(order, judge, dict(approval, reason="")), 400)
    protected(order, lambda: decide(order, users.clerk, approval), 403)
    result = decide(order, judge, approval)
    assert result["state"] == "ACTIVE" and result["revision"] == before["revision"] + 1
    assert result["version"] == fields["expectedVersion"] + 1
    assert any(c["changeId"] == change_id and c["status"] == "APPROVED"
               and approval["reason"] in c["decision"] for c in result["changes"])
    assert env.sql(f"""
        SELECT l.state,l.initial_qty,l.owner_id,s.seq_no<0 FROM mes_route_lot l
        JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id
        WHERE l.workorder_id={order.id} AND l.lot_id={int(working['lotId'])} AND l.revision={int(before['revision'])}
    """) == f"ISOLATED\t1000\t{worker.id}\t1"
    order = replace(order, quantity=1080)
    ready = order.view(worker)
    assert not ready["lots"] and "CLAIM" in ready["actions"] and ready["code"] == "FORGEFLOW-N005"
    assert ready["stageId"] != working["stageId"] and ready["totals"]["produced"] == 0
    for stage in (working["stageId"], ready["stageId"]):
        forged = dict(stale, expectedVersion=ready["version"], revision=ready["revision"], stageId=stage)
        order.reject(worker, forged, 403, 404, 409)
    claim = order.act(worker, "CLAIM", quantity=1080)
    active = order.verify(worker, "WORKING", 1080, claim, "REPORT")
    made = order.act(worker, "REPORT", active, quantity=1080, final=True)
    waiting = order.verify(users.inspect, "WAIT_CHECK", 1080, made, "CHECK")
    order.inspect(users.inspect, waiting, 1080)
    now = order.view(users.boss)
    assert now["totals"]["produced"] == now["totals"]["qualified"] == 1080
    assert sum(item["quantity"] for item in now["lots"]) == 1080
    assert order.env.sql(f"""
        SELECT COUNT(*) FROM mes_route_lot WHERE workorder_id={order.id} AND state='ISOLATED' AND initial_qty=1000
    """) == "1"
    return order


def pending_transfer(env, users, judge, external):
    """Neither isolation nor cancellation can dispose of a delivery still in another party's hands."""
    if external:
        order = open_lot_order(env, users, 32, "锌合金")
        receiver = users.alloy
        sent = order.act(users.maker, "SEND", quantity=1000, supplier="合成在途压铸厂")
        state = "OUTSIDE"
    else:
        order, waiting = produce(env, users, 33)
        receiver = users.pack
        inspected = order.inspect(users.inspect, waiting, 1000)
        passed = order.verify(users.inspect, "PASS", 1000, inspected)
        sent = order.act(users.inspect, "RELEASE", passed, quantity=1000)
        state = "HANDOVER"
    print(f"Revision {order.serial} outstanding {state} bars approval and cancellation", flush=True)
    transfer = order.verify(receiver, state, 1000, sent, "RECEIVE")
    change_id = proposal(order, users, {"productionSheet": {"quantity": 1080}})
    fields = review(order, judge, change_id, transfer)
    protected(order, lambda: decide(order, judge, dict(fields, isolateLots=True)), 409)
    cancellation = dict(expectedVersion=fields["expectedVersion"], reason="实物尚未核实，尝试撤销")
    protected(order, lambda: decide(order, judge, cancellation, "cancel"), 409)
    restored = decide(order, judge, dict(fields, reason="驳回变更，先清点在途实物"), "reject")
    assert restored["state"] == "ACTIVE" and restored["revision"] == 1
    cancellation["expectedVersion"] = restored["version"]
    protected(order, lambda: decide(order, judge, cancellation, "cancel"), 409)
    transfer = order.verify(receiver, state, 1000, sent, "RECEIVE")
    received = order.act(receiver, "RECEIVE", transfer, quantity=1000)
    order.verify(receiver, "WAIT_CHECK", 1000, received, "CHECK")
    assert env.sql(f"SELECT COUNT(*) FROM mes_route_lot WHERE workorder_id={order.id} AND state='ISOLATED'") == "0"
    return order


def upstream_continues(env, users, judge):
    draft = lot_draft(env, users, 34, printing=True)
    order = open_draft(env, users, draft)
    print(f"Revision {order.serial} removing downstream print preserves active upstream production", flush=True)
    worker, qc = users.iron, users.inspect
    claimed = order.act(worker, "CLAIM", quantity=1000)
    working = order.verify(worker, "WORKING", 1000, claimed, "REPORT")
    original = order.view(worker)
    finishing = dict(draft["execution"], print=False)
    for key in ("printOperator", "printMethod", "printColorNote"):
        finishing.pop(key)
    change_id = proposal(order, users, {"execution": finishing})
    stale_approval = review(order, judge, change_id)
    made = order.act(worker, "REPORT", working, quantity=1000, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 1000, made, "CHECK")
    inspected = order.inspect(qc, waiting, 1000)
    passed = order.verify(qc, "PASS", 1000, inspected)
    view = order.view(qc)
    assert "RELEASE" not in passed["actions"]
    old_release = order.body(view, "RELEASE", passed, quantity=1000)
    order.reject(qc, old_release, 409)
    protected(order, lambda: decide(order, judge, stale_approval), 409)
    current = review(order, judge, change_id)
    result = decide(order, judge, current)
    assert result["state"] == "ACTIVE" and result["revision"] == original["revision"] + 1
    order.reject(qc, old_release, 409)
    changed = order.view(qc)
    assert not {"FORGEFLOW-N016", "FORGEFLOW-N017"} & {s["code"] for s in changed["steps"]}
    assert stage_id(changed, "FORGEFLOW-N005") == working["stageId"]
    live = lot(changed, "PASS", 1000, lot_id=passed["lotId"], action="RELEASE")
    released = order.act(qc, "RELEASE", live, quantity=1000)
    arrived = order.verify(users.pack, "HANDOVER", 1000, released, "RECEIVE")
    assert arrived["code"] == "FORGEFLOW-N020" and arrived["stageId"] != stage_id(original, "FORGEFLOW-N020")
    assert env.sql(f"SELECT COUNT(*) FROM mes_route_lot WHERE workorder_id={order.id} AND state='ISOLATED'") == "0"
    return order


def combined_revision(env, users, judge):
    draft = lot_draft(env, users, 35, plate=True, printing=True)
    order = open_draft(env, users, draft)
    spec = dict(draft["execution"], printOperator="模拟操作员2")
    assert spec["printOperator"] != draft["execution"]["printOperator"]
    for field, value, expected in (("platingRequirements", "改镀银色", "FORGEFLOW-N008"),
                                   ("productionInstructions", "更换制胚工艺", "FORGEFLOW-N005")):
        change_id = proposal(order, users, {"productionSheet": {field: value}, "execution": spec})
        pending = execution(order, judge)["pendingChange"]
        code = env.sql(f"SELECT workshop_code_snapshot FROM badge_order_stage WHERE workorder_id={order.id} "
                       f"AND seq_no={int(pending['firstSeq'])}")
        assert code == expected, (order.serial, field, expected, code)
        decide(order, judge, review(order, judge, change_id), action="reject")
    return order


def check_lot_revision(env):
    users = lot_users(env)
    judge = actor(env, "lrapp", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    first = change_quantity(env, users, judge)
    pending_transfer(env, users, judge, True)
    pending_transfer(env, users, judge, False)
    upstream_continues(env, users, judge)
    last = combined_revision(env, users, judge)
    return f"T19 {first.serial}–{last.serial} isolate, refuse outstanding transfers, retain unaffected lots"
