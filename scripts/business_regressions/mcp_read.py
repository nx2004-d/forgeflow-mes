"""Exercise independent read-only grants against the pinned synthetic HTTP environment."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone, timedelta
import json
from urllib.error import HTTPError
from urllib.request import Request

from .access import denied
from .intake import actor

GRANTS = "/mes/mcp/grants"
TOOLS = ["order_progress", "order_blockers", "order_owners", "daily_production",
         "delivery_risk", "quality_exceptions", "outsourcing_batches"]


def check_mcp_read(env):
    if not env.project.startswith("forgeflow-collab-test-"):
        raise ValueError("Needs a dedicated synthetic project")
    admin = env.admin
    manager = actor(env, "mcpm", ["mes:route:manage", "mes:pro:workorder:list"])
    clerk = actor(env, "mcpc", ["mes:pro:workorder:list"])
    work = env.legacy_fixture("MCP-" + env.run_id, "PRIVATE-MCP-" + env.run_id)
    other = env.legacy_fixture("LIMIT-" + env.run_id, "OTHER-MCP-" + env.run_id)
    serial = env.sql(f"SELECT serial_no FROM pro_workorder WHERE workorder_id={work}")
    excluded = env.sql(f"SELECT serial_no FROM pro_workorder WHERE workorder_id={other}")

    def business():
        return env.sql(f"""SELECT f.current_stage_id,f.version,w.status,w.quantity,
               (SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id={work}),
               (SELECT COUNT(*) FROM mes_route_movement WHERE workorder_id={work})
               FROM pro_workorder w JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.workorder_id={work}""")

    def message(method, params=None):
        return {"jsonrpc": "2.0", "id": 7, "method": method, "params": params or {}}

    def request(token, data, expected=200, **extra):
        headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
                   "MCP-Protocol-Version": "2025-11-25", **extra}
        if token:
            headers["Authorization"] = "Bearer " + token
        req = Request(env.api + "/mcp/mes", json.dumps(data).encode(), headers, method="POST")
        try:
            response = admin.opener.open(req, timeout=40)
        except HTTPError as error:
            response = error
        with response:
            assert response.status == expected, (response.status, expected, "MCP response")
            raw = response.read()
            assert not token or token.encode() not in raw
            if expected == 202:
                assert not raw
            if expected != 200:
                return response.status
            assert "no-store" in response.headers.get("Cache-Control", "")
            obj = json.loads(raw)
            assert obj.get("jsonrpc") == "2.0" and obj.get("id") == 7
            assert "PRIVATE-MCP" not in str(obj) and excluded not in str(obj)
            for blocked in ("password", "phonenumber", "email", "clientName", "storageKey", "token_digest",
                            "artworkId", "photoId", "photoKey", "attachment", "trackingNo", "customer",
                            "costVariance", "unitPrice", "materialCost", "knownActual", "budgetVersion"):
                assert blocked not in str(obj), blocked
            return obj

    def issue(owner, tools, hours=1):
        return admin.call(GRANTS, "POST", {"ownerId": str(owner), "serials": [serial], "hours": hours, "tools": tools})["data"]

    def call(token, name, args):
        return request(token, message("tools/call", {"name": name, "arguments": args}))

    before = business()
    denied(lambda: clerk.client.call(GRANTS), 403)
    denied(lambda: manager.client.call(GRANTS), 403)
    denied(lambda: issue(clerk.id, ["order_progress"]), 403)
    denied(lambda: issue(1, ["order_progress"], 25), 400)
    denied(lambda: issue(1, ["report_progress"]), 400)
    request(None, message("tools/list"), 401)
    request(admin.token, message("tools/list"), 401)
    response = issue(manager.id, TOOLS)
    key, identifier = response["token"], int(response["grantId"])
    try:
        page=admin.call(GRANTS+"?activeOnly=true")["data"]
        assert key not in str(page) and page["currentOwner"] == "1"
        assert any(int(g["grantId"]) == identifier for g in page["grants"])
        older=admin.call(GRANTS+"?before="+str(identifier))["data"]
        assert all(int(g["grantId"]) < identifier for g in older["grants"])
        denied(lambda: admin.call(GRANTS+"?before=0"), 400)
        request(key, message("tools/list"), 403, Origin="https://invalid.example")
        request(key, message("tools/list"), 400, **{"MCP-Protocol-Version": "unknown"})
        request(key, [message("tools/list")], 400)
        info = request(key, message("initialize", {"protocolVersion": "2025-11-25", "capabilities": {},
            "clientInfo": {"name": "mes-synthetic", "version": "1"}}))["result"]
        assert set(info["capabilities"]) == {"tools"}
        request(key, {"jsonrpc": "2.0", "method": "notifications/initialized"}, 202)
        tools = request(key, message("tools/list"))["result"]["tools"]
        assert {t["name"] for t in tools} == set(TOOLS)
        assert all(t["annotations"]["readOnlyHint"] and not t["inputSchema"]["additionalProperties"] for t in tools)
        assert request(key, message("resources/read"))["error"]["code"] == -32601
        for name in TOOLS:
            daily = name == "daily_production"
            day = datetime.now(timezone(timedelta(hours=8))).date().isoformat()
            result = call(key, name, {"date": day} if daily else {"serialNo": serial})["result"]
            value = result["structuredContent"]
            assert value["asOf"] and value["timezone"] == "Asia/Shanghai" and "sourceRecords" in value
            assert value["scope"]["serialNos"] == [serial] if daily else value["scope"]["serialNo"] == serial
            assert "isError" in result and not result["isError"]
            if name == "delivery_risk":
                assert not value.get("finishDate") and not value.get("shipDate") and value.get("reasons")
        assert call(key, "order_progress", {"serialNo": excluded})["error"]["code"] == -32001
        assert call(key, "order_progress", {"serialNo": serial, "extra": "unapproved"})["error"]["code"] == -32602
        assert call(key, "daily_production", {"date": "2026-02-30"})["error"]["code"] == -32602
        assert call(key, "write_order", {"serialNo": serial})["error"]["code"] == -32001
        admin.call("/system/user/changeStatus", "PUT", {"userId": manager.id, "status": "1"})
        request(key, message("tools/list"), 401)
        admin.call("/system/user/changeStatus", "PUT", {"userId": manager.id, "status": "0"})
        request(key, message("tools/list"), 401)
    finally:
        admin.call(GRANTS + "/" + str(identifier), "DELETE")
    rate = issue(1, ["order_progress"])
    restricted = rate["token"]
    rid = int(rate["grantId"])
    try:
        only = request(restricted, message("tools/list"))["result"]["tools"]
        assert [entry["name"] for entry in only] == ["order_progress"]
        assert call(restricted, "order_owners", {"serialNo": serial})["error"]["code"] == -32001
        # Begin at the last available slot of a synthetic grant, then contend on the same row.
        def contend(_):
            req = Request(env.api + "/mcp/mes", json.dumps(message("ping")).encode(),
                          {"Content-Type": "application/json", "Authorization": "Bearer " + restricted,
                           "Accept": "application/json, text/event-stream"}, method="POST")
            try:
                with admin.opener.open(req, timeout=40) as r:
                    return r.status
            except HTTPError as error:
                error.close()
                return error.code
        for _ in range(3):
            slot = env.sql(f"""UPDATE mes_mcp_grant SET minute_slot=FLOOR(UNIX_TIMESTAMP()/60),calls=29
                              WHERE grant_id={rid} AND issued_by=1;
                              SELECT minute_slot FROM mes_mcp_grant WHERE grant_id={rid}""")
            with ThreadPoolExecutor(max_workers=3) as pool:
                codes = sorted(pool.map(contend, range(3)))
            actual = env.sql(f"SELECT minute_slot,calls FROM mes_mcp_grant WHERE grant_id={rid}").split("\t")
            if actual[0] == slot:
                assert codes == [200, 429, 429] and actual[1] == "30", codes
                break
        else:
            raise AssertionError("Unstable isolated test clock")
    finally:
        admin.call(GRANTS + "/" + str(rid), "DELETE")
    request(restricted, message("tools/list"), 401)
    assert business() == before
    audit = env.sql(f"SELECT DISTINCT outcome FROM mes_mcp_audit WHERE grant_id IN ({identifier},{rid})")
    assert {"OK", "DENIED", "ISSUED", "REVOKED", "RATE_LIMIT", "INVALID_INPUT"} <= set(audit.splitlines())
    return "7 scoped tools, isolation, account and grant revocation, quota race, audit, no business change"
