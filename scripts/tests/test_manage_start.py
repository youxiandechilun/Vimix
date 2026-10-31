"""启动后端前必须完成数据库升级，避免页面已启动但业务接口持续报错。"""

import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import manage


class StartDatabaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        patched = patch.object(manage, "ROOT", self.root)
        patched.start()
        self.addCleanup(patched.stop)

    def test_explicit_backend_or_desktop_start_includes_deployed_local_speech(self):
        manifest = self.root / "data/models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice/deployment-manifest.json"
        manifest.parent.mkdir(parents=True)
        manifest.write_text("{}")
        for requested, expected in ((["backend"], ["backend", "speech"]), (["desktop"], ["renderer", "desktop", "speech"])):
            with self.subTest(requested=requested), patch.object(manage, "run_database", return_value=0), patch.object(manage, "start", return_value=0) as start:
                self.assertEqual(manage.main(["start", *requested]), 0)
                self.assertEqual([call.args[0] for call in start.call_args_list], expected)

    def test_database_migrates_before_starting_any_requested_service(self):
        events = []
        with patch.object(manage, "run_database", side_effect=lambda args: events.append(("db", args)) or 0), \
                patch.object(manage, "start", side_effect=lambda name: events.append(("start", name)) or 0):
            self.assertEqual(manage.main(["start", "source", "backend", "desktop"]), 0)
        self.assertEqual(events, [("db", ["migrate"]), ("start", "source"), ("start", "backend"),
                                  ("start", "renderer"), ("start", "desktop")])

    def test_failed_migration_prevents_partial_startup(self):
        with patch.object(manage, "run_database", return_value=1), patch.object(manage, "start") as start:
            self.assertEqual(manage.main(["start"]), 1)
            start.assert_not_called()

    def test_frontend_only_start_does_not_require_database(self):
        with patch.object(manage, "run_database") as database, patch.object(manage, "start", return_value=0):
            self.assertEqual(manage.main(["start", "admin"]), 0)
            database.assert_not_called()

    def test_invalid_targets_fail_before_migration_or_process_changes(self):
        for command in (["start", "backend", "typo"], ["stop", "backend", "typo"],
                        ["check", "typo"], ["build", "typo"]):
            with self.subTest(command=command), patch.object(manage, "run_database") as database, \
                    patch.object(manage, "start") as start, patch.object(manage, "stop") as stop, \
                    patch.object(manage, "run_steps") as steps:
                self.assertEqual(1, manage.main(command))
                database.assert_not_called()
                start.assert_not_called()
                stop.assert_not_called()
                steps.assert_not_called()

    def test_failed_renderer_does_not_launch_dependent_desktop(self):
        with patch.object(manage, "start", return_value=7) as start:
            self.assertEqual(7, manage.main(["start", "desktop"]))
            start.assert_called_once_with("renderer")

    def test_default_check_includes_every_regression_suite(self):
        with patch.object(manage, "run_steps", return_value=0) as run:
            self.assertEqual(0, manage.main(["check"]))
        steps = run.call_args.args[0]
        tested_directories = {directory for _, command, directory in steps
                              if "--test" in command or "unittest" in command or command[-1] == "test"}
        self.assertEqual({self.root / name for name in (
            "backend", "agent-host", "frontend/apps/admin", "frontend/apps/desktop", "integrations/douyin-source",
            "integrations/media", "integrations/speech", "integrations/asr", "scripts/tests")}, tested_directories)

    def test_integration_check_propagates_failure_without_building_other_modules(self):
        with patch.object(manage, "run_steps", return_value=3) as run:
            self.assertEqual(3, manage.main(["check", "integrations"]))
        steps = run.call_args.args[0]
        self.assertTrue(all("unittest" in command for _, command, _ in steps))
        self.assertEqual(5, len(steps))


if __name__ == "__main__":
    unittest.main()
