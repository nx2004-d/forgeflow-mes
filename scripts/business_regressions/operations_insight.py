"""Production coordination through the isolated API and dedicated synthetic legacy records."""
from datetime import datetime, timedelta

from .delivery import operation
from .intake import actor
from .lots import denied, lot, lot_draft, open_draft, production_only, race
from .processing import disposition, processing_users, receive, send, stamp


ROOT = "/mes/operations"


def command(action, **fields):
    return dict(action=action, operationId=operation(), note="合成统筹依据", confirmed=True, **fields)


def post(client, body):
    return client.call(ROOT + "/record", "POST", body)


def calendar_version(env, day, resource):
    rows = env.admin.call(ROOT + "/calendar?day=" + day)["data"]["resources"]
    return next(row["calendarVersion"] for row in rows if row["id"] == resource)


def check_operations_insight(env):
    users = processing_users(env)
    lead = actor(env, "coord", ["mes:route:manage", "mes:pro:workorder:query"]).client
    draft = lot_draft(env, users, 96, quantity=90, plate=True)
    vendor = draft["execution"]["platingFactory"]
    order = open_draft(env, users, draft)
    path = f"{ROOT}/orders/{order.id}"

    def read():
        result = lead.call(path + "/planning")["data"]
        production_only(result)
        assert not any(k in result for k in ("costs", "costVariance", "versions", "files", "materialCost", "extraCost"))
        return result

    for restricted in (users.board, users.inspect, users.iron, users.boss):
        denied(order.state, lambda: restricted.client.call(path + "/planning"), 403, 404)
    denied(order.state, lambda: lead.call(path), 403)
    denied(order.state, lambda: lead.call(ROOT + "/metrics"), 403)
    before = order.state()
    initial = read()
    forecast = initial["forecast"]
    assert forecast["status"] == "PENDING" and not forecast.get("shipDate") and forecast["reasons"]
    assert not initial["outsourcing"]["batches"]
    stage = next(s for s in forecast["stages"] if s["code"] == "FORGEFLOW-N005")
    assert stage["remaining"] == 90 and stage["planned"] == 0
    day = (datetime.fromisoformat(forecast["asOf"]) + timedelta(days=1)).date().isoformat()
    code = "OP-" + env.run_id
    machine = command("resource", code=code, name="合成设备", owner="本班", capacity=80)
    denied(order.state, lambda: post(lead, machine), 403)
    post(env.admin, machine)
    post(env.admin, command("resource", code=code + "-P", userId=users.iron.id, capacity=40))

    def availability():
        result = lead.call(path + "/availability?day=" + day)["data"]
        assert not result.get("bookings")
        return {r["code"]: r for r in result["resources"]}

    resources = availability()
    device, person = [resources[k]["id"] for k in (code, code + "-P")]
    assert resources[code + "-P"]["kind"] == "PERSON"
    closed = command("calendar", resourceId=device, day=day, lastDay=day, minutes=0, previousId=0)
    post(env.admin, closed)
    post(env.admin, closed)
    terms = dict(orderId=order.id, expectedVersion=initial["version"], revision=initial["revision"])
    plan = command("plan", **terms, stageId=stage["stageId"], attempt=stage["attempt"], day=day,
                   resourceId=device, personId=person, minutes=30, quantity=30)
    denied(order.state, lambda: post(lead, plan), 409)
    reopen = dict(closed, operationId=operation(), minutes=80, previousId=calendar_version(env, day, device))
    post(env.admin, reopen)
    denied(order.state, lambda: post(env.admin, dict(closed, operationId=operation())), 409)
    post(env.admin, command("calendar", resourceId=person, day=day, lastDay=day, minutes=40, previousId=0))
    denied(order.state, lambda: post(lead, dict(plan, confirmed=False)), 400)
    denied(order.state, lambda: post(lead, dict(plan, expectedVersion=initial["version"] + 1)), 409)
    denied(order.state, lambda: post(lead, dict(plan, minutes=41)), 409)
    denied(order.state, lambda: post(users.iron.client, plan), 403)
    competitor = dict(plan, operationId=operation())
    winner, _ = race(lambda: post(lead, plan), lambda: post(lead, competitor))
    accepted = [plan, competitor][winner]
    post(lead, accepted)
    denied(order.state, lambda: post(env.admin, accepted), 409)
    denied(order.state, lambda: post(lead, dict(accepted, quantity=31)), 409)
    resources = availability()
    assert resources[code]["used"] == resources[code + "-P"]["used"] == 30
    denied(order.state, lambda: post(env.admin, dict(closed, operationId=operation(),
                                                      previousId=calendar_version(env, day, device))), 409)
    (booking,) = read()["plans"]
    cancel = command("voidPlan", **terms, id=booking["id"])
    post(lead, cancel)
    post(lead, cancel)
    assert availability()[code + "-P"]["used"] == 0 and order.state() == before

    good = stamp(order, users, 100)
    outside = send(order, users.inspect, users.plater, good, 100, vendor)
    signed = read()
    batches = signed["outsourcing"]["batches"]
    assert len(batches) == 1 and batches[0]["sourceId"] == outside["lotId"]
    assert batches[0]["pending"] == 100 and not batches[0].get("expectedAt")
    before = order.state()
    eta = command("returnPlan", orderId=order.id, source="LOT", sourceId=outside["lotId"],
                  expectedVersion=signed["version"], revision=signed["revision"], previousId=0,
                  attempt=outside["attemptNo"], expectedAt=day + "T09:00")
    denied(order.state, lambda: post(lead, dict(eta, sourceId=good["lotId"])), 409)
    post(lead, eta)
    post(lead, eta)
    old = read()["outsourcing"]["batches"][0]
    post(lead, dict(eta, previousId=old["etaId"], operationId=operation(), expectedAt=day + "T16:00"))
    changed = read()["outsourcing"]["batches"][0]
    assert old["dueAt"] == changed["dueAt"] and changed["expectedAt"] != old["expectedAt"]
    assert order.state() == before and read()["forecast"]["committedDate"] == forecast["committedDate"]

    order.inspect(users.plater, receive(order, users.plater, outside, 60), 60)
    partial = read()["outsourcing"]["summary"][0]
    assert partial["pending"] == 40 and partial["inspected"] == partial["passed"] == 60
    assert partial["dated"] == 0 and partial["cycleCount"] == 0
    changed_version = read()
    denied(order.state, lambda: post(lead, dict(plan, operationId=operation(), stageId=outside["stageId"],
                                               attempt=outside["attemptNo"], expectedVersion=changed_version["version"],
                                               quantity=41)), 409)
    # 60 of 100 have passed. Distinct days still share the remaining 40 pieces.
    split = dict(plan, operationId=operation(), stageId=outside["stageId"], attempt=outside["attemptNo"],
                 expectedVersion=changed_version["version"], quantity=20, minutes=5)
    post(lead, split)
    post(lead, split)
    other_day = (datetime.fromisoformat(day) + timedelta(days=1)).date().isoformat()
    choices = [dict(split, day=other_day, operationId=operation()) for _ in range(2)]
    winner, _ = race(lambda: post(lead, choices[0]), lambda: post(lead, choices[1]))
    post(lead, choices[winner])
    booked = read()
    current = next(s for s in booked["forecast"]["stages"] if s["stageId"] == outside["stageId"])
    assert current["scheduledFromToday"] == current["remaining"] == current["planned"] == 40
    assert len(booked["plans"]) == 2
    denied(order.state, lambda: post(lead, dict(split, operationId=operation(), quantity=1)), 409)
    for entry in booked["plans"]:
        cancel = command("voidPlan", orderId=order.id, id=entry["id"], expectedVersion=booked["version"],
                         revision=booked["revision"])
        post(lead, cancel)
        post(lead, cancel)
    assert not read()["plans"] and availability()[code + "-P"]["used"] == 0
    remaining = lot(order.view(users.plater), "OUTSIDE", 40)
    order.inspect(users.plater, receive(order, users.plater, remaining, 40), 35, 5, reason="合成电镀不良")
    defect = lot(order.view(users.plater), "DEFECT", 5)
    order.reject(users.plater, disposition(order, users.plater, defect, "LOSS"), 400, 409)
    open_inspection = read()
    assert not open_inspection["forecast"].get("shipDate")
    unresolved = open_inspection["outsourcing"]["batches"][0]
    assert unresolved["reviewBase"] == 5 and unresolved["signs"] == 2 and unresolved["received"] == 100
    review = command("reviewBatch", orderId=order.id, source="LOT", sourceId=outside["lotId"],
                     expectedVersion=open_inspection["version"], revision=open_inspection["revision"],
                     previousId=0, attempt=outside["attemptNo"], reviewBase=5, reviewBasis=unresolved["reviewBasis"],
                     transportQty=2, internalQty=1, supplierQty=1)
    assert len(unresolved["reviewBasis"]) == 64 and "reviewFacts" not in unresolved
    before = order.state()
    denied(order.state, lambda: post(lead, dict(review, reviewBasis=None)), 409)
    denied(order.state, lambda: post(lead, dict(review, reviewBasis="0"*64)), 409)
    denied(order.state, lambda: post(lead, dict(review, supplierQty=3)), 400)
    post(lead, review)
    post(lead, review)
    checked = read()["outsourcing"]["summary"][0]
    assert checked["transportDifference"] == 2 and checked["internalFault"] == checked["unknownFault"] == 1
    assert order.state() == before
    order.dispose(users.plater, defect, "RETURN", "原厂返镀复检")
    return_lot = lot(order.view(users.plater), "OUTSIDE", 5)
    order.inspect(users.plater, receive(order, users.plater, return_lot, 5), 5)
    final = read()["outsourcing"]
    (summary,) = final["summary"]
    assert len(final["batches"]) == 2 and summary["kind"] == "PLATING" and summary["supplier"] == vendor
    assert summary["pending"] == 0 and summary["firstPassRate"] == 95 and summary["reworkRate"] == 5
    assert summary["inspected"] == 100 and summary["rechecked"] == 5 and summary["supplierFault"] == 5
    assert summary["transportDifference"] == 0 and summary["cycleCount"] == 2
    original, = [b for b in final["batches"] if b["sourceId"] == outside["lotId"]]
    assert original["reviewStale"] and "reviewedTransport" not in original and "storedBasis" not in original
    metrics = env.admin.call(ROOT + "/metrics")["data"]["suppliers"]
    assert {b["sourceId"] for b in metrics["batches"] if b["orderId"] == order.id} == {
        outside["lotId"], return_lot["lotId"]}
    check_alloy_and_printing(env, users, lead)
    check_historical_performance(env, lead)
    check_projection(env, lead, day, device, person)
    return f"operations {order.serial} forecast, paired capacity, holidays, 3 processes and legacy samples"


def check_alloy_and_printing(env, users, lead):
    """No quality flags are supplied to the indicator. Read back actual signed and inspected lots."""
    order = open_draft(env, users, lot_draft(env, users, 97, material="锌合金", quantity=90))
    sign = order.act(users.maker, "SEND", quantity=100, supplier="合成外协合金")
    first = order.verify(users.alloy, "OUTSIDE", 100, sign, "RECEIVE")
    order.inspect(users.alloy, receive(order, users.alloy, first, 40), 40)
    rest = lot(order.view(users.alloy), "OUTSIDE", 60)
    order.inspect(users.alloy, receive(order, users.alloy, rest, 60), 55, 5)
    defect = lot(order.view(users.alloy), "DEFECT", 5)
    order.reject(users.alloy, disposition(order, users.alloy, defect, "LOSS"), 400, 409)
    order.dispose(users.alloy, defect, "REPAIR", "合成合金件内部修复")
    repair = lot(order.view(users.alloy), "REPAIRING", 5, action="REPAIR")
    repaired = order.act(users.alloy, "REPAIR", repair, quantity=5, reason="合成修复完成")
    waiting = order.verify(users.alloy, "WAIT_CHECK", 5, repaired, "CHECK")
    order.inspect(users.alloy, waiting, 5)
    report = lead.call(f"{ROOT}/orders/{order.id}/planning")["data"]["outsourcing"]
    (batch,) = report["batches"]
    (summary,) = report["summary"]
    assert batch["signs"] == 2 and batch["received"] == 100 and batch["supplier"] == "合成外协合金"
    assert summary["kind"] == "ALLOY" and summary["inspected"] == 100 and summary["rechecked"] == 5
    assert summary["firstPassRate"] == 95 and summary["reworkRate"] == 5
    assert summary["pending"] == 0 and summary["cycleCount"] == 1
    assert not summary.get("onTimeRate") and summary["dated"] == 0 and batch["missing"]

    draft = lot_draft(env, users, 98, quantity=100, printing=True)
    order = open_draft(env, users, draft)
    good = stamp(order, users, 100)
    outside = send(order, users.inspect, users.printer, good, 100, draft["execution"]["printOperator"])
    order.inspect(users.printer, receive(order, users.printer, outside, 100), 90, 10)
    defect = lot(order.view(users.printer), "DEFECT", 10)
    order.reject(users.printer, disposition(order, users.printer, defect, "LOSS"), 400, 409)
    order.dispose(users.printer, defect, "RETURN", "退原印刷人复检")
    outside = lot(order.view(users.printer), "OUTSIDE", 10)
    order.inspect(users.printer, receive(order, users.printer, outside, 4), 4)
    report = lead.call(f"{ROOT}/orders/{order.id}/planning")["data"]["outsourcing"]
    (summary,) = report["summary"]
    assert len(report["batches"]) == 2 and summary["supplier"] == draft["execution"]["printOperator"]
    assert summary["kind"] == "PRINT" and summary["rechecked"] == 4 and summary["pending"] == 6
    assert summary["firstPassRate"] == 90 and summary["reworkRate"] == 10
    assert summary["dated"] == 0 and summary.get("onTimeRate") is None
    followup = lot(order.view(users.printer), "OUTSIDE", 6)
    order.inspect(users.printer, receive(order, users.printer, followup, 6), 5, 1)
    report = lead.call(f"{ROOT}/orders/{order.id}/planning")["data"]["outsourcing"]
    (summary,) = report["summary"]
    assert summary["inspected"] == 100 and summary["rechecked"] == 10
    assert summary["cycleCount"] == 2 and summary["pending"] == 0
    assert summary["pendingDisposition"] == 1 and summary["recheckPassed"] == 9
    assert summary["reworkBase"] == 100 and summary["reworkRate"] == 10
    flagged, = [b for b in report["batches"] if "不良处置待核" in b["missing"]]
    assert flagged["round"] == 2 and flagged["pendingDisposition"] == 1
    again = lot(order.view(users.printer), "DEFECT", 1)
    order.reject(users.printer, disposition(order, users.printer, again, "LOSS"), 400, 409)
    order.dispose(users.printer, again, "RETURN", "第二轮仍有不良，退原印刷人")
    outside = lot(order.view(users.printer), "OUTSIDE", 1)
    order.inspect(users.printer, receive(order, users.printer, outside, 1), 1)
    report = lead.call(f"{ROOT}/orders/{order.id}/planning")["data"]["outsourcing"]
    (summary,) = report["summary"]
    assert summary["pendingDisposition"] == 0 and summary["pending"] == 0
    assert summary["inspected"] == 100 and summary["passed"] == 90 and summary["reworkRate"] == 10
    assert summary["rechecked"] == 11 and summary["recheckPassed"] == 10
    assert all("不良处置待核" not in b["missing"] for b in report["batches"])


def check_historical_performance(env, lead):
    """Old forms have no write paths for explicit-v1 orders. Seed only this disposable synthetic old order."""
    oid = env.legacy_fixture("OP-LEGACY-" + env.run_id, "合成外协旧记录")
    env.sql(f"""
        START TRANSACTION;
        SET @id={oid}, @now=DATE_ADD(UTC_TIMESTAMP(), INTERVAL 8 HOUR);
        UPDATE badge_order_stage s JOIN md_workshop w ON w.workshop_code='FORGEFLOW-N025'
           SET s.workshop_id=w.workshop_id,s.workshop_code_snapshot=w.workshop_code,s.workshop_name_snapshot=w.workshop_name
         WHERE s.workorder_id=@id AND s.workshop_code_snapshot='FORGEFLOW-N005';
        SELECT stage_id INTO @alloy FROM badge_order_stage WHERE workorder_id=@id AND workshop_code_snapshot='FORGEFLOW-N025';
        SELECT stage_id INTO @plate FROM badge_order_stage WHERE workorder_id=@id AND workshop_code_snapshot='FORGEFLOW-N008';
        SELECT stage_id INTO @out FROM badge_order_stage WHERE workorder_id=@id AND workshop_code_snapshot='FORGEFLOW-N016';
        SELECT stage_id INTO @back FROM badge_order_stage WHERE workorder_id=@id AND workshop_code_snapshot='FORGEFLOW-N017';
        INSERT INTO mes_route_receipt(stage_id,attempt_no,sent,got,passed,status,operator_id)
            VALUES (@alloy,1,100,70,67,'DRAFT',1);
        INSERT INTO mes_print_production_movement(stage_id,attempt_no,operation_id,workorder_id,quantity,actor_id,recorded_at)
            VALUES (@out,1,UUID(),@id,100,1,NOW()-INTERVAL 3 DAY),
                   (@back,1,UUID(),@id,40,1,NOW()-INTERVAL 2 DAY),
                   (@back,1,UUID(),@id,20,1,NOW()-INTERVAL 1 DAY);
        INSERT INTO mes_quality_policy(workorder_id,start_after,enabled,strict_photos,modes,actor)
            VALUES (@id,0,1,0,'{{}}',1);
        SET @policy=LAST_INSERT_ID();
        INSERT INTO mes_quality_check(stage_id,attempt_no,batch_key,check_key,round_no,policy_id,mode,origin,quantity,
            rejected,status,reason,disposition,remark,actor,operation_id,request_hash)
            VALUES (@back,1,'RETURN-0',SHA2('test-op-a-{env.run_id}',256),1,@policy,'SPECIAL','REPORT',40,2,'CLOSED','DEFECT',
                        'REWORK','合成旧印刷',1,UUID(),SHA2(UUID(),256)),
                   (@back,1,'RETURN-0',SHA2('test-op-a-{env.run_id}',256),2,@policy,'SPECIAL','RECHECK',2,0,'PASS','','PASS','',1,UUID(),SHA2(UUID(),256)),
                   (@back,1,'RETURN-40',SHA2('test-op-b-{env.run_id}',256),1,@policy,'SPECIAL','REPORT',20,0,'PASS','','PASS','',1,UUID(),SHA2(UUID(),256));
        INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,expected_return_at,status,created_by,operation_id)
            VALUES ('OP-P-{env.run_id}','BEFORE','合成旧电镀',@now-INTERVAL 72 HOUR,@now-INTERVAL 24 HOUR,'SENT',1,UUID());
        SET @d=LAST_INSERT_ID();
        INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,sent_quantity)
            VALUES (@d,@id,@plate,1,0,100);
        SET @l=LAST_INSERT_ID();
        INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,sent_quantity,
                is_remake,remake_parent_line_id) VALUES (@d,@id,@plate,1,0,5,1,@l);
        SET @remake=LAST_INSERT_ID();
        INSERT INTO mes_plating_shortage_resolution(dispatch_line_id,resolution_type,settled_quantity,
            confirmed_no_more_supply,reason,created_by,operation_id,status)
            VALUES (@l,'CLOSE_SHORT',5,1,'合成短缺',1,UUID(),'CLOSED');
        INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)
            VALUES (@d,@now-INTERVAL 48 HOUR,1,UUID());
        INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (LAST_INSERT_ID(),@l,90);
        SET @r=LAST_INSERT_ID();
        INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)
            VALUES (@d,@now-INTERVAL 26 HOUR,1,UUID());
        INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (LAST_INSERT_ID(),@remake,5);
        SET @r2=LAST_INSERT_ID();
        INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,defect_quantity,
            inspected_at,created_by,operation_id) VALUES (@r,90,83,7,0,@now-INTERVAL 47 HOUR,1,UUID()),
                (@r2,5,5,0,0,@now-INTERVAL 25 HOUR,1,UUID());
        INSERT INTO mes_plating_replate_dispatch(source_return_line_id,target_type,supplier_name,quantity,sent_at,expected_return_at,actor_id,operation_id)
            VALUES (@r,'INTERNAL',NULL,2,@now-INTERVAL 40 HOUR,NULL,1,UUID()),
                (@r,'ORIGINAL_SUPPLIER','合成旧电镀',5,@now-INTERVAL 39 HOUR,@now-INTERVAL 20 HOUR,1,UUID());
        SELECT replate_dispatch_id INTO @rep FROM mes_plating_replate_dispatch WHERE source_return_line_id=@r AND target_type='ORIGINAL_SUPPLIER';
        INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id)
            VALUES (@d,@now-INTERVAL 21 HOUR,1,UUID());
        INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity,is_replate,source_return_line_id,replate_dispatch_id)
            VALUES (LAST_INSERT_ID(),@l,5,1,@r,@rep);
        INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,defect_quantity,
            inspected_at,created_by,operation_id) VALUES (LAST_INSERT_ID(),5,5,0,0,@now-INTERVAL 20 HOUR,1,UUID());
        INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,sent_quantity)
            VALUES (@d,@id,@plate,1,0,10);
        COMMIT;
    """)
    report = lead.call(f"{ROOT}/orders/{oid}/planning")["data"]["outsourcing"]
    summaries = {row["kind"]: row for row in report["summary"]}
    alloy, printing, plating = (summaries[k] for k in ("ALLOY", "PRINT", "PLATING"))
    assert alloy["pending"] == 30 and alloy["dated"] == 0 and alloy.get("firstPassRate") is None
    assert printing["pending"] == 40 and printing["inspected"] == 60 and printing["rechecked"] == 2
    assert printing["firstPassRate"] == 96.7 and printing["reworkRate"] == 3.3 and not printing.get("supplier")
    assert plating["batches"] == 3 and plating["pending"] == 10 and plating["shortage"] == 5
    assert plating["inspected"] == 95 and plating["passed"] == 88 and plating["rechecked"] == 5
    assert plating["cycleCount"] == 1 and plating["avgHours"] == 18
    assert plating["onTime"] == 1 and plating["dated"] == 2 and plating["onTimeRate"] == 50
    period = env.admin.call(ROOT + "/metrics")["data"]["suppliers"]
    matches = [b for b in period["batches"] if b["orderId"] == oid]
    assert period["undatedAlloy"] > 0 and len(matches) == 4 and all(b["kind"] != "ALLOY" for b in matches)



def check_projection(env, lead, start, device, person):
    """Synthetic 100-minute work and shipment history isolates the factory-calendar calculation."""
    dates = [(datetime.fromisoformat(start) + timedelta(days=i)).date().isoformat() for i in range(8)]
    history = env.legacy_fixture("OP-HIST-" + env.run_id, "合成历史工时")
    active = env.legacy_fixture("OP-LOAD-" + env.run_id, "合成有限产能")
    env.sql(f"""
        START TRANSACTION;
        UPDATE pro_workorder SET quantity=100,quantity_specified=1,request_date='{dates[3]}'
            WHERE workorder_id IN ({history},{active});
        UPDATE badge_order_flow f SET f.template_version='ops-{env.run_id}',f.current_stage_id=(
            SELECT s.stage_id FROM badge_order_stage s WHERE s.workorder_id=f.workorder_id AND s.workshop_code_snapshot='FORGEFLOW-N020')
            WHERE f.workorder_id IN ({history},{active});
        UPDATE badge_order_stage SET stage_status='SKIPPED'
            WHERE workorder_id IN ({history},{active}) AND workshop_code_snapshot NOT IN ('FORGEFLOW-N020','FORGEFLOW-N021');
        UPDATE badge_order_stage SET stage_status='DONE',handed_off_at=NOW()-INTERVAL 180 MINUTE,
            received_at=NOW()-INTERVAL 170 MINUTE,completed_at=NOW()-INTERVAL 70 MINUTE
            WHERE workorder_id={history} AND workshop_code_snapshot IN ('FORGEFLOW-N020','FORGEFLOW-N021');
        UPDATE badge_order_stage SET stage_status='WAIT_RECEIVE',handed_off_at=NOW()-INTERVAL 5 MINUTE
            WHERE workorder_id={active} AND workshop_code_snapshot='FORGEFLOW-N020';
        COMMIT;
    """)
    path = f"{ROOT}/orders/{active}/planning"

    def state():
        return env.sql(f"""SELECT w.request_date,f.version,f.current_stage_id,f.flow_status
            FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id) WHERE w.workorder_id={active}""")

    def calendar(resource, begin, end, minutes):
        post(env.admin, command("calendar", resourceId=resource, day=begin, lastDay=end, minutes=minutes,
                                previousId=calendar_version(env, begin, resource)))

    before = state()
    row = lead.call(path)["data"]
    assert row["forecast"]["status"] == "PENDING"
    packing, shipping = row["forecast"]["stages"]
    assert packing["historyCount"] == shipping["historyCount"] == 1
    assert packing["historyWaitMinutes"] == 10 and packing["remaining"] == 100
    for resource, limit in ((device, 80), (person, 40)):
        calendar(resource, start, dates[-1], limit)
    calendar(person, dates[1], dates[1], 0)
    for step, day, minutes in ((packing, dates[0], 30), (shipping, dates[4], 40)):
        post(lead, command("plan", orderId=active, revision=0, expectedVersion=row["version"],
                           stageId=step["stageId"], attempt=step["attempt"], day=day,
                           resourceId=device, personId=person, quantity=100, minutes=minutes))
    result = lead.call(path)["data"]["forecast"]
    assert result["status"] == "ESTIMATED" and result["risk"] == "AT_RISK", result
    assert result["finishDate"] == result["committedDate"] == dates[3] and result["shipDate"] == dates[6], result
    calendar(person, dates[1], dates[1], 40)
    revised = lead.call(path)["data"]["forecast"]
    assert revised["finishDate"] == dates[2] and revised["shipDate"] == dates[6] and state() == before

    # An unrecorded BOM line or an unknown receipt invalidates otherwise complete dates.
    env.sql(f"""INSERT INTO pro_workorder_bom(workorder_id,item_id,item_code,item_name,unit_of_measure,
             item_or_product,quantity) VALUES({active},1,'OPS-PIN','合成别针','件','ITEM',10)""")
    kit = f"{ROOT}/kitting/{active}"

    def blocked_by(reason):
        forecast = lead.call(path)["data"]["forecast"]
        assert forecast["status"] == "PENDING" and not forecast.get("finishDate") and not forecast.get("shipDate")
        assert any(reason in text for text in forecast["reasons"]) and state() == before

    blocked_by("物料清单")
    (bom,) = env.admin.call(kit)["data"]["bom"]
    (item,) = env.admin.call(kit, "POST", dict(action="create", requestId=operation(), evidence="合成清单",
                           bomLineId=bom["bomLineId"], material=bom["material"], materialCode=bom["materialCode"],
                           unit=bom["unit"], owner="合成材料岗", requiredQty="10"))["data"]["items"]
    blocked_by("材料实收")
    for qty in ("9", "10"):
        (item,) = env.admin.call(kit, "POST", dict(action="verify", requestId=operation(), evidence="合成清点",
                               id=item["id"], revision=item["revision"], confirmedQty=qty))["data"]["items"]
        if qty == "9":
            blocked_by("缺料")
    ready = lead.call(path)["data"]["forecast"]
    assert ready["finishDate"] == revised["finishDate"] and ready["shipDate"] == revised["shipDate"]
    assert state() == before

    # A legacy rejected parent releases only its accepted sub-batch, then the repaired remainder.
    env.sql(f"""
        START TRANSACTION;
        INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,
            actual_quantity,photo_pass,quantity_pass,reason,reviewed_by,rejected_quantity)
        VALUES({active},{packing["stageId"]},{packing["attempt"]},'OP-ROOT',60,60,0,1,'合成不良',1,10);
        SET @parent=LAST_INSERT_ID();
        INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,expected_quantity,
            actual_quantity,photo_pass,quantity_pass,reason,reviewed_by,source_batch_id,release_kind)
        VALUES({active},{packing["stageId"]},{packing["attempt"]},'OP-INITIAL',50,50,1,1,'',1,@parent,'INITIAL'),
              ({active},{packing["stageId"]},{packing["attempt"]},'OP-RECHECK',10,10,1,1,'',1,@parent,'RECHECK');
        COMMIT;
    """)
    blocked_by("今日及以后已排 100 件")
    repack = lead.call(path)["data"]
    assert repack["forecast"]["stages"][0]["remaining"] == 40
    old = next(b for b in repack["plans"] if b["stageId"] == packing["stageId"])
    terms = dict(orderId=active, revision=0, expectedVersion=repack["version"])
    post(lead, command("voidPlan", id=old["id"], **terms))
    part = command("plan", **terms, day=dates[0], resourceId=device, personId=person, minutes=10,
                   stageId=packing["stageId"], attempt=packing["attempt"], quantity=41)
    denied(state, lambda: post(lead, part), 409)
    post(lead, dict(part, quantity=40))
    assert lead.call(path)["data"]["forecast"]["status"] == "ESTIMATED" and state() == before
