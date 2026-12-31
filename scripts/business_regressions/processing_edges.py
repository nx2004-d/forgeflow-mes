"""T22/T23/T28/T29/T36. Exercise physical lots through the isolated regression API."""

from dataclasses import replace
from hashlib import sha256
from urllib.parse import quote

from . import delivery
from .delivery import Actor, IMAGE, PACK, TRACE, Order, operation, read_photo, submit_once
from .lots import ROOT, denied, lot, lot_draft, open_draft, open_lot_order, production_only, stage_id
from .processing import (
    COLOR, COLOR_QC, PLATE, balances, check_rounds, decide_sample, paint, pending,
    processing_users, receive, release_sample, send, stamp,
)


def to_pack(order, source, packer, batch):
    quantity = batch["quantity"]
    moved = order.act(source, "RELEASE", batch, quantity=quantity)
    incoming = order.verify(packer, "HANDOVER", quantity, moved, "RECEIVE")
    assert incoming["code"] == "FORGEFLOW-N020"
    return receive(order, packer, incoming, quantity)


def check_plating_return(env):
    """Packaging discovers a plating problem after two approved batches were merged."""
    u = processing_users(env)
    draft = lot_draft(env, u, 51, quantity=580, plate=True)
    vendor = draft["execution"]["platingFactory"]
    order = open_draft(env, u, draft)
    print(f"Edges {order.serial} return 10 from packaging to original plater, 590 already good", flush=True)
    qc, pack = u.plater, u.pack
    blank = stamp(order, u, 600)
    outside = [send(order, u.inspect, qc, blank, q, vendor) for q in (350, 250)]
    waiting = [receive(order, qc, item, item["quantity"]) for item in outside]
    # Same actor, order, attempt and bytes. Even an unused photo cannot migrate to the other lot.
    pictures = [order.photo(qc, item, replay=True) for item in waiting]
    assert pictures[0] != pictures[1]
    wrong = order.body(order.view(qc), "CHECK", waiting[0], quantity=350, passed=350,
                       rejected=0, photoId=pictures[1])
    order.reject(qc, wrong, 409)
    good = []
    for item, photo in zip(waiting, pictures):
        receipt = order.inspect(qc, item, item["quantity"], photoId=photo)
        good.append(order.verify(qc, "PASS", item["quantity"], receipt))
    merged = order.act(qc, "MERGE", good[0], lotIds=[item["lotId"] for item in good])
    approved = order.verify(qc, "PASS", 600, merged, "RELEASE")
    final = to_pack(order, qc, pack, approved)
    inspection = order.inspect(pack, final, 590, 10, reason="包装终检发现十件镀层起泡")
    assert "photoId" not in inspection
    view = order.view(pack)
    defect = lot(view, "DEFECT", 10, action="DISPOSE")
    plate = stage_id(view, PLATE)
    request = order.body(view, "DISPOSE", defect, mode="RETURN", responsibleStageId=plate,
                         handlingStageId=plate, reason="电镀不良须退回原厂返镀")
    for edits in (dict(mode="LOSS"), dict(mode="REPAIR"), dict(supplier="合成电镀乙厂"),
                  dict(handlingStageId=defect["stageId"])):
        order.reject(pack, dict(request, **edits), 409)
    returned = order.submit(pack, request)
    again = order.verify(qc, "OUTSIDE", 10, returned, "RECEIVE")
    assert again["stageId"] == plate and again["supplier"] == vendor and again["roundNo"] == 2
    interim = order.view(u.boss)
    lot(interim, "PASS", 590, code="FORGEFLOW-N020")
    assert interim["totals"]["produced"] == 600 and interim["totals"]["loss"] == 0
    checked = order.inspect(qc, receive(order, qc, again, 10), 10)
    recheck = order.verify(qc, "PASS", 10, checked, "RELEASE")
    order.inspect(pack, to_pack(order, qc, pack, recheck), 10)
    balances(order, u, "FORGEFLOW-N020", PASS=600)
    check_rounds(order, PLATE, qc, ["1\t600\t0", "2\t10\t0"])
    assert env.sql(f"""
        SELECT q.status,q.disposition,q.rejected,q.target_stage_id,q.actor,q.photo_key IS NULL
        FROM mes_quality_check q WHERE q.id={inspection['checkId']} AND q.stage_id={defect['stageId']}
    """) == f"CLOSED\tRETURN\t10\t{plate}\t{pack.id}\t1"
    (audit,) = order.history("DISPOSE")
    assert audit[1] == pack.id and audit[2] == request and audit[3] == returned
    return order


def packaging_release(order, pack, qualified):
    (row,) = pack.client.call(f"{PACK}?search={order.serial}")["data"]
    assert row["workorderId"] == order.id and row["qualifiedQuantity"] == qualified
    assert row["lotBased"] and row["canAddFinalPhoto"] and not row["canBox"]
    assert row["packagingRequirements"] == "测试袋装" and row["accessoryRequirements"] == "测试配件"
    path = f"{PACK}/{order.id}"
    body = {"attemptNo": row["attemptNo"], "version": row["version"]}
    denied(order.state, lambda: pack.client.call(path + "/boxes", "POST", dict(body, operationId=operation())), 409)
    art = int(order.env.sql(f"SELECT artwork_id FROM mes_order_execution WHERE workorder_id={order.id}"))
    final = Order(order.env, order.id, int(order.serial), row["designNo"], art, 0, 0)
    picture = final.photo(pack, "PACKAGING", row["version"])
    ready = submit_once(order, pack, path + "/final-photo", dict(body, photoId=picture))
    assert ready["finalPhotoId"] == picture and ready["canBox"] and not ready["boxedQuantity"]
    (line,) = order.env.sql(f"""
        SELECT m.batch_id,l.quantity FROM mes_packaging_route_lot m JOIN mes_route_lot l USING(lot_id)
        WHERE l.workorder_id={order.id} AND l.state='PACKED' AND l.quantity>0
    """).splitlines()
    batch, count = map(int, line.split("\t"))
    assert count == qualified
    return final, batch


def check_split_boxes(env):
    """Correct a partial box, fill the remainder normally, then reprint both current labels."""
    u = processing_users(env)
    qc, pack = u.inspect, u.pack
    order = open_lot_order(env, u, 53)
    print(f"Edges {order.serial} approved 1020, split box 700 revised to 600, pack 400, reserve 20", flush=True)
    claim = order.act(u.iron, "CLAIM", quantity=1100)
    report = order.act(u.iron, "REPORT", order.verify(u.iron, "WORKING", 1100, claim), quantity=1100, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 1100, report)
    order.inspect(qc, waiting, 1020, 80, reason="合成冲压毛边")
    order.dispose(qc, lot(order.view(qc), "DEFECT", 80), "LOSS", "足数后登记已核实的废品")
    checked = to_pack(order, qc, pack, lot(order.view(qc), "PASS", 1020))
    order.inspect(pack, checked, 1020)
    final, batch = packaging_release(order, pack, 1020)
    other = open_lot_order(env, u, 54, quantity=15)
    order2_waiting = to_pack(other, qc, pack, stamp(other, u, 15))
    other.inspect(pack, order2_waiting, 15)
    second, foreign = packaging_release(other, pack, 15)
    assert batch != foreign
    # Only the existing trace endpoint uses the isolated administrator, as in delivery.inspect_and_split.
    admin = Actor(env.admin, 1)
    trace = f"{TRACE}/{order.id}"
    label = f"BOX-{order.serial}"
    line = dict(batchId=batch, handoffLineId=None, quantity=700)
    body = dict(operationId=operation(), boxNo=label, revision=0, lines=[line])
    mixed = dict(body, lines=[line, dict(line, batchId=foreign, quantity=1)])
    snapshot = lambda: (order.state(), other.state())
    denied(snapshot, lambda: pack.client.call(trace, "POST", body), 403)
    denied(snapshot, lambda: admin.client.call(trace, "POST", mixed), 409)
    denied(snapshot, lambda: admin.client.call(trace, "POST", dict(body, lines=[dict(line, quantity=1001)])), 409)
    submit_once(order, admin, trace, body)
    previous = final.one(pack, PACK)
    assert previous["boxes"] == [dict(boxNo=label, revision=1, quantity=700)]
    correction = dict(body, operationId=operation(), revision=1, reason="复点首箱改为600件",
                      lines=[dict(line, quantity=600)])
    denied(order.state, lambda: admin.client.call(trace, "POST", dict(correction, reason="")), 400)
    submit_once(order, admin, trace, correction)
    denied(order.state, lambda: admin.client.call(trace, "POST", dict(correction, operationId=operation())), 409)
    corrected = final.one(pack, PACK)
    assert corrected["canBox"] and corrected["boxedQuantity"] == 600 and corrected["spareQuantity"] == 20
    assert corrected["boxes"] == [dict(boxNo=label, revision=2, quantity=600)]

    def automatic(target, row):
        return submit_once(target, pack, f"{PACK}/{target.id}/boxes", {
            "operationId": operation(), "attemptNo": row["attemptNo"], "version": row["version"],
        })

    packed = automatic(order, corrected)
    assert not packed["canBox"] and packed["boxedQuantity"] == 1000 and packed["spareQuantity"] == 20
    assert len({b["boxNo"] for b in packed["boxes"]}) == 2
    assert sorted((b["quantity"], b["revision"]) for b in packed["boxes"]) == [(400, 1), (600, 2)]
    single = automatic(other, second.one(pack, PACK))
    (single_box,) = single["boxes"]
    assert single_box["quantity"] == 15 and single_box["boxNo"] not in {b["boxNo"] for b in packed["boxes"]}
    before = snapshot()
    for _ in range(2):
        assert final.one(pack, PACK)["boxes"] == packed["boxes"]
        assert second.one(pack, PACK)["boxes"] == single["boxes"]
    contents = env.admin.call(trace)["data"]
    assert not contents["shipments"] and len(contents["batches"]) == 1
    assert contents["batches"][0]["remaining"] == 20
    assert [(r["revision"], r["active"], r["lines"][0]["quantity"]) for r in contents["history"]] == [
        (1, True, 400), (2, True, 600), (1, False, 700)]
    for revision in contents["history"]:
        (source,) = revision["lines"]
        assert source["batchId"] == batch and not source["invalid"]
    assert snapshot() == before, "Reading or reprinting labels changed the box history or stock"
    assert env.sql(f"""
        SELECT b.revision_no,s.quantity,b.created_by,l.workorder_id FROM mes_box_revision b
        JOIN mes_box_source s USING(revision_id) JOIN mes_packaging_route_lot m USING(batch_id)
        JOIN mes_route_lot l USING(lot_id) WHERE b.workorder_id={order.id} ORDER BY b.revision_id
    """).splitlines() == [f"1\t700\t1\t{order.id}", f"2\t600\t1\t{order.id}", f"1\t400\t{pack.id}\t{order.id}"]
    # A shipping form must become stale when the box is corrected, even if the total returns to 1000.
    shipper = delivery.operator(env, "edgebox", "mes:shipping:work", "shipping_operator", "021")
    original = final.one(shipper, delivery.SHIP)
    stale = delivery.shipping_request(final, shipper, original)
    for revision, quantity in [(2, 599), (3, 600)]:
        update = dict(correction, operationId=operation(), revision=revision, reason="复核箱单数量",
                      lines=[dict(line, quantity=quantity)])
        submit_once(order, admin, trace, update)
    latest = final.one(shipper, delivery.SHIP)
    assert latest["version"] == original["version"] + 2 and latest["boxedQuantity"] == 1000
    final.reject(shipper, f"{delivery.SHIP}/{order.id}/ship", stale, (409,))
    return order


def upload_form(order, actor, batch, purpose):
    form = order.body(order.view(actor), "REPORT", batch, purpose=purpose, file=("proof.png", "image/png", IMAGE))
    form.pop("action")
    return form


def retry_upload(order, actor, form):
    """Lose the first upload response, then recover by operation id after logging in again."""
    path = order.path + "/photos"
    actor.client.call(path, "POST", form=form)
    snapshot = order.state()
    actor = replace(actor, client=actor.relogin())
    recovered = actor.client.call(path, "POST", form=form)["data"]
    assert snapshot == order.state(), "Retry wrote a second photo"
    assert recovered["contentUrl"] == f"{path}/{recovered['photoId']}"
    read_photo(actor, recovered["contentUrl"])
    assert order.env.sql(f"""
        SELECT photo_id,lot_id,attempt_no,actor,sha256,used_by IS NULL FROM mes_route_photo
        WHERE workorder_id={order.id} AND operation_id='{form["operationId"]}'
    """) == f"{recovered['photoId']}\t{form['lotId']}\t{form['attemptNo']}\t{actor.id}\t{sha256(IMAGE).hexdigest()}\t1"
    return actor, recovered


def check_color_handover(env):
    """Scan, assign, upload and report. Reassignment must end the first painter's execution rights."""
    u = processing_users(env)
    order = open_draft(env, u, lot_draft(env, u, 52, quantity=10, color=True))
    print(f"Edges {order.serial} scan and assign 6 + 4, recover upload, change shift", flush=True)
    lead, first, second, qc = u.lead, u.painter, u.relief, u.color_qc
    blank = stamp(order, u, 10)
    for amount in (6, 4):
        order.act(u.inspect, "RELEASE", blank, quantity=amount)
    number = env.sql(f"SELECT workorder_code FROM pro_workorder WHERE workorder_id={order.id}")
    query = f"{ROOT}/lots?orderNo=" + quote(number, safe="")
    (scanned,) = lead.client.call(query)["data"]
    production_only(scanned)
    incoming = lot(scanned, "HANDOVER", 6, code=COLOR, action="ASSIGN")
    other = lot(scanned, "HANDOVER", 4, code=COLOR, action="ASSIGN")
    order.submit(lead, order.body(scanned, "ASSIGN", incoming, ownerId=first.id, reason="扫码后整单派给早班"))
    read_photo(first, order.path + "/artwork")
    working = paint(order, first, incoming)
    form = upload_form(order, first, working, "WORK")
    first, evidence = retry_upload(order, first, form)
    report = order.body(order.view(first), "REPORT", working, quantity=6, final=True, photoId=evidence["photoId"])
    done = order.submit(first, report)
    assert done["photoId"] == evidence["photoId"]
    inspected = order.verify(qc, "WAIT_CHECK", 6, done, "CHECK")
    changed = order.act(lead, "ASSIGN", other, ownerId=second.id, reason="晚班接手所有未签收实物")
    old = order.view(first)
    assert not old.get("artworkUrl") and old["version"] == changed["version"]
    blocked = lot(old, "HANDOVER", 4, code=COLOR)
    assert not blocked["actions"] and not blocked["canRead"] and blocked["reason"]
    assert not {"ownerName", "ownerId", "photoId"}.intersection(blocked)
    denied(order.state, lambda: first.client.call(order.path + "/artwork"), 403, 404)
    order.reject(first, order.body(old, "RECEIVE", other, quantity=4), 403, 409)
    order.reject(first, order.body(old, "WITHDRAW", inspected, reason="旧班不能撤回已交实物"), 409)
    assert order.receipt(first, report["operationId"]) == done
    denied(order.state, lambda: order.receipt(second, report["operationId"]), 403, 404)
    proof = order.photo(qc, inspected, replay=True)
    denied(order.state, lambda: first.client.call(f"{order.path}/photos/{proof}"), 403, 404)
    order.inspect(qc, inspected, 6, photoId=proof)
    read_photo(second, order.path + "/artwork")
    work = paint(order, second, other)
    next_form = upload_form(order, second, work, "WORK")
    path = order.path + "/photos"
    denied(order.state, lambda: first.client.call(path, "POST", form=next_form), 403, 404)
    denied(order.state, lambda: second.client.call(path, "POST", form=dict(next_form, purpose="INSPECT")), 403, 404)
    second, new = retry_upload(order, second, next_form)
    assert new["photoId"] != evidence["photoId"]
    denied(order.state, lambda: first.client.call(new["contentUrl"]), 403, 404)
    next_report = order.body(order.view(second), "REPORT", work, quantity=4, final=True, photoId=new["photoId"])
    order.reject(first, next_report, 403, 409)
    order.reject(second, dict(next_report, photoId=evidence["photoId"]), 409)
    result = order.submit(second, next_report)
    order.inspect(qc, order.verify(qc, "WAIT_CHECK", 4, result), 4)
    balances(order, u, COLOR_QC, PASS=10)
    history = order.history("ASSIGN", "ASSIGN")
    assert [row[2]["ownerId"] for row in history] == [first.id, second.id]
    assert env.sql(f"""
        SELECT p.actor,p.photo_id,m.quantity FROM mes_route_photo p JOIN mes_route_movement m
          ON m.operation_id=p.used_by AND p.actor=m.actor AND p.workorder_id=m.workorder_id
        WHERE p.workorder_id={order.id} AND p.purpose='WORK' AND m.action='REPORT' ORDER BY p.photo_id
    """).splitlines() == [f"{first.id}\t{evidence['photoId']}\t6", f"{second.id}\t{new['photoId']}\t4"]
    return order


def check_photo_rounds(env):
    """Identical bytes from a superseded sample cannot certify another attempt or count as bulk."""
    u = processing_users(env)
    draft = lot_draft(env, u, 55)
    draft["execution"].update(sample=True, sampleQuantity=5, confirmation="FINAL")
    order = open_draft(env, u, draft)
    print(f"Edges {order.serial} sample photos across two attempts and an interrupted upload", flush=True)
    worker, qc = u.iron, u.inspect
    path = order.path + "/photos"

    def sample_lot():
        claim = order.act(worker, "CLAIM", quantity=5)
        active = order.verify(worker, "WORKING", 5, claim)
        result = order.act(worker, "REPORT", active, quantity=5, final=True)
        return order.verify(qc, "WAIT_CHECK", 5, result, "CHECK")

    first = sample_lot()
    original = upload_form(order, qc, first, "INSPECT")
    cut = dict(original, file=("proof.png", "image/png", IMAGE[:8]))
    denied(order.state, lambda: qc.client.call(path, "POST", form=cut), 400)
    qc, photo = retry_upload(order, qc, original)
    unused = order.photo(qc, first, replay=True)
    assert unused != photo["photoId"]
    order.inspect(qc, first, 5, photoId=photo["photoId"])
    checkpoint = pending(order, u, "FORGEFLOW-N005", final=True)
    decide_sample(order, u, checkpoint, "第一次样品待修正", target=first["stageId"])
    second = sample_lot()
    assert first["stageId"] == second["stageId"] and first["attemptNo"] < second["attemptNo"]
    now = upload_form(order, qc, second, "INSPECT")
    for invalid in (dict(now, attemptNo=first["attemptNo"]), dict(now, lotId=first["lotId"]),
                    dict(now, expectedVersion=original["expectedVersion"]), dict(now, operationId=original["operationId"])):
        denied(order.state, lambda: qc.client.call(path, "POST", form=invalid), 409)
    current = order.body(order.view(qc), "CHECK", second, quantity=5, passed=5, rejected=0)
    for old in (unused, photo["photoId"]):
        order.reject(qc, dict(current, photoId=old), 409)
    qc, fresh = retry_upload(order, qc, now)
    assert fresh["photoId"] not in (photo["photoId"], unused)
    order.reject(qc, dict(current, photoId=fresh["photoId"], attemptNo=first["attemptNo"]), 409)
    accepted = order.submit(qc, dict(current, photoId=fresh["photoId"]))
    assert accepted["photoId"] == fresh["photoId"]
    read_photo(qc, photo["contentUrl"])
    read_photo(qc, fresh["contentUrl"])
    next_point = pending(order, u, "FORGEFLOW-N005", final=True, round_no=2)
    assert checkpoint["photos"] != next_point["photos"]
    confirmed = decide_sample(order, u, next_point, "第二次样品已确认")
    bulk = release_sample(order, u, confirmed)
    assert bulk.view(worker)["totals"]["produced"] == 0
    assert env.sql(f"""
        SELECT l.sample_round,p.attempt_no,p.photo_id,p.used_by IS NOT NULL,
               p.sha256='{sha256(IMAGE).hexdigest()}',q.photo_sha=p.sha256
        FROM mes_route_photo p JOIN mes_route_lot l ON l.lot_id=p.lot_id AND l.workorder_id=p.workorder_id
        LEFT JOIN mes_quality_check q ON q.operation_id=p.used_by AND q.stage_id=p.stage_id AND q.attempt_no=p.attempt_no
        WHERE p.workorder_id={order.id} AND p.actor={qc.id} AND l.phase='SAMPLE' ORDER BY p.photo_id
    """).splitlines() == [
        f"1\t{first['attemptNo']}\t{photo['photoId']}\t1\t1\t1",
        f"1\t{first['attemptNo']}\t{unused}\t0\t1\tNULL",
        f"2\t{second['attemptNo']}\t{fresh['photoId']}\t1\t1\t1",
    ]
    return bulk


def check_processing_edges(env):
    from . import route_review

    plate = check_plating_return(env)
    colors = check_color_handover(env)
    boxes = check_split_boxes(env)
    photos = check_photo_rounds(env)
    routes = route_review.run(env)
    return f"T22 {plate.serial}, T23 {colors.serial}, T28/T29 {boxes.serial}, T36 {photos.serial}, routes {routes}"
