"""Run the business flows against the Docker Compose test environment."""

import argparse
from importlib import import_module
import json
import os
from pathlib import Path
import re
import subprocess
import time
import traceback
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import uuid4

from .proof import running_artifacts


ROOT = Path(__file__).resolve().parents[2]

# Every registered HTTP group runs in full acceptance. Mark the regular CI subset here.
GROUPS = {
    "intake": "full", "delivery": "ci", "execution": "full", "candidates": "full",
    "mould": "full", "lots": "full", "physical": "full", "lot_revision": "full",
    "artwork_scope": "full", "processing_edges": "full", "processing": "full",
    "alerts": "full", "role_scope": "full", "photo": "ci", "printing": "ci",
    "excel": "ci", "access": "ci", "art_quality": "full", "mcp_read": "full",
    "operations_insight": "full", "intake_receipt": "full", "staff_concurrency": "full",
    "cost_variance": "full",
}
LOCAL_DEFAULT = ("excel", "photo", "printing", "delivery")


def planned_groups(plan):
    if set(GROUPS.values()) - {"ci", "full"} or GROUPS.get("access") != "ci":
        raise RuntimeError("Every HTTP group needs a CI plan and access must run in both jobs")
    if plan == "full":
        return tuple(GROUPS)
    if plan == "ci":
        return tuple(name for name, scope in GROUPS.items() if scope == "ci")
    raise ValueError("Unknown regression plan")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class Client:
    def __init__(self, api, token=None):
        self.api = api
        self.token = token
        self.opener = build_opener(ProxyHandler({}), NoRedirect())

    def request(self, path, method="GET", data=None, content_type=None):
        if not path.startswith("/") or path.startswith("//"):
            raise ValueError("Provide an application API path")
        headers = {}
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        if content_type:
            headers["Content-Type"] = content_type
        try:
            with self.opener.open(Request(self.api + path, data, headers, method=method), timeout=90) as response:
                return response.headers, response.read()
        except HTTPError as error:
            try:
                detail = json.loads(error.read()).get("msg", error.reason)
            except (ValueError, AttributeError):
                detail = error.reason
            raise AssertionError(f"{method} {path} returned HTTP {error.code}: {detail}") from None

    def call(self, path, method="GET", body=None, form=None):
        if form is not None:
            boundary = uuid4().hex
            content_type = f"multipart/form-data; boundary={boundary}"
            fields = []
            for name, value in form.items():
                disposition = f'Content-Disposition: form-data; name="{name}"'
                if isinstance(value, tuple):
                    filename, mime, content = value
                    disposition += f'; filename="{filename}"\r\nContent-Type: {mime}'
                else:
                    content = str(value).encode()
                fields.append(f"--{boundary}\r\n{disposition}\r\n\r\n".encode() + content + b"\r\n")
            data = b"".join(fields) + f"--{boundary}--\r\n".encode()
        elif body is not None:
            data = json.dumps(body).encode()
            content_type = "application/json"
        else:
            data = content_type = None
        _, payload = self.request(path, method, data, content_type)
        response = json.loads(payload)
        if response.get("code") != 200:
            raise AssertionError(f"{method} {path} returned code {response.get('code')}: {response.get('msg')}")
        return response


class TestEnvironment:
    def __init__(self, suffix, offset=0):
        if offset and (not suffix or not 0 < offset <= 9000):
            raise ValueError("A port offset requires a dedicated test project")
        self.run_id = uuid4().hex[:10]
        self.project = "forgeflow-collab-test" + (f"-{suffix}" if suffix else "")
        env_file = ROOT / ".env.test"
        self.config = dict(
            line.split("=", 1) for line in env_file.read_text().splitlines()
            if line.strip() and not line.lstrip().startswith("#")
        )
        expected = {"LOCAL_DB_NAME": "forgeflow_test", "LOCAL_WEB_PORT": str(49082 + offset), "LOCAL_API_PORT": str(49080 + offset)}
        if any(self.config.get(key) != value for key, value in expected.items()):
            raise RuntimeError("Expected the isolated forgeflow_test database and loopback test ports")
        if self.config.keys() & os.environ.keys():
            raise RuntimeError("Remove local Compose configuration overrides from the shell")
        self.compose_prefix = [
            "docker", "compose", "--project-directory", str(ROOT), "--env-file", str(env_file),
            "-p", self.project, "-f", str(ROOT / "compose.yaml"),
            "-f", str(ROOT / "infra/docker/compose.test.yaml"),
        ]
        if (self.compose("port", "web", "80") != f"127.0.0.1:{49082 + offset}"
                or self.compose("port", "backend", "8080") != f"127.0.0.1:{49080 + offset}"):
            raise RuntimeError(f"Expected the loopback web port for {self.project}")
        self.api = f"http://127.0.0.1:{49082 + offset}/prod-api"
        # Pin SQL to the local test container already checked by Compose. A restart that
        # replaces the container must fail the run instead of resolving a different database.
        self.mysql_id = self.compose("ps", "-q", "mysql")
        if not re.fullmatch(r"[a-f0-9]{64}", self.mysql_id):
            raise RuntimeError("Expected one running MySQL test container")
        if self.sql("SELECT DATABASE()") != "forgeflow_test":
            raise RuntimeError("Expected to connect to forgeflow_test")
        self.admin = self.login("admin", self.config["LOCAL_ADMIN_PASSWORD"])

    def compose(self, *args, stdin=None):
        result = subprocess.run(
            [*self.compose_prefix, *args], cwd=ROOT, check=True, input=stdin,
            capture_output=True, encoding="utf-8", timeout=90,
        )
        return result.stdout.rstrip("\r\n")

    def sql(self, query):
        return subprocess.run([
            "docker", "exec", "-i", self.mysql_id, "sh", "-ec",
            'test "$MYSQL_DATABASE" = forgeflow_test; export MYSQL_PWD="$MYSQL_PASSWORD"; '
            'exec mysql --protocol=TCP --host=127.0.0.1 --user="$MYSQL_USER" '
            '--database=forgeflow_test --default-character-set=utf8mb4 --batch --skip-column-names',
        ], cwd=ROOT, check=True, input=query, capture_output=True, encoding="utf-8", timeout=90).stdout.rstrip("\r\n")

    def login(self, username, password):
        response = Client(self.api).call("/login", "POST", {"username": username, "password": password})
        return Client(self.api, response["token"])

    def legacy_fixture(self, design_no, product_name, *, order_date=None):
        """An old 13-stage order for archive-only photo and legacy printing tests.

        Do not send an incomplete order through today's intake just to force an obsolete route.
        """
        code = "CI-" + uuid4().hex[:18]
        serial = 20000000000000 + int(uuid4().hex[:11], 16)
        stages = ",".join(f"'FORGEFLOW-N{n:03d}'" for n in (1, 2, 5, 8, 9, 11, 13, 14, 15, 16, 17, 20, 21))
        date = "NULL" if not order_date else f"UNHEX('{order_date.encode().hex()}')"
        return int(self.sql(f"""
            START TRANSACTION;
            INSERT INTO pro_workorder(workorder_code,workorder_name,serial_no,serial_origin,order_source,product_id,
                product_code,product_name,unit_of_measure,unit_name,quantity,parent_id,ancestors,status,workorder_type,
                design_no,order_date,create_by,create_time)
            VALUES ('{code}','{code}',{serial},'NORMAL','ORDER',10022,'CUSTOM-ORDER',UNHEX('{product_name.encode().hex()}'),
                'PCS','个',0,0,'0','CONFIRMED','SELF',UNHEX('{design_no.encode().hex()}'),{date},'fixture',NOW());
            SET @id=LAST_INSERT_ID();
            INSERT INTO badge_order_flow(workorder_id,flow_status,qr_payload,create_operation_id,created_by,
                version,created_at,started_at,updated_at) VALUES(@id,'ACTIVE','{code}',UUID(),1,0,NOW(),NOW(),NOW());
            SET @flow=LAST_INSERT_ID();
            INSERT INTO badge_order_stage(flow_id,workorder_id,seq_no,workshop_id,workshop_code_snapshot,
                workshop_name_snapshot,stage_status,handed_off_at,updated_at)
            SELECT @flow,@id,FIELD(workshop_code,{stages}),workshop_id,workshop_code,workshop_name,
                IF(workshop_code='FORGEFLOW-N001','WAIT_RECEIVE','BLOCKED'),IF(workshop_code='FORGEFLOW-N001',NOW(),NULL),NOW()
                FROM md_workshop WHERE enable_flag='Y' AND workshop_code IN ({stages});
            UPDATE badge_order_flow SET current_stage_id=(SELECT stage_id FROM badge_order_stage WHERE flow_id=@flow AND seq_no=1)
                WHERE flow_id=@flow;
            COMMIT;
            SELECT @id;
        """))


def main():
    if not __debug__:
        raise RuntimeError("Business regression tests require Python assertions")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project-suffix", default="", help="Matches local.ps1 -TestProjectSuffix")
    parser.add_argument("--test-port-offset", type=int, default=0, help="Matches local.ps1 -TestPortOffset")
    parser.add_argument("--plan", choices=("ci", "full"), help="Run regular CI or every registered HTTP group")
    parser.add_argument("--report", type=Path, help="Write a new JSON result file without business data")
    parser.add_argument("cases", nargs="*", metavar="CASE", help=", ".join(GROUPS))
    args = parser.parse_args()
    if args.project_suffix and not re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*", args.project_suffix):
        parser.error("Invalid test project suffix")

    if args.plan and args.cases:
        parser.error("Use a plan or specific test cases, not both")
    selected = planned_groups(args.plan) if args.plan else args.cases or LOCAL_DEFAULT
    if invalid := set(selected) - set(GROUPS):
        parser.error(f"Unknown test case(s): {', '.join(sorted(invalid))}")
    if "access" in selected and not args.project_suffix:
        parser.error("The access group requires a dedicated test project suffix")
    print(f"HTTP plan {args.plan or 'local'} ({len(selected)}): {', '.join(selected)}", flush=True)
    if args.report and args.report.exists():
        parser.error("Report path must be new")
    started = time.time()
    env = TestEnvironment(args.project_suffix, args.test_port_offset)
    binding = running_artifacts(env)
    results = {}
    failures = 0
    for name in selected:
        print(f"RUN {name}", flush=True)
        try:
            case = import_module(".execution" if name == "candidates" else f".{name}", __package__)
            detail = getattr(case, f"check_{name}")(env)
            results[name] = "passed"
            print(f"PASS {name}" + (f" — {detail}" if detail else ""), flush=True)
        except Exception:
            results[name] = "failed"
            print(f"FAIL {name}", flush=True)
            traceback.print_exc()
            failures += 1
    print(f"Business regressions: {len(selected) - failures} passed, {failures} failed", flush=True)
    if binding and running_artifacts(env) != binding:
        raise ValueError("Running artifacts changed during tests")
    if args.report:
        with args.report.open("x", encoding="utf-8") as report:
            json.dump({"started": started, "finished": time.time(), "groups": results,
                       "plan": args.plan, "binding": binding, "exitCode": int(bool(failures))}, report, indent=2)
    return int(bool(failures))


if __name__ == "__main__":
    raise SystemExit(main())
