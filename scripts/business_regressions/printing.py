"""Exercise printing reporting with a real, restricted operator account."""

from datetime import datetime, timedelta, timezone
from secrets import token_hex
from uuid import uuid4


def timestamp(value):
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None:
        # Compose gives both the backend and MySQL the Asia/Shanghai time zone.
        parsed = parsed.replace(tzinfo=timezone(timedelta(hours=8)))
    return int(parsed.timestamp())


def check_printing(env):
    operator_name = f"reg_print_{env.run_id}"
    password = token_hex(10)
    dispatch_name = f"Synthetic dispatch {env.run_id}"
    design_no = f"REG-PRINT-{env.run_id}"
    remark = "Synthetic printing completion"
    target_qty = 7
    role_id = int(env.sql(
        "SELECT role_id FROM sys_role WHERE role_key='printing_operator' "
        "AND status='0' AND del_flag='0'"
    ))
    admin_id = int(env.admin.call("/getInfo")["user"]["userId"])
    env.admin.call("/system/user", "POST", body={
        "userName": operator_name,
        "nickName": f"Synthetic printer {env.run_id}",
        "password": password,
        "status": "0",
        "roleIds": [role_id],
    })
    operator = env.login(operator_name, password)
    identity = operator.call("/getInfo")
    operator_id = int(identity["user"]["userId"])
    assert identity["user"]["userName"] == operator_name, "Authenticated username differs from the test operator"
    assert operator_id != admin_id, "The test operator has the administrator user ID"
    assert identity["roles"] == ["printing_operator"], identity["roles"]
    assert "mes:printing:work" in identity["permissions"], identity["permissions"]
    assert {"mes:printing:manage", "*:*:*"}.isdisjoint(identity["permissions"]), identity["permissions"]

    # The printing queue compares dated orders to the latest order for each design.
    order_id = env.legacy_fixture(
        design_no, "Synthetic printing regression order", order_date=env.sql("SELECT CURRENT_DATE()"),
    )
    env.admin.call("/mes/printing/people", "POST", body={
        "name": dispatch_name,
        "active": True,
    })
    (person_id,) = [
        int(person["id"]) for person in operator.call("/mes/printing/people")["data"]
        if person["name"] == dispatch_name
    ]
    # Seed the dispatch assignment so this check starts at the reporting boundary.
    task_id = int(env.sql(f"""
        START TRANSACTION;
        INSERT INTO mes_print_assignment (record_key, workorder_id, design_no, person_id, source_date)
        VALUES (SHA2('{design_no}', 256), {order_id}, '{design_no}', {person_id}, CURRENT_DATE());
        INSERT INTO mes_print_task (assignment_id, color_raw, color_display, color_key,
                                   production_type, task_status, target_qty)
        VALUES (LAST_INSERT_ID(), 'Synthetic Blue', 'Synthetic Blue', 'synthetic blue',
                'SAMPLE', 'READY', {target_qty});
        SET @task_id = LAST_INSERT_ID();
        INSERT INTO mes_print_order_state (workorder_id, print_status) VALUES ({order_id}, 'READY');
        COMMIT;
        SELECT @task_id;
    """))

    task_url = f"/mes/printing/tasks?status=ALL&search={design_no}"
    history_url = f"/mes/printing/tasks/{task_id}/history"
    (before,) = operator.call(task_url)["data"]["rows"]
    assert before["id"] == task_id and before["workorderId"] == order_id, before
    assert before["personId"] == person_id and before["personName"] == dispatch_name, before
    assert before["status"] == before["overallStatus"] == "READY", before
    assert before["completedQty"] == 0 and before["targetQty"] == target_qty, before
    assert before["startedAt"] is None and before["completedAt"] is None, before
    assert operator.call(history_url)["data"] == [], "New task already has history"

    operation_id = str(uuid4())
    earliest = int(env.sql("SELECT UNIX_TIMESTAMP()"))
    receipt = operator.call("/mes/printing/report", "POST", body={
        "operationId": operation_id,
        "status": "DONE",
        "quantity": target_qty,
        "remark": remark,
        "items": [{"id": task_id, "version": before["version"]}],
    })["data"]
    latest = int(env.sql("SELECT UNIX_TIMESTAMP()"))
    assert receipt["count"] == 1, receipt

    (after,) = operator.call(task_url)["data"]["rows"]
    assert after["id"] == task_id and after["workorderId"] == order_id, after
    assert after["personId"] == person_id and after["personName"] == dispatch_name, after
    assert after["status"] == after["overallStatus"] == "DONE", after
    assert after["completedQty"] == target_qty and after["version"] == before["version"] + 1, after
    (event,) = operator.call(history_url)["data"]
    assert event["operatorName"] == operator_name and event["personName"] == dispatch_name, event
    assert event["eventType"] == "REPORT" and event["oldStatus"] == "READY", event
    assert event["newStatus"] == "DONE" and event["quantity"] == target_qty, event
    assert event["remark"] == remark, event
    assert event["startedAt"] == after["startedAt"] and event["completedAt"] == after["completedAt"], event
    started = timestamp(event["startedAt"])
    completed = timestamp(event["completedAt"])
    occurred = timestamp(event["occurredAt"])
    assert earliest <= occurred <= latest, event
    # MySQL DATETIME rounds fractional seconds set by Java while CURRENT_TIMESTAMP
    # records whole seconds, so the report can round to one second after the event.
    assert earliest <= started <= completed <= occurred + 1, event

    persisted = env.sql(f"""
        SELECT e.event_id, e.operator_id, e.person_id, o.receipt_count
          FROM mes_print_event AS e
          JOIN mes_print_operation AS o ON o.operator_id = e.operator_id
         WHERE e.task_id = {task_id} AND o.operation_id = '{operation_id}'
    """)
    assert persisted.split("\t") == [str(event["id"]), str(operator_id), str(person_id), "1"], persisted
    return (
        f"one READY -> DONE event at {event['occurredAt']}, quantity {target_qty}, "
        "persisted operator distinct from dispatch assignee"
    )
