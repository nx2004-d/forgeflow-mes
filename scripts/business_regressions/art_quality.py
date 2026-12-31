"""Artwork rules on isolated HTTP fixtures, including inherited quality decisions and real lot reinspection."""
from copy import copy
from dataclasses import replace
from hashlib import sha256
import json
from urllib.parse import quote

from .delivery import IMAGE, operation, operator
from .execution import ALT, ROOT, reject, upload
from .intake import actor
from .lot_revision import decide, proposal, review
from .lots import lot, lot_users, production_only, race, start_iron

ART = "/mes/quality/artwork"
CHECKS = "/mes/quality/checks"
ITEMS = [dict(name="颜色", standard="对照核定色卡"), dict(name="位置", standard="左缘 5 mm")]


def lookup(who, term):
    data = who.client.call(ART + "?query=" + quote(str(term), safe=""))["data"]
    production_only(data)
    assert not data.get("blocked") and data["originals"]
    return data


def rule_body(data, stage, **updates):
    current, = [s for s in data["stages"] if s["stageId"] == stage]
    body = dict(orderId=data["orderId"], stageId=stage, artworkId=data["originals"][0]["artworkId"],
                snapshot=current["snapshot"], enabled=True, items=ITEMS, operationId=operation())
    body.update(updates)
    return body


def apply_rule(who, body):
    return who.client.call(ART, "POST", body)["data"]["ruleId"]


def result(row, failed=False):
    last = dict(item=1, **{"pass": not failed})
    if failed:
        last.update(x=2500, y=7500, note="边缘偏移")
    return dict(scope=row["artCheck"]["scope"], verdicts=[{"item": 0, "pass": True}, last])


def explicit(env, users):
    order, working = start_iron(env, users, 87, 10)
    worker, qc, boss = users.iron, users.inspect, users.boss
    order.act(worker, "REPORT", working, quantity=4, final=False)
    order.act(worker, "REPORT", lot(order.view(worker), "WORKING", 6), quantity=6, final=True)
    first = lot(order.view(qc), "WAIT_CHECK", 4)
    assert "artCheck" not in first
    data = lookup(boss, order.serial)
    assert data["orderId"] == order.id and data["phase"] == "BULK"
    body = rule_body(data, first["stageId"])
    reject(lambda: lookup(qc, order.serial), 403)
    reject(lambda: apply_rule(qc, body), 403)
    reject(lambda: lookup(users.unscoped, order.serial), 403)
    reject(lambda: apply_rule(users.unscoped, body), 403)
    assert not data["canRead"] and all("name" not in art for art in data["originals"])
    reject(lambda: apply_rule(boss, dict(body, artworkId=0)), 409)
    reject(lambda: apply_rule(boss, dict(body, items=ITEMS + ITEMS)), 400)
    assert apply_rule(boss, body) == apply_rule(boss, body)
    stale = result(lot(order.view(qc), "WAIT_CHECK", 4))
    current = lookup(boss, data["orderNo"])
    changes = [rule_body(current, first["stageId"]) for _ in range(2)]
    _, rule = race(*(lambda change=c: apply_rule(boss, change) for c in changes))
    view = order.view(qc)
    first, second = (lot(view, "WAIT_CHECK", n) for n in (4, 6))
    assert first["artCheck"]["ruleId"] == rule
    assert all("artCheck" not in row for row in order.view(worker)["lots"])
    assert first["artCheck"]["scope"] != second["artCheck"]["scope"]
    photo = order.photo(qc, first)
    other = order.photo(qc, second)
    payload = order.body(view, "CHECK", first, quantity=4, passed=3, rejected=1, reason="位置偏移", photoId=photo)
    valid = result(first, True)
    order.reject(qc, payload, 409)
    for bad, code in ((stale, 409), (result(second, True), 409), (result(first), 400),
                      (dict(valid, verdicts=valid["verdicts"][:1]), 400),
                      (dict(valid, verdicts=[valid["verdicts"][0], dict(valid["verdicts"][1], x=-1)]), 400)):
        order.reject(qc, dict(payload, artCheck=bad), code)
    order.reject(qc, dict(payload, artCheck=valid, photoId=other), 409)
    payload.update(artCheck=valid)
    receipt = order.submit(qc, payload)
    assert order.request(qc, payload) == receipt
    assert env.sql(f"""
        SELECT a.rule_id,a.lot_id,c.quantity,c.rejected,c.photo_sha,JSON_UNQUOTE(JSON_EXTRACT(a.verdicts_json,'$[1].x'))
        FROM mes_quality_art_result a JOIN mes_quality_check c ON c.id=a.check_id
        WHERE a.check_id={int(receipt["checkId"])}
    """) == f"{rule}\t{first['lotId']}\t4\t1\t{sha256(IMAGE).hexdigest()}\t2500"
    stop = rule_body(lookup(boss, order.serial), first["stageId"], enabled=False, items=[])
    reject(lambda: apply_rule(boss, stop), 409)
    order.dispose(qc, lot(order.view(qc), "DEFECT", 1), "REPAIR", "按标记修复")
    repair = lot(order.view(worker), "REPAIRING", 1)
    repaired = order.act(worker, "REPAIR", repair, quantity=1, reason="修正位置")
    check = order.verify(qc, "WAIT_CHECK", 1, repaired)
    assert check["artCheck"]["ruleId"] == rule and check["artCheck"]["roundNo"] == 2
    assert check["artCheck"]["scope"] != valid["scope"]
    reject(lambda: apply_rule(boss, stop), 409)
    order.inspect(qc, check, 1, artCheck=result(check))
    order.inspect(qc, second, 6, photoId=other, artCheck=result(second))
    history = lookup(boss, order.serial)["history"]
    assert len(history) == 3 and history[-1]["artCheck"]["verdicts"] == valid["verdicts"]
    reader = actor(env, "aqev", ["mes:route:inspect", "mes:order:artwork:read",
                                 "mes:pro:workorder:query", "mes:order:artwork:download"], "005")
    files = f"{ROOT}/{order.id}/evidence"
    entries = reader.client.call(files)["data"]["entries"]
    photos = {int(i["recordId"]): i for i in entries if i["kind"] == "lot"}
    assert len(photos) == 3 and photos[photo]["checkId"] == receipt["checkId"]
    assert photos[photo]["batchNo"] == f"B{first['lotId']}" and photos[other]["batchNo"] == f"B{second['lotId']}"
    assert sorted(i["roundNo"] for i in photos.values()) == [1, 1, 2]
    assert all(i["ruleId"] == rule and i["revision"] == 1 and i["artworkId"] == body["artworkId"] for i in photos.values())
    assert reader.client.request(f"{files}/lot/{photo}?download=true")[1] == IMAGE
    reject(lambda: users.clerk.client.call(f"{files}/lot/{photo}"), 404)
    return order, valid


def revised(env, users, foreign):
    order, working = start_iron(env, users, 88, 10)
    boss, qc, worker = users.boss, users.inspect, users.iron
    judge = actor(env, "aqrev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    old = rule_body(lookup(boss, order.serial), working["stageId"])
    apply_rule(boss, old)
    change = proposal(order, users, {"productionSheet": {"quantity": 12}})
    fields = review(order, judge, change, working)
    decide(order, judge, dict(fields, isolateLots=True))
    order = replace(order, quantity=12)
    claimed = order.act(worker, "CLAIM", quantity=12)
    current = order.verify(worker, "WORKING", 12, claimed)
    reported = order.act(worker, "REPORT", current, quantity=12, final=True)
    waiting = order.verify(qc, "WAIT_CHECK", 12, reported)
    assert waiting["artCheck"]["issue"]
    fresh = lookup(boss, order.serial)
    assert fresh["revision"] == 2
    assert any(s["review"] and s["stageId"] == waiting["stageId"] for s in fresh["stages"])
    reject(lambda: apply_rule(boss, dict(old, operationId=operation())), 409)
    payload = order.body(order.view(qc), "CHECK", waiting, quantity=12, passed=12, rejected=0, photoId=order.photo(qc, waiting))
    order.reject(qc, payload, 409)
    apply_rule(boss, rule_body(fresh, waiting["stageId"]))
    waiting = lot(order.view(qc), "WAIT_CHECK", 12)
    order.reject(qc, dict(payload, artCheck=foreign), 409)
    order.submit(qc, dict(payload, artCheck=result(waiting)))
    return order


def challenge(inspector, endpoint, body):
    _, raw = inspector.client.request(endpoint, "POST", json.dumps(body).encode(), "application/json")
    payload = json.loads(raw)
    assert payload["code"] == 460, (payload["code"], payload.get("msg"))
    data = payload["data"]
    assert data["artCheck"]["items"] == ITEMS
    return data


def multi(env, users, inspector, defect, *, split=False, refused=False):
    # Only the old order and its pre-existing route are seeded. The inspector, evidence and rework use HTTP.
    oid = env.legacy_fixture(f"AQ-{env.run_id}-{int(defect)}-{int(split)}-{int(refused)}", "合成图稿检查")
    env.sql(f"""
        START TRANSACTION;
        UPDATE pro_workorder SET quantity=10,quantity_specified=1 WHERE workorder_id={oid};
        SELECT seq_no,flow_id INTO @after,@flow FROM badge_order_stage
          WHERE workorder_id={oid} AND workshop_code_snapshot='FORGEFLOW-N014';
        UPDATE badge_order_stage SET seq_no=seq_no+1 WHERE workorder_id={oid} AND seq_no>@after ORDER BY seq_no DESC;
        INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
            workshop_name_snapshot,stage_status,updated_at)
          SELECT @flow,{oid},@after+1,workshop_id,workshop_code,workshop_name,'BLOCKED',NOW()
          FROM md_workshop WHERE workshop_code='FORGEFLOW-N026' AND enable_flag='Y';
        SELECT seq_no,stage_id INTO @pos,@stage FROM badge_order_stage
          WHERE workorder_id={oid} AND workshop_code_snapshot='FORGEFLOW-N026';
        UPDATE badge_order_stage SET stage_status=IF(seq_no<@pos,'DONE',IF(seq_no=@pos,'WAIT_RECEIVE','BLOCKED'))
          WHERE workorder_id={oid};
        UPDATE badge_order_flow SET template_version='multi-v1',current_stage_id=@stage WHERE workorder_id={oid};
        INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,source,template_id,template_version)
          SELECT {oid},craft,'铁',needs_print,'WEB',id,version FROM mes_route_template WHERE needs_print=1 ORDER BY id LIMIT 1;
        COMMIT;
    """)
    stage, code = env.sql(f"SELECT f.current_stage_id,w.workorder_code FROM badge_order_flow f "
                          f"JOIN pro_workorder w USING(workorder_id) WHERE w.workorder_id={oid}").split("\t")
    stage = int(stage)
    path = f"{ROOT}/{oid}"
    upload(users.clerk, path)
    current = lookup(users.boss, code)
    rule = apply_rule(users.boss, rule_body(current, stage))
    if split:
        receiver = operator(env, "aqclr", "mes:coloring:work", "coloring_operator", "011")
        painting = next(s["stageId"] for s in current["stages"] if s["code"] == "FORGEFLOW-N011")
        packing = next(s["stageId"] for s in current["stages"] if s["code"] == "FORGEFLOW-N020")
        apply_rule(users.boss, rule_body(current, packing))
    endpoint = f"/mes/routes/orders/{oid}/action"
    body = dict(operationId=operation(), expectedVersion=0, stageId=stage, action="PASS", samples=10)
    if defect:
        inspector.client.call(path + "/stage-photos", "POST", form=dict(stageId=stage, attemptNo=1, expectedVersion=0,
                              operationId=operation(), file=("qc.png", "image/png", IMAGE)))
        body = dict(operationId=operation(), expectedVersion=0, stageId=stage, action="REQUEST", type="REWORK",
                    inspectedQuantity=10, defectQuantity=2, targetStageId=painting if split else stage, reason="位置偏移",
                    reworkMode="PARTIAL" if split else "WHOLE")
    data = challenge(inspector, endpoint, body)
    assert data["artCheck"]["ruleId"] == rule and "authorization" not in data
    _, image = inspector.client.request(ART + "/original", "POST", json.dumps({"ticket": data["ticket"]}).encode(), "application/json")
    assert image == IMAGE
    reject(lambda: users.board.client.call(ART + "/original", "POST", {"ticket": data["ticket"]}), 409)
    reject(lambda: users.inspect.client.call(ART + "/original", "POST", {"ticket": data["ticket"]}), 409)
    reject(lambda: users.inspect.client.call(ART + "/original", "POST", {"orderId": oid, "artworkId": 1}), 400)
    form = dict(ticket=data["ticket"], operationId=operation(), rejected=2 if defect else 0)
    if defect:
        form.update(reason="其他", remark="边缘偏移", targetStageId=body["targetStageId"], disposition="REWORK")
    else:
        form.update(file=("qc.png", "image/png", IMAGE))
    reject(lambda: inspector.client.call(CHECKS, "POST", form=form), 409)
    form.update(artCheck=json.dumps(result(data, defect)))
    if not defect:
        upload(users.clerk, path, ALT)
        reject(lambda: inspector.client.call(CHECKS, "POST", form=form), 409)
        current = lookup(users.boss, code)
        assert any(s["review"] for s in current["stages"])
        rule = apply_rule(users.boss, rule_body(current, stage))
        data = challenge(inspector, endpoint, body)
        form.update(ticket=data["ticket"], operationId=operation(), artCheck=json.dumps(result(data)))
    for _ in range(2):
        assert inspector.client.call(CHECKS, "POST", form=form)["data"]["passed"]
        assert inspector.client.call(endpoint, "POST", body)["data"]["ok"]
    files = path + "/evidence"
    if defect:
        assert all(i["kind"] != "quality" for i in inspector.client.call(files)["data"]["entries"])
        request = int(env.sql(f"SELECT id FROM mes_route_request WHERE workorder_id={oid} AND status='PENDING'"))
        approval = dict(action="APPROVE", stageId=stage, expectedVersion=1, operationId=operation(), requestId=request,
                        reason="确认合成样品返工")
        if split:
            approval.update(receiverId=receiver.id, workInstruction="仅对本批两件返工")
        if refused:
            approval.update(action="REJECT", reason="合成照片需核对")
        for _ in range(2):
            assert users.supervisor.client.call(endpoint, "POST", approval)["data"]["ok"]
        if refused:
            canceled = int(env.sql(f"SELECT c.id FROM mes_quality_check c JOIN mes_route_request r ON r.quality_check_id=c.id "
                                   f"WHERE r.id={request} AND r.status='REJECTED' AND c.origin='CANCELED'"))
            assert all(i["kind"] != "quality" for i in inspector.client.call(files)["data"]["entries"])
            reject(lambda: inspector.client.call(f"{files}/quality/{canceled}"), 404)
            return oid
    assert env.sql(f"""
        SELECT COUNT(*),SUM(c.quantity),SUM(c.rejected),MIN(c.origin) FROM mes_quality_check c
        JOIN mes_quality_art_result a ON c.id=a.check_id WHERE c.stage_id={stage} AND a.rule_id={rule}
    """) == ("1\t10\t2\tNATIVE" if defect else "1\t10\t0\tINLINE")
    entries = inspector.client.call(files)["data"]["entries"]
    evidence, = [i for i in entries if i["kind"] == "quality"]
    assert evidence["userId"] == str(inspector.id) and evidence["checkId"] == int(evidence["recordId"])
    assert evidence["ruleId"] == rule and evidence["artworkId"] == current["originals"][0]["artworkId"]
    assert evidence["roundNo"] == evidence["attemptNo"] == 1 and "revision" not in evidence
    assert not {"storageKey", "sha256", "scopeHash", "verdicts", "items", "qualityLot"} & evidence.keys()
    if defect:
        assert evidence["batchNo"] == f"样品申请 {request}"
    evidence_url = f"{files}/quality/{evidence['recordId']}"
    headers, preview = inspector.client.request(evidence_url)
    assert headers.get_content_type() == "image/jpeg" and preview.startswith(b"\xff\xd8\xff")
    reject(lambda: inspector.client.call(evidence_url + "?download=true"), 403)
    reject(lambda: users.clerk.client.call(evidence_url), 404)
    if split:
        children = env.sql(f"""
            SELECT b.workorder_id,b.quantity,COUNT(DISTINCT r.id),COUNT(a.check_id),
                   COUNT(DISTINCT c.photo_id),COUNT(DISTINCT r.artwork_id),MIN(r.artwork_id)
            FROM mes_partial_rework_batch b JOIN mes_quality_art_rule r ON r.workorder_id=b.workorder_id
            JOIN badge_order_stage s ON s.workorder_id=b.workorder_id AND s.stage_id=r.stage_id
              AND s.workshop_code_snapshot=r.stage_code
            LEFT JOIN mes_quality_art_result a ON a.rule_id=r.id
            LEFT JOIN badge_order_stage_photo c ON c.workorder_id=b.workorder_id
            WHERE b.parent_order_id={oid} AND r.stage_code IN ('FORGEFLOW-N026','FORGEFLOW-N020') AND r.enabled=1
            GROUP BY b.workorder_id,b.quantity ORDER BY b.quantity
        """).splitlines()
        assert len(children) == 2
        for row, qty in zip(children, [2, 8]):
            child, count, rules, checks, photos, copies, original = map(int, row.split("\t"))
            assert (count, rules, checks, photos, copies, original) == (qty, 2, 0, 0, 1, current["originals"][0]["artworkId"])
            serial = env.sql(f"SELECT serial_no FROM pro_workorder WHERE workorder_id={child}")
            child_info = users.boss.client.call(ART + "?query=" + serial)["data"]
            assert not child_info["history"]
            reject(lambda: inspector.client.call(f"{ROOT}/{child}/evidence/quality/{evidence['recordId']}"), 404)
            assert len([s for s in child_info["stages"] if s["enabled"] and not s["review"] and s["items"] == ITEMS]) == 2
    return oid


def check_art_quality(env):
    users = copy(lot_users(env))
    users.unscoped = users.boss
    users.boss = actor(env, "aqmgr", ["mes:route:manage", "mes:pro:workorder:query"])
    first, foreign = explicit(env, users)
    second = revised(env, users, foreign)
    inspector = actor(env, "aqins", ["mes:route:inspect", "mes:order:artwork:read", "mes:order:artwork:upload",
                                      "mes:pro:workorder:query"], "026")
    legacy = [multi(env, users, inspector, defect) for defect in (False, True)]
    legacy.append(multi(env, users, inspector, True, split=True))
    legacy.append(multi(env, users, inspector, True, refused=True))
    return f"Artwork checks {first.serial}, {second.serial}, multi {legacy}: scope, version, evidence, repair and approval"
