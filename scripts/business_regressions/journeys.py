"""T39/T40. End-to-end synthetic production, no direct order or inventory updates."""
from argparse import ArgumentParser
from dataclasses import replace
from pathlib import Path
from tempfile import TemporaryDirectory

from playwright.sync_api import expect, sync_playwright

from . import delivery, intake, mould, processing as p
from .__main__ import TestEnvironment
from .lots import LotOrder, lot, lot_draft, open_draft
from .mobile import button, login, snapshot
from .physical import finish_packing


def record(order, label):
    row = order.env.sql(f"""
        SELECT f.flow_status, e.phase, f.version, COALESCE(s.workshop_code_snapshot,'-'),
               COALESCE((SELECT GROUP_CONCAT(CONCAT(l.lot_id,'/',l.state,'/',l.quantity) ORDER BY lot_id)
                         FROM mes_route_lot l JOIN badge_order_stage a ON a.stage_id=l.stage_id
                            AND a.attempt_no=l.attempt_no AND a.seq_no>0
                         WHERE l.workorder_id=f.workorder_id AND l.phase=e.phase AND l.quantity>0),'-')
        FROM badge_order_flow f JOIN mes_order_execution e USING(workorder_id)
        LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE f.workorder_id={order.id}
    """)
    assert row
    print(order.serial, label, row, flush=True)
    return row.split()[0]


def excel(env, u):
    draft = lot_draft(env, u, 39, plate=True, color=True, printing=True)
    draft["execution"].update(confirmation="STAGED", sample=True, sampleQuantity=5)
    serial = draft["serialNo"]
    print("Excel", serial, flush=True)
    people = u.clerk.client.call(f"{intake.ORDERS}/execution/options")["data"]
    with TemporaryDirectory() as name:
        root = Path(name)
        intake.write_daily(root / "test.xlsx", [intake.excel_row(draft, people)])
        reader = intake.DailyImporter(u.clerk.client, root / "state", sheet="开单", delay=0.02, actor_id=u.clerk.id)
        result = reader.scan(root)
        intake.assert_status(result, "新增")
        assert reader.scan(root) == []  # An untouched file is skipped.
        intake.write_daily(root / "test.xlsx", [intake.excel_row(draft, people)])
        intake.assert_status(reader.scan(root), "无变化")
    order = LotOrder(env, result[0]["workorderId"], serial, "铁", 1000, 5)
    assert record(order, "Excel写入") == "ACTIVE"
    row = mould.lookup(u.maker, serial)
    saved = mould.upload(u.maker, mould.photo_form(row, "front"))
    photo = saved["slots"][0]
    assert mould.report(u.maker, mould.lookup(u.maker, serial), (1, photo["photoId"]))["completed"]
    return order


def merge(order, inspector, quantities):
    view = order.view(inspector)
    rows = [r for r in view["lots"] if r["state"] == "PASS"]
    assert sorted(quantities) == sorted(r["quantity"] for r in rows)
    record(order, "分批检验")
    merged = order.act(inspector, "MERGE", rows[0], lotIds=[r["lotId"] for r in rows])
    record(order, "合批")
    return order.verify(inspector, "PASS", sum(quantities), merged)


def plate(order, u, source, passed, rework=False):
    n = passed["quantity"]
    qc = u.plater
    out = p.send(order, source, qc, passed, n, "合成电镀一厂")
    assert order.view(qc)["instructions"]["platingFactory"] == out["supplier"]
    waiting = p.receive(order, qc, out, n)
    checked = order.inspect(qc, waiting, n - (10 if rework else 0), 10 if rework else 0)
    if not rework:
        return order.verify(qc, "PASS", n, checked)
    defect = lot(order.view(qc), "DEFECT", 10)
    sent = order.dispose(qc, defect, "RETURN", "原厂返镀")
    back = order.verify(qc, "OUTSIDE", 10, sent)
    assert out["supplier"] == back["supplier"]
    record(order, "原厂返镀")
    order.inspect(qc, p.receive(order, qc, back, 10), 10)
    return merge(order, qc, [n-10, 10])


def color(order, u, source, passed):
    n = passed["quantity"]
    sent = order.act(source, "RELEASE", passed, quantity=n)
    handover = order.verify(u.lead, "HANDOVER", n, sent)
    order.act(u.lead, "ASSIGN", handover, ownerId=u.painter.id, reason="本轮整单派给一人")
    assert order.view(u.painter)["instructions"]["colorOwner"]
    return p.color_finish(order, u, u.painter, p.paint(order, u.painter, handover))


def imprint(order, u, batch, vendor="模拟操作员1"):
    n = batch["quantity"]
    sent = p.send(order, u.color_qc, u.printer, batch, n, vendor)
    view = order.view(u.printer)
    assert view["instructions"]["printOperator"] == vendor and view["instructions"]["printColorNote"] == "合成黑"
    assert lot(view, "OUTSIDE", n)["actorName"]
    waiting = p.receive(order, u.printer, sent, n)
    checked = order.inspect(u.printer, waiting, n)
    delivery.read_photo(u.printer, f"{order.path}/photos/{checked['photoId']}")
    return order.verify(u.printer, "PASS", n, checked)


def approve(order, u, stage, final, round_no=1):
    pending = p.pending(order, u, stage, final=final, round_no=round_no)
    record(order, "客户待确认")
    decided = p.decide_sample(order, u, pending, "客户已核对本轮样品")
    order = p.release_sample(order, u, decided)
    record(order, "开单员放行")
    return order


def finish(order, u, source, passed, complaint=False):
    qty = passed["quantity"]
    sent = order.act(source, "RELEASE", passed, quantity=qty)
    batch = order.verify(u.pack, "HANDOVER", qty, sent)
    order.inspect(u.pack, p.receive(order, u.pack, batch, qty), qty)
    assert order.view(u.pack)["instructions"]["packagingRequirements"] == "测试袋装"
    record(order, "最终专检")
    final, proof = finish_packing(order, u, qty)
    record(order, "装箱")
    shipper = delivery.operator(order.env, "ship" + order.serial[-2:], "mes:shipping:work", "shipping_operator", "021")
    stranger = delivery.operator(order.env, "str" + order.serial[-2:], "mes:sales:work")
    shipment = delivery.dispatch(final, shipper, u.pack, proof, None, False)
    assert record(order, "实发1000") == "SHIPPED"
    if complaint:
        judge = intake.actor(order.env, "cj40", ["mes:service:judge", "mes:order:artwork:read"])
        batches = final.one(u.sales, delivery.CUSTOMERS)["batches"]
        ref = next(b["batchRef"] for b in batches if "合成电镀一厂" in b["label"])
        assert any("合成压铸一厂" in b["label"] for b in batches)
        delivery.complaint(final, u.sales, judge, stranger, None, source_ref=ref)
        review = final.one(judge, delivery.CUSTOMERS)
        delivery.read_photo(judge, review["artworkUrl"])
        assert any(b.get("inspectionHistory") and "电镀" in b["label"] for b in review["batches"])
        assert record(order, "投诉判责解决") == "SHIPPED"
    delivery.confirm(final, u.sales, shipper, stranger, shipment)
    assert record(order, "业务员关单") == "CLOSED"
    trace = u.boss.client.call(f"/mes/workshop/orders/{order.id}")["data"]
    assert trace["execution"]["source"] == ("EXCEL" if order.serial.endswith("39") else "WEB")
    assert trace["balances"] and len(trace["checks"]) >= (2 if order.serial.endswith("49") else 4)
    assert sum(box["quantity"] for box in trace["boxes"]) == 1000
    assert trace["shipped"][0]["recordedQuantity"] == 1000
    assert trace["shipped"][0]["spareQuantity"] == qty - 1000
    assert len(trace["samples"]) == (2 if order.serial.endswith("39") else 0)
    assert len(trace["serviceCases"]) == int(complaint)


def initial_sample(env, u):
    order = excel(env, u)
    plated = plate(order, u, u.inspect, p.stamp(order, u, 5))
    colored = color(order, u, u.plater, plated)
    order = approve(order, u, p.COLOR_QC, False)
    imprint(order, u, colored)
    return approve(order, u, p.PRINT, True)


def check_reapproval(env, u):
    """T19/T25. A changed plating finish invalidates both approvals even if the printer changes too."""
    order = initial_sample(env, u)
    old = p.sample_rows(order, u.sales)
    assert len(old) == 2 and all(row["status"] == "RELEASED" for row in old)
    judge = intake.actor(env, "dual", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
    draft = lot_draft(env, u, 39, plate=True, color=True, printing=True)
    draft["execution"].update(confirmation="STAGED", sample=True, sampleQuantity=5, printOperator="模拟操作员2")
    change_id = p.proposal(order, u, {"execution": draft["execution"],
                                      "productionSheet": {"platingRequirements": "改镀银色"}})
    approved = p.decide(order, judge, p.review(order, judge, change_id))
    assert approved["phase"] == "SAMPLE"
    sample = replace(order, sample=5)
    view = sample.view(u.plater)
    assert view["sampleRound"] == 2 and view["code"] == "FORGEFLOW-N008" and "SEND" in view["actions"]
    assert not view["lots"], "Superseded samples must not appear as current stock"
    assert {r["id"] for r in p.sample_rows(sample, u.sales) if r["status"] == "SUPERSEDED"} == {r["id"] for r in old}
    for row in old:
        path = f"{p.SAMPLES}/{row['id']}/release"
        body = dict(operationId=delivery.operation(), expectedVersion=approved["version"])
        p.denied(sample.state, lambda: u.clerk.client.call(path, "POST", body), 409)
    p.no_bulk(sample, u)
    sent = sample.act(u.plater, "SEND", quantity=5)
    out = sample.verify(u.plater, "OUTSIDE", 5, sent)
    checked = sample.inspect(u.plater, p.receive(sample, u.plater, out, 5), 5)
    colored = color(sample, u, u.plater, sample.verify(u.plater, "PASS", 5, checked))
    sample = approve(sample, u, p.COLOR_QC, False, 2)
    imprint(sample, u, colored, "模拟操作员2")
    resumed = approve(sample, u, p.PRINT, True, 2)
    assert sorted((r["sampleRound"], r["status"]) for r in p.sample_rows(resumed, u.sales)) == (
        [(1, "SUPERSEDED")] * 2 + [(2, "RELEASED")] * 2)
    print("PASS T19/T25", order.serial, "both approvals superseded and renewed", flush=True)


def check_iron(env, u):
    order = initial_sample(env, u)
    plated = plate(order, u, u.inspect, p.stamp(order, u, 1020), True)
    colored = color(order, u, u.plater, plated)
    finish(order, u, u.printer, imprint(order, u, colored))
    print("PASS T39", order.serial, flush=True)


def web_reorder(env, u, output):
    old = lot_draft(env, u, 49, material="锌合金")
    old["execution"]["craft"] = old["productionSheet"]["processRequirements"] = "仿珐琅"
    source = open_draft(env, u, old)
    sent = source.act(u.maker, "SEND", quantity=1000, supplier="合成压铸一厂")
    out = source.verify(u.alloy, "OUTSIDE", 1000, sent)
    check = source.inspect(u.alloy, p.receive(source, u.alloy, out, 1000), 1000)
    finish(source, u, u.alloy, source.verify(u.alloy, "PASS", 1000, check))
    serial = lot_draft(env, u, 40)["serialNo"]
    print("Web reorder", serial, "from", source.serial, flush=True)
    folder = output / serial
    folder.mkdir(parents=True)
    with sync_playwright() as pw:
        browser = pw.chromium.launch()
        page = login(browser, env, u.clerk, f"/orders/new?from={source.id}")
        page.set_default_timeout(15000)

        def field(name):
            return page.get_by_label(name, exact=True)

        try:
            field("生产流水号").fill(serial)
            field("数量").fill("1000")
            expect(field("图号")).to_have_value(old["productionSheet"]["designNo"])
            field("主工艺").select_option("仿珐琅")
            field("制胚材料").select_option("锌合金")
            field("业务员").select_option(str(u.sales.id))
            for name in ("制胚", "电镀", "上色", "印刷", "打样"):
                group = page.get_by_role("group", name=name, exact=True)
                button(group, "不需要" if name in ("印刷", "打样") else "需要").click()
            field("刻模人员").select_option(str(u.maker.id))
            expect(button(page, "改为多套")).to_be_visible()
            field("申请刻模部门核旧模").check()
            field("指定电镀厂").fill("合成电镀一厂")
            field("复制原图稿到新单").check()
            expect(page.locator(".execution-preview")).to_contain_text("上色品检")
            snapshot(page, folder, "40-reorder")
            with page.expect_response(lambda r: r.url.endswith("/mes/orders") and r.request.method == "POST") as response:
                button(page, "确认创建").click()
            saved = response.value.json()
            assert saved["code"] == 200, saved.get("msg")
            oid = saved["data"]["workorderId"]
            section = page.locator(".execution-order")
            button(section, "查看本单原图").click()
            expect(page.locator('img[alt="本单黑白稿"]')).to_be_visible()
            page.get_by_label("已核对流水号、图号和黑白稿").check()
            snapshot(page, folder, "41-artwork")
            with page.expect_response(lambda r: r.url.endswith("/execution/bind")) as response:
                button(section, "核定本版图稿").click()
            bound = response.value.json()
            assert bound["code"] == 200 and bound["data"]["state"] == "ACTIVE", bound.get("msg")
            assert not page.check_errors(), page.check_errors()
        except Exception:
            page.screenshot(path=folder / "failure.png", full_page=True)
            raise
        finally:
            browser.close()
    order = LotOrder(env, oid, serial, "锌合金", 1000)
    assert record(order, "网页续单") == "ACTIVE"
    row = mould.lookup(u.maker, serial)
    decision = mould.compare(row, usable=True, reason="核对同一图号及旧模可复用")
    assert mould.submit(u.maker, "reuse", decision)["completed"]
    assert mould.lookup(u.maker, serial)["reuseStatus"] == "APPROVED"
    assert not p.sample_rows(order, u.sales)
    record(order, "旧模已核")
    return order


def check_alloy(env, u, output):
    order = web_reorder(env, u, output)
    sent = order.act(u.maker, "SEND", quantity=1000, supplier="合成压铸一厂")
    out = order.verify(u.alloy, "OUTSIDE", 1000, sent)
    for qty in (600, 400):
        order.inspect(u.alloy, p.receive(order, u.alloy, out, qty), qty)
        record(order, "合金回厂" + str(qty))
    passed = merge(order, u.alloy, [600, 400])
    colored = color(order, u, u.alloy, passed)
    record(order, "先上色")
    plated = plate(order, u, u.color_qc, colored)
    record(order, "后电镀")
    finish(order, u, u.plater, plated, complaint=True)
    print("PASS T40", order.serial, flush=True)


def main():
    parser = ArgumentParser()
    parser.add_argument("--project-suffix", required=True)
    parser.add_argument("--test-port-offset", type=int, default=0)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--case", choices=["39", "40", "both", "revision"], default="both")
    args = parser.parse_args()
    env = TestEnvironment(args.project_suffix, args.test_port_offset)
    users = p.processing_users(env)
    if args.case == "revision":
        return check_reapproval(env, users)
    if args.case != "40":
        check_iron(env, users)
    if args.case != "39":
        check_alloy(env, users, args.output)


if __name__ == "__main__":
    main()
