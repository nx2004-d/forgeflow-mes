"""T28–T33 on the isolated Compose API. Only pre-existing production history is seeded."""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import re
from secrets import token_hex
from threading import Barrier
from uuid import uuid4


PACK = "/mes/packaging-qc/orders"
SHIP = "/mes/shipping/orders"
CUSTOMERS = "/mes/shipping/customers"
TRACE = "/mes/operations/boxes"
IMAGE = (Path(__file__).resolve().parents[2] / "web/tests/e2e/fixtures/synthetic-image.png").read_bytes()


def operation():
    return str(uuid4())


@dataclass(frozen=True)
class Actor:
    client: object
    id: int
    relogin: object = None


def operator(env, name, permission, role=None, workshop=None):
    login = f"reg_{name}_{env.run_id}"
    if role:
        role_id = int(env.sql(f"""
            SELECT role_id FROM sys_role WHERE role_key='{role}' AND status='0' AND del_flag='0'
        """))
    else:
        # Sales and judgement deliberately have no default grants. Bind only this fixture's role.
        role = login
        role_id = int(env.sql(f"""
            START TRANSACTION;
            INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag)
                VALUES ('{role}','{role}',120,'5','0','0');
            SET @role_id=LAST_INSERT_ID();
            INSERT INTO sys_role_menu(role_id,menu_id)
                SELECT @role_id,menu_id FROM sys_menu WHERE perms='{permission}' AND status='0';
            COMMIT;
            SELECT @role_id;
        """))
    departments = []
    if workshop:
        departments.append(int(env.sql(f"""
            SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N{workshop}' AND enable_flag='Y'
        """)))
    password = token_hex(10)
    env.admin.call("/system/user", "POST", {
        "userName": login, "nickName": login, "password": password, "status": "0",
        "roleIds": [role_id], "productionDeptIds": departments,
    })
    client = env.login(login, password)
    info = client.call("/getInfo")
    actor_id = int(info["user"]["userId"])
    assert actor_id != 1 and info["user"]["userName"] == login
    assert info["roles"] == [role] and set(info["permissions"]) == {permission}, name
    actual = env.sql(f"SELECT workshop_id FROM badge_user_department WHERE user_id={actor_id}")
    assert list(map(int, actual.splitlines())) == departments, name
    return Actor(client, actor_id, lambda: env.login(login, password))


def actor(env, name, permissions, workshop=None):
    """Bind only the listed permissions to a synthetic ordinary account."""
    if isinstance(permissions, str):
        permissions = [permissions]
    if not (re.fullmatch(r"[a-z0-9_]{1,5}", name) and re.fullmatch(r"[0-9a-f]{10}", env.run_id)
            and (workshop is None or re.fullmatch(r"\d{3}", workshop))
            and permissions and all(re.fullmatch(r"mes:[a-zA-Z0-9:-]+", p) for p in permissions)):
        raise ValueError("Invalid regression role")
    if len(permissions) == 1:
        return operator(env, name, permissions[0], workshop=workshop)
    login = f"reg_{name}_{env.run_id}"
    grants = ",".join(f"'{p}'" for p in permissions)
    role_id = int(env.sql(f"""
        START TRANSACTION;
        INSERT INTO sys_role(role_name,role_key,role_sort,data_scope,status,del_flag)
            VALUES ('{login}','{login}',120,'5','0','0');
        SET @role_id=LAST_INSERT_ID();
        INSERT INTO sys_role_menu(role_id,menu_id)
            SELECT @role_id,menu_id FROM sys_menu WHERE perms IN ({grants}) AND status='0';
        COMMIT;
        SELECT @role_id;
    """))
    departments = []
    if workshop:
        departments.append(int(env.sql(f"""
            SELECT workshop_id FROM md_workshop WHERE workshop_code='FORGEFLOW-N{workshop}' AND enable_flag='Y'
        """)))
    password = token_hex(10)
    env.admin.call("/system/user", "POST", {
        "userName": login, "nickName": login, "password": password, "status": "0",
        "roleIds": [role_id], "productionDeptIds": departments,
    })
    client = env.login(login, password)
    info = client.call("/getInfo")
    user_id = int(info["user"]["userId"])
    assert user_id != 1 and info["user"]["userName"] == login
    assert info["roles"] == [login] and set(info["permissions"]) == set(permissions), name
    actual = env.sql(f"SELECT workshop_id FROM badge_user_department WHERE user_id={user_id}")
    assert list(map(int, actual.splitlines())) == departments, name
    return Actor(client, user_id)


@dataclass(frozen=True)
class Order:
    env: object
    id: int
    serial: int
    design: str
    artwork: int
    plating: int
    inspection: int

    def one(self, actor, endpoint, query=""):
        rows = actor.client.call(f"{endpoint}?search={self.design}{query}")["data"]
        (row,) = [item for item in rows if int(item["workorderId"]) == self.id]
        assert int(row["workorderId"]) == self.id and int(row["serialNo"]) == self.serial
        return row

    def state(self):
        # The tests never print this snapshot. Include assignments, evidence bindings and receipts.
        queries = [
            f"SELECT * FROM {table} WHERE workorder_id={self.id} ORDER BY 1,2"
            for table in (
                "pro_workorder", "pro_workorder_artwork", "badge_order_flow", "badge_order_stage", "badge_order_flow_event",
                "badge_order_flow_operation", "mes_order_sales", "mes_packaging_qc_batch", "mes_box_revision",
                "mes_commerce_photo", "mes_shipping_dispatch", "mes_shipping_proof", "mes_shipping_reminder",
                "mes_customer_confirmation", "mes_after_sales_case",
            )
        ]
        queries += [
            f"SELECT * FROM mes_box_source JOIN mes_box_revision USING(revision_id) "
            f"WHERE workorder_id={self.id} ORDER BY revision_id,line_no",
            f"SELECT q.* FROM mes_quality_check q JOIN badge_order_stage s ON s.stage_id=q.stage_id "
            f"WHERE s.workorder_id={self.id} ORDER BY q.id",
        ]
        return sha256(self.env.sql(";\n".join(queries) + ";").encode()).digest()

    def reject(self, actor, path, body=None, codes=(400, 409), *, form=None):
        before = self.state()
        method = "POST" if body is not None or form is not None else "GET"
        try:
            actor.client.call(path, method, body, form)
        except AssertionError as error:
            match = re.fullmatch(r".+ returned (?:HTTP|code) (\d+): .+", str(error), re.S)
            if not match or int(match[1]) not in codes:
                raise
        else:
            raise AssertionError(f"Unexpected success for {method} {path}")
        assert self.state() == before, f"Rejected {method} {path} changed the order"

    def photo(self, actor, purpose, version):
        path = f"{SHIP}/{self.id}/photos"
        form = {
            "operationId": operation(), "expectedVersion": version, "purpose": purpose,
            "file": (f"synthetic-{purpose}.png", "image/png", IMAGE),
        }
        result = actor.client.call(path, "POST", form=form)["data"]
        photo = int(result["photoId"])
        assert result["contentUrl"] == f"{path}/{photo}"
        before = self.state()
        assert actor.client.call(path, "POST", form=form)["data"] == result
        assert self.state() == before, "Photo retry changed the business record"
        read_photo(actor, result["contentUrl"])
        assert self.env.sql(f"""
            SELECT photo_id,created_by,purpose,sha256,version,subject IS NULL FROM mes_commerce_photo
            WHERE workorder_id={self.id} AND operation_id='{form['operationId']}'
        """).split("\t") == [str(photo), str(actor.id), purpose, sha256(IMAGE).hexdigest(), str(version), "1"]
        return photo


def read_photo(actor, path):
    headers, original = actor.client.request(path)
    assert headers.get_content_type() == "image/png" and original == IMAGE, "Read-back is not the original"
    assert "private" in headers["Cache-Control"] and "no-store" in headers["Cache-Control"]
    assert headers["X-Content-Type-Options"] == "nosniff"


def fixture(env, packer, owner, name, historical_release=None):
    """Start at packaging. Historical shortages and surplus are inputs, never API test outcomes."""
    design = f"CI-{name}-{env.run_id.upper()}"
    if not hasattr(env, "_delivery_maker"):
        env._delivery_maker = operator(env, "dmake", "mes:mould:intake", "mould_intake", "002")
    serial = str(40000000000000 + int(sha256(design.encode()).hexdigest()[:11], 16))
    data = env.admin.call("/mes/orders", "POST", {
        "createOperationId": operation(), "serialNo": serial, "source": "WEB",
        "execution": {
            "craft": "烤漆", "material": "铁", "blank": True, "plating": True, "coloring": True,
            "print": False, "sample": False, "salesUserId": owner.id,
            "mouldUserId": env._delivery_maker.id, "mouldCount": 1, "platingFactory": "合成电镀厂",
        },
        "productionSheet": {
            "designNo": design, "productName": "Synthetic delivery", "quantity": 1000,
            "materialDescription": "铁", "processRequirements": "烤漆 无需印刷",
            "packagingRequirements": "合成独立袋", "accessoryRequirements": "合成扣",
        },
    })["data"]
    order, serial = int(data["workorderId"]), int(data["serialNo"])
    art = env.admin.call(f"/mes/orders/{order}/artworks", "POST", form={
        "operationId": operation(), "file": ("synthetic-design.png", "image/png", IMAGE),
    })["data"]
    env.admin.call(f"/mes/orders/{order}/execution/bind", "POST", {
        "operationId": operation(), "expectedVersion": data["execution"]["version"],
        "serialNo": serial, "designNo": design, "artworkId": art["artworkId"],
    })
    # The release fixtures cover stock from orders inspected before the photo requirement.
    legacy = ""
    if historical_release is not None:
        legacy = f"""
            INSERT INTO mes_packaging_qc_batch(workorder_id,stage_id,attempt_no,batch_no,
                expected_quantity,actual_quantity,photo_pass,quantity_pass,reason,reviewed_by,next_stage_id,rejected_quantity)
            VALUES ({order},@pack,1,'{design}',{historical_release},{historical_release},1,1,'',{packer.id},@ship,0);
        """
    plated = historical_release or 1000
    line, inspection = map(int, env.sql(f"""
        START TRANSACTION;
        SELECT stage_id INTO @pack FROM badge_order_stage WHERE workorder_id={order} AND workshop_code_snapshot='FORGEFLOW-N020';
        SELECT stage_id INTO @ship FROM badge_order_stage WHERE workorder_id={order} AND workshop_code_snapshot='FORGEFLOW-N021';
        SELECT stage_id INTO @plate FROM badge_order_stage WHERE workorder_id={order} AND workshop_code_snapshot='FORGEFLOW-N008';
        SET @current={'@pack' if historical_release is None else '@ship'};
        SELECT seq_no INTO @seq FROM badge_order_stage WHERE stage_id=@current;
        UPDATE badge_order_stage SET stage_status=IF(seq_no<@seq,'DONE','WAIT_RECEIVE'),
            handed_off_at=NOW(),received_at=IF(seq_no<@seq,NOW(),NULL),completed_at=IF(seq_no<@seq,NOW(),NULL)
            WHERE workorder_id={order} AND seq_no BETWEEN 1 AND @seq;
        UPDATE badge_order_flow SET current_stage_id=@current WHERE workorder_id={order};
        INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,status,created_by,operation_id)
            VALUES ('{design}','BEFORE','合成电镀厂',NOW(),'FINISHED',1,UUID());
        SET @dispatch=LAST_INSERT_ID();
        INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,
            sent_quantity,source_batch,outbound_seq) VALUES (@dispatch,{order},@plate,1,0,{plated},'{design}',1);
        SET @line=LAST_INSERT_ID();
        INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id) VALUES (@dispatch,NOW(),1,UUID());
        INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,quantity) VALUES (LAST_INSERT_ID(),@line,{plated});
        INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,defect_quantity,
            inspected_at,created_by,operation_id) VALUES (LAST_INSERT_ID(),{plated},{plated},0,0,NOW(),1,UUID());
        SET @inspection=LAST_INSERT_ID();
        {legacy}
        COMMIT;
        SELECT @line,@inspection;
    """).split("\t"))
    return Order(env, order, serial, design, int(art["artworkId"]), line, inspection)


def submit_once(order, actor, path, body):
    receipt = actor.client.call(path, "POST", body)["data"]
    before = order.state()
    assert actor.client.call(path, "POST", body)["data"] == receipt, f"Inconsistent retry for {path}"
    assert order.state() == before, f"Duplicate {path} wrote another record"
    return receipt


def inspect_and_split(order, packer, shipper, foreign_batch):
    """T28/29. Verify the current review endpoint and the original multi-box trace."""
    row = order.one(packer, PACK)
    assert row["canReview"] and row["remainingExpected"] == 1000
    assert row["packagingRequirements"] == "合成独立袋" and row["accessoryRequirements"] == "合成扣"
    path = f"{PACK}/{order.id}"
    review = {
        "batchNo": "FIRST", "version": row["version"], "attemptNo": row["attemptNo"],
        "expected": 400, "actual": 400, "quantityPass": True, "photoPass": True,
    }
    order.reject(shipper, path + "/reviews", review, (403,))
    first = submit_once(order, packer, path + "/reviews", review)
    assert first["qualifiedQuantity"] == 400 and first["remainingExpected"] == 600
    assert not first["canBox"] and first["boxBlockedReason"]
    order.reject(packer, path + "/boxes", {
        "operationId": operation(), "attemptNo": first["attemptNo"], "version": first["version"],
    }, (409,))
    second = dict(review, batchNo="LAST", expected=600, actual=600, version=first["version"])
    order.reject(packer, path + "/reviews", second, (400,))
    second["photoId"] = order.photo(packer, "PACKAGING", first["version"])
    order.reject(packer, path + "/reviews", dict(second, version=row["version"]), (409,))
    done = submit_once(order, packer, path + "/reviews", second)
    assert done["stageStatus"] == "DONE" and done["qualifiedQuantity"] == 1000
    assert done["canBox"] and done["finalPhotoId"] == second["photoId"]
    records = order.env.sql(f"""
        SELECT batch_id,actual_quantity,reviewed_by,COALESCE(final_photo_id,0) FROM mes_packaging_qc_batch
        WHERE workorder_id={order.id} ORDER BY batch_id
    """)
    batches = [list(map(int, line.split("\t"))) for line in records.splitlines()]
    assert [row[1:] for row in batches] == [[400, packer.id, 0], [600, packer.id, second["photoId"]]]

    trace = f"{TRACE}/{order.id}"
    admin = Actor(order.env.admin, 1)
    mixed = {
        "operationId": operation(), "boxNo": f"{order.design}-0", "revision": 0,
        "lines": [{"batchId": foreign_batch, "handoffLineId": None, "quantity": 100}],
    }
    order.reject(packer, trace, mixed, (403,))
    order.reject(admin, trace, mixed, (409,))
    for number, (batch, count, _, _) in enumerate(batches, 1):
        submit_once(order, admin, trace, {
            "operationId": operation(), "boxNo": f"{order.design}-{number}", "revision": 0,
            "lines": [{"batchId": batch, "handoffLineId": None, "quantity": count}],
        })
    packed = order.one(packer, PACK)
    assert sorted((b["boxNo"], b["quantity"]) for b in packed["boxes"]) == [
        (f"{order.design}-1", 400), (f"{order.design}-2", 600),
    ]
    assert packed["boxedQuantity"] == 1000 and packed["spareQuantity"] == 0
    return second["photoId"]


def pack_surplus(order, packer, foreign_batch, foreign_photo):
    """T28/29. Existing release, new final photo, automatic single box and reprint."""
    row = order.one(packer, PACK)
    assert row["canAddFinalPhoto"] and not row["canBox"]
    path = f"{PACK}/{order.id}"
    body = {"version": row["version"], "attemptNo": row["attemptNo"]}
    order.reject(packer, path + "/boxes", dict(body, operationId=operation()), (409,))
    order.reject(packer, path + "/final-photo", dict(body, photoId=foreign_photo), (409,))
    photo = order.photo(packer, "PACKAGING", row["version"])
    ready = submit_once(order, packer, path + "/final-photo", dict(body, photoId=photo))
    assert ready["canBox"] and ready["finalPhotoId"] == photo
    box = dict(body, operationId=operation(), version=ready["version"])
    order.reject(packer, path + "/boxes", dict(box, lines=[{"batchId": foreign_batch, "quantity": 1}]), (400,))
    packed = submit_once(order, packer, path + "/boxes", box)
    assert not packed["canBox"] and packed["qualifiedQuantity"] == 1020
    assert packed["boxedQuantity"] == 1000 and packed["spareQuantity"] == 20
    (label,) = packed["boxes"]
    assert label["quantity"] == 1000 and label["revision"] == 1 and label["boxNo"]
    order.reject(packer, path + "/boxes", dict(box, operationId=operation(), version=packed["version"]), (409,))
    before = order.state()
    for _ in range(2):
        assert order.one(packer, PACK)["boxes"] == [label]
    assert order.state() == before, "Reading a label reallocated the box"
    assert order.env.sql(f"""
        SELECT b.box_no,b.created_by,s.quantity,p.workorder_id FROM mes_box_revision b
        JOIN mes_box_source s USING(revision_id) JOIN mes_packaging_qc_batch p USING(batch_id)
        WHERE b.workorder_id={order.id}
    """).split("\t") == [label["boxNo"], str(packer.id), "1000", str(order.id)]
    return photo


def shipping_request(order, shipper, row):
    photo = order.photo(shipper, "SHIPMENT", row["version"])
    return {
        "operationId": operation(), "attemptNo": row["attemptNo"], "expectedVersion": row["version"],
        "artworkId": order.artwork, "carrier": "UPS", "trackingNo": f"CI{order.serial}",
        "shippedQuantity": 1000, "recipient": "合成收件人", "address": "合成测试地址", "photoId": photo,
    }


def reject_shortage(order, packer, shipper):
    row = order.one(shipper, SHIP)
    assert not row["canShip"] and row["qualifiedQuantity"] == 980 and "20" in row["blockedReason"]
    assert not order.one(packer, PACK)["canBox"]
    order.reject(packer, f"{PACK}/{order.id}/boxes", {
        "version": row["version"], "attemptNo": 1, "operationId": operation(),
    }, (409,))
    body = shipping_request(order, shipper, row)
    order.reject(shipper, f"{SHIP}/{order.id}/ship", body, (409,))
    return body["photoId"]


def dispatch(order, shipper, packer, final_photo, foreign_photo, exhaustive):
    """T30–T31. A shipper can ship exactly the order quantity, but cannot close it."""
    row = order.one(shipper, SHIP)
    assert row["canShip"] and not row["canClose"] and not row["blockedReason"]
    assert row["boxedQuantity"] == 1000 and row["qualifiedQuantity"] >= 1000
    (artwork,) = row["artworks"]
    assert artwork["artworkId"] == order.artwork
    assert artwork["contentUrl"] == f"{SHIP}/{order.id}/artworks/{order.artwork}"
    read_photo(shipper, artwork["contentUrl"])
    body = shipping_request(order, shipper, row)
    path = f"{SHIP}/{order.id}/ship"
    if exhaustive:
        for required in ("carrier", "trackingNo", "shippedQuantity", "recipient", "address", "photoId"):
            order.reject(shipper, path, {k: v for k, v in body.items() if k != required}, (400,))
        for required in ("trackingNo", "recipient", "address"):
            order.reject(shipper, path, dict(body, **{required: "\u3000\u00a0\u200b"}), (400,))
        order.reject(shipper, path, dict(body, shippedQuantity=980), (409,))
        order.reject(shipper, path, dict(body, shippedQuantity=1020), (409,))
        order.reject(shipper, path, dict(body, expectedVersion=row["version"]-1), (409,))
        order.reject(shipper, path, dict(body, photoId=final_photo), (409,))
        order.reject(shipper, path, dict(body, photoId=foreign_photo), (409,))
        order.reject(packer, path, body, (403,))
        order.reject(shipper, f"{SHIP}/{order.id}/close", {
            "attemptNo": row["attemptNo"], "operationId": operation(), "artworkId": order.artwork,
            "carrier": "UPS", "trackingNo": body["trackingNo"], "quantityResult": "ENOUGH", "quantityDifference": 0,
        }, (409,))
        original = f"{SHIP}/{order.id}/photos/{body['photoId']}"
        order.reject(packer, original, codes=(403,))
        order.reject(Actor(type(shipper.client)(shipper.client.api), 0), original, codes=(401, 403))

    barrier = Barrier(2)

    def send(_):
        barrier.wait(timeout=10)
        return shipper.client.call(path, "POST", body)["data"]

    with ThreadPoolExecutor(max_workers=2) as pool:
        receipt, retry = pool.map(send, range(2))
    assert receipt == retry and int(receipt["workorderId"]) == order.id
    assert not receipt["canClose"] and not receipt["canShip"] and receipt["customerStatus"] == "PENDING"
    shipment = receipt["shipment"]
    assert shipment["shippedAt"] and all(shipment[k] == body[k] for k in (
        "operationId", "photoId", "shippedQuantity", "artworkId", "carrier", "trackingNo",
    ))
    order.reject(shipper, path, dict(body, trackingNo="CI-CHANGED"), (409,))
    order.reject(shipper, path, dict(body, operationId=operation(), expectedVersion=receipt["version"]), (409,))
    assert shipper.client.call(f"{SHIP}?search={order.design}&status=PENDING")["data"] == []
    assert order.one(shipper, SHIP, "&status=CLOSED")["shipment"] == shipment
    assert order.env.sql(f"""
        SELECT f.flow_status,f.closed_at IS NULL,f.current_stage_id IS NULL,d.closed_by,d.operation_id,
               p.shipped_quantity,p.photo_id,p.recipient='合成收件人',p.address='合成测试地址',
               c.subject=d.operation_id,c.created_by,d.tracking_no,w.quantity=1000,
               w.quantity_produced={int(row["qualifiedQuantity"])}
        FROM badge_order_flow f JOIN mes_shipping_dispatch d USING(workorder_id)
        JOIN mes_shipping_proof p USING(workorder_id) JOIN pro_workorder w USING(workorder_id)
        JOIN mes_commerce_photo c ON c.photo_id=p.photo_id
        WHERE f.workorder_id={order.id};
        SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id={order.id} AND event_type='ORDER_SHIPPED';
        SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id={order.id} AND event_type='ORDER_CLOSED';
        SELECT COUNT(*) FROM mes_customer_confirmation WHERE workorder_id={order.id};
    """).split() == [
        "SHIPPED", "1", "1", str(shipper.id), body["operationId"], "1000", str(body["photoId"]),
        "1", "1", "1", str(shipper.id), body["trackingNo"], "1", "1", "1", "0", "0",
    ]
    return shipment, body, receipt


def customer_action(order, actor, path, body, status):
    expected = body["expectedVersion"] + 1
    assert submit_once(order, actor, path, body) == {
        "workorderId": order.id, "operationId": body["operationId"], "flowStatus": status, "version": expected,
    }
    assert order.env.sql(f"""
        SELECT o.actor_user_id,o.result_version,o.result_flow_status,e.event_type=o.action_name,
               e.actor_user_id=o.actor_user_id,e.to_status=o.result_flow_status
          FROM badge_order_flow_operation o JOIN badge_order_flow_event e USING(workorder_id,operation_id)
         WHERE o.workorder_id={order.id} AND o.operation_id='{body['operationId']}'
    """).split() == [str(actor.id), str(expected), status, "1", "1", "1"]


def complaint(order, owner, judge, other, foreign, *, source_ref=None):
    """T33. Preserve the original dispatch while a supervisor judges and sales resolves the case."""
    row = order.one(owner, CUSTOMERS)
    assert row["canReport"] and not row["canJudge"] and not row["complaints"]
    batches = {item["batchRef"]: item for item in row["batches"]}
    if source_ref:
        ref = source_ref
        assert ref.startswith("LOT:") and "合成电镀一厂" in batches[ref]["label"]
        assert any(row.get("inspectionHistory") for row in batches.values())
        invalid_ref = "LOT:0"
    else:
        ref = f"PLATING:{order.plating}"
        assert batches[ref]["qualified"] == 1020 and batches[ref]["inspections"] == str(order.inspection)
        assert "合成电镀厂" in batches[ref]["label"] and any(key.startswith("PACK:") for key in batches)
        invalid_ref = f"PLATING:{foreign.plating}"
    path = f"{CUSTOMERS}/{order.id}"
    issue = {
        "operationId": operation(), "expectedVersion": row["version"],
        "feedback": "合成掉色反馈，责任待核", "batchRef": ref,
    }
    order.reject(owner, path + "/complaints", issue, (400,))
    photo = order.photo(owner, "COMPLAINT", row["version"])
    issue["photoId"] = photo
    original = f"{SHIP}/{order.id}/photos/{photo}"
    order.reject(other, original, codes=(403,))
    order.reject(owner, path + "/complaints", dict(issue, batchRef=invalid_ref), (409,))
    customer_action(order, owner, path + "/complaints", issue, "SHIPPED")
    order.reject(owner, path + "/complaints", dict(issue, feedback="changed"), (409,))
    current = order.one(judge, CUSTOMERS)
    assert "owner" not in current
    assert current["canJudge"] and not current["canConfirm"] and current["customerStatus"] == "AFTER_SALES"
    (case,) = current["complaints"]
    assert case["status"] == "OPEN" and case["photoId"] == photo and case["batchRef"] == ref
    assert case["canJudge"] and not case.get("judgeBlockedReason")
    assert case["feedback"] == issue["feedback"] and case["createdBy"] == owner.id and case["createdAt"]
    read_photo(judge, original)
    case_path = f"{path}/complaints/{case['id']}"
    verdict = {
        "operationId": operation(), "expectedVersion": current["version"],
        "responsibility": "电镀", "decision": "合成复核确认本批镀层异常",
    }
    outcome = {"operationId": operation(), "expectedVersion": current["version"], "result": "合成补件已核实"}
    own = order.one(owner, CUSTOMERS)
    (registered,) = own["complaints"]
    assert not own["canJudge"] and not registered["canJudge"]
    if "mes:service:judge" in owner.client.call("/getInfo")["permissions"]:
        assert "另一名" in registered["judgeBlockedReason"]
    order.reject(owner, case_path + "/judge", verdict, (403,))
    order.reject(owner, case_path + "/resolve", outcome, (409,))
    order.reject(owner, path + "/confirm", confirmation(current), (409,))
    customer_action(order, judge, case_path + "/judge", verdict, "SHIPPED")
    current = order.one(owner, CUSTOMERS)
    (judged,) = current["complaints"]
    assert judged["status"] == "JUDGED" and judged["judgedBy"] == judge.id and judged["judgedAt"]
    assert judged["decision"] == verdict["decision"] and judged["responsibility"] == verdict["responsibility"]
    assert not current["canConfirm"] and current["canResolve"]
    order.reject(owner, path + "/confirm", confirmation(current), (409,))
    outcome["expectedVersion"] = current["version"]
    order.reject(other, case_path + "/resolve", outcome, (403,))
    customer_action(order, owner, case_path + "/resolve", outcome, "SHIPPED")
    current = order.one(owner, CUSTOMERS)
    (resolved,) = current["complaints"]
    assert resolved["status"] == "RESOLVED" and resolved["resolvedBy"] == owner.id and resolved["resolvedAt"]
    assert resolved["result"] == outcome["result"] and resolved["decision"] == verdict["decision"]
    assert current["customerStatus"] == "PENDING" and current["canConfirm"]
    assert order.env.sql(f"""
        SELECT c.batch_ref,c.created_by,c.judged_by,c.resolved_by,c.photo_id,p.subject IS NOT NULL
        FROM mes_after_sales_case c JOIN mes_commerce_photo p USING(workorder_id,photo_id)
        WHERE c.workorder_id={order.id} AND c.resolved_at IS NOT NULL AND c.judged_at IS NOT NULL
    """).split() == [ref, str(owner.id), str(judge.id), str(owner.id), str(photo), "1"]


def confirmation(row):
    return {"operationId": operation(), "expectedVersion": row["version"], "received": True, "noQualityIssue": True}


def confirm(order, owner, shipper, other, shipment):
    """T32. The assigned sales user must explicitly confirm both conditions."""
    shipment, request, receipt = shipment
    row = order.one(owner, CUSTOMERS)
    assert row["canConfirm"] and row["customerStatus"] == "PENDING" and row["flowStatus"] == "SHIPPED"
    assert row["shippedAt"] == shipment["shippedAt"] and row["shippedQuantity"] == 1000
    assert row["artworkId"] == order.artwork and not row.get("confirmedAt")
    assert not {"address", "recipient"}.intersection(row)
    read_photo(shipper, f"{SHIP}/{order.id}/photos/{shipment['photoId']}")
    assert other.client.call(f"{CUSTOMERS}?search={order.design}")["data"] == []
    path = f"{CUSTOMERS}/{order.id}/confirm"
    body = confirmation(row)
    order.reject(shipper, path, body, (403,))
    order.reject(other, path, body, (403,))
    order.reject(owner, path, dict(body, received=False), (400,))
    order.reject(owner, path, dict(body, noQualityIssue=False), (400,))
    assert order.one(owner, CUSTOMERS)["customerStatus"] == "PENDING"
    customer_action(order, owner, path, body, "CLOSED")
    after = order.one(owner, CUSTOMERS)
    assert after["customerStatus"] == "CLOSED" and not after["canConfirm"]
    assert after["confirmedBy"] == owner.id and after["confirmedAt"]
    before = order.state()
    assert shipper.client.call(f"{SHIP}/{order.id}/ship", "POST", request)["data"] == receipt
    assert order.state() == before
    order.reject(owner, path, confirmation(after), (409,))
    assert order.one(shipper, SHIP, "&status=CLOSED")["shipment"] == shipment
    assert order.env.sql(f"""
        SELECT c.confirmed_by,c.operation_id,c.confirmed_at IS NOT NULL,f.flow_status,f.closed_at IS NOT NULL,
               d.closed_by,d.operation_id,d.artwork_id
        FROM mes_customer_confirmation c JOIN badge_order_flow f USING(workorder_id)
        JOIN mes_shipping_dispatch d USING(workorder_id) WHERE c.workorder_id={order.id};
        SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id={order.id} AND event_type='ORDER_CLOSED';
    """).split() == [
        str(owner.id), body["operationId"], "1", "CLOSED", "1",
        str(shipper.id), shipment["operationId"], str(order.artwork), "1",
    ]


def reassigned_complaints(order, owner, dual, judge, manager, initial):
    """A sale may be reassigned after closing. Check independence on each case, not the entire account."""
    path = f"{CUSTOMERS}/{order.id}/complaints"
    first, = initial["complaints"]
    complaint_path = f"{path}/{first['id']}"

    def assign(target, version):
        body = {"operationId": operation(), "expectedVersion": version, "salesUserId": target.id,
                "reason": "合成售后改派，核实独立判责与处理"}
        result = submit_once(order, manager, f"/mes/orders/{order.id}/execution/assign", body)
        assert result["resultVersion"] == version + 1 and result["salesUserId"] == target.id
        return order.one(target, CUSTOMERS)

    def verdict(row):
        return {"operationId": operation(), "expectedVersion": row["version"],
                "responsibility": "包装", "decision": "已核实合成包装记录"}

    original = order.one(dual, CUSTOMERS)
    assert original["canJudge"] and not original["canReport"]
    current = assign(dual, initial["version"])
    assert current["canReport"] and not current["canJudge"]
    case, = current["complaints"]
    assert not case["canJudge"] and "当前业务员" in case["judgeBlockedReason"]
    order.reject(dual, complaint_path + "/judge", verdict(original), (409,))
    order.reject(dual, complaint_path + "/judge", verdict(current), (403,))

    previous = assign(owner, current["version"])
    body = verdict(previous)
    customer_action(order, dual, complaint_path + "/judge", body, "CLOSED")
    current = assign(dual, previous["version"] + 1)
    assert not current["canResolve"] and "改派" in current["complaints"][0]["resolveBlockedReason"]
    # A valid old receipt remains readable after assignment, but cannot authorize a new resolution.
    before = order.state()
    replay = dual.client.call(complaint_path + "/judge", "POST", body)["data"]
    assert replay["operationId"] == body["operationId"] and replay["version"] == previous["version"] + 1
    assert before == order.state()
    resolution = {"operationId": operation(), "expectedVersion": current["version"], "result": "已核实合成补寄"}
    order.reject(dual, complaint_path + "/resolve", resolution, (403,))

    extra = {"operationId": operation(), "expectedVersion": current["version"], "feedback": "另一件合成售后",
             "photoId": order.photo(dual, "COMPLAINT", current["version"])}
    customer_action(order, dual, path, extra, "CLOSED")
    review = order.one(judge, CUSTOMERS)
    second, = [row for row in review["complaints"] if row["status"] == "OPEN"]
    second_path = f"{path}/{second['id']}"
    customer_action(order, judge, second_path + "/judge", verdict(review), "CLOSED")
    active = order.one(dual, CUSTOMERS)
    cases = {row["id"]: row for row in active["complaints"]}
    assert active["canResolve"] and cases[second["id"]]["canResolve"] and not cases[first["id"]]["canResolve"]
    another = dict(resolution, operationId=operation(), expectedVersion=active["version"])
    order.reject(dual, complaint_path + "/resolve", another, (403,))
    customer_action(order, dual, second_path + "/resolve", another, "CLOSED")

    restored = assign(owner, active["version"] + 1)
    customer_action(order, owner, complaint_path + "/resolve",
                    dict(resolution, operationId=operation(), expectedVersion=restored["version"]), "CLOSED")
    final = order.one(owner, CUSTOMERS)
    assert final["customerStatus"] == "CLOSED" and not final["canConfirm"]
    assert final["confirmedAt"] == initial["confirmedAt"] and final["confirmedBy"] == owner.id
    assert {(c["judgedBy"], c["resolvedBy"]) for c in final["complaints"]} == {
        (dual.id, owner.id), (judge.id, dual.id),
    }


def check_delivery(env):
    if not re.fullmatch(r"[0-9a-f]{10}", env.run_id) or env.sql("SELECT DATABASE()") != "forgeflow_test":
        raise RuntimeError("Synthetic delivery fixtures require the isolated TestEnvironment")
    packer = operator(env, "pack", "mes:packaging-qc:work", "packaging_qc_operator", "020")
    shipper = operator(env, "ship", "mes:shipping:work", "shipping_operator", "021")
    owner = operator(env, "sales", "mes:sales:work")
    other = operator(env, "other", "mes:sales:work")
    judge = operator(env, "judge", "mes:service:judge")
    dual = actor(env, "dual", ["mes:sales:work", "mes:service:judge"])
    assert len({packer.id, shipper.id, owner.id, other.id, judge.id, dual.id}) == 6

    fresh = fixture(env, packer, owner, "PACK")
    surplus = fixture(env, packer, dual, "SPARE", historical_release=1020)
    shortage = fixture(env, packer, owner, "SHORT", historical_release=980)
    print(f"Delivery fixtures: review={fresh.serial}, surplus={surplus.serial}, short={shortage.serial}", flush=True)
    foreign_batch = int(env.sql(f"SELECT batch_id FROM mes_packaging_qc_batch WHERE workorder_id={shortage.id}"))
    fresh_photo = inspect_and_split(fresh, packer, shipper, foreign_batch)
    surplus_photo = pack_surplus(surplus, packer, foreign_batch, fresh_photo)
    foreign_photo = reject_shortage(shortage, packer, shipper)
    ordinary = dispatch(fresh, shipper, packer, fresh_photo, foreign_photo, False)
    confirm(fresh, owner, shipper, other, ordinary)
    shipment = dispatch(surplus, shipper, packer, surplus_photo, foreign_photo, True)
    complaint(surplus, dual, judge, other, fresh)
    confirm(surplus, dual, shipper, other, shipment)
    closed = fresh.one(owner, CUSTOMERS)
    case = {"feedback": "合成关单后反馈", "expectedVersion": closed["version"], "operationId": operation(),
            "photoId": fresh.photo(owner, "COMPLAINT", closed["version"])}
    customer_action(fresh, owner, f"{CUSTOMERS}/{fresh.id}/complaints", case, "CLOSED")
    pending = fresh.one(owner, CUSTOMERS)
    assert pending["customerStatus"] == "AFTER_SALES" and not pending["canConfirm"]
    assert pending["confirmedAt"] == closed["confirmedAt"] and pending["confirmedBy"] == closed["confirmedBy"]
    assert pending["complaints"][0].get("batchRef") is None
    manager = actor(env, "dlead", ["mes:pro:workorder:add", "mes:pro:workorder:edit",
                                   "mes:pro:workorder:list", "mes:order:approve"])
    reassigned_complaints(fresh, owner, dual, judge, manager, pending)
    return (
        f"T28-T33 {fresh.serial} reviewed 400+600, {surplus.serial} pre-inspected 1020, "
        f"1000 shipped once, 20 spare, self-judgement and self-resolution denied after reassignment, sales confirmation, "
        f"{shortage.serial} pre-inspected 980 blocked"
    )
