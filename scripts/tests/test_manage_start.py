"""启动后端前必须完成数据库升级，避免页面已启动但业务接口持续报错。"""

import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import manage


class StartDatabaseTest(unittest.TestCase):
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


if __name__ == "__main__":
    unittest.main()
