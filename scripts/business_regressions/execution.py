"""T03, T05 and T19. Every state transition runs as an ordinary user through the isolated site."""
from base64 import b64decode
from hashlib import sha256
from .delivery import operation, IMAGE, read_photo
from .intake import intake_users, actor

ALT = b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
ROOT = "/mes/orders"


def reject(run, *codes):
    try:
        run()
    except AssertionError as exc:
        if not any(f" {status}:" in str(exc) for status in codes):
            raise
        return
    raise AssertionError("Unsafe action was accepted")


def order_data(env, suffix, **changes):
    _, sales, mould = intake_users(env)
    serial = str(71000000000000 + int(env.run_id, 16) * 10 + suffix)
    spec = dict(craft="烤漆", material="铁", blank=True, plating=True, coloring=True, print=True, sample=False,
                salesUserId=sales.id, mouldUserId=mould.id, mouldCount=2, platingFactory="合成镀厂甲",
                printMethod="移印", printOperator="模拟操作员1", artworkSha256=sha256(IMAGE).hexdigest())
    spec.update(changes)
    return dict(serialNo=serial, createOperationId=operation(), source="WEB", execution=spec,
                productionSheet=dict(designNo="SYN-" + serial, productName="合成徽章", quantity=1000,
                                     materialDescription=spec["material"], processRequirements=spec["craft"],
                                     packagingRequirements="单个袋装", accessoryRequirements="模拟扣"))


def upload(who, path, image=IMAGE):
    return who.client.call(path + "/artworks", "POST", form={
        "operationId": operation(), "file": ("proof.png", "image/png", image)
    })["data"]["artworkId"]


def act(who, path, action, version, **fields):
    return who.client.call(path + "/execution/" + action, "POST",
                           dict(operationId=operation(), expectedVersion=version, **fields))["data"]


def create_bound(env, draft):
    clerk, _, _ = intake_users(env)
    created = clerk.client.call(ROOT, "POST", draft)["data"]
    order = created["workorderId"]
    path = f"{ROOT}/{order}"
    assert created["flowStatus"] == "PENDING_REVIEW" and not created["execution"]["issues"], created.get("execution", {}).get("issues")
    art = upload(clerk, path)
    version = created["execution"]["version"]
    reject(lambda: act(clerk, path, "bind", version, serialNo=draft["serialNo"], designNo="错号", artworkId=art), 409)
    result = act(clerk, path, "bind", version, serialNo=draft["serialNo"],
                 designNo=draft["productionSheet"]["designNo"], artworkId=art)
    assert result["state"] == "ACTIVE" and result["revision"] == 1 and result["artworkId"] == art
    return path, result


def check_execution(env):
    clerk, sales, mould = intake_users(env)
    judge = actor(env, "rev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    reject(lambda: clerk.client.call(ROOT, "POST", {"createOperationId": operation(),
                                                     "productionSheet": {"designNo": "NO-SERIAL"}}), 400)
    reject(lambda: clerk.client.call("/mes/pro/workorder", "POST", {}), 409)
    original = order_data(env, 1)
    path, status = create_bound(env, original)
    order = int(path.split("/")[-1])
    old_stage = status["route"][1]["stageId"]
    assert status["route"][1]["code"] == "FORGEFLOW-N002"
    assert status["route"][1]["status"] == "WAIT_RECEIVE"
    print("Execution", original["serialNo"], "initial", status["version"], flush=True)
    version = status["version"]
    changed = clerk.client.call(path, "PATCH", {"operationId": operation(), "expectedDataVersion": 0,
                                               "orderInfo": {"remark": "合成备注"}})["data"]
    assert changed["dataVersion"] == 1
    reject(lambda: clerk.client.call(path, "PATCH", {"operationId": operation(), "expectedDataVersion": 1,
                                                      "productionSheet": {"quantity": 100}}), 409)
    assert env.sql(f"SELECT quantity=1000,remark='合成备注' FROM pro_workorder WHERE workorder_id={order}") == "1\t1"
    art = upload(clerk, path, ALT)
    assert [a["artworkId"] for a in clerk.client.call(path + "/production-sheet")["data"]["artworks"]] == [status["artworkId"]]
    new_spec = dict(original["execution"], material="锌合金", print=False, artworkSha256=sha256(ALT).hexdigest())
    draft = dict(productionSheet=dict(original["productionSheet"], quantity=1080, materialDescription="锌合金"),
                 execution=new_spec, artworkId=art)
    proposal = act(clerk, path, "change", version, reason="第一次申请改版", draft=draft)
    assert proposal["state"] == "CHANGE_PENDING"
    pending = proposal["pendingChange"]["changeId"]
    reject(lambda: act(clerk, path, "approve", proposal["version"], reason="越权", changeId=pending), 403)
    reject(lambda: act(judge, path, "approve", proposal["version"], reason="错单", changeId=pending + 1), 409)
    assert env.sql(f"SELECT flow_status FROM badge_order_flow WHERE workorder_id={order}") == "ON_HOLD"
    restored = act(judge, path, "reject", proposal["version"], reason="原稿仍然有效", changeId=pending)
    assert restored["state"] == "ACTIVE" and restored["artworkId"] != art and restored["route"][1]["stageId"] == old_stage
    proposal = act(clerk, path, "change", restored["version"], reason="按客户复核意见", draft=draft)
    pending = proposal["pendingChange"]["changeId"]
    approved = act(judge, path, "approve", proposal["version"], reason="旧版在制隔离，按新稿重新核模", changeId=pending)
    assert approved["state"] == "ACTIVE" and approved["revision"] == 2 and len(approved["history"]) == 2
    assert approved["artworkId"] == art and approved["route"][1]["stageId"] != old_stage
    codes = [step["code"] for step in approved["route"]]
    assert "FORGEFLOW-N025" in codes and not set(codes) & {"FORGEFLOW-N005", "FORGEFLOW-N015", "FORGEFLOW-N016", "FORGEFLOW-N017"}
    assert [item["status"] for item in approved["changes"]] == ["APPROVED", "REJECTED"]
    assert [item["artworkId"] for item in approved["history"]] == [art, status["artworkId"]]
    assert [a["artworkId"] for a in clerk.client.call(path + "/production-sheet")["data"]["artworks"]] == [art]
    read_photo(clerk, path + f"/artworks/{status['artworkId']}/content")
    assert clerk.client.request(path + f"/artworks/{art}/content")[1] == ALT
    assert env.sql(f"SELECT quantity=1080,material_description='锌合金' FROM pro_workorder WHERE workorder_id={order}") == "1\t1"
    reject(lambda: act(clerk, path, "change", version, reason="旧版本", draft=draft), 409)
    reject(lambda: clerk.client.call(ROOT, "POST", dict(original, createOperationId=operation())), 409)
    reject(lambda: act(sales, path, "cancel", approved["version"], reason="业务员越权"), 403)
    canceled = act(judge, path, "cancel", approved["version"], reason="客户取消，原物留作核对")
    assert canceled["state"] == "CANCELED"
    reject(lambda: upload(clerk, path), 409)
    reject(lambda: act(clerk, path, "change", canceled["version"], reason="撤销后改版", draft=draft), 409)
    assert env.sql(f"""SELECT f.flow_status, f.current_stage_id IS NULL,
        SUM(s.seq_no>0 AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS'))
        FROM badge_order_flow f JOIN badge_order_stage s USING(flow_id)
        WHERE f.workorder_id={order} GROUP BY f.flow_id""") == "CANCELED\t1\t0"
    return f"T03 T19 {original['serialNo']} rejected, approved, new die casting route, canceled, both originals verified"


def check_candidates(env):
    """Only compare test files and historical workorders in the dedicated test instance."""
    clerk, sales, _ = intake_users(env)
    endpoint = ROOT + "/execution/candidates"
    op = operation()

    def search(client, key, image):
        return client.call(endpoint, "POST", form={"operationId": key, "file": ("customer.png", "image/png", image)})["data"]

    before = env.sql("SELECT COUNT(*) FROM pro_workorder;SELECT COUNT(*) FROM badge_order_flow_event")
    reject(lambda: search(sales.client, operation(), IMAGE), 403)
    first = search(clerk.client, op, IMAGE)
    assert first == search(clerk.client, op, IMAGE)
    reject(lambda: search(clerk.client, op, ALT), 409)
    assert len(first["candidates"]) >= 2, "Run delivery first, as two completed synthetic sources are required"
    assert first["searchId"] == op
    selected = first["candidates"][1]  # a human corrected a first-choice suggestion
    assert selected["similarity"] == 100
    read_photo(clerk, selected["artworkUrl"])
    missing = search(clerk.client, operation(), ALT)
    assert not missing["candidates"] and "重绘" in missing["advice"]
    assert env.sql("SELECT COUNT(*) FROM pro_workorder;SELECT COUNT(*) FROM badge_order_flow_event") == before
    prior = selected["workorderId"]
    history = env.sql(f"SELECT w.status,f.flow_status,f.version,w.data_version,w.quantity FROM pro_workorder w "
                      f"JOIN badge_order_flow f USING(workorder_id) WHERE w.workorder_id={prior}")
    draft = order_data(env, 7, searchId=op, reuse=True)
    draft["reorderSourceId"] = prior
    draft["productionSheet"]["designNo"] = selected["designNo"]
    invalid = order_data(env, 8, searchId=missing["searchId"], reuse=True)
    invalid["reorderSourceId"] = prior
    reject(lambda: clerk.client.call(ROOT, "POST", invalid), 409)
    path, bound = create_bound(env, draft)
    assert bound["route"][1]["code"] == "FORGEFLOW-N002"  # reuse requested but verification still required
    new_id = int(path.rsplit("/", 1)[1])
    assert new_id != prior and draft["serialNo"] != selected["serialNo"]
    assert history == env.sql(f"SELECT w.status,f.flow_status,f.version,w.data_version,w.quantity FROM pro_workorder w "
                              f"JOIN badge_order_flow f USING(workorder_id) WHERE w.workorder_id={prior}")
    redraw = order_data(env, 8, searchId=missing["searchId"])
    new_order = clerk.client.call(ROOT, "POST", redraw)["data"]
    assert new_order["execution"]["state"] == "WAIT_ARTWORK" and not new_order.get("reorderSourceId")
    receipt = env.sql(f"""SELECT new_order_id,source_order_id,actor,decided_at IS NOT NULL
        FROM mes_artwork_search WHERE search_id='{op}'""")
    assert receipt.split() == [str(new_id), str(prior), str(clerk.id), "1"]
    return f"T05 T37 {selected['serialNo']} -> {draft['serialNo']}, redraw {redraw['serialNo']}, originals and human choice retained"
