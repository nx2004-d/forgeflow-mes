"""Real route supply through packaging and close. No fixture state edits."""
from . import delivery
from .delivery import PACK, SHIP, operation, submit_once
from .lots import lot_users, open_lot_order, lot


def finish_packing(order, users, passed):
    pack = users.pack
    row = order.view(pack)
    assert row["totals"]["qualified"] == passed and passed >= 1000
    (preview,) = pack.client.call(f"{PACK}?search={order.serial}")["data"]
    assert preview["lotBased"] and preview["canAddFinalPhoto"] and not preview["canReview"]
    assert preview["qualifiedQuantity"] == passed
    art = int(order.env.sql(f"SELECT artwork_id FROM mes_order_execution WHERE workorder_id={order.id}"))
    final = delivery.Order(order.env, order.id, int(order.serial), row["designNo"], art, 0, 0)
    path = f"{PACK}/{order.id}"
    proof = final.photo(pack, "PACKAGING", preview["version"])
    ready = submit_once(final, pack, path + "/final-photo", {
        "attemptNo": preview["attemptNo"], "version": preview["version"], "photoId": proof,
    })
    packed = submit_once(final, pack, path + "/boxes", {
        "attemptNo": ready["attemptNo"], "version": ready["version"], "operationId": operation(),
    })
    assert packed["boxedQuantity"] == 1000 and packed["spareQuantity"] == passed - 1000
    return final, proof


def ship_and_close(order, users, passed):
    final, photo = finish_packing(order, users, passed)
    shipper = delivery.operator(order.env, "flsh", "mes:shipping:work", "shipping_operator", "021")
    stranger = delivery.operator(order.env, "flst", "mes:sales:work")
    shipment = delivery.dispatch(final, shipper, users.pack, photo, None, False)
    delivery.confirm(final, users.sales, shipper, stranger, shipment)
    return final


def check_physical(env):
    users = lot_users(env)
    order = open_lot_order(env, users, 13)
    print(f"Physical {order.serial} order 1000, manufacture 1100, loss 80, ship 1000, spare 20", flush=True)
    op, qc, pack = users.iron, users.inspect, users.pack
    order.act(op, "CLAIM", quantity=1100)
    working = lot(order.view(op), "WORKING", 1100)
    order.act(op, "REPORT", working, quantity=1100, final=True)
    waiting = lot(order.view(qc), "WAIT_CHECK", 1100)
    order.inspect(qc, waiting, 1020, 80, reason="核实冲压毛边")
    defect = lot(order.view(qc), "DEFECT", 80)
    order.dispose(qc, defect, "LOSS", "经专检逐件核实，合格件已足数")
    good = lot(order.view(qc), "PASS", 1020)
    order.act(qc, "RELEASE", good, quantity=1020)
    handover = lot(order.view(pack), "HANDOVER", 1020)
    order.act(pack, "RECEIVE", handover, quantity=1020)
    final = lot(order.view(pack), "WAIT_CHECK", 1020)
    order.inspect(pack, final, 1020)
    totals = order.view(users.boss)["totals"]
    assert [totals[k] for k in ("planned", "produced", "loss", "qualified", "spare")] == [1100, 1100, 80, 1020, 20], totals
    ship_and_close(order, users, 1020)
    assert env.sql(f"""
        SELECT state,SUM(quantity) FROM mes_route_lot WHERE workorder_id={order.id} AND quantity>0 GROUP BY state ORDER BY state;
        SELECT flow_status FROM badge_order_flow WHERE workorder_id={order.id};
    """).splitlines() == ["LOSS\t80", "PACKED\t1020", "CLOSED"]
    return f"T07 T28 T30–32 {order.serial} 1100−80=1020, 1000 shipped, 20 held, customer confirmed"
