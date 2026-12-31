"""T42. Seed synthetic daily Excel orders and reconcile after the operator restarts the test API."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import asdict, dataclass, replace
from datetime import date, timedelta
from hashlib import sha256
import json
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from time import monotonic, sleep

from . import execution, mould
from .__main__ import TestEnvironment
from .intake import IMAGE_HASH, ORDERS, DailyImporter, actor, body_for, detail, excel_row, write_daily
from .lots import ROOT, LotOrder, lot
from .physical import ship_and_close
from .processing import color_finish, paint, processing_users, stamp
from .processing_edges import to_pack


MATERIALS = ("铁", "铜", "铝", "锌合金", "压合金")
SPECIAL = ("铁", "铜", "铁", "铁", "铝", "铁", "铁", "锌合金", "铁")


def digest(*parts):
    return sha256(json.dumps(parts, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


@dataclass(frozen=True)
class Run:
    tag: str
    count: int
    days: int

    def __post_init__(self):
        if not (re.fullmatch("[a-f0-9]{10}", self.tag) and len(SPECIAL) < self.count <= 10000
                and 2 <= self.days <= self.count):
            raise ValueError("Invalid synthetic range")

    def serial(self, index):
        return 64_000_000_000_000 + int(self.tag[:7], 16) * 10_000 + index

    def design(self, index):
        return f"VOL-{self.tag.upper()}-{index:04d}"

    def day(self, index):
        return date(2026, 12, 23) - timedelta(days=self.days - 1 - index % self.days)

    @staticmethod
    def material(index):
        return SPECIAL[index] if index < len(SPECIAL) else MATERIALS[index % len(MATERIALS)]

    @staticmethod
    def quantity(index):
        return 1000 if index == 0 else 10 if index < len(SPECIAL) else 20 + (37 * index) % 81

    @property
    def where(self):
        return f"w.serial_no BETWEEN {self.serial(0)} AND {self.serial(self.count-1)}"

    def batches(self, size):
        for day in range(self.days):
            indexes = range(day, self.count, self.days)
            for start in range(0, len(indexes), size):
                yield indexes[start:start + size]

    def draft(self, index, users):
        normal = index >= len(SPECIAL)
        payload = body_for(self.serial(index), self.design(index), users.sales, users.maker,
                           material=self.material(index), plate=normal and index % 2 == 0,
                           color=index == 5 or (normal and index % 3 == 0), printing=normal and index % 5 == 0)
        payload["execution"]["mouldCount"] = 1
        payload["productionSheet"].update(quantity=self.quantity(index), orderDate=self.day(index).isoformat(),
                                           requestDate=(self.day(index) + timedelta(days=14)).isoformat())
        return payload


def import_batch(run, users, people, indexes, duplicate):
    """Only the generated workbook enters this freshly created, isolated watch folder."""
    started = monotonic()
    rows = [excel_row(run.draft(i, users), people) for i in indexes]
    with TemporaryDirectory(dir=Path(__file__).resolve().parents[2]) as folder:
        root = Path(folder)
        path = root / "day.xlsx"
        write_daily(path, rows)
        job = DailyImporter(users.clerk.client, root / "state", sheet="开单", delay=0.02, actor_id=users.clerk.id)
        report = job.scan(root)
        expected = [str(run.serial(i)) for i in indexes]
        errors = []
        if [r["serialNo"] for r in report] != expected:
            errors.append({"index": indexes[0], "kind": "workbook-row-mismatch"})
        for index, row in zip(indexes, report):
            if row["status"] != "新增":
                errors.append({"index": index, "kind": row["status"]})
        repeated = 0
        if duplicate and not errors:
            (root / "copy.xlsx").write_bytes(path.read_bytes())
            again = job.scan(root)
            if ([(r.get("serialNo"), r.get("workorderId")) for r in report] !=
                    [(r.get("serialNo"), r.get("workorderId")) for r in again]):
                errors.append({"index": indexes[0], "kind": "duplicate-order-mismatch"})
            for index, row in zip(indexes, again):
                if row["status"] != "无变化":
                    errors.append({"index": index, "kind": "duplicate-" + row["status"]})
            repeated = sum(row["status"] == "无变化" for row in again)
        return sum(row["status"] == "新增" for row in report), repeated, errors, round(monotonic() - started, 2)


def import_days(env, run, users, args, report):
    assert env.sql(f"SELECT COUNT(*) FROM pro_workorder w WHERE {run.where}") == "0"
    people = users.clerk.client.call(f"{ORDERS}/execution/options")["data"]
    jobs = list(run.batches(args.batch_size))
    stats = report["import"] = dict(created=0, duplicates=0, batches=len(jobs), workers=args.workers, seconds=[])
    failures = report["failures"]
    started = monotonic()

    def record(number, result):
        created, repeated, issues, seconds = result
        stats["created"] += created
        stats["duplicates"] += repeated
        stats["seconds"].append(seconds)
        failures.extend(dict(item, batch=number) for item in issues)
        print(f"T42 batch={number}/{len(jobs)} created={created} duplicate={repeated} "
              f"failures={len(issues)} seconds={seconds}", flush=True)

    # Check the first day and an exact copy before applying concurrent load.
    record(1, import_batch(run, users, people, jobs[0], True))
    assert not failures
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        pending = {pool.submit(import_batch, run, users, people, job, False): number
                   for number, job in enumerate(jobs[1:], 2)}
        for future in as_completed(pending):
            number = pending[future]
            try:
                record(number, future.result())
            except Exception as exc:
                failures.append(dict(batch=number, **failure(exc)))
    stats["elapsed"] = round(monotonic() - started, 2)
    assert not failures and stats["created"] == run.count and stats["duplicates"] == len(jobs[0])


def progress_orders(env, run, users):
    """Leave a measured mixture of finished, paused, assigned, exceptional and waiting work."""
    orders = []
    for i in range(len(SPECIAL)):
        serial = str(run.serial(i))
        row = detail(users.clerk.client, serial)
        state = row["execution"]
        order = LotOrder(env, row["workorderId"], serial, run.material(i), run.quantity(i))
        orders.append(order)
        if i == 4:
            judge = actor(env, "vapp", ["mes:order:approve", "mes:pro:workorder:query", "mes:order:artwork:read"])
            cancelled = execution.act(judge, f"{ORDERS}/{order.id}", "cancel", state["version"], reason="合成订单取消")
            assert cancelled["state"] == "CANCELED"
            continue
        task = mould.lookup(users.maker, serial)
        assert task["workorderId"] == order.id and task["artworkId"] == state["artworkId"]
        photo = mould.upload(users.maker, mould.photo_form(task, "front"))["slots"][0]["photoId"]
        assert mould.report(users.maker, mould.lookup(users.maker, serial), (1, photo))["completed"]

    complete, unclaimed, stopped, rejected, _, shift, short, alloy, inspect = orders
    assert "CLAIM" in unclaimed.view(users.copper)["actions"]
    packed = to_pack(complete, users.inspect, users.pack, stamp(complete, users, 1000))
    complete.inspect(users.pack, packed, 1000)
    ship_and_close(complete, users, 1000)

    for order in (stopped, rejected, inspect):
        working = order.verify(users.iron, "WORKING", 10, order.act(users.iron, "CLAIM", quantity=10))
        if order is stopped:
            order.act(users.iron, "PAUSE", working, reason="合成跨班暂停，等待交班核实")
            continue
        sent = order.act(users.iron, "REPORT", working, quantity=10, final=True)
        check = order.verify(users.inspect, "WAIT_CHECK", 10, sent)
        if order is rejected:
            order.inspect(users.inspect, check, 8, 2, reason="合成冲压毛边待处理")

    blank = stamp(shift, users, 10)
    for qty in (6, 4):
        shift.act(users.inspect, "RELEASE", blank, quantity=qty)
    view = shift.view(users.lead)
    first, rest = (lot(view, "HANDOVER", qty, action="ASSIGN") for qty in (6, 4))
    shift.act(users.lead, "ASSIGN", first, ownerId=users.painter.id, reason="早班负责整单")
    color_finish(shift, users, users.painter, paint(shift, users.painter, first))
    shift.act(users.lead, "ASSIGN", rest, ownerId=users.relief.id, reason="早班交班，晚班接余量")
    assert lot(shift.view(users.relief), "HANDOVER", 4, action="RECEIVE")["ownerId"] == users.relief.id

    good = stamp(short, users, 10)
    moved = short.act(users.inspect, "RELEASE", good, quantity=10)
    incoming = short.verify(users.pack, "HANDOVER", 10, moved)
    short.act(users.pack, "RECEIVE", incoming, quantity=9)
    alloy.act(users.maker, "SEND", quantity=10, supplier="合成压铸一厂")


def ledger(env, run):
    """Match every imported order to its plan and every positive lot to the intended physical balance."""
    orders = env.sql(f"""
        SELECT w.serial_no,w.design_no,DATE_FORMAT(w.order_date,'%Y-%m-%d'),CAST(w.quantity AS UNSIGNED),
               w.material_description,e.source,e.phase,e.state,f.flow_status,s.workshop_code_snapshot,
               s.stage_status,a.sha256='{IMAGE_HASH}',w.workorder_id,e.mould_user_id,e.artwork_id,
               f.current_stage_id,f.version,s.attempt_no,
               (SELECT COUNT(*) FROM pro_workorder_artwork x WHERE x.workorder_id=w.workorder_id),
               (SELECT COUNT(*) FROM mes_execution_version v WHERE v.workorder_id=w.workorder_id)
        FROM pro_workorder w JOIN badge_order_flow f USING(workorder_id)
        JOIN mes_order_execution e USING(workorder_id)
        JOIN pro_workorder_artwork a ON a.workorder_id=w.workorder_id AND a.artwork_id=e.artwork_id AND a.status='READY'
        LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.workorder_id=f.workorder_id
        WHERE {run.where} ORDER BY w.serial_no
    """)
    rows = [line.split("\t") for line in orders.splitlines()]
    assert len(rows) == run.count and len({row[12] for row in rows}) == run.count
    assert len({row[13] for row in rows}) == 1 and rows[0][13] != "NULL"
    for index, row in enumerate(rows):
        assert row[:7] == [str(run.serial(index)), run.design(index), run.day(index).isoformat(),
                           str(run.quantity(index)), run.material(index), "EXCEL", "BULK"]
        assert row[11] == "1" and row[-2:] == ["1", "1"]
        assert row[8] == {0: "CLOSED", 4: "CANCELED"}.get(index, "ACTIVE")
        if index == 4:
            assert row[7] == "CANCELED"
        elif index >= len(SPECIAL):
            assert row[7:11] == ["ACTIVE", "ACTIVE", "FORGEFLOW-N002", "WAIT_RECEIVE"]

    batches = env.sql(f"""
        SELECT w.serial_no,s.workshop_code_snapshot,l.state,l.quantity,l.paused_at IS NOT NULL,l.lot_id,l.owner_id,
               l.stage_id,l.attempt_no,l.parent_id,l.actor,l.round_no,l.revision
        FROM pro_workorder w JOIN mes_route_lot l USING(workorder_id)
        JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id AND s.attempt_no=l.attempt_no
        WHERE {run.where} AND l.phase='BULK' AND l.quantity>0 ORDER BY w.serial_no,l.lot_id
    """)
    live = [line.split("\t") for line in batches.splitlines()]
    observed = [(int(r[0])-run.serial(0), r[1], r[2], int(r[3]), int(r[4])) for r in live]
    assert sorted(observed) == [
        (0, "FORGEFLOW-N020", "PACKED", 1000, 0), (2, "FORGEFLOW-N005", "WORKING", 10, 1),
        (3, "FORGEFLOW-N005", "DEFECT", 2, 0), (3, "FORGEFLOW-N005", "PASS", 8, 0),
        (5, "FORGEFLOW-N011", "HANDOVER", 4, 0), (5, "FORGEFLOW-N026", "PASS", 6, 0),
        (6, "FORGEFLOW-N020", "DIFFERENCE", 1, 0), (6, "FORGEFLOW-N020", "WAIT_CHECK", 9, 0),
        (7, "FORGEFLOW-N025", "OUTSIDE", 10, 0), (8, "FORGEFLOW-N005", "WAIT_CHECK", 10, 0),
    ]
    issues = env.sql(f"""
        SELECT w.serial_no,i.kind,i.quantity,i.lot_id,i.issue_id,i.actor FROM pro_workorder w
        JOIN mes_route_issue i USING(workorder_id) WHERE {run.where} AND i.status='OPEN' ORDER BY w.serial_no,i.issue_id
    """)
    unresolved = [line.split("\t") for line in issues.splitlines()]
    assert [(int(r[0])-run.serial(0), r[1], int(r[2])) for r in unresolved] == [(3, "DEFECT", 2), (6, "DIFFERENCE", 1)]
    for issue in unresolved:
        assert any(row[5] == issue[3] and row[2:4] == issue[1:3] for row in live)

    moves = env.sql(f"""
        SELECT w.serial_no,m.id,m.action,m.actor,m.stage_id,m.quantity,m.lot_id,m.operation_id,m.request_hash,
               JSON_UNQUOTE(JSON_EXTRACT(m.request_json,'$.ownerId'))
        FROM pro_workorder w JOIN mes_route_movement m USING(workorder_id) WHERE {run.where} ORDER BY m.id
    """)
    logs = [line.split("\t") for line in moves.splitlines()]
    assignments = [r[-1] for r in logs if r[2] == "ASSIGN" and int(r[0]) == run.serial(5)]
    assert len(set(assignments)) == len(assignments) == 2 and "NULL" not in assignments
    assert [r[6] for r in live if r[2] == "HANDOVER"] == [assignments[-1]]
    assert len({r[7] for r in logs}) == len(logs)
    assert env.sql(f"""
        SELECT COUNT(*),SUM(p.shipped_quantity) FROM pro_workorder w JOIN mes_shipping_proof p USING(workorder_id)
        WHERE {run.where}
    """) == "1\t1000"
    units = Counter()
    for _, _, state, qty, _ in observed:
        units[state] += qty
    return dict(orders=len(rows), days=len({r[2] for r in rows}), materials=dict(Counter(r[4] for r in rows)),
                orderedPieces=sum(int(r[3]) for r in rows), status=dict(Counter(r[8] for r in rows)),
                mouldPending=sum(r[9] == "FORGEFLOW-N002" for r in rows), liveLots=len(live),
                lotPieces=dict(units), movements=len(logs), shipped=1000, openIssues=len(unresolved),
                issuePieces={i[1]: int(i[2]) for i in unresolved}, checksum=digest(orders, batches, issues, moves))


def assigned_queues(users, run):
    """Only the original assignees can see their private queues. No password is written to the report."""
    pending = set()
    expected = set(range(len(SPECIAL), run.count))
    for page in range(1, (len(expected) + 49) // 50 + 1):
        tasks = users.maker.client.call(
            f"{mould.ROOT}/pending?search=VOL-{run.tag.upper()}&pageNum={page}&pageSize=50")["data"]
        assert tasks["total"] == len(expected)
        for row in tasks["rows"]:
            index = int(row["serialNo"]) - run.serial(0)
            assert index not in pending and row["orderNo"] == run.design(index) and row["hasArtwork"]
            pending.add(index)
    assert pending == expected
    assigned = users.relief.client.call(f"{ROOT}/lots")["data"]
    (current,) = [row for row in assigned if int(row["serialNo"]) == run.serial(5)]
    waiting = lot(current, "HANDOVER", 4, code="FORGEFLOW-N011", action="RECEIVE")
    assert waiting["ownerId"] == users.relief.id
    previous = users.painter.client.call(f"{ROOT}/lots")["data"]
    assert all(int(row["serialNo"]) != run.serial(5) for row in previous)
    return dict(mould=len(pending), shift=waiting["quantity"])


def shared_queues(users, run):
    """These ordinary departmental queues can be read by another authorized test login after restart."""
    checks = [
        (users.copper, 1, "CLAIM", None, 0), (users.inspect, 3, "DISPOSE", "DEFECT", 2),
        (users.inspect, 8, "CHECK", "WAIT_CHECK", 10), (users.pack, 6, "SUPPLY", "DIFFERENCE", 1),
        (users.alloy, 7, "RECEIVE", "OUTSIDE", 10), (users.lead, 5, "ASSIGN", "HANDOVER", 4),
    ]
    inboxes = {}
    results = []
    for user, index, action, state, quantity in checks:
        if user.id not in inboxes:
            inboxes[user.id] = user.client.call(f"{ROOT}/lots")["data"]
        (row,) = [item for item in inboxes[user.id] if int(item["serialNo"]) == run.serial(index)]
        if state:
            batch = lot(row, state, quantity, action=action)
            results.append((index, batch["lotId"], batch["stageId"], batch["attemptNo"], action, quantity))
        else:
            assert action in row["actions"]
            results.append((index, row["stageId"], row["attemptNo"], action, row["quantity"]))
    return digest(results)


def backend_marker(env):
    # Read the start time of this Compose backend only. The caller controls the actual restart.
    container = env.compose("ps", "-q", "backend")
    if not re.fullmatch("[a-f0-9]{64}", container):
        raise RuntimeError("Test backend unavailable")
    started = subprocess.run(["docker", "inspect", "--format", "{{.State.StartedAt}}", container],
                             check=True, capture_output=True, text=True, timeout=15).stdout.strip()
    assert re.fullmatch(r"\d{4}-\d\d-\d\dT[0-9:.]+Z", started)
    return digest(container, started)


def wait_for_restart(env, marker, users, seconds):
    deadline = monotonic() + seconds
    while monotonic() < deadline:
        sleep(3)
        try:
            if backend_marker(env) == marker:
                continue
            client = users.maker.relogin()
        except (RuntimeError, OSError, subprocess.SubprocessError, ValueError, AssertionError):
            continue
        users.maker = replace(users.maker, client=client)
        for key in ("relief", "painter", "copper", "inspect", "pack", "alloy", "lead"):
            user = getattr(users, key)
            setattr(users, key, replace(user, client=user.relogin()))
        return
    raise TimeoutError("The isolated backend has not restarted and accepted a fresh login")


def verify(env, report, original=None):
    assert report["schema"] == "volume-v1" and report["project"] == digest(env.project, env.api)
    assert report["status"] in ("READY", "VERIFIED") and report["import"]["created"] == report["run"]["count"]
    run = Run(**report["run"])
    after = backend_marker(env)
    assert after != report["before"], "Backend restart not observed"
    current = ledger(env, run)
    assert current == report["ledger"], "The physical or order ledger changed during restart"
    users = original or processing_users(env)
    assert shared_queues(users, run) == report["sharedQueues"]
    if original is not None:
        assert assigned_queues(original, run) == report["assignedQueues"]
    assert after == backend_marker(env)
    report["restart"] = dict(after=after, matched=True, sameAssignees=original is not None)
    report["status"] = "VERIFIED"
    print(f"PASS T42 restart, ledger and departmental queues matched, original assignees={original is not None}", flush=True)


def seed(env, args, report):
    run = Run(digest(env.run_id)[:10], args.count, args.days)
    report.update(schema="volume-v1", project=digest(env.project, env.api), before=backend_marker(env),
                  run=asdict(run), status="IMPORTING", failures=[])
    users = processing_users(env)
    import_days(env, run, users, args, report)
    report["status"] = "PROGRESSING"
    progress_orders(env, run, users)
    report["status"] = "RECONCILING"
    report["ledger"] = ledger(env, run)
    report["sharedQueues"] = shared_queues(users, run)
    report["assignedQueues"] = assigned_queues(users, run)
    assert backend_marker(env) == report["before"]
    report["status"] = "READY"
    save(args.report, report)
    print("T42", json.dumps(report["ledger"], ensure_ascii=False), flush=True)
    print("READY_FOR_RESTART", flush=True)
    if args.wait_for_restart:
        wait_for_restart(env, report["before"], users, args.wait_for_restart)
        verify(env, report, users)
        save(args.report, report)


def save(path, report):
    path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def failure(exc):
    # Never dump request bodies, original file names, logins, raw response details or subprocess arguments.
    result = {"kind": type(exc).__name__}
    trace = exc.__traceback__
    while trace:
        if trace.tb_frame.f_globals.get("__package__") == __package__:
            result.update(function=trace.tb_frame.f_code.co_name, line=trace.tb_lineno)
        trace = trace.tb_next
    code = re.search(r" returned (?:HTTP|code) (\d{3}):", str(exc))
    if code:
        result["code"] = int(code[1])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("seed", "verify"))
    parser.add_argument("--project-suffix", default="")
    parser.add_argument("--test-port-offset", type=int, default=0)
    parser.add_argument("--report", type=Path, required=True, help="Fresh JSON file for seed, same file for verify")
    parser.add_argument("--count", type=int, default=1000)
    parser.add_argument("--days", type=int, default=10)
    parser.add_argument("--batch-size", type=int, default=50)
    parser.add_argument("--workers", type=int, default=3)
    parser.add_argument("--wait-for-restart", type=int, default=0, metavar="SECONDS")
    args = parser.parse_args()
    if not __debug__:
        parser.error("Python assertions must be enabled")
    if args.project_suffix and not re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*", args.project_suffix):
        parser.error("Invalid test project suffix")
    if not (len(SPECIAL) < args.count <= 10000 and 2 <= args.days <= args.count
            and args.workers > 0 and args.batch_size > 0 and args.wait_for_restart >= 0):
        parser.error("Use 10–10000 orders and at least two days, with positive batch and worker counts")
    if args.report.suffix.lower() != ".json" or args.report.is_symlink():
        parser.error("Expected a regular JSON report file")
    report = {}
    try:
        if args.mode == "verify":
            report = json.loads(args.report.read_text(encoding="utf-8"))
        else:
            with args.report.open("x", encoding="utf-8") as output:
                output.write("{}\n")
        env = TestEnvironment(args.project_suffix, args.test_port_offset)
        if args.mode == "seed":
            seed(env, args, report)
        else:
            verify(env, report)
            save(args.report, report)
    except Exception as exc:
        error = failure(exc)
        print("FAIL T42", json.dumps(error), flush=True)
        if args.mode == "seed" and report and report.get("status") not in ("READY", "VERIFIED"):
            report["failures"].append(error)
            save(args.report, report)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
