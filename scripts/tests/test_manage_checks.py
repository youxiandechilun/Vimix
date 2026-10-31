"""Check/build must never replace files loaded by live services or opt into a database silently."""
import os
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import manage


class CheckEntryTest(unittest.TestCase):
    def steps(self, target="backend"):
        return [("fixture", ["mvn", "-q", "test"] if target == "backend" else ["npm", "run", "build"], manage.ROOT / target)]

    def test_live_backend_is_rejected_before_any_subprocess_and_is_never_stopped(self):
        with patch.object(manage, "running_pid", return_value=123), patch.object(manage, "stop") as stop, \
                patch.object(manage.subprocess, "run") as run:
            self.assertEqual(1, manage.run_steps(self.steps()))
            run.assert_not_called()
            stop.assert_not_called()

    def test_unmanaged_healthy_host_is_also_protected(self):
        with patch.object(manage, "running_pid", return_value=None), patch.object(manage, "healthy", return_value=True), \
                patch.object(manage.subprocess, "run") as run:
            self.assertEqual(1, manage.run_steps(self.steps("agent-host")))
            run.assert_not_called()

    def test_default_check_removes_database_opt_in_only_from_the_child_environment(self):
        key = "VIMIX_SDK_BILLING_TEST_JDBC_URL"
        with patch.dict(os.environ, {key: "jdbc:mysql://127.0.0.1:3306/mysql"}), \
                patch.object(manage, "running_pid", return_value=None), patch.object(manage, "healthy", return_value=False), \
                patch.object(manage.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
            self.assertEqual(0, manage.run_steps(self.steps()))
            self.assertNotIn(key, run.call_args.kwargs["env"])
            self.assertIn(key, os.environ)

    def test_mysql_requires_explicit_local_url_and_preserves_it_when_requested(self):
        key = "VIMIX_SDK_BILLING_TEST_JDBC_URL"
        with patch.dict(os.environ, {}, clear=True), patch.object(manage, "running_pid", return_value=None), \
                patch.object(manage, "healthy", return_value=False), \
                patch.object(manage.subprocess, "run", return_value=subprocess.CompletedProcess([], 0)) as run:
            for url in (None, "jdbc:mysql://remote.invalid:3306/test"):
                with self.subTest(url=url):
                    if url is None: os.environ.pop(key, None)
                    else: os.environ[key] = url
                    self.assertEqual(1, manage.run_steps(self.steps(), mysql=True))
                    run.assert_not_called()
            os.environ[key] = "jdbc:mysql://127.0.0.1:3306/mysql"
            self.assertEqual(0, manage.run_steps(self.steps(), mysql=True))
            self.assertEqual(os.environ[key], run.call_args.kwargs["env"][key])

    def test_missing_tool_returns_a_controlled_failure(self):
        with patch.object(manage, "running_pid", return_value=None), patch.object(manage, "healthy", return_value=False), \
                patch.object(manage.subprocess, "run", side_effect=FileNotFoundError):
            self.assertEqual(1, manage.run_steps(self.steps()))

    def test_help_and_repository_target_do_not_run_services(self):
        with patch.object(manage, "start") as start, patch.object(manage, "run_steps", return_value=0) as run:
            self.assertEqual(0, manage.main(["--help"]))
            run.assert_not_called()
            self.assertEqual(0, manage.main(["check", "repository"]))
            self.assertEqual(str(manage.ROOT / "scripts/check_repository.py"), run.call_args.args[0][0][1][-1])
            start.assert_not_called()

    def test_existing_unhealthy_process_is_not_started_twice(self):
        with patch.object(manage, "running_pid", return_value=123), patch.object(manage, "healthy", return_value=False), \
                patch.object(manage.subprocess, "Popen") as launch:
            self.assertEqual(1, manage.start("backend"))
            launch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
