"""Exercise the Docker readiness script with a fixed clock and local, offline HTTP stub."""
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

PROBE = Path(__file__).resolve().parents[1] / "infra/docker/backend-ready.sh"


def shell():
    sh = shutil.which("sh")
    if not sh and os.name == "nt" and shutil.which("git"):
        candidate = Path(shutil.which("git")).resolve().parents[1] / "bin/sh.exe"
        if candidate.is_file():
            return str(candidate)
    return sh


@unittest.skipUnless(shell(), "POSIX shell required for the Docker health script")
class BackendReadyTest(unittest.TestCase):
    def test_requires_fresh_business_and_http_health(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            for name, body in {
                "date": "echo 1800000000",
                "curl": 'echo "$*" > calls\nprintf "%s#%s" "$BODY" "$HTTP_STATUS"\n[ "$HTTP_OK" = yes ]',
            }.items():
                stub = root / name
                stub.write_bytes(("#!/bin/sh\n" + body + "\n").encode())
                stub.chmod(0o700)

            success = '{"msg":"操作成功","code":200,"captchaOnOff":false}'
            env = dict(os.environ, FORGEFLOW_WATCH_STATUS_FILE="snapshot", HTTP_OK="yes", HTTP_STATUS="200", BODY=success)
            status = root / "snapshot"
            calls = root / "calls"

            def run():
                # Git for Windows prepends its own tools at shell startup. Pin and check both stubs inside sh.
                wrapper = ('export PATH="$PWD:$PATH"; '
                           '[ "$(command -v date)" = "$PWD/date" ] && [ "$(command -v curl)" = "$PWD/curl" ] '
                           '|| exit 99; . "$1"')
                result = subprocess.run([shell(), "-c", wrapper, "probe", PROBE.as_posix()], env=env, cwd=root,
                                        timeout=10, capture_output=True)
                self.assertNotEqual(result.returncode, 99, "Offline stubs unavailable")
                self.assertEqual(result.stdout, b"")
                self.assertEqual(result.stderr, b"")
                return result.returncode

            self.assertNotEqual(run(), 0)
            healthy = dict(checkedAt=1800000000000, database=True, orders=True, cache=True, scanBase="")
            for changes in (dict(checkedAt=None), dict(checkedAt=1799999939000), dict(checkedAt=1800000006000),
                            dict(database=False), dict(orders=False), dict(cache=False)):
                with self.subTest(changes=changes):
                    status.write_text(json.dumps(dict(healthy, **changes)), encoding="utf8")
                    self.assertNotEqual(run(), 0)
                    self.assertFalse(calls.exists())
            status.write_text(json.dumps(healthy, separators=(",", ":")), encoding="utf8")
            env["HTTP_OK"] = "no"
            self.assertNotEqual(run(), 0)
            self.assertEqual(calls.read_text().strip(),
                             "--noproxy * --fail --silent --max-time 3 --write-out #%{http_code} http://127.0.0.1:8080/captchaImage")
            env["HTTP_OK"] = "yes"
            for code, body in (("302", success), ("503", success), ("200", ""), ("200", "<html>OK</html>"),
                               ("200", '{"code":500,"msg":"fixture error"}'), ("200", '{"code":"200"}'),
                               ("200", '{"code":2000}'), ("200", '{"data":{"code":200}}'),
                               ("200", '{"code":500,"code":200}'), ("200", '{"captchaOnOff":false}')):
                with self.subTest(http=code, body=body):
                    env.update(HTTP_STATUS=code, BODY=body)
                    self.assertNotEqual(run(), 0)
            for body in (success, '{"code":200}', '{"captchaOnOff":false, "code" : 200}\n',
                         json.dumps(dict(code=200, captchaOnOff=True, img="fixture-image", uuid="fixture-id"), indent=2)):
                with self.subTest(body=body):
                    env.update(HTTP_STATUS="200", BODY=body)
                    self.assertEqual(run(), 0)
            for checked_at in (1799999940000, 1800000005000):
                status.write_text(json.dumps(dict(healthy, checkedAt=checked_at)), encoding="utf8")
                self.assertEqual(run(), 0)
