"""T35 and T37 with ordinary test logins, real lot ids and deterministic synthetic PNGs."""

from dataclasses import dataclass
from hashlib import sha256
from io import BytesIO
import json
from random import Random

from PIL import Image, ImageDraw

from .delivery import operation, operator, read_photo
from .execution import ROOT as ORDERS, act, upload
from .intake import CLERK, actor
from .lots import denied, lot_draft, open_draft, production_only, rejection
from .processing import processing_users
from .processing_edges import upload_form


@dataclass(frozen=True)
class Target:
    order: object
    receipt: dict
    inspector: object
    batch: dict
    proof: int
    request: dict
    artwork: int
    private: str


def target(env, u, index, material):
    draft = lot_draft(env, u, index, material=material, quantity=10)
    private = f"PRIVATE-{index}-{env.run_id}"
    draft["productionSheet"].update(clientName=private, deliveryNote=private, clientCode=private)
    draft["orderInfo"]["remark"] = private
    order = open_draft(env, u, draft)
    if material == "铁":
        qc = u.inspect
        claim = order.act(u.iron, "CLAIM", quantity=10)
        work = order.verify(u.iron, "WORKING", 10, claim)
        receipt = order.act(u.iron, "REPORT", work, quantity=10, final=True)
    else:
        qc = u.alloy
        sent = order.act(u.maker, "SEND", supplier="合成压铸厂", quantity=10)
        outside = order.verify(qc, "OUTSIDE", 10, sent)
        receipt = order.act(qc, "RECEIVE", outside, quantity=10)
    batch = order.verify(qc, "WAIT_CHECK", 10, receipt, "CHECK")
    proof = order.photo(qc, batch, replay=True)
    request = order.body(order.view(qc), "CHECK", batch, quantity=10, passed=10, rejected=0, photoId=proof)
    business = u.clerk.client.call(f"{ORDERS}/{order.id}")["data"]
    assert business["productionSheet"]["clientName"] == business["orderInfo"]["remark"] == private
    return Target(order, receipt, qc, batch, proof, request, business["execution"]["artworkId"], private)


def check_role_matrix(env):
    """Each actor faces a live, otherwise valid action in another department or material group."""
    u = processing_users(env)
    steel = target(env, u, 61, "铁")
    alloy = target(env, u, 62, "锌合金")
    reviewer = actor(env, "rsrev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    roles = [
        ("entry", u.clerk, steel), ("order-review", reviewer, steel), ("sales", u.sales, steel),
        ("other-sales", operator(env, "rssal", "mes:sales:work"), steel),
        ("mould", u.maker, steel), ("iron", u.iron, alloy), ("other-metal", u.copper, steel),
        ("stamping-qc", u.inspect, alloy), ("other-metal-qc", u.other, steel), ("alloy-qc", u.alloy, steel),
        ("plating-qc", u.plater, steel), ("plating-legacy", u.legacy, steel),
        ("color-lead", u.lead, steel), ("painter", u.painter, steel), ("color-qc", u.color_qc, steel),
        ("print-qc", u.printer, steel),
        ("printing-legacy", operator(env, "rsprt", "mes:printing:work", workshop="017"), steel),
        ("packaging", u.pack, steel),
        ("shipping", operator(env, "rssh", "mes:shipping:work", "shipping_operator", "021"), steel),
        ("service-judge", operator(env, "rsjd", "mes:service:judge"), steel),
        ("department", u.supervisor, alloy), ("chief", u.boss, steel), ("board", u.board, steel),
    ]
    assert len({account.id for _, account, _ in roles}) == len(roles)
    snapshots = {item.order.id: item.order.state() for item in (steel, alloy)}
    for name, account, item in roles:
        print(f"Scope {name} on {item.order.material}", flush=True)
        order = item.order
        current = snapshots[order.id]
        assert current == order.state()

        def forbidden(label, attempt, *codes):
            try:
                attempt()
            except AssertionError as exc:
                rejection(exc, codes or (403, 404))
            else:
                raise AssertionError(f"{name} obtained unauthorized {label}")
            assert current == order.state(), f"Rejected {name} {label} changed production"

        client = account.client
        path = f"{ORDERS}/{order.id}"
        if account not in (u.clerk, reviewer):
            forbidden("customer detail", lambda: client.call(path))
            forbidden("serial lookup", lambda: client.call(f"{ORDERS}/resolve?serialNo={order.serial}"))
            forbidden("order artwork", lambda: client.call(f"{path}/artworks/{item.artwork}/content"))
        else:
            assert client.call(path)["data"]["orderInfo"]["remark"] == item.private
            read_photo(account, f"{path}/artworks/{item.artwork}/content")
        if account is not u.clerk:
            forbidden("production sheet", lambda: client.call(path + "/production-sheet"))
        else:
            assert client.call(path + "/production-sheet")["data"]["workorderId"] == order.id
        if account in (u.pack, u.boss):
            # Packaging is on the route, and the chief may supervise the order. Neither can sign a foreign inspection.
            view = order.view(account)
            production_only(view)
            assert item.private not in json.dumps(view, ensure_ascii=False)
            assert all("CHECK" not in row["actions"] and not row.get("photoId") for row in view["lots"])
            if account is u.pack:
                assert not any(row.get("ownerId") or row.get("ownerName") for row in view["lots"])
                read_photo(account, order.path + "/artwork")
        else:
            forbidden("lot detail", lambda: client.call(order.path))
        if account is not u.pack:
            forbidden("route artwork", lambda: client.call(order.path + "/artwork"))
        forbidden("inspection photo", lambda: client.call(f"{order.path}/photos/{item.proof}"))
        forbidden("foreign receipt", lambda: order.receipt(account, item.receipt["operationId"]))
        form = upload_form(order, item.inspector, item.batch, "INSPECT")
        forbidden("upload", lambda: client.call(order.path + "/photos", "POST", form=form), 403)
        forbidden("check", lambda: order.request(account, item.request), 403)

    def both():
        return steel.order.state(), alloy.order.state()

    for item, foreign in ((steel, alloy), (alloy, steel)):
        order = item.order
        # Here the caller *can* inspect the target. Only the supplied lot, photo or operation belongs elsewhere.
        for wrong in (dict(item.request, lotId=foreign.batch["lotId"]),
                      dict(item.request, photoId=foreign.proof),
                      dict(item.request, operationId=foreign.receipt["operationId"])):
            denied(both, lambda: order.request(item.inspector, wrong), 409)
        denied(both, lambda: order.receipt(item.inspector, foreign.receipt["operationId"]), 404)
    assert both() == (snapshots[steel.order.id], snapshots[alloy.order.id])
    for item in (steel, alloy):
        receipt = item.order.submit(item.inspector, item.request)
        assert receipt["photoId"] == item.proof
        item.order.verify(item.inspector, "PASS", 10, receipt)
        assert item.order.request(item.inspector, item.request) == receipt
    return len(roles)


def badge_image(tag, tint=0, inverse=False):
    """An in-memory test grid. Tint changes every pixel while retaining the pattern."""
    rng = Random(tag)
    image = Image.new("RGB", (128, 128))
    drawing = ImageDraw.Draw(image)
    for y in range(0, 128, 16):
        for x in range(0, 128, 16):
            value = (40 if rng.choice((True, False)) != inverse else 184) + tint
            drawing.rectangle((x, y, x + 15, y + 15), fill=(value, value, value))
    result = BytesIO()
    image.save(result, format="PNG")
    return result.getvalue()


def historical_source(env, clerk, number, image):
    """Only pre-existing history is staged. Its picture still enters via the normal upload API."""
    design = f"SIM-{env.run_id}-{number}"
    oid = env.legacy_fixture(design, "合成相似图比对")
    drawing = upload(clerk, f"{ORDERS}/{oid}", image)
    env.sql(f"""
        START TRANSACTION;
        UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW() WHERE workorder_id={oid};
        UPDATE badge_order_flow SET flow_status='CLOSED',current_stage_id=NULL WHERE workorder_id={oid};
        UPDATE pro_workorder SET status='FINISHED' WHERE workorder_id={oid} AND design_no='{design}';
        COMMIT;
    """)
    return oid, drawing


def check_similar(env):
    """Choose the less similar of two genuine matches, then repeat the uploads and check the audit trail."""
    u = processing_users(env)
    clerk = u.clerk
    peer = actor(env, "rscl", CLERK)
    query = badge_image(env.run_id)
    images = [badge_image(env.run_id, 12), badge_image(env.run_id, 30), badge_image(env.run_id, inverse=True)]
    assert len({sha256(image).digest() for image in [query, *images]}) == 4
    sources = [historical_source(env, clerk, index, image) for index, image in enumerate(images)]
    original_ids = ",".join(str(oid) for oid, _ in sources)
    op = operation()
    endpoint = ORDERS + "/execution/candidates"
    form = dict(operationId=op, file=("customer.png", "image/png", query))
    draft = lot_draft(env, u, 63, quantity=10)
    serial = int(draft["serialNo"])

    def originals():
        return env.sql(f"""
            SELECT w.workorder_id,w.data_version,w.quantity,w.status,f.flow_status,f.version,a.artwork_id,a.sha256,a.status
            FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id) JOIN pro_workorder_artwork a USING(workorder_id)
            WHERE w.workorder_id IN ({original_ids}) ORDER BY w.workorder_id,a.artwork_id
        """)

    def snapshot():
        return originals(), env.sql(f"""
            SELECT * FROM mes_artwork_search WHERE search_id='{op}';
            SELECT w.workorder_id,w.data_version,w.reorder_source_id,f.version,e.state,e.artwork_id,a.artwork_id,a.sha256
            FROM pro_workorder w LEFT JOIN badge_order_flow f USING(workorder_id) LEFT JOIN mes_order_execution e USING(workorder_id)
            LEFT JOIN pro_workorder_artwork a USING(workorder_id) WHERE w.serial_no BETWEEN {serial} AND {serial+1}
            ORDER BY w.workorder_id,a.artwork_id;
        """)

    before = originals()
    result = clerk.client.call(endpoint, "POST", form=form)["data"]
    assert result["searchId"] == op
    candidates = [row for row in result["candidates"] if row["workorderId"] in {oid for oid, _ in sources}]
    assert [(row["workorderId"], row["artworkId"]) for row in candidates] == sources[:2]
    top, chosen = candidates
    assert 82 <= chosen["similarity"] < top["similarity"] < 100
    print(f"Scope similar photos {top['similarity']} and {chosen['similarity']}, choose second", flush=True)
    for row, content in zip(candidates, images[:2]):
        headers, actual = clerk.client.request(row["artworkUrl"])
        assert headers.get_content_type() == "image/png" and actual == content
    assert env.sql(f"""
        SELECT actor,image_hash,new_order_id,source_order_id,decided_at FROM mes_artwork_search WHERE search_id='{op}';
        SELECT COUNT(*) FROM pro_workorder WHERE serial_no={serial}
    """).splitlines() == [f"{clerk.id}\t{sha256(query).hexdigest()}\tNULL\tNULL\tNULL", "0"]
    pending = snapshot()
    assert clerk.client.call(endpoint, "POST", form=form)["data"] == result and snapshot() == pending
    denied(snapshot, lambda: peer.client.call(endpoint, "POST", form=form), 409)
    draft["execution"].update(searchId=op, reuse=True, artworkSha256=sha256(images[1]).hexdigest())
    draft["productionSheet"]["designNo"] = chosen["designNo"]
    draft["reorderSourceId"] = chosen["workorderId"]
    invalid = dict(draft, createOperationId=operation(), reorderSourceId=sources[2][0])
    denied(snapshot, lambda: clerk.client.call(ORDERS, "POST", invalid), 409)
    denied(snapshot, lambda: peer.client.call(ORDERS, "POST", dict(draft, createOperationId=operation())), 409)
    created = clerk.client.call(ORDERS, "POST", draft)["data"]
    oid = created["workorderId"]
    state = created["execution"]
    assert state["state"] == "WAIT_ARTWORK" and not state.get("artworkId")
    assert oid not in {source for source, _ in sources}
    repeated = dict(draft, serialNo=str(serial + 1), createOperationId=operation())
    denied(snapshot, lambda: clerk.client.call(ORDERS, "POST", repeated), 409)
    path = f"{ORDERS}/{oid}"
    fields = dict(operationId=operation(), file=("drawing.png", "image/png", images[1]))
    drawing = clerk.client.call(path + "/artworks", "POST", form=fields)["data"]["artworkId"]
    uploaded = snapshot()
    assert clerk.client.call(path + "/artworks", "POST", form=fields)["data"]["artworkId"] == drawing
    assert snapshot() == uploaded
    wrong = dict(fields, file=("drawing.png", "image/png", images[0]))
    denied(snapshot, lambda: clerk.client.call(path + "/artworks", "POST", form=wrong), 409)
    bound = act(clerk, path, "bind", state["version"], serialNo=draft["serialNo"], designNo=chosen["designNo"],
                artworkId=drawing)
    assert bound["artworkId"] == drawing and bound["state"] == "ACTIVE"
    assert env.sql(f"""
        SELECT a.actor,a.new_order_id,a.source_order_id,a.decided_at IS NOT NULL,w.reorder_source_id,
               e.artwork_id,p.sha256 FROM mes_artwork_search a JOIN pro_workorder w ON w.workorder_id=a.new_order_id
        JOIN mes_order_execution e ON e.workorder_id=w.workorder_id JOIN pro_workorder_artwork p ON p.workorder_id=w.workorder_id
        WHERE a.search_id='{op}'
    """) == f"{clerk.id}\t{oid}\t{chosen['workorderId']}\t1\t{chosen['workorderId']}\t{drawing}\t{sha256(images[1]).hexdigest()}"
    assert originals() == before
    return top["similarity"], chosen["similarity"]


def check_role_scope(env):
    roles = check_role_matrix(env)
    first, selected = check_similar(env)
    return f"T35 {roles} role cases, T37 similar candidates {first}/{selected}, second chosen and retained"
