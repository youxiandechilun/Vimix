"""Windows 媒体直连启动时必须使用绑定 IP 当前所属的网卡，不能沿用过期编号。"""

import contextlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import manage


class MediaDirectInterfaceTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.config_file = self.root / "data" / "runtime" / "media-direct.json"
        self.config_file.parent.mkdir(parents=True)
        self.config = {
            "bindAddress": "192.0.2.20", "interfaceIndex": 11,
            "hostsFile": "direct-hosts.json", "dnsServer": "192.0.2.1",
        }
        self.config_file.write_text(json.dumps(self.config), encoding="utf-8")
        self.root_patch = patch.object(manage, "ROOT", self.root)
        self.root_patch.start()
        self.addCleanup(self.root_patch.stop)

    def query_result(self, rows, returncode=0):
        return subprocess.CompletedProcess([], returncode, json.dumps(rows), "")

    def assert_index(self, configured, index):
        for name in ("host", "backend"):
            self.assertEqual(configured[name].env["VIMIX_MEDIA_DIRECT_INTERFACE_INDEX"], str(index))
            self.assertEqual(configured[name].env["VIMIX_MEDIA_DIRECT_BIND"], self.config["bindAddress"])
            self.assertEqual(configured[name].env["VIMIX_MEDIA_NATIVE_SCRIPT"],
                             str(self.root / "integrations" / "media" / "direct_request.py"))
        for name in ("source", "admin", "renderer", "desktop", "speech"):
            self.assertNotIn("VIMIX_MEDIA_DIRECT_INTERFACE_INDEX", configured[name].env)

    def test_matching_current_interface_is_injected_into_both_services(self):
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run", return_value=
                self.query_result({"IPAddress": "192.0.2.20", "InterfaceIndex": 11})) as query:
            self.assert_index(manage.services(), 11)
        query.assert_called_once()
        self.assertEqual(query.call_args.args[0][0], "powershell.exe")
        self.assertEqual(query.call_args.kwargs["timeout"], 15)

    def test_stale_index_is_replaced_without_rewriting_config(self):
        original = self.config_file.read_bytes()
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run", return_value=
                self.query_result([
                    {"IPAddress": "192.0.2.99", "InterfaceIndex": 11},
                    {"IPAddress": "192.0.2.20", "InterfaceIndex": 13},
                ])):
            self.assert_index(manage.services(), 13)
        self.assertEqual(self.config_file.read_bytes(), original)

    def test_windows_resolves_interface_even_when_config_has_no_number(self):
        del self.config["interfaceIndex"]
        self.config_file.write_text(json.dumps(self.config), encoding="utf-8")
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run", return_value=
                self.query_result({"IPAddress": "192.0.2.20", "InterfaceIndex": 13})):
            self.assert_index(manage.services(), 13)

    def test_missing_bind_address_fails_instead_of_using_old_index(self):
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run", return_value=
                self.query_result([{"IPAddress": "192.0.2.99", "InterfaceIndex": 11}])):
            with self.assertRaisesRegex(RuntimeError, "192.0.2.20 不在本机 IPv4 网卡上"):
                manage.services()

    def test_ambiguous_address_fails_instead_of_guessing_interface(self):
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run", return_value=
                self.query_result([
                    {"IPAddress": "192.0.2.20", "InterfaceIndex": 11},
                    {"IPAddress": "192.0.2.20", "InterfaceIndex": 13},
                ])):
            with self.assertRaisesRegex(RuntimeError, "对应多个网卡"):
                manage.services()

    def test_query_failure_is_explicit(self):
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run", return_value=
                self.query_result([], returncode=1)):
            with self.assertRaisesRegex(RuntimeError, "网卡查询失败.*退出码 1"):
                manage.services()

    def test_query_timeout_and_missing_powershell_are_explicit(self):
        for error, message in (
            (subprocess.TimeoutExpired("powershell.exe", 15), "网卡查询超时"),
            (FileNotFoundError("powershell.exe"), "无法执行媒体直连网卡查询"),
        ):
            with self.subTest(error=type(error).__name__), patch.object(manage, "IS_WIN", True), \
                    patch.object(manage.subprocess, "run", side_effect=error):
                with self.assertRaisesRegex(RuntimeError, message):
                    manage.services()

    def test_invalid_query_results_are_rejected(self):
        for output in ("not json", "null", '[{"IPAddress":"192.0.2.20","InterfaceIndex":0}]',
                       '[{"IPAddress":"192.0.2.20","InterfaceIndex":true}]'):
            with self.subTest(output=output), patch.object(manage, "IS_WIN", True), \
                    patch.object(manage.subprocess, "run", return_value=
                                 subprocess.CompletedProcess([], 0, output, "")):
                with self.assertRaisesRegex(RuntimeError, "网卡查询结果无效"):
                    manage.services()

    def test_invalid_bind_address_does_not_run_a_network_query(self):
        self.config["bindAddress"] = "not-an-ip"
        self.config_file.write_text(json.dumps(self.config), encoding="utf-8")
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run") as query:
            with self.assertRaisesRegex(RuntimeError, "bindAddress 必须是有效的 IPv4 地址"):
                manage.services()
        query.assert_not_called()

    def test_non_windows_keeps_configured_index_without_powershell(self):
        with patch.object(manage, "IS_WIN", False), patch.object(manage.subprocess, "run") as query:
            self.assert_index(manage.services(), 11)
        query.assert_not_called()

    def test_absent_direct_configuration_does_not_probe_network(self):
        self.config_file.unlink()
        with patch.object(manage, "IS_WIN", True), patch.object(manage.subprocess, "run") as query:
            self.assertNotIn("VIMIX_MEDIA_DIRECT_BIND", manage.services()["host"].env)
        query.assert_not_called()

    def test_failed_probe_prevents_service_launch_and_reports_reason(self):
        for name in ("host", "backend"):
            output = io.StringIO()
            with self.subTest(name=name), patch.object(manage, "IS_WIN", True), \
                    patch.object(manage, "running_pid", return_value=None), \
                    patch.object(manage.subprocess, "run", return_value=self.query_result([])), \
                    patch.object(manage.subprocess, "Popen") as launch, contextlib.redirect_stdout(output):
                self.assertEqual(manage.start(name), 1)
                launch.assert_not_called()
                self.assertIn(f"{name} 启动失败", output.getvalue())
                self.assertIn("不在本机 IPv4 网卡上", output.getvalue())

    def test_frontend_start_is_independent_of_direct_network_probe(self):
        with patch.object(manage, "running_pid", return_value=None), \
                patch.object(manage, "services", wraps=manage.services) as service_specs, \
                patch.object(manage, "IS_WIN", True), \
                patch.object(manage.subprocess, "CREATE_NEW_PROCESS_GROUP", 0, create=True), \
                patch.object(manage.subprocess, "run") as query, \
                patch.object(manage.subprocess, "Popen") as launch, \
                patch.object(manage, "healthy", return_value=True), \
                patch.object(manage, "LOGS", self.root / "logs"), \
                patch.object(manage, "RUN", self.root / "run"):
            launch.return_value.poll.return_value = None
            launch.return_value.pid = 12345
            result = manage.start("admin")
            launch.call_args.kwargs["stdout"].close()
            self.assertEqual(result, 0)
            service_specs.assert_called_once_with(resolve_direct_interface=False)
            query.assert_not_called()
            launch.assert_called_once()


if __name__ == "__main__":
    unittest.main()
