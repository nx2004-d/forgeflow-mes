"""Opt-in Playwright smoke using the same checked, local-only MySQL/API as delivery.

python -m scripts.business_regressions.mobile --project-suffix demo --test-port-offset 300 --output PATH
"""
import argparse
import json
import re
from pathlib import Path
from time import monotonic
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

from .__main__ import TestEnvironment
from .delivery import IMAGE, fixture, operator


def login(browser, env, actor, path):
    origin = env.api.removesuffix("/prod-api")
    host = urlsplit(origin).netloc
    assert origin.startswith("http://127.0.0.1:")
    context = browser.new_context(viewport={"width": 390, "height": 844}, has_touch=True,
                                  is_mobile=True, locale="zh-CN", service_workers="block")
    context.route("**/*", lambda r: r.continue_() if urlsplit(r.request.url).netloc == host else r.abort())
    # Each session has its own browser storage. No traces, credentials or session files are written.
    context.add_init_script("if (location.origin===" + json.dumps(origin) +
                            ") sessionStorage.setItem('forgeflow-v3-token'," + json.dumps(actor.client.token) + ")")
    page = context.new_page()
    page.set_default_timeout(10000)
    errors = []
    page.on("response", lambda r: errors.append((r.status, urlsplit(r.url).path)) if r.status >= 400 else None)
    page.on("pageerror", lambda e: errors.append(("javascript", e.name)))
    page.check_errors = lambda: errors
    page.goto(origin + path)
    return page


def snapshot(page, output, name):
    page.evaluate("window.scrollTo(0, 0)")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), f"overflow: {name}"
    page.screenshot(path=output / (name + ".png"), full_page=True, animations="disabled")


def button(page, label):
    return page.get_by_role("button", name=label, exact=True)


def upload(page, title):
    page.get_by_label("选择" + title).set_input_files(
        {"name": "synthetic.png", "mimeType": "image/png", "buffer": IMAGE})
    button(page, "上传" + title).click()
    expect(button(page, "查看" + title + "原图")).to_be_visible(timeout=15000)


def delivery(browser, env, output, packer, shipper, owner, order):
    serial = str(order.serial)
    page = login(browser, env, packer, "/packaging-qc?search=" + serial)
    expect(page.get_by_text("合成扣", exact=False).first).to_be_visible()
    start = monotonic()
    page.get_by_role("spinbutton", name=re.compile("本批应检数")).fill("1000")
    for label in ("实物包装判定", "数量判定"):
        button(page.get_by_role("group", name=label), "通过").click()
    save = button(page, "保存品检结果")
    expect(save).to_be_disabled()
    upload(page, "成品照片")
    snapshot(page, output, "01-packaging")
    save.click()
    pack = button(page, "按订购量装箱")
    expect(pack).to_be_enabled()
    with page.expect_response(lambda r: r.url.endswith("/boxes") and r.request.method == "POST") as result:
        pack.click()
    assert result.value.json()["code"] == 200
    print(f"{serial} review + box {monotonic() - start:.2f}s")
    assert not page.check_errors(), page.check_errors()
    page.context.close()

    page = login(browser, env, shipper, "/shipping?search=" + serial)
    sheet = page.locator(".shipping .sheet")
    expect(sheet).to_contain_text(serial)
    start = monotonic()
    sheet.locator(".thumb").first.click()
    button(page, "确认使用这张图稿").click()
    sheet.locator("select").first.select_option("UPS")
    for name, value in (("运单号", "MOCK-" + serial), ("实发件数", "1000"),
                        ("收件人", "合成收件人"), ("收件地址", "合成测试地址")):
        page.get_by_label(name, exact=name == "运单号").fill(value)
    expect(button(page, "登记发货")).to_be_disabled()
    upload(page, "发货照片")
    expect(button(page, "业务员确认关单")).to_have_count(0)
    snapshot(page, output, "02-ship")
    button(page, "登记发货").click()
    with page.expect_response(lambda r: r.url.endswith("/ship")) as result:
        button(page, "确认发货").click()
    assert result.value.json()["code"] == 200
    print(f"{serial} ship {monotonic() - start:.2f}s")
    assert not page.check_errors(), page.check_errors()
    page.context.close()

    page = login(browser, env, owner, "/shipping/customers?search=" + serial)
    expect(page.get_by_role("heading", name=re.compile("流水号 " + serial))).to_be_visible()
    start = monotonic()
    close = button(page, "业务员确认关单")
    expect(close).to_be_disabled()
    snapshot(page, output, "03-await-customer")
    page.get_by_label("客户已确认收货").check()
    expect(close).to_be_disabled()
    page.get_by_label("客户已确认无质量问题").check()
    close.click()
    expect(page.get_by_text(re.compile("原关单时间"))).to_be_visible()
    print(f"{serial} close {monotonic() - start:.2f}s")
    snapshot(page, output, "04-closed")
    assert not page.check_errors(), page.check_errors()
    page.context.close()
    assert env.sql(f"SELECT flow_status FROM badge_order_flow WHERE workorder_id={order.id}") == "CLOSED"


def intake(browser, env, output):
    from .intake import intake_users
    from .execution import order_data
    clerk, sales, mould = intake_users(env)
    draft = order_data(env, 9)
    serial = draft["serialNo"]
    output = output / serial
    output.mkdir(parents=True)
    print("Mobile entry", serial)
    page = login(browser, env, clerk, "/orders/new")
    page.set_default_timeout(15000)
    def field(name):
        return page.get_by_label(name, exact=True)
    try:
        for name, value in [("生产流水号", serial), ("产品", "合成金属徽章"),
                            ("图号", "M-" + serial), ("数量", "1000")]:
            field(name).fill(value)
        field("业务员").select_option(str(sales.id))
        field("主工艺").select_option("烤漆")
        field("制胚材料").select_option("铁")
        for name in ("制胚", "电镀", "上色", "印刷", "打样"):
            group = page.get_by_role("group", name=name, exact=True)
            button(group, "不需要" if name in ("印刷", "打样") else "需要").click()
        field("刻模人员").select_option(str(mould.id))
        expect(button(page, "改为多套")).to_be_visible()
        field("指定电镀厂").fill("合成镀厂甲")
        page.locator(".artwork-card input[type=file]").first.set_input_files(
            {"name": "entry.png", "mimeType": "image/png", "buffer": IMAGE})
        expect(page.locator(".execution-preview")).to_contain_text("上色品检", timeout=15000)
        snapshot(page, output, "05-order")
        with page.expect_response(lambda r: r.url.endswith("/mes/orders") and r.request.method == "POST") as response:
            button(page, "确认创建").click()
        saved = response.value.json()
        assert saved["code"] == 200, saved.get("msg")
        order = saved["data"]["workorderId"]
        section = page.locator(".execution-order")
        button(section, "查看本单原图").click()
        expect(page.locator('img[alt="本单黑白稿"]')).to_be_visible(timeout=15000)
        page.get_by_label("已核对流水号、图号和黑白稿").check()
        snapshot(page, output, "06-bind")
        with page.expect_response(lambda r: r.url.endswith("/execution/bind")) as response:
            button(section, "核定本版图稿").click()
        checked = response.value.json()
        assert checked["code"] == 200, checked.get("msg")
        assert checked["data"]["state"] == "ACTIVE"
        assert env.sql(f"""SELECT f.flow_status,s.workshop_code_snapshot,s.stage_status,e.phase,e.mould_user_id,
            e.artwork_id IS NOT NULL FROM badge_order_flow f JOIN mes_order_execution e USING(workorder_id)
            JOIN badge_order_stage s ON s.stage_id=f.current_stage_id WHERE f.workorder_id={order}""").split() == [
            "ACTIVE", "FORGEFLOW-N002", "WAIT_RECEIVE", "BULK", str(mould.id), "1"]
        assert not page.check_errors(), page.check_errors()
        print("PASS mobile intake", serial)
    except Exception:
        page.screenshot(path=output / "failure.png", full_page=True)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project-suffix", type=str, required=True)
    parser.add_argument("--test-port-offset", type=int, default=0)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--scenario", choices=["delivery", "intake"], default="delivery")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z0-9-]{1,32}", args.project_suffix):
        parser.error("Dedicated project suffix required")
    env = TestEnvironment(args.project_suffix, args.test_port_offset)
    if args.scenario == "intake":
        with sync_playwright() as pw:
            browser = pw.chromium.launch()
            try:
                intake(browser, env, args.output)
            finally:
                browser.close()
        return
    packer = operator(env, "pack", "mes:packaging-qc:work", "packaging_qc_operator", "020")
    shipper = operator(env, "ship", "mes:shipping:work", "shipping_operator", "021")
    owner = operator(env, "sales", "mes:sales:work")
    order = fixture(env, packer, owner, "MOBILE")
    output = args.output / str(order.serial)
    output.mkdir(parents=True)
    print("Synthetic mobile", order.serial)
    with sync_playwright() as pw:
        browser = pw.chromium.launch()
        try:
            delivery(browser, env, output, packer, shipper, owner, order)
        except Exception:
            for context in browser.contexts:
                for page in context.pages:
                    page.screenshot(path=output / "failure.png", full_page=True)
            raise
        finally:
            browser.close()
    print("PASS mobile", order.serial)


if __name__ == "__main__":
    main()
