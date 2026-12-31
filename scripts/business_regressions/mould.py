"""HTTP checks for assigned mould work on disposable synthetic orders only."""
import re
from dataclasses import replace
from hashlib import sha256
from urllib.parse import urlencode

from .delivery import IMAGE, operation, operator
from .execution import ALT, act, create_bound, order_data, reject, upload as upload_artwork
from .intake import actor, intake_users

ROOT = "/mes/mould-intake"


def historical_order(env):
    """Prefer the closed order from this run's delivery checks; allow running this scenario alone."""
    source = env.sql(f"""
        SELECT w.workorder_id FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id)
        JOIN mes_customer_confirmation c USING(workorder_id)
        WHERE w.design_no='CI-SPARE-{env.run_id.upper()}' AND f.flow_status='CLOSED'
    """)
    if source:
        return int(source)
    draft = order_data(env, 6)
    path, _ = create_bound(env, draft)
    order = int(path.rsplit("/", 1)[1])
    design = draft["productionSheet"]["designNo"]
    # Only the newly created fixture is staged as historical. Closure is tested in delivery.py.
    env.sql(f"""
        START TRANSACTION;
        UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW() WHERE workorder_id={order};
        UPDATE badge_order_flow SET flow_status='CLOSED',current_stage_id=NULL WHERE workorder_id={order};
        UPDATE pro_workorder SET status='FINISHED' WHERE workorder_id={order} AND design_no='{design}';
        COMMIT;
    """)
    return order


def lookup(who, serial):
    return who.client.call(f"{ROOT}/lookup?identifier={serial}")["data"]


def identity(row):
    return dict(orderNo=row["orderNo"], serialNo=row["serialNo"],
                stageId=int(row["stageId"]), attemptNo=row["attemptNo"])


def compare(row, **fields):
    return dict(**identity(row), flowVersion=row["flowVersion"], operationId=operation(),
                artworkId=row["artworkId"], checked=True, **fields)


def photo_form(row, slot, image=IMAGE):
    return dict(**identity(row), operationId=operation(), expectedPhotoId=0, slot=slot,
                file=("mould.png", "image/png", image))


def upload(who, form):
    return who.client.call(ROOT + "/slot-photo", "POST", form=form)["data"]


def original(who, row, photo, content):
    params = urlencode({key: value for key, value in identity(row).items() if key != "orderNo"})
    headers, payload = who.client.request(f"{ROOT}/slot-photo/{photo}?{params}")
    assert payload == content and headers.get_content_type() == "image/png"
    assert "no-store" in headers["Cache-Control"] and headers["X-Content-Type-Options"] == "nosniff"


def submit(who, action, body):
    return who.client.call(f"{ROOT}/{action}", "POST", body)["data"]


def report(who, row, *pairs):
    body = compare(row, sets=[dict(setNo=n, photoId=p) for n, p in pairs])
    receipt = submit(who, "sets", body)
    assert submit(who, "sets", body) == receipt
    assert receipt["workorderId"] == row["workorderId"] and receipt["version"] == row["flowVersion"] + 1
    return receipt


def check_mould(env):
    if not re.fullmatch(r"[0-9a-f]{10}", env.run_id) or env.sql("SELECT DATABASE()") != "forgeflow_test":
        raise RuntimeError("Mould regression requires the isolated TestEnvironment")
    clerk, _, unassigned = intake_users(env)
    maker = operator(env, "maker", "mes:mould:intake", "mould_intake", "002")
    source = historical_order(env)
    snapshot = f"""
        SELECT w.serial_no,w.status,w.quantity,w.data_version,f.flow_status,f.version
        FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id) WHERE w.workorder_id={source}
    """
    before = env.sql(snapshot)
    assert "\tCLOSED\t" in before

    def new(suffix, reuse=False):
        draft = order_data(env, suffix, mouldUserId=maker.id, reuse=reuse)
        if reuse:
            draft["reorderSourceId"] = source
        path, state = create_bound(env, draft)
        serial = draft["serialNo"]
        assert serial != before.split("\t")[0]
        reject(lambda: lookup(unassigned, serial), 403)
        row = lookup(maker, serial)
        assert row["mode"] == "REPORT" and row["mouldCount"] == 2 and not row["reportedSets"]
        assert int(path.rsplit("/", 1)[1]) == row["workorderId"] and row["artworkId"] == state["artworkId"]
        assert row["reuseStatus"] == ("REQUESTED" if reuse else "NEW")
        if reuse:
            assert row["sourceOrderId"] == source
        return row

    def finished(row, made):
        order = int(row["workorderId"])
        assert env.sql(f"""
            SELECT w.quantity=1000,s.workshop_code_snapshot,s.stage_status,
                (SELECT COUNT(*) FROM mes_mould_report r WHERE r.workorder_id=w.workorder_id AND r.action_name='MADE')
            FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id)
            JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE w.workorder_id={order}
        """) == f"1\tFORGEFLOW-N005\tWAIT_RECEIVE\t{made}"

    # A real approval retires the old stage, even though its replacement has the same attempt number.
    previous = new(3)
    form = photo_form(previous, "front")
    old_photo = int(upload(maker, form)["slots"][0]["photoId"])
    path = f"/mes/orders/{previous['workorderId']}"
    changed_art = upload_artwork(clerk, path, ALT)
    revised = order_data(env, 3, mouldUserId=maker.id, reuse=False, artworkSha256=sha256(ALT).hexdigest())
    draft = dict(execution=revised["execution"], productionSheet=revised["productionSheet"], artworkId=changed_art)
    proposal = act(clerk, path, "change", previous["flowVersion"], reason="更换本次合成图稿", draft=draft)
    judge = actor(env, "mrev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    act(judge, path, "approve", proposal["version"], reason="原模隔离，按新稿重新刻模",
        changeId=proposal["pendingChange"]["changeId"])
    current = lookup(maker, previous["serialNo"])
    assert current["stageId"] != previous["stageId"] and current["artworkId"] == changed_art
    assert not current["slots"] and not current["reportedSets"]
    reject(lambda: upload(maker, form), 409)
    reject(lambda: report(maker, current, (1, old_photo)), 409)
    assert maker.client.request(f"{ROOT}/pending/{previous['serialNo']}/artwork?full=true")[1] == ALT

    one = current
    serial = one["serialNo"]
    assert maker.client.call(f"{ROOT}/pending?search={serial}")["data"]["total"] == 1
    assert unassigned.client.call(f"{ROOT}/pending?search={serial}")["data"]["total"] == 0
    front = photo_form(one, "front")
    reject(lambda: upload(unassigned, front), 403)
    reject(lambda: submit(maker, "finish", dict(**identity(one), flowVersion=one["flowVersion"],
                                               operationId=operation())), 409)
    reject(lambda: submit(maker, "sets", compare(one, sets=[])), 400)
    # A failed attempt and an unacknowledged success both retry with the original operation id.
    reject(lambda: upload(maker, dict(front, file=("mould.png", "image/png", b""))), 400)
    first = upload(maker, front)
    assert first["photoSaved"] and not first["progressApplied"]
    renewed = maker.relogin()
    assert renewed is not maker.client and int(renewed.call("/getInfo")["user"]["userId"]) == maker.id
    maker = replace(maker, client=renewed)
    replay = upload(maker, front)
    assert replay["replayed"] and len(replay["slots"]) == 1
    photo = int(replay["slots"][0]["photoId"])
    reject(lambda: upload(maker, dict(front, file=("mould.png", "image/png", ALT))), 409)
    original(maker, one, photo, IMAGE)
    reject(lambda: submit(unassigned, "sets", compare(one, sets=[dict(setNo=1, photoId=photo)])), 403)
    assert not report(maker, one, (1, photo))["completed"]
    partial = lookup(maker, serial)
    assert [r["setNo"] for r in partial["reportedSets"]] == [1]
    reject(lambda: submit(maker, "slot-photo/remove", dict(**identity(partial), photoId=photo,
                                                           operationId=operation())), 409)
    reject(lambda: report(maker, partial, (2, photo)), 409)
    second = upload(maker, photo_form(partial, "back", ALT))
    back = int(second["slots"][-1]["photoId"])
    assert photo != back and len(second["slots"]) == 2
    reject(lambda: report(maker, one, (2, back)), 409)
    reject(lambda: report(maker, dict(partial, attemptNo=partial["attemptNo"] + 1), (2, back)), 409)
    assert report(maker, partial, (2, back))["completed"]
    finished(one, 2)
    original(maker, one, back, ALT)

    reuse = new(4, True)
    reject(lambda: upload(maker, photo_form(reuse, "front")), 409)
    decision = compare(reuse, usable=True, reason="核对图稿和原模后确认复用")
    reject(lambda: submit(unassigned, "reuse", decision), 403)
    receipt = submit(maker, "reuse", decision)
    assert receipt["completed"] and submit(maker, "reuse", decision) == receipt
    assert lookup(maker, reuse["serialNo"])["reuseStatus"] == "APPROVED"
    finished(reuse, 0)

    remake = new(5, True)
    decision = compare(remake, usable=False, reason="原模损坏，需重做")
    assert not submit(maker, "reuse", decision)["completed"]
    remake = lookup(maker, remake["serialNo"])
    assert remake["reuseStatus"] == "DECLINED" and remake["mode"] == "REPORT"
    upload(maker, photo_form(remake, "upper"))
    both = upload(maker, photo_form(remake, "lower", ALT))
    upper, lower = [int(slot["photoId"]) for slot in both["slots"]]
    assert len({photo, back, upper, lower}) == 4
    reject(lambda: report(maker, remake, (1, photo), (2, lower)), 409)
    reject(lambda: report(maker, dict(remake, artworkId=one["artworkId"]), (1, upper), (2, lower)), 409)
    assert report(maker, remake, (1, upper), (2, lower))["completed"]
    finished(remake, 2)
    original(maker, remake, upper, IMAGE)

    assert env.sql(snapshot) == before
    return (f"T05 T06 T36 {serial} separate sets, {reuse['serialNo']} reused, "
            f"{remake['serialNo']} remade together, old artwork evidence rejected after revision")
