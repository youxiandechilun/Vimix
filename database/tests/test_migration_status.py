"""状态检查必须报告磁盘上的未执行升级，不能只列出历史执行记录。"""

import hashlib
import io
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import MagicMock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import manage_db


class MigrationStatusTest(unittest.TestCase):
    def test_status_exposes_pending_upgrade_and_changed_applied_file(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ("schema", "upgrade", "seed"):
                (root / name).mkdir()
            schema = "SELECT 1;\n"
            (root / "schema" / "001_base.sql").write_text(schema, encoding="utf-8")
            (root / "upgrade" / "008_payment.sql").write_text("SELECT 2;\n", encoding="utf-8")
            (root / "seed" / "001_required.sql").write_text("SELECT 3;\n", encoding="utf-8")
            applied = {
                "schema/001_base.sql": (hashlib.sha256(schema.encode()).hexdigest(), "APPLIED"),
                "seed/001_required.sql": ("0" * 64, "APPLIED"),
            }
            target = manage_db.DbTarget("127.0.0.1", 3306, "test", "", "test", "local")
            output = io.StringIO()
            with patch.object(manage_db, "DATABASE_DIR", root), \
                    patch.object(manage_db, "connect", return_value=MagicMock()), \
                    patch.object(manage_db, "ensure_migration_table"), \
                    patch.object(manage_db, "applied_files", return_value=applied), redirect_stdout(output):
                manage_db.status(target)
            states = {parts[1]: parts[0] for line in output.getvalue().splitlines() if (parts := line.split())}
            self.assertEqual(states, {
                "schema/001_base.sql": "APPLIED",
                "seed/001_required.sql": "CHANGED",
                "upgrade/008_payment.sql": "PENDING",
            })


if __name__ == "__main__":
    unittest.main()
