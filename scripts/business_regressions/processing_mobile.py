"""T23/T36: cold scan to assignment, production, photo retry, receipt and authenticated original."""
from argparse import ArgumentParser
from dataclasses import replace
from pathlib import Path
from urllib.parse import quote

from playwright.sync_api import expect, sync_playwright

from .__main__ import TestEnvironment
from .delivery import IMAGE, read_photo
from .lots import lot, lot_draft, open_draft
from .lot_mobile import complete
from .mobile import login, snapshot, button
from .processing import processing_users, stamp


def exercise(browser, env, users, order, output):
    blank = stamp(order, users, 5)
    order.act(users.inspect, "RELEASE", blank, quantity=5)
    code = env.sql(f"SELECT workorder_code FROM pro_workorder WHERE workorder_id={order.id}")
    scanned = "/scan/upload?orderNo=" + quote(code, safe="")
    before = order.state()
    lead = login(browser, env, users.lead, scanned)
    expect(button(lead, "指定上色人员")).to_be_visible()
    assert before == order.state()
    button(lead, "指定上色人员").click()
    lead.get_by_label("本单上色人员", exact=True).select_option(str(users.painter.id))
    lead.get_by_label("办理说明").fill("本单五件样品由一个人上色")
    snapshot(lead, output, "21-assign")
    complete(lead, "指定上色人员")
    assert not lead.check_errors(), lead.check_errors()
    lead.context.close()

    painter = login(browser, env, users.painter, scanned)
    button(painter, "实收清点").click()
    painter.get_by_label("本次实收数").fill("5")
    complete(painter, "实收清点")
    button(painter, "登记产出").click()
    painter.get_by_label("本次产出数").fill("5")
    snapshot(painter, output, "22-painter")
    complete(painter, "登记产出")
    assert not painter.check_errors(), painter.check_errors()
    painter.context.close()

    inspector = users.color_qc
    page = login(browser, env, inspector, scanned)
    button(page, "提交专检").click()
    button(page, "整批 5 件合格").click()
    disabled = button(page, "确认提交专检")
    expect(disabled).to_be_disabled()
    version = order.view(inspector)["version"]
    upload = "**/mes/routes/orders/%s/lots/photos" % order.id
    photos = []

    def interrupt(route):
        response = route.fetch()
        assert response.status == 200
        photos.append(response.json()["data"])
        route.abort("connectionreset")
    page.route(upload, interrupt, times=1)
    page.get_by_label("选择专检照片").set_input_files(
        {"name": "sample.png", "mimeType": "image/png", "buffer": IMAGE})
    button(page, "上传专检照片").click()
    retry = button(page, "重试原照片上传")
    expect(retry).to_be_enabled()
    assert len(photos) == 1 and order.view(inspector)["version"] == version
    expect(disabled).to_be_disabled()
    snapshot(page, output, "23-retry")
    with page.expect_response(lambda r: r.url.endswith("/lots/photos")) as replay:
        retry.click()
    assert replay.value.json()["data"] == photos[0]
    expect(disabled).to_be_enabled()
    with page.expect_response(lambda r: r.request.method == "POST" and r.url.endswith("/lots")) as submitted:
        complete(page, "提交专检")
    receipt = submitted.value.json()["data"]
    assert receipt["photoId"] == photos[0]["photoId"] and receipt["quantity"] == 5
    snapshot(page, output, "24-receipt")
    assert not page.check_errors(), page.check_errors()
    page.context.close()

    inspector = replace(inspector, client=inspector.relogin())
    assert order.receipt(inspector, receipt["operationId"]) == receipt
    read_photo(inspector, photos[0]["contentUrl"])
    assert lot(order.view(inspector), "PASS", 5)["photoId"] == photos[0]["photoId"]
    assert env.sql(f"""SELECT COUNT(*),COUNT(used_by) FROM mes_route_photo
        WHERE workorder_id={order.id} AND actor={inspector.id};
        SELECT COUNT(*) FROM mes_sample_checkpoint WHERE workorder_id={order.id} AND status='PENDING'""").split() == ["1", "1", "1"]
    print("PASS scan, assignment, interrupted upload, sample receipt and byte-exact original", order.serial)


def main():
    parser = ArgumentParser()
    parser.add_argument("--project-suffix", required=True)
    parser.add_argument("--test-port-offset", type=int, default=0)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    env = TestEnvironment(args.project_suffix, args.test_port_offset)
    users = processing_users(env)
    draft = lot_draft(env, users, 36, color=True)
    draft["execution"].update(sample=True, sampleQuantity=5, confirmation="FINAL")
    order = open_draft(env, users, draft)
    print("QR sample", order.serial)
    out = args.output / str(order.serial)
    out.mkdir(parents=True)
    with sync_playwright() as pw:
        browser = pw.chromium.launch()
        try:
            exercise(browser, env, users, order, out)
        except Exception:
            for context in browser.contexts:
                for page in context.pages:
                    print(page.check_errors())
                    page.screenshot(path=out / "failure.png", full_page=True)
            raise
        finally:
            browser.close()


if __name__ == "__main__":
    main()
