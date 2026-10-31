"""Validate acceptance gates without opening services, reading real credentials, or submitting jobs."""
import importlib
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import acceptance_support as support


class AcceptanceSupportTest(unittest.TestCase):
    def test_credentials_are_explicit_pairs_and_seed_parser_stops_at_chinese_punctuation(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(support, "ROOT", Path(directory)), patch.dict(os.environ, {}, clear=True):
            seed = Path(directory) / "database/seed/002_development_seed.sql"
            seed.parent.mkdir(parents=True)
            seed.write_text("-- 管理员 fixture-admin / admin-fixture；用户 fixture-user / user-fixture。", encoding="utf-8")
            self.assertEqual(("fixture-admin", "admin-fixture"), support.development_credentials(admin=True))
            self.assertEqual(("fixture-user", "user-fixture"), support.development_credentials())
            os.environ["VIMIX_STUDIO_TEST_USERNAME"] = "explicit-user"
            with self.assertRaises(ValueError): support.development_credentials()
            os.environ["VIMIX_STUDIO_TEST_PASSWORD"] = "explicit-fixture"
            self.assertEqual(("explicit-user", "explicit-fixture"), support.development_credentials())

    def test_dev_checks_never_change_preferences_and_reject_real_models_or_review(self):
        api = Mock()
        api.ok.return_value = [{"kind": "TEXT", "effective": {"id": 7, "isDev": True}}]
        self.assertEqual({"TEXT": 7}, support.require_dev_preferences(api, ("TEXT",)))
        api.ok.assert_called_once_with("GET", "/models/preferences")
        with self.assertRaises(SystemExit): support.require_dev_preferences(api, ("VIDEO",))
        for quote in ({"lines": [{"isDev": False}]}, {"lines": []}, {"lines": [{"isDev": True}], "review": {"isDev": False}}):
            with self.subTest(quote=quote), self.assertRaises(SystemExit): support.require_dev_quote(quote)
        support.require_dev_quote({"lines": [{"isDev": True}]})

    def test_paid_or_mutating_entrypoints_stop_before_api_creation_without_run(self):
        cases = {
            "real_model_check": ["--model", "fixture"], "real_media_check": ["--image", "fixture.png"],
            "real_canvas_check": ["--reference", "1"], "local_e2e": ["--creator-url", "https://example.invalid/fixture"],
            "creation_studio_check": [], "studio_workshops_http_check": [], "capture_ui": [], "demo_content": [],
            "epay_local_check": [],
        }
        argv_main = {"real_model_check", "real_media_check", "real_canvas_check", "local_e2e", "capture_ui"}
        for name, args in cases.items():
            with self.subTest(script=name):
                module = importlib.import_module(name)
                with patch.object(module, "Api", side_effect=AssertionError("API must not be opened")), \
                        patch.object(sys, "argv", [name, *args]), patch.object(sys, "stdout", Utf8Buffer()), patch.object(sys, "stderr", io.StringIO()):
                    with self.assertRaises(SystemExit) as result:
                        module.main(args) if name in argv_main else module.main()
                    self.assertEqual(2, result.exception.code)

    def test_project_import_uses_only_an_explicit_existing_session_for_the_expected_account(self):
        module = importlib.import_module("receive_project_records")
        with patch.dict(os.environ, {}, clear=True), patch.object(module, "api") as api:
            with self.assertRaises(RuntimeError): module.session_for(7)
            api.assert_not_called()
            os.environ["VIMIX_EXISTING_SESSION_TOKEN"] = "fixture-existing-session"
            api.return_value = {"id": 8}
            with self.assertRaises(RuntimeError): module.session_for(7)
            api.return_value = {"id": 7}
            self.assertEqual("fixture-existing-session", module.session_for(7))
            api.assert_called_with("fixture-existing-session", "/me")


class Utf8Buffer(io.StringIO):
    def reconfigure(self, **kwargs):
        pass


if __name__ == "__main__":
    unittest.main()
