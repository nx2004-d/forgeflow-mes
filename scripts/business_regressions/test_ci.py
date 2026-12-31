"""Offline contract tests for both CI HTTP plans. No Compose environment is started."""

import ast
from contextlib import redirect_stderr, redirect_stdout
from importlib.util import module_from_spec, spec_from_file_location
from io import StringIO
from pathlib import Path
import subprocess
import sys
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import Mock, patch

from . import __main__ as runner


class HttpPlanTest(TestCase):
    def test_delivery_needs_no_excel_packages_in_clean_install(self):
        # Match the standard-library-only runner and stop before any database access.
        subprocess.run([sys.executable, "-B", "-E", "-S", "-c", """
from types import SimpleNamespace
from unittest import TestCase
from scripts.business_regressions.delivery import check_delivery
with TestCase().assertRaisesRegex(RuntimeError, 'isolated TestEnvironment'):
    check_delivery(SimpleNamespace(run_id='invalid'))
"""], cwd=runner.ROOT, check=True, timeout=30)

    def test_registered_groups_have_runnable_checks_and_an_explicit_plan(self):
        checks = set()
        for path in Path(__file__).parent.glob("*.py"):
            tree = ast.parse(path.read_text(encoding="utf-8-sig"))
            for node in tree.body:
                if isinstance(node, ast.FunctionDef) and node.name.startswith("check_"):
                    name = node.name[6:]
                    if name == path.stem or (path.stem, name) == ("execution", "candidates"):
                        checks.add(name)
        self.assertEqual(checks, set(runner.planned_groups("full")))
        self.assertEqual(set(runner.planned_groups("ci")), {*runner.LOCAL_DEFAULT, "access"})
        with patch.dict(runner.GROUPS, {"new_group": "unassigned"}), self.assertRaises(RuntimeError):
            runner.planned_groups("full")
        with patch.dict(runner.GROUPS, {"access": "full"}), self.assertRaises(RuntimeError):
            runner.planned_groups("ci")

    def test_permission_failure_fails_both_plans_and_success_runs_every_group_once(self):
        for plan in ("ci", "full"):
            for fail in (False, True):
                with self.subTest(plan=plan, fail=fail):
                    called = []

                    def load(module, package):
                        def check(name):
                            def run(env):
                                called.append(name)
                                if fail and name == "access":
                                    raise AssertionError("synthetic access failure")
                            return run
                        return SimpleNamespace(**{"check_" + name: check(name) for name in runner.GROUPS})

                    args = ["regressions", "--project-suffix", "offline", "--plan", plan]
                    output = StringIO()
                    with patch.object(sys, "argv", args), patch.object(runner, "TestEnvironment"), \
                            patch.object(runner, "import_module", load), redirect_stderr(output), redirect_stdout(output):
                        result = runner.main()
                    self.assertEqual(int(fail), result)
                    self.assertEqual(list(runner.planned_groups(plan)), called)
                    self.assertIn("FAIL access" if fail else "PASS access", output.getvalue())

    def test_ci_entry_points_select_the_reviewed_plans(self):
        workflow = (runner.ROOT / ".github/workflows/verify.yml").read_text(encoding="utf8")
        self.assertIn("python -m scripts.business_regressions --project-suffix business --plan ci", workflow)
        self.assertIn("python scripts/ci-flow-acceptance.py", workflow)
        manual = (runner.ROOT / "scripts/ci-flow-acceptance.py").read_text(encoding="utf8")
        self.assertIn('("http", "", [*ARGS, "--plan", "full"])', manual)

    def test_capacity_restart_and_both_switches_share_the_local_wait_budget(self):
        scripts = runner.ROOT / "scripts"
        spec = spec_from_file_location("acceptance", scripts / "ci-flow-acceptance.py")
        acceptance = module_from_spec(spec)
        processing = SimpleNamespace(check_plating=Mock(return_value="fixture"))
        with patch.dict(sys.modules, {"scripts.business_regressions.processing": processing}), \
                patch.object(sys, "path", sys.path.copy()):
            spec.loader.exec_module(acceptance)
        env = SimpleNamespace(compose_prefix=["stub"], config={}, mysql_id="fixture", compose=Mock())
        with patch.object(acceptance, "TestEnvironment", return_value=env), \
                patch.object(acceptance.os, "environ", {}), patch.object(acceptance.subprocess, "run") as compose, \
                patch.object(acceptance, "run_module", return_value=False) as volume, redirect_stdout(StringIO()):
            acceptance.check_capacity(env, scripts)
            acceptance.check_plating_switch(env)
        args = volume.call_args.args[1]
        wait = args[args.index("--wait-for-restart") + 1]
        self.assertIn("--wait-timeout " + wait, (scripts / "local.ps1").read_text(encoding="utf8"))
        self.assertEqual(2, compose.call_count)
        for call in compose.call_args_list:
            args = call.args[0]
            self.assertEqual(wait, args[args.index("--wait-timeout") + 1])
            self.assertGreater(call.kwargs["timeout"], int(wait))
            self.assertTrue(call.kwargs["check"])
