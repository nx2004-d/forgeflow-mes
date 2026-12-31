"""T03/T05/T35/T37. General order data, production artwork and historical search have separate scopes."""

from hashlib import sha256
from urllib.parse import quote

from .delivery import IMAGE, operation, read_photo
from .execution import ALT, ROOT, act, upload
from .intake import actor
from .lot_revision import protected
from .lots import LotOrder, lot_draft, lot_users, production_only


def progress_photo(clerk, path, image):
    return clerk.client.call(path + "/artworks", "POST", form={
        "operationId": operation(), "caption": "进度识别照片", "file": ("progress.png", "image/png", image),
    })["data"]["artworkId"]


def legacy_candidates(env, users):
    """Seed only the historical status. Upload, search, selection and content reads all use the ordinary APIs."""
    design = f"LEG-{env.run_id}"
    oid = env.legacy_fixture(design, "合成历史比对")
    path = f"{ROOT}/{oid}"
    clerk = users.clerk
    drawing = upload(clerk, path)
    progress = progress_photo(clerk, path, IMAGE)
    assert progress != drawing
    env.sql(f"""
        START TRANSACTION;
        UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW() WHERE workorder_id={oid};
        UPDATE badge_order_flow SET flow_status='CLOSED',current_stage_id=NULL WHERE workorder_id={oid};
        UPDATE pro_workorder SET status='FINISHED' WHERE workorder_id={oid} AND design_no='{design}';
        COMMIT;
    """)
    for account in (users.board, users.copper):
        assert account.client.call(path)["data"]["workorderId"] == oid, "Historical scope changed"
    form = {"operationId": operation(), "file": ("match.png", "image/png", IMAGE)}
    endpoint = ROOT + "/execution/candidates"
    result = clerk.client.call(endpoint, "POST", form=form)["data"]
    assert result == clerk.client.call(endpoint, "POST", form=form)["data"]
    matches = [r for r in result["candidates"] if r["workorderId"] == oid]
    assert [r["artworkId"] for r in matches] == [drawing], "Progress evidence entered artwork search"
    read_photo(clerk, matches[0]["artworkUrl"])
    return oid


def check_evidence(env, users, order, drawing, new_art, progress, original, legacy):
    path = f"{ROOT}/{order.id}/evidence"
    clerk = users.clerk
    index = clerk.client.call(path)["data"]
    assert index["orderId"] == str(order.id) and index["serialNo"] == str(order.serial)
    assert not index["canDownload"]
    entries = {int(row["recordId"]): row for row in index["entries"] if row["kind"] == "art"}
    assert entries[drawing]["usageLabel"] == "版本留档" and entries[drawing]["revision"] == 1
    assert entries[drawing]["designNo"] == original
    assert entries[new_art]["usageLabel"] == "核定图稿" and entries[new_art]["revision"] == 2
    assert entries[new_art]["designNo"] == original + "-R"
    assert entries[progress]["category"] == "进度识别照片"
    assert all(row["userId"] == str(clerk.id) and row["atTime"] for row in entries.values())
    assert all(not {"storageKey", "sha256", "storage_key", "path", "operationId"} & row.keys() for row in index["entries"])
    old_file = f"{path}/art/{drawing}"
    for key in (drawing, new_art):
        headers, preview = clerk.client.request(f"{path}/art/{key}")
        assert headers.get_content_type() == "image/jpeg" and preview.startswith(b"\xff\xd8\xff")
        assert len(preview) <= 200 * 1024 and "no-store" in headers["Cache-Control"]
    protected(order, lambda: clerk.client.call(old_file + "?download=true"), 403)
    protected(order, lambda: users.board.client.call(path), 403)
    protected(order, lambda: users.iron.client.call(old_file), 403)
    protected(order, lambda: clerk.client.call(f"{ROOT}/{legacy}/evidence/art/{drawing}"), 404)
    protected(order, lambda: clerk.client.call(f"{path}/invalid/{drawing}"), 404)
    reviewer = actor(env, "aevid", ["mes:pro:workorder:query", "mes:order:artwork:read", "mes:order:artwork:download"])
    headers, data = reviewer.client.request(old_file + "?download=true")
    assert data == IMAGE and headers.get_content_disposition() == "attachment"
    assert reviewer.client.request(f"{path}/art/{new_art}?download=true")[1] == ALT
    assert env.admin.call(path)["data"]["canDownload"]


def check_artwork_scope(env):
    users = lot_users(env)
    clerk = users.clerk
    reviewer = actor(env, "arev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    scoped = actor(env, "aprnt", ["mes:order:print", "mes:order:artwork:read"], workshop="005")
    draft = lot_draft(env, users, 42)
    draft["productionSheet"].update(clientName="合成受限客户", deliveryNote="合成交货资料")
    draft["orderInfo"]["remark"] = "合成内部业务备注"
    created = clerk.client.call(ROOT, "POST", draft)["data"]
    order = LotOrder(env, created["workorderId"], draft["serialNo"], "铁", 1000)
    path = f"{ROOT}/{order.id}"
    print(f"Artwork {order.serial} progress evidence, revised design and production scope", flush=True)
    version = created["execution"]["version"]
    original = draft["productionSheet"]["designNo"]
    progress = progress_photo(clerk, path, IMAGE)
    identity = dict(serialNo=order.serial, designNo=original)
    protected(order, lambda: act(clerk, path, "bind", version, artworkId=progress, **identity), 409)
    drawing = upload(clerk, path)
    bound = act(clerk, path, "bind", version, artworkId=drawing, **identity)
    assert bound["artworkId"] == drawing
    for account in (users.iron, users.copper, users.board, scoped):
        for endpoint in (path, f"{ROOT}/resolve?serialNo={order.serial}", path + "/production-sheet", path + "/evidence",
                         path + f"/artworks/{drawing}/content"):
            protected(order, lambda: account.client.call(endpoint), 403)
    for account in (clerk, reviewer):
        details = account.client.call(path)["data"]
        assert details["productionSheet"]["clientName"] == draft["productionSheet"]["clientName"]
        assert details["orderInfo"]["remark"] == draft["orderInfo"]["remark"]
    trace = users.board.client.call(f"/mes/workshop/orders/{order.id}")["data"]
    production_only(trace)
    assert trace["orderId"] == order.id and "orderInfo" not in trace
    code = quote(created["orderNo"], safe="")
    scan = users.board.client.call(f"/badge/flow/resolve?orderNo={code}")["data"]
    assert not scan["allowedActions"] and scan["order"]["workorderId"] == order.id
    read_photo(users.iron, order.path + "/artwork")

    def propose(**updates):
        change = dict(productionSheet={"designNo": original + "-R"}, **updates)
        return act(clerk, path, "change", bound["version"], reason="按客户确认更换图号", draft=change)

    duplicate = upload(clerk, path, IMAGE)
    protected(order, lambda: propose(), 409)
    protected(order, lambda: propose(artworkId=drawing), 409)
    protected(order, lambda: propose(artworkId=duplicate), 409)
    revised = dict(draft["execution"], artworkSha256=sha256(ALT).hexdigest())
    wrong = progress_photo(clerk, path, ALT)
    protected(order, lambda: propose(artworkId=wrong, execution=revised), 409)
    new_art = upload(clerk, path, ALT)
    request = propose(artworkId=new_art, execution=revised)
    assert request["state"] == "CHANGE_PENDING"
    approved = act(reviewer, path, "approve", request["version"], changeId=request["pendingChange"]["changeId"],
                   reason="核对客户确认的新图号和稿件")
    assert approved["artworkId"] == new_art and approved["revision"] == 2
    assert [v["artworkId"] for v in approved["history"]] == [new_art, drawing]
    sheet = clerk.client.call(path + "/production-sheet")["data"]
    assert sheet["productionSheet"]["designNo"] == original + "-R"
    assert [item["artworkId"] for item in sheet["artworks"]] == [new_art]
    assert users.iron.client.request(order.path + "/artwork")[1] == ALT
    read_photo(clerk, path + f"/artworks/{drawing}/content")
    # Even with an unchanged design number, a fresh upload of the first release is still old artwork.
    old_copy = upload(clerk, path, IMAGE)
    old_draft = dict(productionSheet={"designNo": original + "-R"}, artworkId=old_copy, execution=draft["execution"])
    protected(order, lambda: act(clerk, path, "change", approved["version"], reason="同图号旧稿复传", draft=old_draft), 409)
    legacy = legacy_candidates(env, users)
    check_evidence(env, users, order, drawing, new_art, progress, original, legacy)
    return f"T03/T05/T35/T37 {order.serial} current artwork and restricted details, legacy {legacy}"
