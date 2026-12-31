"""Run the handover HTTP, browser and restart scenarios serially in the disposable CI project."""

import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from scripts.business_regressions.__main__ import TestEnvironment
from scripts.business_regressions.processing import check_plating

SUFFIX = "takeover1223"
OFFSET = 1100
ARGS = ["--project-suffix", SUFFIX, "--test-port-offset", str(OFFSET)]
BACKEND_WAIT_SECONDS = 780  # Match Start-LocalStack in scripts/local.ps1.


def run_module(name, args, evidence, restart=None):
    module = "scripts.business_regressions" + ("." + name if name else "")
    cmd = [sys.executable, "-B", "-X", "utf8", "-u", "-m", module, *args]
    with evidence.open("x", encoding="utf8") as log, subprocess.Popen(
        cmd, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        encoding="utf8", errors="replace"
    ) as proc:
        for line in proc.stdout:
            log.write(line)
            if line.startswith(("HTTP plan ", "PASS ", "FAIL ", "Business regressions:", "T42 batch=")):
                print(line.rstrip(), flush=True)
            if line.strip() == "READY_FOR_RESTART" and restart:
                restart()
        return proc.wait() == 0


def check_restart(env):
    current = TestEnvironment(SUFFIX, OFFSET)
    if current.project != env.project or current.mysql_id != env.mysql_id:
        raise RuntimeError("Test project identity changed before the restart")
    current.compose("restart", "backend")


def check_capacity(env, folder):
    report = folder / "volume.json"
    passed = run_module("volume", ["seed", *ARGS, "--count", "1000", "--days", "10",
                        "--workers", "3", "--batch-size", "50", "--wait-for-restart", str(BACKEND_WAIT_SECONDS),
                        "--report", str(report)], folder / "T42.log", lambda: check_restart(env))
    if not passed:
        return False
    data = json.loads(report.read_text(encoding="utf8"))
    ok = (data["status"] == "VERIFIED" and data["restart"]["matched"]
          and data["restart"]["sameAssignees"] and data["run"]["count"] == 1000
          and data["run"]["days"] == 10 and data["import"]["created"] == 1000
          and data["import"]["duplicates"] == 50 and not data["failures"])
    if ok:
        print("PASS T42 verified counts 1000 new, 50 duplicates, 10 days, original assignees matched")
    return ok


def check_plating_switch(env):
    if env.config.get("LOCAL_PLATING_MOBILE_ENABLED", "false").lower() != "false":
        raise RuntimeError("Expected the default isolated backend switch to be off")

    def configure(variables):
        subprocess.run([*env.compose_prefix, "up", "-d", "--no-deps", "--wait",
                        "--wait-timeout", str(BACKEND_WAIT_SECONDS), "backend"],
                       cwd=ROOT, env=variables, check=True, timeout=BACKEND_WAIT_SECONDS + 30, capture_output=True)
        env.compose("restart", "web")
        current = TestEnvironment(SUFFIX, OFFSET)
        if current.mysql_id != env.mysql_id:
            raise RuntimeError("Test database identity changed during switch verification")
        return current

    try:
        detail = check_plating(configure(dict(os.environ, LOCAL_PLATING_MOBILE_ENABLED="true")), True)
    finally:
        configure(dict(os.environ))
    print("PASS plating-on " + detail + ", default restored", flush=True)


def main():
    if not __debug__ or os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted":
        raise RuntimeError("Use the dedicated GitHub-hosted test job with assertions enabled")
    env = TestEnvironment(SUFFIX, OFFSET)
    if env.project != "forgeflow-collab-test-takeover1223" or env.sql("SELECT DATABASE()") != "forgeflow_test":
        raise RuntimeError("Unexpected test project or database")

    failed = []
    with TemporaryDirectory(prefix="forgeflow-acceptance-") as temporary:
        folder = Path(temporary)
        cases = [
            ("http", "", [*ARGS, "--plan", "full"]),
            ("journeys", "journeys", [*ARGS, "--case", "both", "--output", str(folder / "journeys")]),
            ("mobile-intake", "mobile", [*ARGS, "--scenario", "intake", "--output", str(folder / "intake")]),
            ("mobile-delivery", "mobile", [*ARGS, "--scenario", "delivery", "--output", str(folder / "delivery")]),
            ("lot-mobile", "lot_mobile", [*ARGS, "--output", str(folder / "lots")]),
            ("processing-mobile", "processing_mobile", [*ARGS, "--output", str(folder / "processing")]),
        ]
        for label, module, args in cases:
            print("Running " + label, flush=True)
            if not run_module(module, args, folder / (label + ".log")):
                if label == "http":
                    raise SystemExit("HTTP regressions failed")
                failed.append(label)
        if not check_capacity(env, folder):
            failed.append("T42")
        check_plating_switch(env)
    if failed:
        raise SystemExit("Failed groups: " + ", ".join(failed))


if __name__ == "__main__":
    main()
