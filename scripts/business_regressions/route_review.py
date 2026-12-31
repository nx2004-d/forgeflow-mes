"""Regression checks on newly created synthetic orders in the dedicated forgeflow_test environment."""

import re

from .delivery import PACK, Order, operation, submit_once
from .intake import body_for, web_entry
from .lots import (ROOT, LotOrder, denied, issue, lot, lot_draft, open_draft, production_only,
                   stage_id, sum_state)
from .processing import (decide_sample, pending, processing_users, receive, release_sample,
                         sample_rows, send, stamp)
from .processing_edges import to_pack

STAMP, PLATE, COLOR, PRINT, PACK_STAGE = ("FORGEFLOW-N005", "FORGEFLOW-N009", "FORGEFLOW-N011", "FORGEFLOW-N017", "FORGEFLOW-N020")
ARRIVALS = "/mes/production-arrivals"


def _direct(env, users, index, coloring=False):
    base = lot_draft(env, users, index)
    draft = body_for(base["serialNo"], base["productionSheet"]["designNo"], users.sales, users.maker,
                     "Die-struck" if coloring else "Offset Print", "无", plate=False,
                     color=coloring, printing=not coloring)
    draft["productionSheet"]["quantity"] = 100
    data = web_entry(users.clerk.client, draft)
    spec = data["execution"]
    assert not spec["issues"] and spec["state"] == "ACTIVE" and spec["artworkId"]
    return LotOrder(env, data["workorderId"], draft["serialNo"], "无", 100)


def _once(order, who, body):
    result = order.submit(who, body)
    saved = order.state()
    assert order.request(who, body) == result and order.state() == saved
    return result


def mixed_restart(env, users, index, loss=0):
    order = open_draft(env, users, lot_draft(env, users, index, plate=True))
    initial = stamp(order, users, 1000)
    outside = send(order, users.inspect, users.plater, initial, 600, "合成电镀一厂")
    plated = order.inspect(users.plater, receive(order, users.plater, outside, 600), 600)
    passed = order.verify(users.plater, "PASS", 600, plated, "RELEASE")
    order.inspect(users.pack, to_pack(order, users.plater, users.pack, passed), 600 - loss, loss)
    if loss:
        defect = lot(order.view(users.pack), "DEFECT", loss, code=PACK_STAGE)
        order.dispose(users.pack, defect, "DISPUTE", "合成返工前包装损耗")
        dispute = issue(order.view(users.boss), defect, "JUDGE")
        order.act(users.boss, "JUDGE", defect, issueId=dispute["issueId"], mode="LOSS",
                  responsibleStageId=defect["stageId"], handlingStageId=defect["stageId"], reason="核实包装损耗")
    returning = 1000 - loss
    before = order.view(users.boss)
    early = lot(before, "PASS", 400, code=STAMP)
    late = lot(before, "PASS", 600 - loss, code=PACK_STAGE, action="RESTART")
    assert before["restartQuantity"] == returning and before["restartReason"]
    assert before["restartSources"] == [{"stageId": early["stageId"], "quantity": 400},
                                        {"stageId": late["stageId"], "quantity": 600 - loss}]
    assert before["restartTargetStageIds"] == [early["stageId"]]
    body = order.body(before, "RESTART", late, targetStageId=early["stageId"], reason="合成整单复检")
    for target in (late["stageId"], stage_id(before, PLATE)):
        order.reject(users.boss, dict(body, targetStageId=target), 409)
    order.reject(users.pack, body, 403, 409)
    assert order.view(users.boss)["version"] == before["version"]
    restarted = _once(order, users.boss, body)
    assert restarted["quantity"] == returning
    repair = order.verify(users.iron, "REPAIRING", returning, restarted, "REPAIR")
    assert repair["code"] == STAMP

    def downstream_blocked():
        assert env.sql(f"""SELECT COUNT(*) FROM badge_order_stage WHERE workorder_id={order.id}
            AND workshop_code_snapshot IN ('{PLATE}', '{PACK_STAGE}') AND stage_status='BLOCKED'
            AND handed_off_at IS NULL AND received_at IS NULL AND received_by IS NULL
            AND completed_at IS NULL AND completed_by IS NULL""") == "2"

    downstream_blocked()
    assert env.sql(f"""SELECT COUNT(*),SUM(quantity) FROM mes_route_merge
                        WHERE lot_id={int(repair['lotId'])}""") == f"2\t{returning}"
    repaired = order.act(users.iron, "REPAIR", repair, quantity=returning, reason="合成冲压返工完成")
    downstream_blocked()
    checked = order.inspect(users.inspect, order.verify(users.inspect, "WAIT_CHECK", returning, repaired), returning)
    good = order.verify(users.inspect, "PASS", returning, checked, "RELEASE")
    outside = send(order, users.inspect, users.plater, good, returning, "合成电镀一厂")
    passed = order.inspect(users.plater, receive(order, users.plater, outside, returning), returning)
    ready = order.verify(users.plater, "PASS", returning, passed)
    moved = order.act(users.plater, "RELEASE", ready, quantity=returning)
    waiting = order.verify(users.pack, "HANDOVER", returning, moved, "RECEIVE")
    assert env.sql(f"""SELECT stage_status FROM badge_order_stage WHERE stage_id={int(waiting['stageId'])}""") == "WAIT_RECEIVE"
    incoming = receive(order, users.pack, waiting, returning)
    order.inspect(users.pack, incoming, returning)
    after = order.view(users.boss)
    assert sum_state(after, "PASS", PACK_STAGE) == returning and after["totals"]["produced"] == 1000
    assert after["totals"]["loss"] == loss
    order.history("RESTART", "REPAIR")
    return {"serial": order.serial, "blocked": 2, "returned": returning, "replated": returning, "accepted": returning}


def _arrivals(order, actor, cursor):
    result = actor.client.call(f"{ARRIVALS}?after={int(cursor)}")["data"]
    production_only(result)
    return [row for row in result["arrivals"] if str(row["workorderId"]) == str(order.id)
            and int(row["eventId"]) > cursor and row["kind"] == "LOT_RECEIVE"]


def _queue(order, actor, expected):
    rows = actor.client.call(f"{ROOT}/lots")["data"]
    production_only(rows)
    ids = [row["workorderId"] for row in rows]
    assert len(ids) == len(set(ids))
    matches = [row for row in rows if row["workorderId"] == order.id]
    assert len(matches) == int(bool(expected))
    if matches:
        (exact,) = order.queue(actor)
        assert exact["totals"] == matches[0]["totals"]
        for row in (exact, matches[0]):
            visible = {x["lotId"] for x in row["lots"] if "RECEIVE" in x["actions"]}
            assert visible == {x["lotId"] for x in expected}


def _release_with_arrivals(order, users, printed):
    baseline = int(order.env.sql("SELECT COALESCE(MAX(event_id),0) FROM badge_order_flow_event"))
    cursor = int(users.pack.client.call(f"{ARRIVALS}?after={baseline}")["data"]["cursor"])
    _queue(order, users.pack, [])

    def move(quantity):
        moved = order.act(users.printer, "RELEASE", printed, quantity=quantity)
        return order.verify(users.pack, "HANDOVER", quantity, moved, "RECEIVE")

    def arrivals(expected):
        rows = _arrivals(order, users.pack, cursor)
        identities = [(int(r["lotId"]), int(r["stageId"]), int(r["attemptNo"]), r["stageCode"]) for r in rows]
        assert identities == [(r["lotId"], r["stageId"], r["attemptNo"], PACK_STAGE) for r in expected]
        assert _arrivals(order, users.pack, cursor) == rows
        assert not _arrivals(order, users.printer, cursor)
        _queue(order, users.pack, expected)

    whole = move(100)
    arrivals([whole])
    taken_back = order.act(users.printer, "WITHDRAW", whole, reason="分批重交")
    assert taken_back["lotId"] == printed["lotId"]
    arrivals([])
    first, second = move(60), move(40)
    arrivals([first, second])
    waiting = receive(order, users.pack, first, 60)
    order.inspect(users.pack, waiting, 60)
    arrivals([second])
    return receive(order, users.pack, second, 40)


def print_makeup(env, users, index):
    order = _direct(env, users, index)
    sent = order.act(users.printer, "SEND", quantity=100)
    outside = order.verify(users.printer, "OUTSIDE", 100, sent, "RECEIVE")
    checked = order.inspect(users.printer, receive(order, users.printer, outside, 100), 100)
    printed = order.verify(users.printer, "PASS", 100, checked, "RELEASE")
    waiting = _release_with_arrivals(order, users, printed)
    order.inspect(users.pack, waiting, 38, 2)
    defect = lot(order.view(users.pack), "DEFECT", 2, code=PACK_STAGE)
    order.dispose(users.pack, defect, "DISPUTE", "合成包装损耗复核")
    case = issue(order.view(users.boss), defect, "JUDGE")
    order.act(users.boss, "JUDGE", defect, issueId=case["issueId"], mode="LOSS", reason="核实包装损耗",
              responsibleStageId=defect["stageId"], handlingStageId=defect["stageId"])
    view = order.view(users.boss)
    ready = lot(view, "PASS", 60, code=PACK_STAGE, action="MAKEUP")
    assert view["totals"]["shortage"] == 2 and view["totals"]["qualified"] == 98
    assert view["makeupTargetStageIds"] == [stage_id(view, "FORGEFLOW-N016")]
    art = int(env.sql(f"SELECT artwork_id FROM mes_order_execution WHERE workorder_id={order.id}"))
    final = Order(env, order.id, int(order.serial), view["designNo"], art, 0, 0)
    path = f"{PACK}/{order.id}"
    early = final.one(users.pack, PACK)
    assert early["qualifiedQuantity"] == 98 and not early["canAddFinalPhoto"] and not early["canBox"]
    assert "还差 2 件" in early["reviewBlockedReason"]
    photo = final.photo(users.pack, "PACKAGING", early["version"])
    denied(order.state, lambda: users.pack.client.call(path + "/final-photo", "POST",
           dict(attemptNo=early["attemptNo"], version=early["version"], photoId=photo)), 409)
    request = order.body(view, "MAKEUP", ready, quantity=2, targetStageId=stage_id(view, "FORGEFLOW-N016"),
                         reason="按原工单补印两件")
    order.reject(users.pack, request, 403)
    order.reject(users.boss, dict(request, quantity=3), 409)
    for code in (PRINT, PACK_STAGE):
        order.reject(users.boss, dict(request, targetStageId=stage_id(view, code)), 409)
    extra = _once(order, users.boss, request)
    makeup = order.verify(users.printer, "MAKEUP", 2, extra, "SEND")
    dispatch = order.body(order.view(users.printer), "SEND", makeup, quantity=2)
    order.reject(users.printer, dict(dispatch, quantity=1), 409)
    order.reject(users.printer, dict(dispatch, printOperator="非原加工方"), 409)
    sent = _once(order, users.printer, dispatch)
    new = order.verify(users.printer, "OUTSIDE", 2, sent, "RECEIVE")
    assert new["supplier"] == outside["supplier"] and new["code"] == PRINT
    second = receive(order, users.printer, new, 2)
    order.reject(users.printer, order.body(order.view(users.printer), "RELEASE", second, quantity=2), 409)
    checked = order.inspect(users.printer, second, 2)
    passed = order.verify(users.printer, "PASS", 2, checked, "RELEASE")
    packing = to_pack(order, users.printer, users.pack, passed)
    assert not final.one(users.pack, PACK)["canAddFinalPhoto"]
    order.inspect(users.pack, packing, 2)
    summary = order.view(users.boss)["totals"]
    assert (summary["qualified"], summary["loss"], summary["produced"], summary["shortage"]) == (100, 2, 102, 0)
    complete = final.one(users.pack, PACK)
    assert complete["qualifiedQuantity"] == 100 and complete["canAddFinalPhoto"]
    photo = final.photo(users.pack, "PACKAGING", complete["version"])
    released = submit_once(order, users.pack, path + "/final-photo",
                           dict(attemptNo=complete["attemptNo"], version=complete["version"], photoId=photo))
    assert released["canBox"]
    packed = submit_once(order, users.pack, path + "/boxes",
                         dict(attemptNo=released["attemptNo"], version=released["version"], operationId=operation()))
    assert packed["boxedQuantity"] == 100 and not packed["canBox"]
    assert env.sql(f"SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id={order.id}") == "0"
    order.history("MAKEUP")
    return {"serial": order.serial, "short": 2, "reprinted": 2, "boxed": 100, "loss": 2,
            "arrivals": ["whole", "withdrawn", "split", "partially received"]}


def paused_sample(env, users, index):
    draft = lot_draft(env, users, index)
    draft["execution"].update(sample=True, sampleQuantity=5, confirmation="FINAL")
    order = open_draft(env, users, draft)
    qc = users.inspect
    claim = order.act(users.iron, "CLAIM", quantity=5)
    working = order.verify(users.iron, "WORKING", 5, claim, "REPORT")
    made = order.act(users.iron, "REPORT", working, quantity=5, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 5, made, "CHECK")
    checked = order.inspect(qc, waiting, 3)
    first = order.verify(qc, "PASS", 3, checked, "PAUSE")
    order.act(qc, "PAUSE", first, reason="合成样品暂停核对")
    rest = lot(order.view(qc), "WAIT_CHECK", 2, action="CHECK")
    order.inspect(qc, rest, 2)
    held = order.view(qc)
    assert held["samplePauseReason"] and held["flowStatus"] == "ACTIVE"
    paused = lot(held, "PASS", 3, action="RESUME")
    assert paused["pausedAt"] and paused["pauseReason"] == "合成样品暂停核对"
    assert not sample_rows(order, users.sales) and not sample_rows(order, users.clerk)
    resume = order.body(held, "RESUME", paused, reason="实物核对完成")
    order.reject(users.iron, resume, 403, 409)
    _once(order, qc, resume)
    point = pending(order, users, STAMP, final=True)
    assert len(point["photos"]) == 2
    assert env.sql(f"""SELECT COUNT(*),SUM(qualified_quantity) FROM mes_sample_evidence
                        WHERE checkpoint_id={int(point['id'])}""") == "2\t5"
    decide_sample(order, users, point, "客户要求调整样品", target=first["stageId"])
    stamp(order, users, 5)
    new = pending(order, users, STAMP, final=True, round_no=2)
    confirmed = decide_sample(order, users, new, "核对新样并确认")
    bulk = release_sample(order, users, confirmed)
    assert "CLAIM" in bulk.view(users.iron)["actions"]
    return {"serial": order.serial, "paused": 3, "inspectedDuringPause": 2, "rechecked": 5, "phase": "BULK"}


def direct_correction(env, users, index):
    order = _direct(env, users, index, coloring=True)
    assigned = order.act(users.lead, "ASSIGN", ownerId=users.painter.id, reason="合成首站派单")
    incoming = order.verify(users.painter, "HANDOVER", 100, assigned, "RECEIVE")
    assert incoming["code"] == COLOR and incoming.get("parentId") is None
    _queue(order, users.painter, [incoming])
    _queue(order, users.relief, [])
    order.act(users.painter, "RECEIVE", incoming, quantity=90)
    for actual in (90, 95, 80):
        view = order.view(users.painter)
        difference = lot(view, "DIFFERENCE", action="CORRECT")
        discrepancy = issue(view, difference, "CORRECT")
        assert discrepancy["firstReceipt"] and discrepancy["correctionMax"] == 100
        assert discrepancy["receivedQuantity"] + difference["quantity"] == 100
        body = order.body(view, "CORRECT", difference, issueId=discrepancy["issueId"],
                          quantity=actual, reason="实收误录复核")
        order.reject(users.painter, dict(body, quantity=101), 409)
        order.reject(users.relief, body, 403, 409)
        _once(order, users.painter, body)
        pending_view = order.view(users.boss)
        request = issue(pending_view, difference, "APPROVE")
        assert request["quantity"] == actual
        approve = order.body(pending_view, "APPROVE", difference, issueId=request["issueId"], reason="核对实物后批准")
        order.reject(users.painter, approve, 403)
        order.reject(users.painter, order.body(pending_view, "SUPPLY", difference,
                     quantity=difference["quantity"], issueId=discrepancy["issueId"]), 409)
        result = _once(order, users.boss, approve)
        assert result["firstReceipt"] and result["requestedQuantity"] == actual
        assert (result["receivedQuantity"], result["differenceQuantity"]) == (actual, 100 - actual)
        after = order.view(users.boss)
        assert sum_state(after, "WORKING") == actual and sum_state(after, "DIFFERENCE") == 100 - actual
        assert sum_state(after, "PASS") == 0 and [r["kind"] for r in after["issues"]] == ["DIFFERENCE"]
    view = order.view(users.painter)
    missing = lot(view, "DIFFERENCE", 20, action="SUPPLY")
    body = order.body(view, "SUPPLY", missing, issueId=issue(view, missing, "SUPPLY")["issueId"], quantity=20)
    _once(order, users.painter, body)
    restored = order.view(users.painter)
    assert not restored["issues"] and sum_state(restored, "WORKING") == restored["required"] == 100
    task = max((r for r in restored["lots"] if "REPORT" in r["actions"]), key=lambda r: r["quantity"])
    order.act(users.painter, "REPORT", task, quantity=60, final=False)
    view = order.view(users.painter)
    remaining = next(r for r in view["lots"] if "CORRECT" in r["actions"])
    assert remaining["correctionMin"] == 60 and remaining["correctionMax"] == 100
    order.reject(users.painter, order.body(view, "CORRECT", remaining, quantity=59, reason="不得下调已报工件数"), 409)
    return {"serial": order.serial, "corrected": [90, 95, 80], "supplied": 20, "target": 100, "protected": 60}


def run(env, users=None, first_index=91):
    if not __debug__ or not re.fullmatch("[a-f0-9]{10}", env.run_id) or env.sql("SELECT DATABASE()") != "forgeflow_test":
        raise RuntimeError("Only for an isolated TestEnvironment with assertions enabled")
    if not 1 <= first_index <= 95:
        raise ValueError("Reserve five distinct lot fixture numbers")
    users = users or processing_users(env)
    results = {}
    for offset, (label, check) in enumerate((("F1", mixed_restart), ("F3/S03", print_makeup),
                                              ("F2", paused_sample), ("F4/F6", direct_correction))):
        print("Checking synthetic route", label, flush=True)
        results[label] = check(env, users, first_index + offset)
    print("Checking synthetic route F1 with a prior loss", flush=True)
    results["F1-with-loss"] = mixed_restart(env, users, first_index + 4, loss=1)
    return results
