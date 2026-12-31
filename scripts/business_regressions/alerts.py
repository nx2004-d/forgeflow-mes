"""T18/T41. Local alert delivery without UI polling or direct order writes."""
from time import monotonic, sleep
from urllib.parse import urlencode

from .delivery import operation
from .lots import denied, lot, lot_draft, lot_users, open_draft, scan_read_only

PATH = "/mes/workshop/alerts"
STAMP = "FORGEFLOW-N005"


def query(user, order, scope="OPEN", **filters):
    url = PATH + "?" + urlencode(dict(search=order.serial, scope=scope, **filters))
    result = user.client.call(url)["data"]
    assert all(str(r["serialNo"]) == order.serial for r in result["rows"])
    return result


def change(order, who, action, **fields):
    path = f"{PATH}/orders/{order.id}/{action}"
    payload = dict(operationId=operation(), expectedVersion=order.view(who)["version"],
                   reason="合成单核对时间与实物", **fields)
    result = who.client.call(path, "POST", payload)["data"]
    assert result["version"] == payload["expectedVersion"] + 1
    assert who.client.call(path, "POST", payload)["data"] == result
    return result


def check_alerts(env):
    u = lot_users(env)
    draft = lot_draft(env, u, 41, plate=True, quantity=10)
    draft["execution"]["craft"] = draft["productionSheet"]["processRequirements"] = "Die-struck"
    order = open_draft(env, u, draft)
    print("Alerts", order.serial, flush=True)
    worker, qc = u.iron, u.inspect
    claim = order.act(worker, "CLAIM", quantity=10)
    scan_read_only(order, u, worker)
    view = order.view(worker)
    codes = [r["code"] for r in view["steps"]]
    assert codes == ["FORGEFLOW-N%03d" % n for n in [1, 2, 5, 8, 9, 20, 21]], codes
    working = lot(view, "WORKING", 10)
    first = order.act(worker, "REPORT", working, quantity=4, final=False)
    waiting = order.verify(qc, "WAIT_CHECK", 4, first)
    rest = lot(order.view(worker), "WORKING", 6)
    order.act(worker, "PAUSE", rest, reason="本批等材料")
    order.inspect(qc, waiting, 4)
    paused = lot(order.view(worker), "WORKING", 6, action="RESUME")
    order.act(worker, "RESUME", paused, reason="已就绪")
    overview = query(u.boss, order)
    assert {row["code"] for row in overview["rows"]} == {STAMP}
    assert not query(u.copper, order)["rows"]
    assert not any(row["canPause"] or row["canAdjust"] for row in query(u.board, order)["rows"])
    policy = next(p for p in overview["policies"] if p["code"] == STAMP)
    threshold = dict(operationId=operation(), expectedVersion=policy["version"], code=STAMP,
                     operatorMinutes=1, departmentMinutes=2, chiefMinutes=3, reason="仅在隔离库验证逐级升级")
    denied(order.state, lambda: u.board.client.call(PATH + "/policy", "POST", threshold), 403)
    receipt = u.boss.client.call(PATH + "/policy", "POST", threshold)
    assert receipt == u.boss.client.call(PATH + "/policy", "POST", threshold)
    change(order, u.boss, "pause")
    order.reject(worker, order.body(order.view(worker), "REPORT", rest, quantity=6, final=True), 403, 409)
    sleep(2)
    change(order, u.boss, "resume")
    change(order, u.supervisor, "deadline", stageId=rest["stageId"], attemptNo=rest["attemptNo"],
           dueAt="2020-01-01 10:00")
    print("Waiting for background escalation", order.serial, flush=True)
    # Observe the database only, so a GET request cannot generate the reminders.
    query_count = f"SELECT COUNT(*) FROM mes_workshop_notice WHERE workorder_id={order.id} AND lot_id={claim['lotId']}"
    end = monotonic() + 220
    while int(env.sql(query_count)) < 3 and monotonic() < end:
        sleep(5)
    assert int(env.sql(query_count)) == 3, "Expected one notification per escalation level"
    for user, level in [(worker, "OPERATOR"), (u.supervisor, "DEPARTMENT"), (u.boss, "CHIEF")]:
        rows = [row for row in query(user, order, notice="true")["rows"] if row["lotId"] == claim["lotId"]]
        assert any(r["level"] == level and r["pausedSeconds"] >= 2 for r in rows), (level, rows)
    last = order.act(worker, "REPORT", rest, quantity=6, final=True)
    order.inspect(qc, order.verify(qc, "WAIT_CHECK", 6, last), 6)
    assert not [r for r in query(worker, order, notice="true")["rows"] if r["lotId"] == claim["lotId"]]
    history = query(u.boss, order, "HISTORY")["rows"]
    assert history and not any(r["code"] in ("FORGEFLOW-N011", "FORGEFLOW-N026") for r in history)
    assert env.sql(query_count) == "3"
    return f"T18 T41 {order.serial} pause, 3 notices, no coloring"
