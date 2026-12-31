"""Use the live cost ledger and kitting endpoints on two isolated, synthetic customer orders."""
from hashlib import sha256
from json import dumps, loads

from .delivery import operation
from .intake import actor
from .lot_revision import decide, proposal, review
from .lots import denied, lot_users, open_lot_order, parallel, race
from .operations_insight import ROOT, post


KINDS = ("MATERIAL", "LABOR", "MACHINE", "OUTSOURCE", "SCRAP", "REWORK", "OTHER")


def check_cost_variance(env):
    if not env.project.startswith("forgeflow-collab-test-"):
        raise ValueError("Cost tests require a dedicated test suffix")
    users = lot_users(env)
    manager = actor(env, "cvpm", ["mes:route:manage", "mes:pro:workorder:query"]).client
    order = open_lot_order(env, users, 78, quantity=10)
    other = open_lot_order(env, users, 79, quantity=10)
    before = order.state(), other.state()
    detail = f"{ROOT}/orders/{order.id}"
    kit = f"{ROOT}/kitting/{order.id}"

    def read():
        return env.admin.call(detail)["data"]

    def account():
        result = read()
        return result["costVariance"], result["costs"]

    def variance():
        return read()["costVariance"]

    def row(kind):
        return next(r for r in variance()["rows"] if r["kind"] == kind)

    def command(action, **fields):
        return dict(action=action, orderId=order.id, operationId=operation(), note="合成凭证", **fields)

    def save(body):
        return post(env.admin, body)

    def item(action, **fields):
        return env.admin.call(kit, "POST", dict(action=action, requestId=operation(),
                              evidence="合成领料凭据", **fields))["data"]

    first, costs = account()
    assert not costs and not first["history"] and int(first["budgetVersion"]) == 0
    assert tuple(r["kind"] for r in first["rows"]) == KINDS
    assert all(r["missing"] and all(r.get(k) is None for k in ("actual", "budget", "variance"))
               for r in first["rows"])
    assert all(first["totals"].get(k) is None for k in ("budget", "actual", "variance"))
    amounts = dict(zip(KINDS, ["10", "2", "3", "4", "0", "1", "0"]))
    partial = command("costBudget", scopeVersion=first["scopeVersion"], budgetVersion=0,
                      amounts=dict(amounts, LABOR=None))
    for client in (manager, users.iron.client):
        denied(account, lambda: client.call(detail), 403)
        denied(account, lambda: post(client, partial), 403)
        denied(account, lambda: client.call(kit), 403)
    for bad in ("-1", "1.005", "10000000000000000", "4e1"):
        denied(account, lambda: save(dict(partial, amounts=dict(amounts, OTHER=bad))), 400)
    denied(account, lambda: save(dict(partial, scopeVersion="0" * 64)), 409)
    parallel(lambda: save(partial), lambda: save(partial))
    assert len(variance()["history"]) == 1
    assert variance()["totals"].get("budget") is None and row("LABOR").get("budget") is None
    assert row("SCRAP")["budget"] == "0.00" and row("SCRAP").get("actual") is None
    denied(account, lambda: save(dict(partial, amounts=amounts)), 409)

    # Use existing kitting events. A confirmed quantity with no invoice is still an unknown cost.
    (line,) = item("create", material="合成铁料", unit="件", owner="材料岗", requiredQty="10")["items"]
    for amount in (None, "11.30", "11.20"):
        state = item("verify", id=line["id"], revision=line["revision"], confirmedQty="10", actualCost=amount)
        (line,) = state["items"]
        assert row("MATERIAL").get("actual") == amount
    assert [loads(e["snapshot"]).get("actualCost") for e in state["events"][:3]] == ["11.20", "11.30", None]
    scope = variance()["scopeVersion"]
    budgets = [command("costBudget", scopeVersion=scope, budgetVersion=1, amounts=amounts) for _ in range(2)]
    budgets[1]["amounts"] = dict(amounts, OUTSOURCE="5")
    winner, _ = race(lambda: save(budgets[0]), lambda: save(budgets[1]))
    save(budgets[winner])
    assert len(variance()["history"]) == 2
    if winner:
        save(command("costBudget", scopeVersion=scope, budgetVersion=2, amounts=amounts))
    assert variance()["totals"]["budget"] == "20.00"
    assert variance()["totals"].get("variance") is None

    def actual(kind, price, units="1", **fields):
        return command("cost", kind=kind, scopeVersion=scope, units=units, unitPrice=price, **fields)

    denied(account, lambda: save(actual("MATERIAL", "1")), 400)
    labor = actual("LABOR", "1.005", units="2")
    parallel(lambda: save(labor), lambda: save(labor))
    denied(account, lambda: save(dict(labor, unitPrice="8")), 409)
    denied(account, lambda: save(dict(labor, orderId=other.id)), 409)
    (original,) = read()["costs"]
    assert original["amount"] == "2.01"
    # A half cent on each machine line is rounded on the line, never after summation.
    for kind, price in [("MACHINE", "1.005"), ("MACHINE", "1.995"), ("OUTSOURCE", "4"),
                        ("REWORK", "1"), ("SCRAP", "0")]:
        save(actual(kind, price))
    assert row("MACHINE")["actual"] == "3.01"
    assert variance()["totals"].get("variance") is None and row("OTHER")["missing"]
    save(actual("OTHER", "0"))
    total = variance()["totals"]
    assert total["actual"] == "21.22" and total["variance"] == "1.22"
    assert row("MATERIAL")["variance"] == "1.20" and row("SCRAP")["variance"] == "0.00"
    assert "costVariance" not in manager.call(detail + "/planning")["data"]

    correction = actual("LABOR", "2.50", replacesId=original["id"])
    denied(account, lambda: save(dict(correction, orderId=other.id)), 409, 404)
    denied(account, lambda: save(dict(correction, units="-1")), 400)
    assert variance()["totals"]["actual"] == "21.22"
    save(correction)
    save(correction)
    summary, entries = account()
    assert summary["totals"]["actual"] == "21.71" and summary["totals"]["variance"] == "1.71"
    old = next(e for e in entries if e["id"] == original["id"])
    new = next(e for e in entries if e.get("replacesId") == old["id"])
    assert old["voidBy"] and old["voidReason"] and old["voidAt"] and old["replacedById"] == new["id"]
    denied(account, lambda: save(command("voidCost", id=old["id"])), 409)
    revoke = command("voidCost", id=new["id"], scopeVersion=scope)
    denied(account, lambda: post(manager, revoke), 403)
    parallel(lambda: save(revoke), lambda: save(revoke))
    denied(account, lambda: save(dict(revoke, note="改动的冲销理由")), 409)
    assert row("LABOR").get("actual") is None and variance()["totals"].get("variance") is None
    assert len(read()["costs"]) == len(entries)
    # This second order has one known material and a BOM line not yet copied into its own ledger.
    other_detail = f"{ROOT}/orders/{other.id}"
    assert not env.admin.call(other_detail)["data"]["costs"]
    other_kit = f"{ROOT}/kitting/{other.id}"
    (film,) = env.admin.call(other_kit, "POST", dict(action="create", requestId=operation(),
                            evidence="合成物料", material="合成底片", unit="件", owner="材料岗",
                            requiredQty="10"))["data"]["items"]
    env.admin.call(other_kit, "POST", dict(action="verify", requestId=operation(), evidence="合成采购记录",
                   id=film["id"], revision=film["revision"], confirmedQty="10", actualCost="4.00"))
    assert env.admin.call(other_detail)["data"]["costVariance"]["rows"][0]["actual"] == "4.00"
    env.sql(f"""INSERT INTO pro_workorder_bom(workorder_id,item_id,item_code,item_name,unit_of_measure,
              item_or_product,quantity) VALUES({other.id},1,'SYN-BOM','合成别针','件','ITEM',10)""")
    other_read = env.admin.call(other_detail)["data"]
    assert int(other_read["missingBom"]) == 1
    assert other_read["costVariance"]["rows"][0]["knownActual"] == "4.00"
    assert other_read["costVariance"]["rows"][0].get("actual") is None
    assert other_read["costVariance"]["rows"][0]["missing"]
    shared = actual("OTHER", "0")
    duplicate = dict(shared, orderId=other.id, scopeVersion=other_read["costVariance"]["scopeVersion"])
    accepted, _ = race(lambda: save(shared), lambda: save(duplicate))
    save((shared, duplicate)[accepted])
    combined = read()["costs"] + env.admin.call(other_detail)["data"]["costs"]
    assert sum(e["operationId"] == shared["operationId"] for e in combined) == 1
    active = next(e for e in read()["costs"] if not e.get("voidAt"))
    denied(account, lambda: save(command(" voidCost ", id=active["id"])), 400)
    denied(account, lambda: save(command(" cost ", id=active["id"])), 400)
    assert (order.state(), other.state()) == before

    # A pre-upgrade actual has the old request hash and no row in the new operation table.
    # Replaying it must not add a second row or assert that its scope was verified.
    legacy = command("cost", kind="LABOR", units="1", unitPrice="7.01")
    serialized = dumps(legacy, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
    digest = sha256(serialized).hexdigest()
    env.sql(f"""INSERT INTO mes_ops_cost(workorder_id,kind,units,unit_price,note,created_by,created_at,
              operation_id,request_hash) VALUES({order.id},'LABOR',1,7.01,'合成凭证',1,NOW(),
              '{legacy["operationId"]}','{digest}')""")
    previous = account()
    save(legacy)
    assert account() == previous and row("LABOR")["knownActual"] == "7.01"
    assert row("LABOR").get("actual") is None and variance()["totals"].get("variance") is None
    legacy_id = next(c["id"] for c in read()["costs"] if c["operationId"] == legacy["operationId"])
    save(command("voidCost", id=legacy_id))
    save(command("cost", kind="LABOR", units="1", unitPrice="2"))
    assert row("LABOR").get("actual") is None and row("LABOR")["knownActual"] == "2.00"
    denied(account, lambda: save(command("cost", kind="SCRAP", units="1", unitPrice="0")), 409)
    denied(account, lambda: save(command("cost", kind="REWORK", units="1", unitPrice="0")), 409)
    assert (order.state(), other.state()) == before

    # Change quantity through the real proposal/approval endpoints. No reuse of the old order basis.
    judge = actor(env, "cvapp", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    change = proposal(order, users, {"productionSheet": {"quantity": 12}})
    approved = decide(order, judge, review(order, judge, change))
    assert approved["state"] == "ACTIVE" and approved["revision"] == 2
    changed = variance()
    assert changed["scopeVersion"] != scope and changed["history"][0]["stale"]
    assert changed["totals"].get("budget") is None and changed["totals"].get("variance") is None
    denied(account, lambda: save(actual("MACHINE", "8.00")), 409)
    assert all(c["stale"] for c in read()["costs"] if not c.get("voidAt"))
    return (f"{order.serial} budget 20.00 vs 21.22, corrected to 21.71, void restores unknown, "
            f"{other.serial} missing BOM, separate receipts, legacy replay and version 2 require verification")
