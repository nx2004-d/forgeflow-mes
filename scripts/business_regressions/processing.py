"""T21–T27 through the isolated MES API, starting from newly opened synthetic orders."""

from dataclasses import replace
from types import SimpleNamespace

from .delivery import operation, operator, read_photo, submit_once
from .intake import actor
from .lot_revision import decide, proposal, review
from .lots import (
    denied, lot, lot_draft, lot_users, open_draft, rejection, stage_id,
)


SAMPLES = "/mes/samples"
PLATE, COLOR, COLOR_QC, PRINT = ("FORGEFLOW-N009", "FORGEFLOW-N011", "FORGEFLOW-N026", "FORGEFLOW-N017")


def processing_users(env):
    if not hasattr(env, "_processing_users"):
        base = lot_users(env)
        env._processing_users = SimpleNamespace(
            **vars(base),
            plater=operator(env, "ppqc", "mes:route:inspect", workshop="009"),
            legacy=operator(env, "ppold", "mes:plating:work", workshop="009"),
            lead=operator(env, "pcld", "mes:coloring:assign", workshop="011"),
            painter=operator(env, "pcday", "mes:coloring:work", workshop="011"),
            relief=operator(env, "pceve", "mes:coloring:work", workshop="011"),
            color_qc=operator(env, "pcol", "mes:route:inspect", workshop="026"),
            printer=operator(env, "pprt", "mes:route:inspect", workshop="017"),
        )
    return env._processing_users


def stamp(order, users, quantity):
    """The same real production path is used for initial samples, revisions and bulk."""
    who, qc = users.iron, users.inspect
    view = order.view(who)
    assert "CLAIM" in view["actions"] and view["code"] == "FORGEFLOW-N005"
    if order.sample:
        order.reject(who, order.body(view, "CLAIM", quantity=order.quantity), 409)
    claimed = order.act(who, "CLAIM", quantity=quantity)
    working = order.verify(who, "WORKING", quantity, claimed, "REPORT")
    made = order.act(who, "REPORT", working, quantity=quantity, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", quantity, made, "CHECK")
    inspected = order.inspect(qc, waiting, quantity)
    return order.verify(qc, "PASS", quantity, inspected)


def balances(order, users, code, **expected):
    """Counts are current physical balances. Rework and external receipts never increase output."""
    view = order.view(users.boss)
    observed = {}
    for batch in view["lots"]:
        assert batch["code"] == code and batch["quantity"] > 0
        state = batch["state"]
        observed[state] = observed.get(state, 0) + batch["quantity"]
    assert observed == expected, (order.serial, expected, observed)
    assert view["totals"]["produced"] == sum(expected.values()), view["totals"]


def receive(order, who, outside, quantity):
    received = order.act(who, "RECEIVE", outside, quantity=quantity)
    return order.verify(who, "WAIT_CHECK", quantity, received, "CHECK")


def send(order, source, receiver, batch, quantity, destination):
    request = order.body(order.view(source), "RELEASE", batch, quantity=quantity)
    sent = order.submit(source, request)
    assert order.request(source, request) == sent
    outside = order.verify(receiver, "OUTSIDE", quantity, sent, "RECEIVE")
    assert outside["supplier"] == destination and outside["parentId"] == batch["lotId"]
    return outside


def disposition(order, who, defect, mode, **extra):
    return order.body(order.view(who), "DISPOSE", defect, mode=mode, reason="合成不良分类",
                      responsibleStageId=defect["stageId"], handlingStageId=defect["stageId"], **extra)


def reject_missing_evidence(order, who, batch, rejected):
    quantity = batch["quantity"]
    missing = order.body(order.view(who), "CHECK", batch, quantity=quantity,
                         passed=quantity-rejected, rejected=rejected, reason="合成不良缺照")
    order.reject(who, missing, 400)


def legacy_plating(order, users, outside, mobile_enabled):
    """Check each configured deployment. The caller owns the switch, process and test project."""
    worker = users.legacy
    before = order.state()
    legacy = worker.client.call(f"/mes/plating/tasks?search={order.serial}")["data"]
    assert all(not section["rows"] for section in legacy["sections"])
    denied(order.state, lambda: worker.client.call(order.path), 403, 404)
    path = "/mes/plating/mobile"
    try:
        tasks = worker.client.call(f"{path}/tasks?search={order.serial}")["data"]
    except AssertionError as error:
        rejection(error, (404,))
        enabled = False
    else:
        enabled = True
        assert tasks["total"] == 0 and not tasks["rows"]
        denied(order.state, lambda: worker.client.call(f"{path}/orders/{order.id}"), 403, 404)
        legacy_body = {
            "operationId": operation(), "workorderId": order.id, "stageId": outside["stageId"],
            "stageVersion": order.view(users.plater)["version"], "attemptNo": outside["attemptNo"],
            "quantity": 1, "sourceBatch": outside["batchNo"], "decision": "ACCEPT",
        }
        denied(order.state, lambda: worker.client.call(path + "/intake", "POST", legacy_body), 403, 404, 409)
    if mobile_enabled is not None:
        assert enabled == mobile_enabled, f"Unexpected legacy mobile configuration: enabled={enabled}"
    assert before == order.state()
    return enabled


def check_plating(env, mobile_enabled=None):
    """T21/T22. Retest all rejected plating even if good count exceeds the order."""
    u = processing_users(env)
    draft = lot_draft(env, u, 22 if mobile_enabled else 21, quantity=580, plate=True)
    vendor = draft["execution"]["platingFactory"]
    order = open_draft(env, u, draft)
    print(f"Processing {order.serial} plate 350 + 250, return all defects to original supplier", flush=True)
    passed = stamp(order, u, 600)
    source, qc = u.inspect, u.plater
    request = order.body(order.view(source), "RELEASE", passed, quantity=350)
    for key in ("supplier", "platingFactory"):
        order.reject(source, dict(request, **{key: "合成电镀乙厂"}), 400, 409)
    order.reject(qc, request, 403, 409)
    first = send(order, source, qc, passed, 350, vendor)
    second = send(order, source, qc, passed, 250, vendor)
    assert first["lotId"] != second["lotId"]
    balances(order, u, PLATE, OUTSIDE=600)
    enabled = legacy_plating(order, u, first, mobile_enabled)
    wrong = order.body(order.view(qc), "RECEIVE", first, quantity=200)
    order.reject(source, wrong, 403, 409)
    order.reject(u.printer, wrong, 403, 404)
    early = receive(order, qc, first, 200)
    balances(order, u, PLATE, OUTSIDE=400, WAIT_CHECK=200)
    order.inspect(qc, early, 200)
    balances(order, u, PLATE, OUTSIDE=400, PASS=200)
    order.inspect(qc, receive(order, qc, first, 150), 150)
    late = receive(order, qc, second, 250)
    balances(order, u, PLATE, WAIT_CHECK=250, PASS=350)
    reject_missing_evidence(order, qc, late, 10)
    order.inspect(qc, late, 240, 10, reason="合成电镀色差")
    balances(order, u, PLATE, PASS=590, DEFECT=10)
    defect = lot(order.view(qc), "DEFECT", 10, code=PLATE)
    for mode in ("LOSS", "REPAIR"):
        order.reject(qc, disposition(order, qc, defect, mode), 400, 409)
    order.reject(qc, disposition(order, qc, defect, "RETURN", supplier="合成电镀乙厂"), 400, 409)
    sent = order.dispose(qc, defect, "RETURN", "全部退回开单指定厂返镀")
    back = order.verify(qc, "OUTSIDE", 10, sent, "RECEIVE")
    assert back["supplier"] == vendor and back["roundNo"] > defect["roundNo"]
    balances(order, u, PLATE, PASS=590, OUTSIDE=10)
    retest = receive(order, qc, back, 10)
    order.inspect(qc, retest, 10)
    balances(order, u, PLATE, PASS=600)
    check_rounds(order, PLATE, qc, ["1\t600\t10", "2\t10\t0"])
    assert order.env.sql(f"""
        SELECT COUNT(*),COUNT(DISTINCT supplier),SUM(initial_qty) FROM mes_route_lot
        WHERE workorder_id={order.id} AND state='OUTSIDE' AND round_no=1 AND actor={source.id}
    """) == "2\t1\t600"
    return f"T21/T22 {order.serial} mobile-enabled={enabled}"


def check_rounds(order, code, inspector, expected):
    assert code in (PLATE, PRINT)
    rows = order.env.sql(f"""
        SELECT q.round_no,SUM(q.quantity),SUM(q.rejected) FROM mes_quality_check q
        JOIN badge_order_stage s ON s.stage_id=q.stage_id
        WHERE s.workorder_id={order.id} AND s.workshop_code_snapshot='{code}' AND q.actor={inspector.id}
          AND q.origin='LOT' AND q.mode='SPECIAL'
        GROUP BY q.round_no ORDER BY q.round_no
    """)
    assert rows.splitlines() == expected, rows


def paint(order, painter, incoming):
    qty = incoming["quantity"]
    received = order.act(painter, "RECEIVE", incoming, quantity=qty)
    working = order.verify(painter, "WORKING", qty, received, "REPORT")
    assert working["code"] == COLOR and working["ownerId"] == painter.id
    return working


def color_finish(order, users, painter, working):
    qty = working["quantity"]
    produced = order.act(painter, "REPORT", working, quantity=qty, final=True)
    qc = users.color_qc
    waiting = order.verify(qc, "WAIT_CHECK", qty, produced, "CHECK")
    assert waiting["code"] == COLOR_QC
    if order.sample:
        order.reject(qc, order.body(order.view(qc), "CHECK", waiting, quantity=qty, passed=qty, rejected=0), 400)
    else:
        reject_missing_evidence(order, qc, waiting, 1)
    checked = order.inspect(qc, waiting, qty)
    return order.verify(qc, "PASS", qty, checked)


def check_coloring(env, users):
    """T23. Split handoffs remain assigned to one person, including an authorized shift change."""
    order = open_draft(env, users, lot_draft(env, users, 23, quantity=10, color=True))
    print(f"Processing {order.serial} one color assignee, shift change after completion", flush=True)
    lead, worker, relief = users.lead, users.painter, users.relief
    passed = stamp(order, users, 10)
    first = order.act(users.inspect, "RELEASE", passed, quantity=6)
    second = order.act(users.inspect, "RELEASE", passed, quantity=4)
    view = order.view(lead)
    assert {worker.id, relief.id} <= {person["userId"] for person in view["colorUsers"]}
    incoming = lot(view, "HANDOVER", 6, lot_id=first["lotId"], action="ASSIGN")
    rest = lot(view, "HANDOVER", 4, lot_id=second["lotId"], action="ASSIGN")
    assign = order.body(view, "ASSIGN", incoming, ownerId=worker.id, reason="指定一名上色人员")
    order.reject(worker, assign, 403, 404)
    order.reject(lead, dict(assign, ownerId=users.inspect.id), 403, 409)
    order.submit(lead, assign)
    current = order.view(lead)
    assert {row["ownerId"] for row in current["lots"] if row["code"] == COLOR} == {worker.id}
    split = order.body(current, "ASSIGN", rest, ownerId=relief.id, quantity=4, reason="尝试拆给第二人")
    order.reject(lead, split, 400, 409)
    order.reject(relief, order.body(current, "RECEIVE", rest, quantity=4), 403, 409)
    order.act(worker, "PAUSE", incoming, reason="待复核上色要求")
    blocked = order.body(order.view(lead), "ASSIGN", rest, ownerId=relief.id, reason="换班前仍有暂停批次")
    order.reject(lead, blocked, 409)
    order.act(worker, "RESUME", incoming, reason="复核完成")
    working = paint(order, worker, incoming)
    change = order.body(order.view(lead), "ASSIGN", rest, ownerId=relief.id, reason="尚有在制件不能同时换班")
    order.reject(lead, change, 409)
    color_finish(order, users, worker, working)
    change = order.body(order.view(lead), "ASSIGN", rest, ownerId=relief.id, reason="交接剩余整单任务")
    order.reject(lead, dict(change, reason=""), 400, 409)
    order.submit(lead, change)
    assigned = order.view(relief)
    assert lot(assigned, "HANDOVER", 4, action="RECEIVE")["ownerId"] == relief.id
    order.reject(worker, order.body(assigned, "RECEIVE", rest, quantity=4), 403, 409)
    end = paint(order, relief, rest)
    order.reject(worker, order.body(order.view(relief), "REPORT", end, quantity=4, final=True), 403, 409)
    color_finish(order, users, relief, end)
    balances(order, users, COLOR_QC, PASS=10)
    assignments = order.history("ASSIGN", "ASSIGN")
    assert [(m[1], m[2]["ownerId"]) for m in assignments] == [(lead.id, worker.id), (lead.id, relief.id)]
    assert assignments[1][2]["reason"] == change["reason"]
    return order


def check_sample_revision(env, users):
    """T24. A single serial, two rounds of five, old proof preserved and bulk reusing the mould."""
    draft = lot_draft(env, users, 24, quantity=1000)
    draft["execution"].update(sample=True, sampleQuantity=5, confirmation="FINAL")
    order = open_draft(env, users, draft)
    print(f"Processing {order.serial} sample revision 5 + 5, bulk 1000", flush=True)
    old_pass = stamp(order, users, 5)
    point = pending(order, users, "FORGEFLOW-N005", final=True)
    release = f"{SAMPLES}/{point['id']}/release"
    body = dict(operationId=operation(), expectedVersion=point["version"])
    denied(order.state, lambda: users.clerk.client.call(release, "POST", body), 409)
    first = decide_sample(order, users, point, "客户要求修正冲压边缘", target=old_pass["stageId"])
    revised = order.view(users.iron)
    assert revised["sampleRound"] == 2 and not revised["lots"] and revised["totals"]["qualified"] == 0
    assert revised["attemptNo"] > old_pass["attemptNo"] and first["targetStageId"] == old_pass["stageId"]
    order.reject(users.inspect, order.body(revised, "RELEASE", old_pass, quantity=5), 409)
    stamp(order, users, 5)
    next_point = pending(order, users, "FORGEFLOW-N005", final=True, round_no=2)
    assert next_point["id"] != point["id"] and next_point["photos"] != point["photos"]
    confirmed = decide_sample(order, users, next_point, "客户已确认第二轮样品")
    order = release_sample(order, users, confirmed)
    stamp(order, users, 1000)
    totals = order.view(users.boss)["totals"]
    assert totals["produced"] == totals["qualified"] == 1000
    records = sorted(sample_rows(order, users.clerk), key=lambda row: row["sampleRound"])
    assert [(p["status"], p["sampleRound"], p["feedback"]) for p in records] == [
        ("REJECTED", 1, first["feedback"]), ("RELEASED", 2, confirmed["feedback"])]
    for item in records:
        read_photo(users.clerk, item["photos"][0]["contentUrl"])
    assert env.sql(f"""
        SELECT c.sample_round,c.status,c.decided_by,c.released_by,e.qualified_quantity,e.inspected_by
        FROM mes_sample_checkpoint c JOIN mes_sample_evidence e ON e.checkpoint_id=c.id
        WHERE c.workorder_id={order.id} AND c.decided_at IS NOT NULL ORDER BY c.sample_round
    """).splitlines() == [
        f"1\tREJECTED\t{users.sales.id}\tNULL\t5\t{users.inspect.id}",
        f"2\tRELEASED\t{users.sales.id}\t{users.clerk.id}\t5\t{users.inspect.id}"]
    return order


def check_sample_print(env, users, staged, *, index=None):
    """T25/T26. Color confirmation alone never opens bulk when printing is specified."""
    mode = "STAGED" if staged else "FINAL"
    if index is None:
        index = 25 if staged else 26
    draft = lot_draft(env, users, index, quantity=1000, color=True, printing=True)
    draft["execution"].update(sample=True, sampleQuantity=5, confirmation=mode)
    order = open_draft(env, users, draft)
    print(f"Processing {order.serial} sample color and print confirmation {mode}", flush=True)
    blank = stamp(order, users, 5)
    assert not sample_rows(order, users.sales)
    incoming = order.act(users.inspect, "RELEASE", blank, quantity=5)
    handover = order.verify(users.lead, "HANDOVER", 5, incoming)
    order.act(users.lead, "ASSIGN", handover, ownerId=users.painter.id, reason="样品指定上色人员")
    working = paint(order, users.painter, handover)
    colored = color_finish(order, users, users.painter, working)
    if staged:
        point = pending(order, users, COLOR_QC, final=False)
        order.reject(users.color_qc, order.body(order.view(users.color_qc), "RELEASE", colored, quantity=5), 409)
        accepted = decide_sample(order, users, point, "客户只确认上色部分")
        order = release_sample(order, users, accepted)
        # The released lot remains at color QC until it is physically sent to the printer.
        qc = users.color_qc
        released = order.view(qc)
        assert next(s for s in released["steps"] if s["code"] == COLOR_QC)["status"] == "DONE"
        for action in ("PAUSE", "RESUME"):
            before = order.view(qc)
            batch = lot(before, "PASS", 5, lot_id=colored["lotId"], action=action)
            if action == "RESUME":
                assert batch["pauseReason"] == "送印前复核"
                order.reject(qc, order.body(before, "RELEASE", batch, quantity=5), 409)
            body = order.body(before, action, batch, reason="送印前复核" if action == "PAUSE" else "送印复核完成")
            result = order.submit(qc, body)
            saved = order.state()
            assert order.request(qc, body) == result and order.state() == saved
            after = order.view(qc)
            assert after["stageId"] == released["stageId"] and after["steps"] == released["steps"]
            assert after["version"] == result["version"]
            (existing,) = sample_rows(order, users.sales)
            assert existing["id"] == point["id"] and existing["status"] == "RELEASED"
            assert existing["photos"] == point["photos"]
        lot(after, "PASS", 5, lot_id=colored["lotId"], action="RELEASE")
    else:
        assert not sample_rows(order, users.sales)
    no_bulk(order, users)
    outside = send(order, users.color_qc, users.printer, colored, 5, draft["execution"]["printOperator"])
    assert outside["code"] == PRINT
    waiting = receive(order, users.printer, outside, 5)
    no_bulk(order, users)
    without_proof = order.body(order.view(users.printer), "CHECK", waiting, quantity=5, passed=5, rejected=0)
    order.reject(users.printer, without_proof, 400)
    order.inspect(users.printer, waiting, 5)
    last = pending(order, users, PRINT, final=True)
    body = dict(operationId=operation(), expectedVersion=last["version"])
    denied(order.state, lambda: users.clerk.client.call(f"{SAMPLES}/{last['id']}/release", "POST", body), 409)
    if staged:
        denied(order.state, lambda: users.clerk.client.call(f"{SAMPLES}/{point['id']}/release", "POST", body), 409)
    accepted = decide_sample(order, users, last, "客户已核实印刷样品")
    order = release_sample(order, users, accepted)
    records = sample_rows(order, users.sales)
    assert {row["stageCode"] for row in records} == ({COLOR_QC, PRINT} if staged else {PRINT})
    assert len(records) == (2 if staged else 1) and all(row["status"] == "RELEASED" for row in records)
    bulk = order.view(users.iron)
    assert stage_id(bulk, PRINT) and stage_id(bulk, COLOR)
    # Sample assignments must not grant access to a new bulk attempt.
    if index == 25:
        blank = stamp(order, users, 1000)
        incoming = order.act(users.inspect, "RELEASE", blank, quantity=1000)
        handover = order.verify(users.lead, "HANDOVER", 1000, incoming)
        order.reject(users.painter, order.body(order.view(users.lead), "RECEIVE", handover, quantity=1000), 403, 404, 409)
        order.act(users.lead, "ASSIGN", handover, ownerId=users.relief.id, reason="大货重新派工")
        paint(order, users.relief, handover)
    return order


def sample_rows(order, actor):
    rows = actor.client.call(f"{SAMPLES}?search={order.serial}")["data"]
    assert all(row["workorderId"] == order.id and row["serialNo"] == order.serial for row in rows)
    return rows


def pending(order, users, stage, *, final, round_no=1, retained=""):
    points = sample_rows(order, users.sales)
    (point,) = [row for row in points if row["status"] == "PENDING"]
    assert point["stageCode"] == stage and point["sampleRound"] == round_no
    assert point["sampleQuantity"] == order.sample == 5 and point["finalStage"] is final
    assert point["canDecide"] and not point["canRelease"]
    assert point["photos"]
    for photo in point["photos"]:
        assert photo["contentUrl"] == f"{SAMPLES}/{point['id']}/photos/{photo['photoId']}"
        read_photo(users.sales, photo["contentUrl"])
        read_photo(users.clerk, photo["contentUrl"])
        denied(order.state, lambda: users.iron.client.call(photo["contentUrl"]), 403, 404)
    no_bulk(order, users, retained)
    return point


def bulk_balances(order):
    return order.env.sql(f"""
        SELECT l.lot_id,l.parent_id,l.stage_id,l.attempt_no,l.state,l.quantity,l.owner_id,l.actor,l.check_id,
               s.stage_status,s.attempt_no,s.received_by,s.received_at
        FROM mes_route_lot l JOIN badge_order_stage s ON l.stage_id=s.stage_id
        WHERE l.workorder_id={order.id} AND l.phase='BULK' ORDER BY l.lot_id
    """)


def no_bulk(order, users, retained=""):
    """Use the current revision and the actual stamping stage, including branches held for confirmation."""
    view = order.view(users.iron)
    (start,) = [step for step in view["steps"] if step["code"] == "FORGEFLOW-N005"]
    attempt = order.body(view, "CLAIM", quantity=order.quantity)
    attempt.update(stageId=start["stageId"], attemptNo=start["attemptNo"])
    order.reject(users.iron, attempt, 403, 409)
    assert bulk_balances(order) == retained, "Sample processing created or changed bulk lots"


def decide_sample(order, users, point, feedback, target=None):
    path = f"{SAMPLES}/{point['id']}/decision"
    body = dict(operationId=operation(), expectedVersion=point["version"], approved=target is None, feedback=feedback)
    if target:
        assert target in {row["stageId"] for row in point["targets"]}
        body["targetStageId"] = target
    denied(order.state, lambda: users.clerk.client.call(path, "POST", body), 403)
    denied(order.state, lambda: users.sales.client.call(path, "POST", dict(body, feedback="")), 400)
    result = submit_once(order, users.sales, path, body)
    assert result["version"] == point["version"] + 1 and result["phase"] == "SAMPLE"
    (record,) = [row for row in sample_rows(order, users.clerk) if row["id"] == point["id"]]
    assert record["status"] == ("REJECTED" if target else "CONFIRMED") and record["feedback"] == feedback
    assert record["canRelease"] is (target is None)
    return record


def release_sample(order, users, point, *, retained=""):
    path = f"{SAMPLES}/{point['id']}/release"
    body = dict(operationId=operation(), expectedVersion=point["version"])
    denied(order.state, lambda: users.sales.client.call(path, "POST", body), 403)
    no_bulk(order, users, retained)
    result = submit_once(order, users.clerk, path, body)
    assert result["version"] == point["version"] + 1
    assert result["phase"] == ("BULK" if point["finalStage"] else "SAMPLE")
    duplicate = dict(operationId=operation(), expectedVersion=result["version"])
    denied(order.state, lambda: users.clerk.client.call(path, "POST", duplicate), 409)
    if point["finalStage"]:
        order = replace(order, sample=0)
        view = order.view(users.iron)
        assert view["code"] == "FORGEFLOW-N005"
        assert bulk_balances(order) == retained
        if retained:
            assert "CLAIM" not in view["actions"]
        else:
            assert "CLAIM" in view["actions"] and not view["lots"]
            assert view["totals"]["produced"] == view["totals"]["qualified"] == 0
        assert order.env.sql(f"""
            SELECT COUNT(*),COUNT(DISTINCT photo_id) FROM mes_mould_report
            WHERE workorder_id={order.id} AND action_name='MADE'
        """) == "1\t1"
    return order


def check_printing(env, users, enough):
    """T25–T27. The print operator is a supplier name. In-house users send and inspect each lot."""
    draft = lot_draft(env, users, 27 if enough else 28, quantity=580 if enough else 600, printing=True)
    vendor = draft["execution"]["printOperator"]
    order = open_draft(env, users, draft)
    print(f"Processing {order.serial} print 600 ordered {order.quantity}, 10 rejected", flush=True)
    assert not sample_rows(order, users.sales)
    source, qc = users.inspect, users.printer
    passed = stamp(order, users, 600)
    first_send = order.body(order.view(source), "RELEASE", passed, quantity=340)
    for key in ("supplier", "printOperator"):
        order.reject(source, dict(first_send, **{key: "模拟操作员2"}), 400, 409)
    first = send(order, source, qc, passed, 340, vendor)
    second = send(order, source, qc, passed, 260, vendor)
    assert first["code"] == second["code"] == PRINT and first["lotId"] != second["lotId"]
    balances(order, users, PRINT, OUTSIDE=600)
    early = receive(order, qc, first, 200)
    check = order.body(order.view(qc), "CHECK", early, quantity=200, passed=200, rejected=0)
    order.reject(source, check, 403, 404)
    order.reject(qc, check, 400)
    proof = order.photo(qc, early, replay=True)
    approved = order.submit(qc, dict(check, photoId=proof))
    good = order.verify(qc, "PASS", 200, approved)
    following = receive(order, qc, first, 140)
    order.reject(qc, order.body(order.view(qc), "CHECK", following, quantity=140, passed=140, rejected=0,
                                photoId=proof), 400, 409)
    order.inspect(qc, following, 140)
    late = receive(order, qc, second, 260)
    reject_missing_evidence(order, qc, late, 10)
    order.inspect(qc, late, 250, 10, reason="印刷合成偏位")
    balances(order, users, PRINT, PASS=590, DEFECT=10)
    defect = lot(order.view(qc), "DEFECT", 10, code=PRINT)
    loss = disposition(order, qc, defect, "LOSS")
    if enough:
        order.submit(qc, loss)
        balances(order, users, PRINT, PASS=590, LOSS=10)
        check_rounds(order, PRINT, qc, ["1\t600\t10"])
    else:
        order.reject(qc, loss, 409)
        order.reject(qc, disposition(order, qc, defect, "RETURN", printOperator="模拟操作员2"), 400, 409)
        receipt = order.dispose(qc, defect, "RETURN", "数量不足，退回原印刷人")
        returned = order.verify(qc, "OUTSIDE", 10, receipt, "RECEIVE")
        assert returned["supplier"] == vendor and returned["roundNo"] > defect["roundNo"]
        first_back = receive(order, qc, returned, 4)
        order.reject(qc, order.body(order.view(qc), "CHECK", first_back, quantity=10, passed=10, rejected=0,
                                    photoId=order.photo(qc, first_back)), 409)
        order.inspect(qc, first_back, 4)
        balances(order, users, PRINT, PASS=594, OUTSIDE=6)
        order.reject(qc, order.body(order.view(qc), "RELEASE", good, quantity=200), 409)
        check_rounds(order, PRINT, qc, ["1\t600\t10", "2\t4\t0"])
        order.inspect(qc, receive(order, qc, returned, 6), 6)
        balances(order, users, PRINT, PASS=600)
        check_rounds(order, PRINT, qc, ["1\t600\t10", "2\t10\t0"])
    assert not sample_rows(order, users.clerk)
    assert env.sql(f"""
        SELECT COUNT(*),COUNT(DISTINCT l.supplier),SUM(l.initial_qty),
               MIN(l.supplier=JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.printOperator'))),
               MIN(l.actor={source.id}),MIN(JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.printMethod'))='丝印')
        FROM mes_route_lot l JOIN mes_order_execution e USING(workorder_id)
        WHERE l.workorder_id={order.id} AND l.state='OUTSIDE' AND l.round_no=1
    """) == "2\t1\t600\t1\t1\t1"
    assert env.sql(f"""
        SELECT COUNT(*),COUNT(p.photo_id),COUNT(DISTINCT p.photo_id),MIN(q.actor={qc.id})
        FROM mes_quality_check q JOIN badge_order_stage s ON s.stage_id=q.stage_id
        LEFT JOIN mes_route_photo p ON p.used_by=q.operation_id AND p.actor=q.actor AND p.stage_id=q.stage_id
        WHERE s.workorder_id={order.id} AND s.workshop_code_snapshot='FORGEFLOW-N017'
    """) == ("3\t3\t3\t1" if enough else "5\t5\t5\t1")
    return order


def check_sample_resume(env, users=None):
    """A print-only revision must resume existing bulk stock without starting a second blank order."""
    users = users or processing_users(env)
    order = check_sample_print(env, users, True, index=29)
    judge = actor(env, "prrev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    print(f"Processing {order.serial} revise print sample, preserve 400 checked and 600 in progress", flush=True)
    worker, inspector, printer = users.iron, users.inspect, users.printer
    claimed = order.act(worker, "CLAIM", quantity=1000)
    working = order.verify(worker, "WORKING", 1000, claimed)
    made = order.act(worker, "REPORT", working, quantity=400, final=False)
    first = order.inspect(inspector, order.verify(inspector, "WAIT_CHECK", 400, made), 400)
    before = order.view(worker)
    remaining = lot(before, "WORKING", 600, lot_id=working["lotId"])
    assert before["totals"]["produced"] == 400
    stale = order.body(before, "REPORT", remaining, quantity=600, final=True)
    saved = bulk_balances(order)
    assert saved
    spec = lot_draft(env, users, 29, color=True, printing=True)["execution"]
    spec.update(sample=True, sampleQuantity=5, confirmation="STAGED", printOperator="模拟操作员2")
    change_id = proposal(order, users, {"execution": spec})
    change = review(order, judge, change_id)
    approved = decide(order, judge, dict(change, reason="保留在制冲压批，只重做印刷样品"))
    assert approved["phase"] == "SAMPLE" and approved["revision"] == before["revision"] + 1
    sample = replace(order, sample=5)
    revised = sample.view(printer)
    assert revised["code"] == "FORGEFLOW-N016" and revised["sampleRound"] == 2 and "SEND" in revised["actions"]
    assert revised["stageId"] != stage_id(before, "FORGEFLOW-N016")
    assert env.sql(f"""
        SELECT resume_stage_id,revision FROM mes_sample_resume WHERE workorder_id={order.id}
    """) == f"{working['stageId']}\t{approved['revision']}"
    trace = users.boss.client.call(f"/mes/workshop/orders/{order.id}")["data"]
    assert not trace["balances"]
    assert sorted((r["state"], r["quantity"]) for r in trace["heldBulk"]) == [("PASS", 400), ("WORKING", 600)]
    sample.reject(worker, stale, 409)
    sample.reject(worker, dict(stale, expectedVersion=revised["version"], revision=revised["revision"]), 409)
    send_sample = sample.body(revised, "SEND", quantity=5)
    sample.reject(printer, dict(send_sample, quantity=1000), 409)
    sample.reject(printer, dict(send_sample, printOperator="模拟操作员1"), 400, 409)
    sent = sample.submit(printer, send_sample)
    outside = sample.verify(printer, "OUTSIDE", 5, sent, "RECEIVE")
    assert outside["code"] == PRINT and outside["supplier"] == "模拟操作员2"
    waiting = receive(sample, printer, outside, 5)
    sample.inspect(printer, waiting, 5)
    pending_print = pending(sample, users, PRINT, final=True, round_no=2, retained=saved)
    assert pending_print["revision"] == approved["revision"]
    confirmed = decide_sample(sample, users, pending_print, "已确认第二轮印刷新样")
    order = release_sample(sample, users, confirmed, retained=saved)
    resumed = order.view(worker)
    assert resumed["stageId"] == working["stageId"] and resumed["attemptNo"] == working["attemptNo"]
    assert resumed["totals"]["produced"] == resumed["totals"]["qualified"] == 400
    remaining = lot(resumed, "WORKING", 600, lot_id=working["lotId"], action="REPORT")
    assert remaining["ownerId"] == worker.id
    lot(resumed, "PASS", 400, lot_id=first["lotId"])
    assert env.sql(f"SELECT COUNT(*) FROM mes_sample_resume WHERE workorder_id={order.id}") == "0"
    old_color, old_print, updated = sorted(sample_rows(order, users.sales), key=lambda r: r["id"])
    assert old_color["stageCode"] == COLOR_QC and old_color["status"] == "RELEASED"
    assert old_print["stageCode"] == PRINT and old_print["status"] == "SUPERSEDED"
    assert updated["stageCode"] == PRINT and updated["status"] == "RELEASED"
    assert old_print["photos"] != updated["photos"]
    read_photo(users.sales, old_print["photos"][0]["contentUrl"])
    order.reject(worker, stale, 409)
    more = order.act(worker, "REPORT", remaining, quantity=600, final=True)
    order.inspect(inspector, order.verify(inspector, "WAIT_CHECK", 600, more), 600)
    balances(order, users, "FORGEFLOW-N005", PASS=1000)
    assert env.sql(f"""
        SELECT COUNT(*),SUM(quantity) FROM mes_route_movement
        WHERE workorder_id={order.id} AND phase='BULK' AND action='CLAIM'
    """) == "1\t1000"
    return order


def check_photo_integrity(env, users):
    """A corrupt synthetic proof must not be consumed, even if the upload previously succeeded."""
    from hashlib import sha256
    from .delivery import IMAGE

    order = open_draft(env, users, lot_draft(env, users, 38, quantity=10))
    print("Proof integrity", order.serial, flush=True)
    maker, qc = users.iron, users.inspect
    claim = order.act(maker, "CLAIM", quantity=10)
    working = order.verify(maker, "WORKING", 10, claim, "REPORT")
    made = order.act(maker, "REPORT", working, quantity=10, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 10, made, "CHECK")
    photo = order.photo(qc, waiting, replay=True)
    payload = order.body(order.view(qc), "CHECK", waiting, quantity=10, passed=10, rejected=0, photoId=photo)
    where = f"workorder_id={order.id} AND photo_id={photo} AND actor={qc.id}"
    digest = sha256(IMAGE).hexdigest()
    assert env.sql(f"SELECT sha256 FROM mes_route_photo WHERE {where}") == digest
    try:
        env.sql(f"UPDATE mes_route_photo SET sha256=REPEAT('0',64) WHERE {where}")
        order.reject(qc, payload, 409, 503)
    finally:
        env.sql(f"UPDATE mes_route_photo SET sha256='{digest}' WHERE {where}")
    accepted = order.request(qc, payload)
    assert accepted["photoId"] == photo
    return order


def check_processing(env, mobile_enabled=None):
    users = processing_users(env)
    check_photo_integrity(env, users)
    plated = check_plating(env, mobile_enabled)
    color = check_coloring(env, users)
    revision = check_sample_revision(env, users)
    check_sample_resume(env, users)
    check_sample_print(env, users, True)
    check_sample_print(env, users, False)
    check_printing(env, users, True)
    final = check_printing(env, users, False)
    return f"{plated}, T23 {color.serial}, T24 {revision.serial}, T25–T27 through {final.serial}"
