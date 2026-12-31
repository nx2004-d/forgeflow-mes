"""Isolated mobile Chromium exercise with delayed and lost responses (no API stubs)."""
from argparse import ArgumentParser
from time import monotonic
from pathlib import Path
from urllib.parse import quote

from playwright.sync_api import expect, sync_playwright

from .__main__ import TestEnvironment
from .lots import lot_users, open_lot_order, lot
from .mobile import login, button, snapshot, upload


def complete(page, label):
    button(page, "确认" + label).click()
    expect(page.locator(".confirmed")).to_contain_text(label + "已记录")


def run(browser, env, users, order, out):
    receipt = ".confirmed"
    page = login(browser, env, users.iron, f"/lots?search={order.serial}")
    expect(button(page, "核对批次")).to_be_visible()
    code = env.sql(f"SELECT workorder_code FROM pro_workorder WHERE workorder_id={order.id}")
    scanned = "/scan/upload?orderNo=" + quote(code, safe="")
    before = order.state()
    start = monotonic()
    page.goto(env.api.removesuffix("/prod-api") + scanned)
    expect(button(page, "领取生产")).to_be_visible()
    print("scan URL to active claim %.2fs" % (monotonic()-start))
    assert order.state() == before, "Scanning must never perform a production action"
    snapshot(page, out, "11-claim")
    start = monotonic()
    button(page, "领取生产").click()
    page.get_by_label("计划制件数").fill("100")
    complete(page, "领取生产")
    print("claim to receipt %.2fs" % (monotonic()-start))
    expect(button(page, "登记产出")).to_be_visible()
    start = monotonic()
    button(page, "登记产出").click()
    page.get_by_label("本次产出数").fill("40")
    page.get_by_role("checkbox", name="本次生产已结束", exact=False).uncheck()
    complete(page, "登记产出")
    print("report normal %.2fs" % (monotonic()-start))
    expect(page.locator(receipt)).to_contain_text("40 件")
    expect(button(page, "登记产出")).to_be_visible()
    snapshot(page, out, "12-production")

    # Emulate a slow connection after loading the task. The server still commits for real.
    cdp = page.context.new_cdp_session(page)
    cdp.send("Network.enable")
    cdp.send("Network.emulateNetworkConditions", {
        "offline": False, "latency": 500, "downloadThroughput": 64000, "uploadThroughput": 32000,
    })
    start = monotonic()
    button(page, "登记产出").click()
    page.get_by_label("本次产出数").fill("50")
    page.get_by_role("checkbox", name="本次生产已结束", exact=False).uncheck()
    complete(page, "登记产出")
    expect(page.locator(receipt)).to_contain_text("50 件")
    print("report delayed %.2fs" % (monotonic()-start))
    cdp.send("Network.emulateNetworkConditions", {
        "offline": False, "latency": 0, "downloadThroughput": -1, "uploadThroughput": -1,
    })
    posts = []
    def lose_response(route):
        if route.request.method != "POST":
            return route.continue_()
        result = route.fetch()
        assert result.status == 200
        posts.append(result.json()["data"]["operationId"])
        route.abort("connectionreset")
    page.route("**/mes/routes/orders/%s/lots" % order.id, lose_response)
    button(page, "登记产出").click()
    page.get_by_label("本次产出数").fill("10")
    button(page, "确认登记产出").click()
    expect(button(page, "核对原操作")).to_be_visible()
    assert len(posts) == 1
    snapshot(page, out, "13-recover")
    page.reload()
    with page.expect_response(lambda r: r.url.endswith("/receipts/" + posts[0])) as record:
        button(page, "核对原操作").click()
    assert record.value.status == 200 and len(posts) == 1
    expect(page.locator(receipt)).to_contain_text("10 件")
    assert order.view(users.iron)["totals"]["produced"] == 100
    assert not page.check_errors(), page.check_errors()
    page.context.close()

    page = login(browser, env, users.inspect, scanned)
    expect(button(page, "提交专检")).to_have_count(3)
    snapshot(page, out, "14-inspect")
    page.set_viewport_size({"width": 844, "height": 390})
    snapshot(page, out, "15-landscape")
    page.set_viewport_size({"width": 390, "height": 844})
    button(page, "提交专检").first.click()
    button(page, "整批 40 件合格").click()
    expect(button(page, "确认提交专检")).to_be_disabled()
    start = monotonic()
    upload(page, "专检照片")
    print("synthetic file selection to uploaded photo %.2fs" % (monotonic()-start))
    snapshot(page, out, "16-photo")
    start = monotonic()
    complete(page, "提交专检")
    print("inspection confirmation to receipt %.2fs" % (monotonic()-start))
    expect(button(page, "申请分批")).to_be_visible()
    assert not page.check_errors(), page.check_errors()
    assert lot(order.view(users.inspect), "PASS", 40)["photoId"]
    snapshot(page, out, "17-partial")
    page.context.close()


def main():
    parser = ArgumentParser()
    parser.add_argument("--project-suffix", required=True)
    parser.add_argument("--test-port-offset", type=int, default=0)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    env = TestEnvironment(args.project_suffix, args.test_port_offset)
    users = lot_users(env)
    order = open_lot_order(env, users, 14, quantity=100)
    print("Mobile lot", order.serial)
    out = args.output / str(order.serial)
    out.mkdir(parents=True)
    with sync_playwright() as pw:
        browser = pw.chromium.launch()
        try:
            run(browser, env, users, order, out)
        except Exception:
            for context in browser.contexts:
                for page in context.pages:
                    print(page.check_errors())
                    page.screenshot(path=out / "failure.png", full_page=True)
            raise
        finally:
            browser.close()
    print("PASS mobile lots", order.serial)


if __name__ == "__main__":
    main()
