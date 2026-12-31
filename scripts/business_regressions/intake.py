"""Exercise the daily XLSX and WEB order entry points in the isolated Compose test."""

from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from threading import Barrier

from openpyxl import Workbook
from openpyxl.drawing.image import Image
from openpyxl.utils import get_column_letter

from scripts.order_import.daily import DailyImporter, ORDERS
from scripts.order_import.daily_workbook import HEADERS
from .delivery import IMAGE, actor, operation


IMAGE_HASH = sha256(IMAGE).hexdigest()
CLERK = [
    "mes:pro:workorder:add", "mes:pro:workorder:list", "mes:pro:workorder:query",
    "mes:pro:workorder:edit", "mes:order:edit:production",
    "mes:order:artwork:read", "mes:order:artwork:upload", "mes:order:print",
]


def intake_users(env):
    if not hasattr(env, "_intake_users"):
        clerk = actor(env, "clerk", CLERK)
        sales = actor(env, "isale", "mes:sales:work")
        mould = actor(env, "mould", "mes:mould:intake", "002")
        env._intake_users = clerk, sales, mould
    return env._intake_users


def body_for(serial, design, sales, mould, craft="烤漆", material="铁", *,
             plate=True, color=True, printing=False, sequence=None):
    spec = {
        "material": material, "salesUserId": sales.id, "blank": material != "无",
        "plating": plate, "coloring": color, "print": printing, "sample": False,
        "artworkSha256": IMAGE_HASH,
    }
    sheet = {
        "designNo": design, "productName": "合成开单", "clientCode": "SYNTHETIC",
        "quantity": 1000, "orderDate": "2026-12-23", "requestDate": "2027-01-08",
        "materialDescription": material, "packagingRequirements": "测试袋装",
        "accessoryRequirements": "测试配件", "productionInstructions": "合成开单验收",
    }
    if craft:
        sheet["processRequirements"] = spec["craft"] = craft
    if spec["blank"]:
        spec.update(mouldUserId=mould.id, mouldCount=2)
    if "3D" in craft:
        spec["artwork3d"] = True
    if plate:
        spec["platingFactory"] = "合成电镀一厂"
    if color:
        spec["colorNote"] = "合成红"
    if sequence:
        spec["sequence"] = sequence
    if printing:
        method = "UV" if craft.startswith("UV") else "胶印" if craft == "Offset Print" else "丝印"
        spec.update(printMethod=method, printOperator="模拟操作员1", printColorNote="合成黑")
    return {
        "source": "WEB", "serialNo": str(serial), "createOperationId": operation(),
        "productionSheet": sheet, "execution": spec, "orderInfo": {"remark": "合成备注"},
    }


def excel_row(body, people):
    """Create independent Chinese input columns. Do not reuse the importer's field mapping."""
    sheet, spec = body["productionSheet"], body["execution"]

    def name(group, key):
        if key in spec:
            return next(person["name"] for person in people[group] if int(person["userId"]) == spec[key])

    def flag(key):
        return "是" if spec[key] else "否"

    return {
        "流水号": body["serialNo"], "图号": sheet["designNo"], "产品": sheet["productName"],
        "客户": sheet["clientCode"], "数量": sheet["quantity"], "下单日期": sheet["orderDate"],
        "交期": sheet["requestDate"], "材料": sheet["materialDescription"], "工艺": sheet.get("processRequirements"),
        "生产说明": sheet["productionInstructions"], "配件": sheet["accessoryRequirements"],
        "包装": sheet["packagingRequirements"], "备注": body["orderInfo"]["remark"],
        "业务员": name("sales", "salesUserId"), "刻模人员": name("mould", "mouldUserId"),
        "模具套数": spec.get("mouldCount"), "上色要求": spec.get("colorNote"),
        "电镀厂": spec.get("platingFactory"), "印刷用色": spec.get("printColorNote"),
        "印刷人员": spec.get("printOperator"), "印刷工艺": spec.get("printMethod"),
        "立体稿核对": spec.get("artwork3d"), "工序顺序": spec.get("sequence"),
        "是否制胚": flag("blank"), "是否印刷": flag("print"), "是否上色": flag("coloring"),
        "是否电镀": flag("plating"), "是否打样": flag("sample"), "打样数量": spec.get("sampleQuantity"),
        "确认方式": spec.get("confirmation"),
    }


def write_daily(path, rows, *, missing=()):
    book = Workbook()
    ws = book.active
    ws.title = "开单"
    ws.append(HEADERS)
    artwork = get_column_letter(HEADERS.index("图稿") + 1)
    for index, row in enumerate(rows):
        assert set(row).issubset(HEADERS)
        ws.append([row.get(col) for col in HEADERS])
        if index not in missing:
            ws.add_image(Image(BytesIO(IMAGE)), f"{artwork}{index + 2}")
    book.save(path)
    book.close()


def detail(client, number):
    return client.call(f"{ORDERS}/resolve?serialNo={number}")["data"]


def web_entry(client, body):
    original = client.call(ORDERS, "POST", body)["data"]
    oid, spec = original["workorderId"], original["execution"]
    if not spec["issues"]:
        assert spec["state"] == "WAIT_ARTWORK" and not spec["artworkId"]
        art = client.call(f"{ORDERS}/{oid}/artworks", "POST", form={
            "operationId": operation(), "file": ("web.png", "image/png", IMAGE), "caption": "合成原图",
        })["data"]
        client.call(f"{ORDERS}/{oid}/execution/bind", "POST", {
            "operationId": operation(), "expectedVersion": spec["version"],
            "serialNo": original["serialNo"], "designNo": body["productionSheet"]["designNo"],
            "artworkId": art["artworkId"],
        })
    return detail(client, body["serialNo"])


class ConcurrentEntry:
    """Both submits go to the real API. One upload response can be dropped after commit."""

    def __init__(self, clerk, web):
        self.clerk = clerk
        self.web = web
        self.web_body = None
        self.web_result = None
        self.interrupt_upload = False

    def call(self, path, method="GET", body=None, form=None):
        if path == ORDERS and self.web_body and body["serialNo"] == self.web_body["serialNo"]:
            assert body["source"] == "EXCEL" and self.web_body["source"] == "WEB"
            gate = Barrier(2, timeout=15)

            def submit(client, payload):
                gate.wait()
                return client.call(ORDERS, "POST", payload)

            with ThreadPoolExecutor(max_workers=2) as pool:
                future = pool.submit(submit, self.web, self.web_body)
                result = submit(self.clerk, body)
                self.web_result = future.result()["data"]
                self.web_body = None
                return result
        response = self.clerk.call(path, method, body, form)
        if self.interrupt_upload and path.endswith("/artworks"):
            self.interrupt_upload = False
            raise TimeoutError("Interrupted after successful upload")
        return response

    def request(self, path):
        return self.clerk.request(path)


def assert_status(report, *expected):
    assert [item["status"] for item in report] == list(expected), report


def counts(env, first, last):
    return env.sql(f"""
        SELECT COUNT(*), COUNT(DISTINCT w.serial_no),
            (SELECT COUNT(*) FROM pro_workorder_artwork a JOIN pro_workorder o USING(workorder_id)
             WHERE o.serial_no BETWEEN {first} AND {last}),
            (SELECT COUNT(*) FROM mes_execution_version v JOIN pro_workorder o USING(workorder_id)
             WHERE o.serial_no BETWEEN {first} AND {last})
        FROM pro_workorder w WHERE w.serial_no BETWEEN {first} AND {last}
    """)


def daily_scenario(env, root, users, people, first):
    clerk, sales, mould = users
    web = actor(env, "iweb", CLERK)
    api = ConcurrentEntry(clerk.client, web.client)
    path = root / "今日.xlsx"
    state_dir = root / "state"

    def restart():
        return DailyImporter(api, state_dir, sheet="开单", delay=0.02, actor_id=clerk.id)

    design = f"INK-{env.run_id}"
    orders = [body_for(first + i, design, sales, mould) for i in range(6)]
    rows = [excel_row(body, people) for body in orders]
    rows[0]["模具套数"] = None
    rows[1]["模具套数"] = 3
    reader = restart()
    write_daily(path, rows[:2])
    assert_status(reader.scan(root), "新增", "新增")
    assert counts(env, first, first + 2) == "2\t2\t2\t2"
    assert int(detail(clerk.client, first)["execution"]["mouldCount"]) == 1
    assert int(detail(clerk.client, first + 1)["execution"]["mouldCount"]) == 3
    rows[1]["模具套数"] = None  # Preserve its recorded three sets on subsequent saves.
    for _ in range(2):
        write_daily(path, rows[:2])
        assert_status(reader.scan(root), "无变化", "无变化")
    copy = root / "另存.xlsx"
    copy.write_bytes(path.read_bytes())
    assert_status(reader.scan(root), "无变化", "无变化")
    reader = restart()
    write_daily(path, rows[:3])
    api.web_body = orders[2]
    report = reader.scan(root)
    assert sorted(item["status"] for item in report) == sorted(["无变化"] * 4 + ["新增"]), report
    created = next(row for row in report if row["status"] == "新增")
    assert api.web_result["workorderId"] == created["workorderId"]
    assert counts(env, first, first + 2) == "3\t3\t3\t3"
    write_daily(path, [dict(rows[1], 数量=999)])
    assert_status(reader.scan(root), "冲突")
    order = detail(clerk.client, first + 1)
    assert float(order["productionSheet"]["quantity"]) == 1000
    assert int(order["execution"]["mouldCount"]) == 3
    assert counts(env, first, first + 2) == "3\t3\t3\t3"

    # T02. The written image survives the dropped reply but must not start production.
    (root / "~$今日.xlsx").write_bytes(b"temporary")
    path.write_bytes(b"PK")
    assert_status(reader.scan(root), "失败")
    api.interrupt_upload = True
    write_daily(path, [rows[3], dict(rows[4], 流水号=None), rows[5]], missing=(0,))
    report = reader.scan(root)
    assert_status(report, "待补", "待补", "失败")
    assert "图稿" in report[0]["reason"] and "流水号" in report[1]["reason"]
    assert counts(env, first + 3, first + 5) == "2\t2\t1\t0"
    for number in (first + 3, first + 5):
        held = detail(clerk.client, number)
        assert held["flowStatus"] == "PENDING_REVIEW" and held["execution"]["state"] == "WAIT_ARTWORK"
        assert not held["execution"].get("artworkId")
        assert all(stage["status"] == "BLOCKED" for stage in held["execution"]["route"])
    reader = restart()
    write_daily(path, rows[3:])
    report = reader.scan(root)
    assert_status([item for item in report if item["file"] == path.name], "已更新", "新增", "已更新")
    assert counts(env, first, first + 5) == "6\t6\t6\t6"
    ids = set()
    for number in range(first, first + 6):
        order = detail(clerk.client, number)
        assert order["execution"]["state"] == "ACTIVE" and order["productionSheet"]["designNo"] == design
        oid, art = order["workorderId"], order["execution"]["artworkId"]
        headers, content = clerk.client.request(f"{ORDERS}/{oid}/artworks/{art}/content")
        assert "private" in headers["Cache-Control"] and content == IMAGE
        ids.add(art)
    assert len(ids) == 6

    # T03. Both requests originate in the workbook. A separate supervisor decides through the API.
    judge = actor(env, "irev", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    for remark in ("备注修订", "再次核对", "备注修订"):
        note = dict(rows[3], 备注=remark, 变更说明="订正普通资料")
        write_daily(path, [note])
        assert_status(reader.scan(root), "已更新")
        current = detail(clerk.client, first + 3)
        assert current["orderInfo"]["remark"] == remark
    oid = current["workorderId"]
    assert env.sql(f"""SELECT COUNT(*) FROM pro_workorder_change_operation
        WHERE workorder_id={oid} AND action_name='DATA' AND actor_user_id={clerk.id}
          AND reason='订正普通资料'""") == "3"
    for action, reason, decision in (
            ("reject", "客户调整数量", "暂按原单保留在制品"),
            ("approve", "客户书面确认数量", "已复核在制件数，按新单数量下发")):
        write_daily(path, [dict(note, 数量=1050, 变更说明=reason)])
        assert_status(reader.scan(root), "待审批")
        pending = detail(clerk.client, first + 3)
        state = pending["execution"]
        assert state["pendingChange"] and float(pending["productionSheet"]["quantity"]) == 1000
        assert float(state["pendingChange"]["draft"]["productionSheet"]["quantity"]) == 1050
        reader = restart()
        assert_status([r for r in reader.scan(root) if r["file"] == path.name], "待审批")
        if action == "approve":
            write_daily(path, [dict(note, 数量=1200, 变更说明=reason)])
            report = reader.scan(root)
            assert_status(report, "冲突")
            assert "未提交" in report[0]["reason"]
            unchanged = detail(clerk.client, first + 3)["execution"]
            assert unchanged["version"] == state["version"]
            assert unchanged["pendingChange"] == state["pendingChange"]
        assert counts(env, first, first + 5) == "6\t6\t6\t6"
        decided = judge.client.call(f"{ORDERS}/{oid}/execution/{action}", "POST", {
            "operationId": operation(), "expectedVersion": state["version"], "reason": decision,
            "changeId": state["pendingChange"]["changeId"],
        })["data"]
        assert decided["state"] == "ACTIVE" and not decided.get("pendingChange")
        assert decided["revision"] == (1 if action == "reject" else 2)
        # Neither the rejected application nor the unsubmitted 1200-piece edit can
        # turn into another application on a restart after the decision.
        reader = restart()
        assert_status([r for r in reader.scan(root) if r["file"] == path.name], "冲突")
        checked = detail(clerk.client, first + 3)
        assert checked["execution"]["version"] == decided["version"]
        assert not checked["execution"].get("pendingChange")
        assert float(checked["productionSheet"]["quantity"]) == (1000 if action == "reject" else 1050)
    assert [entry["status"] for entry in decided["changes"]] == ["APPROVED", "REJECTED"]
    assert env.sql(f"""SELECT COUNT(*) FROM mes_execution_change
        WHERE workorder_id={oid} AND requested_by={clerk.id}""") == "2"
    write_daily(path, [rows[3]])  # Old saved copy, no explicit change request.
    assert_status(reader.scan(root), "冲突")
    assert float(detail(clerk.client, first + 3)["productionSheet"]["quantity"]) == 1050
    assert counts(env, first, first + 5) == "6\t6\t6\t7"


# Ten reference branches, two explicitly omitted operations and two cases held for review.
# The station expectations are independent of the Java planner and the Excel field mapping.
BRANCHES = (
    ("烤漆", "铁", {"printing": True}, [2, 5, 8, 9, 11, 26, 16, 17]),
    ("烤漆", "锌合金", {}, [2, 25, 8, 9, 11, 26]),
    ("仿珐琅", "铜", {}, [2, 5, 11, 26, 8, 9]),
    ("仿珐琅", "压合金", {"printing": True}, [2, 25, 11, 26, 8, 9, 16, 17]),
    ("Die-struck", "铝", {"color": False}, [2, 5, 8, 9]),
    ("3D Casting", "锌合金", {"color": False}, [2, 25, 8, 9]),
    ("3D Enamels", "锌合金", {"sequence": "PLATE_FIRST"}, [2, 25, 8, 9, 11, 26]),
    ("Offset Print", "无", {"plate": False, "color": False, "printing": True}, [16, 17]),
    ("UV", "铁", {"color": False, "printing": True}, [2, 5, 8, 9, 16, 17]),
    ("UV 3D", "锌合金", {"color": False, "printing": True}, [2, 25, 8, 9, 16, 17]),
    ("烤漆", "铁", {"color": False}, [2, 5, 8, 9]),
    ("仿珐琅", "铜", {"plate": False}, [2, 5, 11, 26]),
    ("", "铁", {}, None),
    ("烤漆", "铁", {"sequence": "COLOR_FIRST"}, None),
)


class PreviewEntry:
    def __init__(self, client):
        self.client = client
        self.previews = {}
        self.inputs = {}

    def call(self, path, method="GET", body=None, form=None):
        if path == ORDERS and method == "POST":
            number = body["serialNo"]
            self.inputs[number] = body
            self.previews[number] = self.client.call(f"{ORDERS}/execution/preview", "POST", body)["data"]
        return self.client.call(path, method, body, form)


def route_scenario(env, root, users, people, first):
    clerk, sales, mould = users
    api = PreviewEntry(clerk.client)
    rows, bodies = [], []
    for i, (craft, material, fields, _) in enumerate(BRANCHES):
        design = f"RT-{env.run_id}-{i}"
        number = first + 2 * i
        excel = body_for(number, design, sales, mould, craft, material, **fields)
        rows.append(excel_row(excel, people))
        bodies.append(body_for(number + 1, design, sales, mould, craft, material, **fields))
    write_daily(root / "工艺.xlsx", rows)
    reader = DailyImporter(api, root / "state", sheet="开单", delay=0.02, actor_id=clerk.id)
    reports = reader.scan(root)
    assert len(reports) == len(BRANCHES), reports
    checks = {}
    for i, (body, report) in enumerate(zip(bodies, reports, strict=True)):
        middle = BRANCHES[i][-1]
        codes = [f"FORGEFLOW-N{n:03d}" for n in [1, *middle, 20, 21]] if middle else []
        assert report["status"] == ("新增" if codes else "待补"), report
        excel = detail(api, report["serialNo"])
        web = web_entry(api, body)
        assert excel["workorderId"] != web["workorderId"]
        for entry, source in ((excel, "EXCEL"), (web, "WEB")):
            number = entry["serialNo"]
            submitted = api.inputs[number]
            assert submitted["source"] == source
            for field in ("productionSheet", "execution", "orderInfo"):
                assert submitted[field] == body[field], (i, source, field)
            preview = api.previews[number]
            spec = entry["execution"]
            assert preview["phase"] == spec["phase"] == "BULK"
            assert [step["code"] for step in preview["route"]] == codes, (i, preview)
            assert [step["code"] for step in spec["route"]] == codes, (i, source, spec["route"])
            assert preview["issues"] == spec["issues"]
            assert spec["salesUserId"] == sales.id and spec["sampleRound"] == 0
            if codes:
                assert not spec["issues"] and spec["state"] == "ACTIVE" and spec["artworkId"]
                assert spec["route"][0]["status"] == "DONE"
                assert spec["route"][1]["status"] == "WAIT_RECEIVE"
                assert spec["artworkSha256"] == IMAGE_HASH
                assert [step["code"] for step in spec["history"][0]["route"]] == codes
            else:
                assert spec["issues"] and spec["state"] == "PENDING" and not spec["artworkId"]
                assert entry["flowStatus"] == "PENDING_REVIEW"
            checks[int(number)] = (source, ",".join(codes) or "-", "ACTIVE" if codes else "PENDING")
    last = first + 2 * len(BRANCHES) - 1
    actual = env.sql(f"""
        SELECT w.serial_no, e.source, COALESCE((
            SELECT GROUP_CONCAT(s.workshop_code_snapshot ORDER BY s.seq_no)
            FROM badge_order_stage s WHERE s.workorder_id=w.workorder_id AND s.seq_no>0
        ), '-'), e.state
        FROM pro_workorder w JOIN mes_order_execution e USING(workorder_id)
        JOIN mes_order_sales p USING(workorder_id)
        WHERE w.serial_no BETWEEN {first} AND {last} AND w.quantity=1000
          AND p.sales_user_id={sales.id} AND e.opened_by={clerk.id}
          AND e.phase='BULK' AND e.sample_round=0 ORDER BY w.serial_no
    """)
    expected = "\n".join(f"{number}\t" + "\t".join(checks[number]) for number in sorted(checks))
    assert actual == expected, (expected, actual)


def check_intake(env):
    users = intake_users(env)
    people = users[0].client.call(f"{ORDERS}/execution/options")["data"]
    first = 8_000_000_000 + int(env.run_id[:7], 16) * 100
    with TemporaryDirectory(dir=".") as folder:
        daily_scenario(env, Path(folder), users, people, first)
    with TemporaryDirectory(dir=".") as folder:
        route_scenario(env, Path(folder), users, people, first + 10)
    return (f"T01/T02 + Excel T03 {first}–{first + 5}, T04/T20 {len(BRANCHES)} paired previews and orders "
            f"{first + 10}–{first + 9 + 2 * len(BRANCHES)}")
