"""Import a current XLSX workbook and initialize its production flow transactionally."""

from copy import deepcopy
import datetime
from decimal import Decimal
import hashlib
import json
import os
import pathlib
import uuid
from tempfile import TemporaryDirectory
from urllib.parse import urlencode, urlsplit

from . import workbook
from .workbook import require

REMOVED_FIELDS = {"进度日期", "进度明细", "工序"}


MOULD_PHOTO_CODE = "FORGEFLOW-N002"


ARTWORK_CODE = "FORGEFLOW-N001"


FLOW_TABLES = {"badge_order_flow", "badge_order_stage", "badge_order_flow_event"}
INSERT_AFTER = {f"FORGEFLOW-N{n:03d}" for n in (1, 2, 5, 25, 9, 26, 17)}
RESERVED_NAMES = {
    "黑白稿",
    "刻模",
    "模具照片",
    "冲压品检",
    "合金胚子品检",
    "电镀前",
    "电镀后",
    "上色过程",
    "上色打样过程",
    "上色打样样品",
    "上色样品品检",
    "印刷",
    "印刷样品",
    "去印刷",
    "印刷回",
    "包装品检",
    "出货",
}


def routing_enabled(connection):
    objects = fetch(
        connection,
        """
        SELECT TABLE_NAME AS name, ENGINE AS engine FROM information_schema.tables
        WHERE table_schema=DATABASE() AND table_name IN
            ('mes_route_source_v','mes_route_template','mes_order_route','mes_stamping_order')
        """,
    )
    engines = {row["name"]: row["engine"] for row in objects}
    if not engines.keys() - {"mes_stamping_order"}:
        # Distinguish an old installation from a partial migration or missing grants.
        require(
            not fetch(
                connection, "SELECT 1 FROM md_workshop WHERE attr1='ROUTE_ONLY' LIMIT 1"
            ),
            "存在新路线车间，但找不到路线配置，请检查迁移及导入权限",
        )
        return False
    require(
        "mes_route_source_v" in engines
        and all(
            engines.get(table) == "InnoDB"
            for table in ("mes_route_template", "mes_order_route", "mes_stamping_order")
        ),
        "路线视图或事务表不完整，请检查迁移及导入权限",
    )
    return True


def legacy_departments(connection):
    departments = fetch(
        connection,
        """
        SELECT workshop_id, workshop_code, workshop_name FROM md_workshop
        WHERE enable_flag='Y' AND COALESCE(attr1,'')<>'ROUTE_ONLY'
            AND (workshop_code IN (%s,%s) OR
            (COALESCE(attr1,'')<>'RETIRED_FLOW'
             AND workshop_name NOT IN ('待接单','黑白稿','圆模比对','圆模对比')))
        ORDER BY CASE workshop_code WHEN %s THEN 0 WHEN %s THEN 1 ELSE 2 END,
            CASE WHEN attr3 IS NULL OR attr3<=0 THEN 9223372036854775807 ELSE attr3 END, workshop_id
        FOR SHARE
    """,
        (ARTWORK_CODE, MOULD_PHOTO_CODE, ARTWORK_CODE, MOULD_PHOTO_CODE),
    )
    codes = [row["workshop_code"] for row in departments]
    require(
        all(codes.count(code) == 1 for code in (ARTWORK_CODE, MOULD_PHOTO_CODE)),
        "黑白稿及模具照片工序必须启用且唯一",
    )
    return departments


def route_codes(craft, method, needs_print):
    numbers = [1, 2, 5 if method == "压模" else 25]
    plating, coloring = [8, 9], [11, 13, 14, 26]
    numbers += plating + coloring if craft == "烤漆" else coloring + plating
    if needs_print:
        numbers += [15, 16, 17]
    return [f"FORGEFLOW-N{number:03d}" for number in numbers + [20, 21]]


def route_departments(workshops, codes, extras):
    by_id = {row["workshop_id"]: row for row in workshops}
    by_code = {}
    for row in workshops:
        code = row["workshop_code"]
        if code in codes:
            require(code not in by_code, "路线车间编码重复：" + code)
            by_code[code] = row
    require(len(by_code) == len(codes), "请核对路线必需的车间是否已启用")
    require(isinstance(extras, list) and len(extras) <= 30, "模板最多增加 30 道工序")
    additions = {}
    for extra in extras:
        require(
            isinstance(extra, dict)
            and extra.keys() == {"afterCode", "name", "workshopId"},
            "模板附加工序格式错误",
        )
        after, name, workshop_id = (
            extra.get("afterCode"),
            extra.get("name"),
            extra.get("workshopId"),
        )
        require(
            after in codes
            and after in INSERT_AFTER
            and isinstance(name, str)
            and name.strip() not in RESERVED_NAMES
            and "\x00" not in name
            and 0
            < len(name.strip().encode("utf-16-le"))
            <= 80  # Java String.length() <= 40
            and type(workshop_id) is int
            and workshop_id in by_id,
            "请核对附加工序的位置、名称和接收车间",
        )
        additions.setdefault(after, []).append(
            {
                "workshop_id": workshop_id,
                "workshop_code": "FORGEFLOW-EXTRA",
                "workshop_name": name.strip(),
            }
        )
    departments = []
    for code in codes:
        departments.append(by_code[code])
        departments.extend(additions.get(code, []))
    return departments


def import_route(connection, order_id, routing):
    if not routing:
        return legacy_departments(connection), "artwork-first"
    rows = fetch(
        connection,
        "SELECT craft,material,needs_print,quantity FROM mes_route_source_v WHERE workorder_id=%s",
        (order_id,),
    )
    require(len(rows) == 1, "工单路线识别结果必须存在且唯一")
    source = rows[0]
    craft, material = source["craft"], source["material"]
    needs_print, quantity = source["needs_print"], source["quantity"]
    if craft is None:
        return legacy_departments(connection), "artwork-first"
    method = "压模" if material in ("铁", "铜", "铝") else "合金模"
    template = None
    if (
        craft in ("烤漆", "仿珐琅")
        and material in ("铁", "铜", "铝", "锌合金", "压合金")
        and needs_print in (0, 1)
        and quantity is not None
        and 0 < quantity <= 2147483647
        and int(quantity) == quantity
    ):
        matches = fetch(
            connection,
            """
            SELECT id,name,version,extras FROM mes_route_template
            WHERE craft=%s AND method=%s AND needs_print=%s AND enabled=1 FOR SHARE
            """,
            (craft, method, needs_print),
        )
        require(len(matches) <= 1, "同一组合存在多份启用的路线模板")
        if matches:
            template = matches[0]
    workshops = fetch(
        connection,
        """
        SELECT workshop_id, workshop_code, workshop_name FROM md_workshop
        WHERE enable_flag='Y' AND COALESCE(attr1,'')<>'RETIRED_FLOW' FOR SHARE
        """,
    )
    if template:
        codes = route_codes(craft, method, needs_print)
        departments = route_departments(workshops, codes, decode(template["extras"]))
        metadata = (craft, material, needs_print, template["id"], template["version"])
        if method == "压模":
            execute(
                connection,
                "INSERT INTO mes_stamping_order(workorder_id,iron_quantity,material_group) VALUES(%s,%s,%s)",
                (order_id, int(quantity), "IRON" if material == "铁" else "OTHER"),
            )
    else:
        departments = route_departments(workshops, [ARTWORK_CODE], [])
        metadata = (None,) * 5
    execute(
        connection,
        """
        INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,reuse_mould,
            template_id,template_version,source) VALUES (%s,%s,%s,%s,0,%s,%s,'IMPORT')
        """,
        (order_id, *metadata),
    )
    return departments, "multi-v1" if template else "route-review"


def initialize_flow(
    connection, order_id, order_no, source_hash, source_row, scan_base_url, routing
):
    departments, version = import_route(connection, order_id, routing)
    held = version == "route-review"
    operation = str(
        uuid.uuid5(workbook.NAMESPACE, f"current-flow:{source_hash}:{source_row}")
    )
    qr = scan_base_url.rstrip("/") + "/scan/upload?" + urlencode({"orderNo": order_no})
    flow_id = execute(
        connection,
        """
        INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,
            version,created_at,started_at,updated_at,template_version)
        VALUES (%s,%s,%s,%s,1,0,NOW(),IF(%s,NULL,NOW()),NOW(),%s)
    """,
        (order_id, "ON_HOLD" if held else "ACTIVE", qr, operation, held, version),
    )
    for sequence, department in enumerate(departments, 1):
        stage_status = (
            "ROUTE_HOLD" if held else "WAIT_RECEIVE" if sequence == 1 else "BLOCKED"
        )
        stage_id = execute(
            connection,
            """
            INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
                workshop_name_snapshot,stage_status,handed_off_at,updated_at)
            VALUES (%s,%s,%s,%s,%s,%s,%s,IF(%s=1,NOW(),NULL),NOW())
        """,
            (
                flow_id,
                order_id,
                sequence,
                department["workshop_id"],
                department["workshop_code"],
                department["workshop_name"],
                stage_status,
                stage_status == "WAIT_RECEIVE",
            ),
        )
        if sequence == 1:
            first_stage = stage_id
    execute(
        connection,
        "UPDATE badge_order_flow SET current_stage_id=%s WHERE flow_id=%s",
        (first_stage, flow_id),
    )
    execute(
        connection,
        "UPDATE pro_workorder SET status='CONFIRMED' WHERE workorder_id=%s",
        (order_id,),
    )
    events = [("ORDER_CREATED", None, "CONFIRMED", "")]
    if held:
        events.append(("ROUTE_REVIEW_REQUIRED", first_stage, "ROUTE_HOLD", ":review"))
    else:
        events.append(("FLOW_STARTED", None, "ACTIVE", ":start"))
        events.append(("HANDOFF_READY", first_stage, "WAIT_RECEIVE", ":handoff"))
    for event, stage, status, suffix in events:
        execute(
            connection,
            """
            INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,to_status,
                actor_user_id,operation_id,source,created_at)
            VALUES (%s,%s,%s,%s,1,%s,1,%s,'SYSTEM',NOW())
        """,
            (flow_id, order_id, stage, event, status, operation + suffix),
        )


def verify_flows(connection, source_hash):
    flows = fetch(
        connection,
        """
        SELECT f.template_version, f.flow_status, a.stage_status, a.handed_off_at,
            f.current_stage_id=a.stage_id AS at_first,
            a.workshop_code_snapshot AS first_code, m.workshop_code_snapshot AS second_code,
            (SELECT COUNT(*) FROM badge_order_stage s WHERE s.flow_id=f.flow_id AND s.seq_no>0) AS total,
            (SELECT COUNT(DISTINCT s.workshop_code_snapshot) FROM badge_order_stage s WHERE s.flow_id=f.flow_id
                AND s.seq_no>0 AND s.workshop_code_snapshot IN ('FORGEFLOW-N020','FORGEFLOW-N021')) AS tail_count
        FROM history_order_source h
        LEFT JOIN badge_order_flow f ON f.workorder_id=h.workorder_id
        LEFT JOIN badge_order_stage a ON a.flow_id=f.flow_id AND a.seq_no=1
        LEFT JOIN badge_order_stage m ON m.flow_id=f.flow_id AND m.seq_no=2
        WHERE h.source_sha256=%s
    """,
        (source_hash,),
    )
    require(flows, "批次不存在订单")
    for row in flows:
        require(row["first_code"] == ARTWORK_CODE, "批次存在未开流程或缺少黑白稿的订单")
        if row["template_version"] == "route-review":
            require(
                row["flow_status"] == "ON_HOLD"
                and row["stage_status"] == "ROUTE_HOLD"
                and row["at_first"]
                and row["handed_off_at"] is None
                and row["total"] == 1,
                "待核对工单出现了错误的工序或交接状态",
            )
        elif row["template_version"] == "multi-v1":
            require(row["tail_count"] == 2, "多路线工单缺少包装品检或出货")
        else:
            require(row["second_code"] == MOULD_PHOTO_CODE, "旧流程缺少第二道模具照片")


def same_source(stored, planned):
    raw = planned["raw"]
    if stored == raw:
        return True
    # Older imports wrote their two computed totals into the source JSON. Accept the old
    # representation only when both totals match today's plan and all other fields match.
    if not isinstance(stored, dict) or not isinstance(stored.get("cell_metadata"), dict):
        return False
    legacy = deepcopy(raw)
    legacy["derived_history"].pop("amounts", None)
    for header in ("金额", "含样运金额"):
        total = stored["cell_metadata"].get(header, {}).get("cached_value_recomputed")
        if type(total) not in (float, int) or Decimal(str(total)) != planned["finance"][workbook.FINANCE[header]]:
            return False
        legacy["fields"][header] = total
        legacy["cell_metadata"][header]["cached_value_recomputed"] = total
    return stored == legacy


def verify(c, plans, artwork_root, archive_root):
    serials = []
    artwork_count = 0
    for plan in plans:
        sha = plan["sha"]
        sheet_name = plan["name"]
        batch = fetch(
            c, "SELECT * FROM history_import_batch WHERE source_sha256=%s", (sha,)
        )
        require(
            len(batch) == 1
            and batch[0]["state"] == "COMPLETE"
            and batch[0]["archive_key"] == sha + "/source.xlsx",
            "Import batch is incomplete",
        )
        stored = fetch(
            c,
            "SELECT * FROM history_order_source WHERE source_sha256=%s ORDER BY source_row",
            (sha,),
        )
        require(len(stored) == len(plan["rows"]), "Stored order count differs")
        by_row = {row["source_row"]: row for row in stored}
        require(len(by_row) == len(stored), "Source row identity duplicated")
        for planned in plan["rows"]:
            raw = planned["raw"]
            source_row = by_row.get(raw["row"])
            require(
                source_row
                and source_row["source_sheet"] == sheet_name
                and same_source(decode(source_row["raw_source"]), planned),
                f"第 {raw['row']} 行原始字段或金额与已导入记录不一致，原单未改动，请人工核对",
            )
            require(
                not REMOVED_FIELDS.intersection(
                    decode(source_row["raw_source"]).get("fields", {})
                ),
                "Removed progress fields were reintroduced",
            )
            workorder_id = source_row["workorder_id"]
            workorder = fetch(
                c, "SELECT * FROM pro_workorder WHERE workorder_id=%s", (workorder_id,)
            )[0]
            require(
                workorder["order_source"] == "HISTORY"
                and workorder["serial_origin"] == "HISTORY",
                "Imported order identity differs",
            )
            serials.append(int(workorder["serial_no"]))
            finance = fetch(
                c,
                "SELECT * FROM pro_workorder_finance WHERE workorder_id=%s",
                (workorder_id,),
            )
            require(len(finance) == 1, "Finance row missing")
            for actual, expected in [
                (workorder, planned["sheet"]),
                (finance[0], planned["finance"]),
            ]:
                for key, expected_value in expected.items():
                    actual_value = actual[key]
                    if isinstance(actual_value, (datetime.datetime, datetime.date)):
                        actual_value = actual_value.isoformat()[:10]
                    require(
                        actual_value == expected_value,
                        "Stored order value differs: " + key,
                    )
            require(
                bool(source_row["artwork_missing"])
                == (not any(a["row"] == raw["row"] for a in plan["anchors"])),
                "Artwork coverage differs",
            )
        assets = fetch(
            c,
            "SELECT * FROM history_import_asset WHERE source_sha256=%s ORDER BY anchor_index",
            (sha,),
        )
        require(
            len(assets) == len(plan["anchors"]), "Artwork association count differs"
        )
        for anchor, record in zip(plan["anchors"], assets):
            order_id = by_row[anchor["row"]]["workorder_id"]
            require(
                record["source_sheet"] == sheet_name
                and record["source_row"] == anchor["row"]
                and record["workorder_id"] == order_id
                and record["asset_kind"] == "ARTWORK"
                and record["state"] == "READY"
                and record["source_hash"] == anchor["sha256"]
                and decode(record["anchor_json"]) == anchor,
                "Artwork source mapping differs",
            )
            artwork = fetch(
                c,
                "SELECT * FROM pro_workorder_artwork WHERE artwork_id=%s",
                (record["artwork_id"],),
            )[0]
            operation = str(
                uuid.uuid5(
                    workbook.NAMESPACE,
                    sha + ":" + sheet_name + ":" + str(anchor["anchor_index"]),
                )
            )
            suffix = workbook.artwork_suffix(anchor)
            key = f"orders/{order_id}/{operation}{suffix}"
            require(
                artwork["workorder_id"] == order_id
                and artwork["upload_operation_id"] == operation
                and artwork["storage_key"] == key
                and artwork["sha256"] == anchor["stored_sha256"]
                and artwork["size_bytes"] == anchor["stored_size"]
                and artwork["status"] == "READY"
                and artwork["original_name"] == f"history-{anchor['anchor_index']}{suffix}"
                and artwork["mime_type"] == "image/" + anchor["format"]
                and artwork["width_px"] == anchor["width"]
                and artwork["height_px"] == anchor["height"]
                and artwork["sort_order"] == anchor["order_within_row"],
                "Artwork metadata differs",
            )
            path = pathlib.Path(artwork_root) / key
            require(
                path.is_file()
                and workbook.digest_file(path) == anchor["stored_sha256"],
                "Artwork file missing or changed",
            )
            thumb = pathlib.Path(str(path) + ".thumb.png")
            require(
                thumb.is_file()
                and workbook.digest_file(thumb) == anchor["thumb_sha256"],
                "Artwork thumbnail missing or changed",
            )
            artwork_count += 1
        archived = pathlib.Path(archive_root) / sha / "source.xlsx"
        require(
            archived.is_file() and workbook.digest_file(archived) == sha,
            "Source archive missing or changed",
        )
        verify_flows(c, sha)
    require(
        len(serials) == sum(len(plan["rows"]) for plan in plans)
        and len(set(serials)) == len(serials)
        and serials == list(range(serials[0], serials[-1] + 1)),
        "Order serials are not continuous: " + repr(serials),
    )
    sequence = fetch(
        c,
        "SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'",
    )[0]["current_value"]
    require(int(sequence) >= serials[-1], "Order sequence did not advance")
    return {
        "orders": len(serials),
        "artwork": artwork_count,
        "first_serial": serials[0],
        "last_serial": serials[-1],
        "current_serial": int(sequence),
        "passed": True,
    }


WRITABLE = {
    "pro_workorder",
    "pro_workorder_finance",
    "pro_workorder_artwork",
    "history_order_source",
    "history_import_batch",
    "history_import_asset",
    "history_import_audit",
    "pro_workorder_serial_sequence",
}


def canonical(v):
    return json.dumps(
        v, ensure_ascii=False, sort_keys=True, separators=(",", ":"), default=str
    )


def decode(v):
    return json.loads(v) if isinstance(v, str) else v


class ReviewRequired(ValueError):
    """The caller can inspect rows and explicitly accept this exact review on a new run."""

    def __init__(self, rows, token):
        self.rows = rows
        self.token = token
        lines = ", ".join(str(item["row"]) for item in rows)
        super().__init__(f"第 {lines} 行金额或历史相似单待人工确认，未导入。请核对 rows 后再决定是否接受原表金额并作为新单导入")


def _review(connection, plan, review_token):
    rows = plan["rows"]
    products = sorted({row["sheet"]["product_name"] for row in rows})
    marks = ",".join(["%s"] * len(products))
    # Match the immutable source, not fields an operator may have corrected since import.
    candidates = fetch(connection, f"""
        SELECT h.workorder_id, h.source_sha256, h.source_row, h.raw_source, w.serial_no, a.source_hash
        FROM history_order_source h
        JOIN history_import_batch b ON b.source_sha256=h.source_sha256 AND b.state='COMPLETE'
        JOIN pro_workorder w ON w.workorder_id=h.workorder_id
        LEFT JOIN history_import_asset a ON a.workorder_id=h.workorder_id AND a.asset_kind='ARTWORK'
        WHERE h.source_sha256<>%s AND JSON_UNQUOTE(JSON_EXTRACT(h.raw_source,'$.fields."产品"')) IN ({marks})
        ORDER BY h.workorder_id, a.anchor_index
    """, (plan["sha"], *products))
    prior = {}
    for candidate in candidates:
        item = prior.setdefault(candidate["workorder_id"], (candidate, []))
        if candidate["source_hash"]:
            item[1].append(candidate["source_hash"])
    photos = {}
    for anchor in plan["anchors"]:
        photos.setdefault(anchor["row"], []).append(anchor["sha256"])

    def key(raw, images):
        # Older batches overwrote both totals. Never use those derived cells to exclude a match.
        fields = {k: v for k, v in raw["fields"].items() if k not in ("金额", "含样运金额")}
        return canonical([fields, images])

    index = {}
    for source, images in prior.values():
        raw = decode(source["raw_source"])
        if isinstance(raw, dict) and isinstance(raw.get("fields"), dict):
            index.setdefault(key(raw, images), []).append({
                "serialNo": str(source["serial_no"]), "row": source["source_row"],
                "sourceSha256": source["source_sha256"],
            })
    review = []
    for row in rows:
        raw = row["raw"]
        similar = index.get(key(raw, photos.get(raw["row"], [])), [])
        amounts = {name: data for name, data in raw["derived_history"]["amounts"].items() if data["review"]}
        if amounts or similar:
            review.append({"row": raw["row"], "amounts": amounts, "similarOrders": similar})
    if not review:
        require(review_token is None, "核对内容已变化，请重新查看导入计划")
        return None
    token = hashlib.sha256(canonical([plan["sha"], plan["name"], review]).encode()).hexdigest()
    if review_token != token:
        raise ReviewRequired(review, token)
    return {"token": token, "rows": review, "decision": "ACCEPT_SOURCE_AMOUNTS_AND_IMPORT_AS_NEW"}


def private(path):
    path = pathlib.Path(path)
    require(
        not any(
            p.is_symlink() or (hasattr(p, "is_junction") and p.is_junction())
            for p in (path, *path.parents)
        ),
        "Linked private storage is unsupported",
    )
    path.mkdir(parents=True, exist_ok=True, mode=0o700)
    if os.name != "nt":
        path.chmod(0o700)
    return path


def fetch(c, sql, args=()):
    with c.cursor() as q:
        q.execute(sql, args)
        return q.fetchall() if q.description else []


def execute(c, sql, args=()):
    with c.cursor() as q:
        q.execute(sql, args)
        return q.lastrowid


def precheck(c, expected_uuid, database):
    identity = fetch(c, "SELECT @@server_uuid AS uuid,DATABASE() AS db")[0]
    require(
        identity["uuid"] == expected_uuid and identity["db"] == database,
        "Wrong MySQL instance or database",
    )
    require(
        fetch(
            c,
            "SELECT user_id FROM sys_user WHERE user_id=1 AND status='0' AND del_flag='0'",
        ),
        "Import operator is unavailable",
    )
    require(
        fetch(
            c,
            "SELECT item_id FROM md_item WHERE item_id=10022 AND item_code='CUSTOM-ORDER' AND enable_flag='Y' AND unit_of_measure='PCS'",
        ),
        "Custom order product is unavailable",
    )
    for table in WRITABLE | FLOW_TABLES | {"history_import_auxiliary"}:
        r = fetch(
            c,
            "SELECT ENGINE FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s",
            (table,),
        )
        require(
            len(r) == 1 and r[0]["ENGINE"] == "InnoDB",
            "Transactional table is missing: " + table,
        )
    require(
        len(
            fetch(
                c,
                "SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'",
            )
        )
        == 1,
        "Order sequence is missing",
    )


def import_current_workbook(
    connection,
    source,
    sheet_name,
    artwork_root,
    archive_root,
    *,
    expected_server_uuid,
    expected_database,
    scan_base_url,
    review_token=None,
):
    """Read the workbook and commit its orders using a verified, dedicated DictCursor connection.

    The database principal must be enabled in history_import_authority. Keep the
    workbook and private storage roots outside the checkout. Retries use the same
    workbook bytes, sheet name, and storage roots. The scan base URL must be
    the application's HTTPS origin or base path.
    ReviewRequired.rows lists amount differences and prior orders. Only after a
    human accepts the proposed amounts and verifies all matches are new orders
    should the caller retry with review_token set to that exception's token.
    """
    parsed = urlsplit(scan_base_url)
    require(
        parsed.scheme == "https"
        and parsed.hostname
        and not any(
            (
                parsed.username,
                parsed.password,
                parsed.query,
                parsed.fragment,
            )
        ),
        "Expected an HTTPS scan base URL",
    )
    precheck(connection, expected_server_uuid, expected_database)
    principal = fetch(connection, "SELECT CURRENT_USER() AS principal")[0]["principal"]
    authority = fetch(
        connection,
        "SELECT actor_user_id,enabled FROM history_import_authority WHERE db_principal=%s",
        (principal,),
    )
    require(
        len(authority) == 1 and authority[0] == {"actor_user_id": 1, "enabled": 1},
        "Database account is not authorized for this import",
    )
    artwork_root = private(artwork_root)
    archive_root = private(archive_root)
    with TemporaryDirectory(prefix="forgeflow-current-workbook-") as prepared:
        source = pathlib.Path(source)
        plan = workbook.build_plan(source, sheet_name, pathlib.Path(prepared))
        auxiliary = workbook.load_auxiliary(source)
        return _import_plan(
            connection,
            plan,
            auxiliary,
            artwork_root,
            archive_root,
            principal,
            scan_base_url,
            review_token,
        )


def _import_plan(
    connection, plan, auxiliary, artwork_root, archive_root, principal, scan_base_url, review_token=None
):
    lock_name = "forgeflow-reviewed-monthly-import"
    require(
        fetch(connection, "SELECT GET_LOCK(%s,0) AS acquired", (lock_name,))[0][
            "acquired"
        ]
        == 1,
        "Another import is running",
    )
    committing = False
    written = []
    try:
        connection.commit()
        connection.begin()
        sequence = fetch(
            connection,
            "SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER' FOR UPDATE",
        )[0]["current_value"]
        sha = plan["sha"]
        existing = fetch(
            connection,
            "SELECT COUNT(*) AS n FROM history_order_source WHERE source_sha256=%s",
            (sha,),
        )[0]["n"]
        batch = fetch(
            connection,
            "SELECT source_sha256 FROM history_import_batch WHERE source_sha256=%s",
            (sha,),
        )
        if existing or batch:
            require(
                existing == len(plan["rows"]) and len(batch) == 1,
                "A partial or conflicting batch exists; review it before retrying",
            )
            result = verify(connection, [plan], artwork_root, archive_root)
            _save_auxiliary(connection, sha, auxiliary, verify_only=True)
            connection.rollback()
            return {**result, "already_imported": True}

        review = _review(connection, plan, review_token)
        max_serial = fetch(
            connection, "SELECT COALESCE(MAX(serial_no),0) AS n FROM pro_workorder"
        )[0]["n"]
        serial = max(int(sequence), int(max_serial))
        require(
            serial >= 100000 and serial + len(plan["rows"]) < 2**63,
            "Invalid order serial sequence",
        )
        archive_key = sha + "/source.xlsx"
        workbook.archive_source(plan["source"], archive_root / archive_key, sha)
        execute(
            connection,
            """
            INSERT INTO history_import_batch(
                source_sha256,archive_key,state,quantity_policy,started_by,created_at,updated_at)
            VALUES (%s,%s,'RUNNING','reject',1,NOW(),NOW())
        """,
            (sha, archive_key),
        )

        routing = routing_enabled(connection)
        covered = {anchor["row"] for anchor in plan["anchors"]}
        ids = {}
        for row in plan["rows"]:
            serial += 1
            source_row = row["raw"]["row"]
            ids[source_row] = _insert_order(
                connection,
                plan,
                row,
                serial,
                source_row not in covered,
                scan_base_url,
                routing,
            )
        for anchor in plan["anchors"]:
            _insert_artwork(
                connection, plan, anchor, ids[anchor["row"]], artwork_root, written
            )
        _save_auxiliary(connection, sha, auxiliary)
        execute(
            connection,
            """
            UPDATE history_import_batch SET state='COMPLETE',updated_at=NOW() WHERE source_sha256=%s
        """,
            (sha,),
        )
        execute(
            connection,
            """
            INSERT INTO history_import_audit(source_sha256,actor_user_id,action,details_json,created_at)
            VALUES (%s,1,'COMPLETE',%s,NOW())
        """,
            (
                sha,
                canonical(
                    {
                        "orders": len(plan["rows"]),
                        "artwork": len(plan["anchors"]),
                        "removedFields": sorted(REMOVED_FIELDS),
                        "databasePrincipal": principal,
                        "review": review,
                    }
                ),
            ),
        )
        execute(
            connection,
            "UPDATE pro_workorder_serial_sequence SET current_value=%s WHERE sequence_key='ORDER'",
            (serial,),
        )
        result = verify(connection, [plan], artwork_root, archive_root)
        # A lost commit acknowledgement can still mean the database committed.
        committing = True
        connection.commit()
        return {**result, "already_imported": False}
    except BaseException:
        if not committing:
            connection.rollback()
            for path in reversed(written):
                path.unlink(missing_ok=True)
        raise
    finally:
        if connection.open:
            fetch(connection, "SELECT RELEASE_LOCK(%s)", (lock_name,))


def _insert_order(
    connection, plan, row, serial, artwork_missing, scan_base_url, routing
):
    sha = plan["sha"]
    sheet = plan["name"]
    source_row = row["raw"]["row"]
    order_code = f"HIST-{sha[:32]}-{source_row}"
    columns = [
        "workorder_code",
        "workorder_name",
        "order_source",
        "product_id",
        "product_code",
        "unit_of_measure",
        "unit_name",
        "parent_id",
        "ancestors",
        "status",
        "workorder_type",
        "create_by",
        "create_time",
        "production_sheet_version",
        "serial_no",
        "serial_origin",
    ]
    values = [
        order_code,
        f"历史订单 {sheet}-{source_row}",
        "HISTORY",
        10022,
        "CUSTOM-ORDER",
        "PCS",
        "个",
        0,
        "0",
        "HISTORICAL_UNACTIVATED",
        "SELF",
        "history-import",
        None,
        "A4-P-v1",
        serial,
        "HISTORY",
    ]
    columns.extend(row["sheet"])
    values.extend(row["sheet"].values())
    order_id = execute(
        connection,
        "INSERT INTO pro_workorder ("
        + ",".join(columns)
        + ") VALUES ("
        + ",".join(["%s"] * len(columns))
        + ")",
        values,
    )
    execute(
        connection,
        """
        INSERT INTO history_order_source(workorder_id,source_sha256,source_sheet,source_row,raw_source,artwork_missing)
        VALUES (%s,%s,%s,%s,%s,%s)
    """,
        (order_id, sha, sheet, source_row, canonical(row["raw"]), artwork_missing),
    )
    finance = row["finance"]
    execute(
        connection,
        "INSERT INTO pro_workorder_finance(workorder_id,"
        + ",".join(finance)
        + ") VALUES ("
        + ",".join(["%s"] * (len(finance) + 1))
        + ")",
        [order_id, *finance.values()],
    )
    initialize_flow(
        connection, order_id, order_code, sha, source_row, scan_base_url, routing
    )
    return order_id


def _insert_artwork(connection, plan, anchor, order_id, artwork_root, written):
    sha, sheet = plan["sha"], plan["name"]
    index = anchor["anchor_index"]
    operation = str(uuid.uuid5(workbook.NAMESPACE, f"{sha}:{sheet}:{index}"))
    suffix = workbook.artwork_suffix(anchor)
    key = f"orders/{order_id}/{operation}{suffix}"
    target = artwork_root / key
    image_hash = anchor["stored_sha256"]
    for destination, source, digest in (
        (target, plan["directory"] / f"{image_hash}{suffix}", image_hash),
        (
            pathlib.Path(str(target) + ".thumb.png"),
            plan["directory"] / f"{image_hash}.thumb.png",
            anchor["thumb_sha256"],
        ),
    ):
        existed = destination.exists()
        workbook.atomic_bytes(destination, source.read_bytes(), digest)
        if not existed:
            written.append(destination)
    artwork_id = execute(
        connection,
        """
        INSERT INTO pro_workorder_artwork(workorder_id,upload_operation_id,uploaded_by,original_name,storage_key,
            mime_type,size_bytes,sha256,width_px,height_px,sort_order,status,created_at)
        VALUES (%s,%s,1,%s,%s,%s,%s,%s,%s,%s,%s,'READY',NOW())
    """,
        (
            order_id,
            operation,
            f"history-{index}{suffix}",
            key,
            "image/" + anchor["format"],
            anchor["stored_size"],
            image_hash,
            anchor["width"],
            anchor["height"],
            anchor["order_within_row"],
        ),
    )
    execute(
        connection,
        """
        INSERT INTO history_import_asset(source_sha256,source_sheet,anchor_index,source_row,asset_kind,
            source_hash,anchor_json,workorder_id,artwork_id,state)
        VALUES (%s,%s,%s,%s,'ARTWORK',%s,%s,%s,%s,'READY')
    """,
        (
            sha,
            sheet,
            index,
            anchor["row"],
            anchor["sha256"],
            canonical(anchor),
            order_id,
            artwork_id,
        ),
    )


def _save_auxiliary(connection, sha, auxiliary, verify_only=False):
    for sheet, rows in auxiliary.items():
        for row in rows:
            key = (sha, sheet, row["row"])
            if verify_only:
                existing = fetch(
                    connection,
                    """
                    SELECT raw_record FROM history_import_auxiliary
                    WHERE source_sha256=%s AND source_sheet=%s AND source_row=%s
                """,
                    key,
                )
                require(
                    len(existing) == 1 and decode(existing[0]["raw_record"]) == row,
                    "Existing auxiliary source metadata differs",
                )
            else:
                execute(
                    connection,
                    """
                    INSERT INTO history_import_auxiliary(source_sha256,source_sheet,source_row,raw_record)
                    VALUES (%s,%s,%s,%s)
                """,
                    (*key, canonical(row)),
                )
