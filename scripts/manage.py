"""Vimix 统一运行入口：数据库、各服务启停、检查与构建。

用法：python scripts\\manage.py <命令> [参数]
  db migrate|reset|status [--with-dev-seed]   数据库维护（reset 仅 local）
  start [服务...] / stop [服务...] / status    服务：source host backend admin renderer desktop speech
  check                                       全部离线回归测试、类型检查与构建
  check backend                               后端编译与回归测试
  check backend --mysql                       显式启用已配置的本机随机测试库回归
  check repository                            仓库文档链接与 SDK 制品校验
  check host                                  宿主类型检查、编译与 SDK 接入回归测试
  check source                                抖音源服务与媒体下载回归测试
  check integrations                          Python 数据源、媒体、语音及运行脚本回归测试
  check admin                                 后台回归测试、类型检查与构建
  check desktop                               客户端回归测试、类型检查与构建
  check frontend                              客户端与后台回归测试、类型检查与构建
  build                                       构建后端 jar、前端产物与宿主
  build host                                  仅构建 Agent 宿主
  package                                     在 build 基础上生成 Windows 客户端安装包（frontend/apps/desktop/release）
"""

from __future__ import annotations

import os
import json
import ipaddress
import re
import subprocess
import sys
import time
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LOGS = ROOT / "logs"
RUN = ROOT / "data" / "run"
IS_WIN = os.name == "nt"
VENV_PY = ROOT / ".venv" / ("Scripts/python.exe" if IS_WIN else "bin/python")


@dataclass(frozen=True)
class ServiceSpec:
    name: str
    cwd: Path
    command: list[str]
    health_url: str | None
    env: dict[str, str] = field(default_factory=dict)


def tool(name: str) -> str:
    return f"{name}.cmd" if IS_WIN else name


def windows_media_interface_index(bind_address: str) -> int:
    """网卡编号会随 Windows 网络配置变化，启动时按绑定地址重新确认。"""
    try:
        address = str(ipaddress.IPv4Address(bind_address))
    except ipaddress.AddressValueError as error:
        raise RuntimeError("媒体直连 bindAddress 必须是有效的 IPv4 地址") from error
    command = (
        "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; "
        "$ErrorActionPreference = 'Stop'; "
        "@(Get-NetIPAddress -AddressFamily IPv4 | "
        "Select-Object IPAddress,InterfaceIndex) | ConvertTo-Json -Compress"
    )
    try:
        result = subprocess.run(
            ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command],
            capture_output=True, text=True, encoding="utf-8", timeout=15,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except subprocess.TimeoutExpired as error:
        raise RuntimeError(f"媒体直连网卡查询超时（绑定地址 {address}）") from error
    except OSError as error:
        raise RuntimeError(f"无法执行媒体直连网卡查询（绑定地址 {address}）") from error
    if result.returncode != 0:
        raise RuntimeError(f"媒体直连网卡查询失败（绑定地址 {address}，退出码 {result.returncode}）")
    try:
        rows = json.loads(result.stdout.lstrip("\ufeff"))
        if isinstance(rows, dict):
            rows = [rows]
        if not isinstance(rows, list) or any(not isinstance(row, dict) for row in rows):
            raise ValueError("网卡查询结果格式错误")
        indexes = {row["InterfaceIndex"] for row in rows if row.get("IPAddress") == address}
        if any(isinstance(index, bool) or not isinstance(index, int) or index <= 0 for index in indexes):
            raise ValueError("网卡编号无效")
    except (ValueError, KeyError, TypeError) as error:
        raise RuntimeError(f"媒体直连网卡查询结果无效（绑定地址 {address}）") from error
    if not indexes:
        raise RuntimeError(f"媒体直连绑定地址 {address} 不在本机 IPv4 网卡上，请检查网络或 media-direct.json")
    if len(indexes) != 1:
        raise RuntimeError(f"媒体直连绑定地址 {address} 对应多个网卡，无法确定直连出口")
    return indexes.pop()


def services(*, resolve_direct_interface: bool = True) -> dict[str, ServiceSpec]:
    configured = {
        "source": ServiceSpec("source", ROOT / "integrations" / "douyin-source",
                              [str(VENV_PY), "source_service.py", "--log-file", str(LOGS / "source.log")], None,
                              {"PYTHONIOENCODING": "utf-8"}),
        "host": ServiceSpec("host", ROOT / "agent-host", ["node", "dist/main.js"], "http://127.0.0.1:18090/health"),
        "backend": ServiceSpec("backend", ROOT / "backend", [tool("mvn"), "-q", "spring-boot:run"],
                               "http://127.0.0.1:18080/api/v1/auth/options"),
        "admin": ServiceSpec("admin", ROOT / "frontend", [tool("corepack"), "pnpm", "--filter", "@vimix/admin", "dev"],
                             "http://127.0.0.1:18174/"),
        "renderer": ServiceSpec("renderer", ROOT / "frontend", [tool("corepack"), "pnpm", "--filter", "@vimix/desktop", "dev"],
                                "http://127.0.0.1:18173/"),
        "desktop": ServiceSpec("desktop", ROOT / "frontend", [tool("corepack"), "pnpm", "--filter", "@vimix/desktop", "start"], None),
        "speech": ServiceSpec("speech", ROOT, [str(ROOT / "data" / "runtime" / "speech-venv" /
                                                  ("Scripts/python.exe" if IS_WIN else "bin/python")),
                              "-I", str(ROOT / "integrations" / "speech" / "server.py")],
                              "http://127.0.0.1:18091/health", {"PYTHONIOENCODING": "utf-8"}),
    }
    direct_file = ROOT / "data" / "runtime" / "media-direct.json"
    if direct_file.is_file():
        direct = json.loads(direct_file.read_text(encoding="utf-8"))
        settings = {"VIMIX_MEDIA_DIRECT_BIND": direct["bindAddress"],
                    "VIMIX_MEDIA_DIRECT_HOSTS_FILE": direct["hostsFile"],
                    "VIMIX_MEDIA_DIRECT_DNS": direct["dnsServer"],
                    "VIMIX_MEDIA_DIRECT_TLS_MAX": direct.get("tlsMaxVersion", ""),
                    "VIMIX_MEDIA_RANGE_SCRIPT": str(ROOT / "integrations" / "media" / "direct_download.py"),
                    "VIMIX_MEDIA_DOWNLOAD_CACHE": str(ROOT / "data" / "temporary" / "direct-download"),
                    "VIMIX_PYTHON": str(VENV_PY)}
        interface_index = (windows_media_interface_index(direct["bindAddress"])
                           if IS_WIN and resolve_direct_interface else int(direct.get("interfaceIndex", 0)))
        if interface_index > 0:
            settings["VIMIX_MEDIA_DIRECT_INTERFACE_INDEX"] = str(interface_index)
            settings["VIMIX_MEDIA_NATIVE_SCRIPT"] = str(ROOT / "integrations" / "media" / "direct_request.py")
        for name in ("backend", "host"):
            configured[name].env.update(settings)
    return configured


def pid_file(name: str) -> Path:
    return RUN / f"{name}.pid"


def running_pid(name: str) -> int | None:
    path = pid_file(name)
    if not path.exists():
        return None
    try:
        pid = int(path.read_text(encoding="utf-8").strip())
    except ValueError:
        return None
    if IS_WIN:
        result = subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/NH"], capture_output=True, text=True)
        alive = str(pid) in result.stdout
    else:
        try:
            os.kill(pid, 0)
            alive = True
        except OSError:
            alive = False
    return pid if alive else None


def start(name: str) -> int:
    if running_pid(name):
        address = {"backend": "http://127.0.0.1:18080/api/v1/auth/options", "host": "http://127.0.0.1:18090/health",
                   "admin": "http://127.0.0.1:18174/", "renderer": "http://127.0.0.1:18173/", "speech": "http://127.0.0.1:18091/health"}.get(name)
        if address and not healthy(address):
            print(f"{name} 的进程存在，但健康检查未通过；请检查日志后处理原进程，不会重复启动。")
            return 1
        print(f"{name} 已在运行")
        return 0
    try:
        spec = services(resolve_direct_interface=name in {"host", "backend"})[name]
    except RuntimeError as error:
        print(f"{name} 启动失败：{error}")
        return 1
    LOGS.mkdir(parents=True, exist_ok=True)
    RUN.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy() | spec.env
    flags = (subprocess.CREATE_NEW_PROCESS_GROUP | getattr(subprocess, "CREATE_NO_WINDOW", 0)) if IS_WIN else 0
    try:
        with (LOGS / f"{name}-console.log").open("ab") as log:
            process = subprocess.Popen(spec.command, cwd=spec.cwd, stdout=log, stderr=subprocess.STDOUT, env=env,
                                       creationflags=flags)
    except OSError as error:
        print(f"{name} 启动失败（{type(error).__name__}），请检查运行环境与命令路径")
        return 1
    pid_file(name).write_text(str(process.pid), encoding="utf-8")
    if spec.health_url:
        for _ in range(90):
            if process.poll() is not None:
                pid_file(name).unlink(missing_ok=True)
                print(f"{name} 启动失败，退出码 {process.returncode}，见 {LOGS / (name + '-console.log')}")
                return 1
            if healthy(spec.health_url):
                break
            time.sleep(2)
        else:
            print(f"{name} 健康检查超时，原进程与PID记录保留；请检查 {LOGS / (name + '-console.log')}，不会自动重启或重发任务。")
            return 1
    print(f"{name} 已启动 pid={process.pid}")
    return 0


def stop(name: str) -> int:
    pid = running_pid(name)
    if pid is None:
        pid_file(name).unlink(missing_ok=True)
        print(f"{name} 未运行")
        return 0
    if IS_WIN:
        subprocess.run(["taskkill", "/PID", str(pid), "/T", "/F"], capture_output=True)
    else:
        os.kill(pid, 15)
    pid_file(name).unlink(missing_ok=True)
    print(f"{name} 已停止")
    return 0


def healthy(url: str) -> bool:
    try:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        request = urllib.request.Request(url, headers={"X-Internal-Token": os.environ.get(
            "VIMIX_INTERNAL_TOKEN", "local-internal-token-change-me")})
        with opener.open(request, timeout=3) as response:
            return response.status == 200
    except OSError:
        return False


def run_steps(steps: list[tuple[str, list[str], Path]], *, mysql: bool = False) -> int:
    # Loaded backend classes and host dist files must not change under live jobs.
    protected = set()
    for _, command, cwd in steps:
        if cwd == ROOT / "backend":
            protected.add("backend")
        if cwd == ROOT / "agent-host" and "build" in command:
            protected.add("host")
    addresses = {"backend": "http://127.0.0.1:18080/api/v1/auth/options", "host": "http://127.0.0.1:18090/health"}
    for name in sorted(protected):
        if running_pid(name) or healthy(addresses[name]):
            print(f"{name} 正在运行；本命令会替换其构建文件。请先自行停止该服务，或在隔离输出目录执行检查。不会自动停止服务。")
            return 1
    env = os.environ | {"PYTHONIOENCODING": "utf-8"}
    test_urls = {key: value for key, value in env.items() if key.startswith("VIMIX_") and key.endswith("_TEST_JDBC_URL") and value}
    if mysql:
        if not test_urls or any(not re.match(r"jdbc:mysql://(?:127\.0\.0\.1|localhost):[0-9]+/", value) for value in test_urls.values()):
            print("--mysql 需要显式配置本机 VIMIX_*_TEST_JDBC_URL；仅允许 127.0.0.1 或 localhost，且必须包含端口。")
            return 1
    else:
        for key in test_urls:
            env.pop(key, None)
    for title, command, cwd in steps:
        print(f"== {title}", flush=True)
        try:
            code = subprocess.run(command, cwd=cwd, env=env).returncode
        except OSError as error:
            print(f"{title} 无法启动（{type(error).__name__}），请检查命令路径与运行环境。")
            return 1
        if code != 0:
            print(f"{title} 失败，退出码 {code}")
            return code
    return 0


def run_database(args: list[str]) -> int:
    return subprocess.run([str(VENV_PY), str(ROOT / "database" / "manage_db.py"), *args],
                          env=os.environ.copy() | {"PYTHONIOENCODING": "utf-8"}).returncode


def check_steps(target: str | None) -> list[tuple[str, list[str], Path]]:
    def python_tests(title: str, directory: Path) -> tuple[str, list[str], Path]:
        return (title, [str(VENV_PY), "-m", "unittest", "discover", "-p", "test_*.py"], directory)

    source = [python_tests("抖音源服务与下载回归测试", ROOT / "integrations" / "douyin-source")]
    groups = {
        "repository": [("仓库文档与 SDK 制品校验", [str(VENV_PY), str(ROOT / "scripts/check_repository.py")], ROOT)],
        "source": source,
        "integrations": [*source,
            python_tests("媒体直连回归测试", ROOT / "integrations" / "media"),
            python_tests("本机语音回归测试", ROOT / "integrations" / "speech"),
            python_tests("本机转写回归测试", ROOT / "integrations" / "asr"),
            python_tests("运行脚本回归测试", ROOT / "scripts" / "tests")],
        "backend": [("后端编译与测试", [tool("mvn"), "-q", "test"], ROOT / "backend")],
        "host": [
            ("宿主类型检查", [tool("npm"), "run", "check"], ROOT / "agent-host"),
            ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ("宿主 SDK 接入回归测试", [tool("npm"), "test"], ROOT / "agent-host")],
    }
    for app, title in (("admin", "后台"), ("desktop", "客户端")):
        groups[app] = [
            # Vue 用例会启动 esbuild 子进程；限制并发，避免 Windows 进程启动失败。
            (f"{title}回归测试", ["node", "--test", "--test-concurrency=2"], ROOT / "frontend" / "apps" / app),
            # 两端 build 脚本已包含完整类型检查，避免再执行一遍 vue-tsc/tsc。
            (f"{title}类型检查与构建", [tool("corepack"), "pnpm", "--filter", f"@vimix/{app}", "build"], ROOT / "frontend")]
    groups["frontend"] = [*groups["admin"], *groups["desktop"]]
    if target is not None:
        return groups[target]
    return [step for name in ("repository", "backend", "host", "frontend", "integrations") for step in groups[name]]


def main(argv: list[str]) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    if not argv:
        print(__doc__)
        return 1
    command, rest = argv[0], argv[1:]
    if command in {"--help", "-h", "help"}:
        print(__doc__)
        return 0
    mysql = command == "check" and "--mysql" in rest
    if mysql:
        if rest.count("--mysql") != 1 or [value for value in rest if value != "--mysql"] != ["backend"]:
            print("--mysql 仅支持 check backend --mysql")
            return 1
        rest = ["backend"]
    order = ["source", "host", "backend", "admin", "renderer", "desktop", "speech"]
    valid_targets = {
        "start": all(name in order for name in rest),
        "stop": all(name in order for name in rest),
        "check": not rest or (len(rest) == 1 and rest[0] in
                              {"repository", "source", "integrations", "host", "backend", "frontend", "admin", "desktop"}),
        "build": not rest or rest == ["host"],
        "package": not rest,
        "status": not rest,
    }
    if command in valid_targets and not valid_targets[command]:
        print(f"无效的 {command} 目标：{' '.join(rest)}")
        return 1
    if command == "db":
        return run_database(rest)
    if command == "start":
        targets = rest or ["source", "host", "backend"]
        # A configured local deployment participates in the normal startup. A fresh
        # checkout can still run without downloading multi-gigabyte voice weights.
        if any(name in targets for name in ("backend", "desktop")) and (ROOT / "data" / "models" / "speech" / "Qwen3-TTS-12Hz-1.7B-CustomVoice" / "deployment-manifest.json").is_file():
            targets = [*targets, "speech"]
        if "backend" in targets:
            print("检查数据库升级", flush=True)
            code = run_database(["migrate"])
            if code != 0:
                return code
        if "desktop" in targets and "renderer" not in targets:
            targets = [*targets, "renderer"]  # 未打包的 Electron 加载本机 Vite 渲染层
        for name in order:
            if name in targets:
                code = start(name)
                if code != 0:
                    return code
        return 0
    if command == "stop":
        targets = rest or order
        return max([stop(n) for n in reversed(order) if n in targets] or [0])
    if command == "status":
        for name in order:
            pid = running_pid(name)
            print(f"{name:8} {'运行中 pid=' + str(pid) if pid else '未运行'}")
        return 0
    if command == "check":
        return run_steps(check_steps(rest[0] if rest else None), mysql=mysql)
    if command == "build":
        if rest == ["host"]:
            return run_steps([
                ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ])
        return run_steps([
            ("后端打包", [tool("mvn"), "-q", "-DskipTests", "package"], ROOT / "backend"),
            ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ("前端构建", [tool("corepack"), "pnpm", "-r", "build"], ROOT / "frontend"),
        ])
    if command == "package":
        return run_steps([
            ("后端打包", [tool("mvn"), "-q", "-DskipTests", "package"], ROOT / "backend"),
            ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ("后台构建", [tool("corepack"), "pnpm", "--filter", "@vimix/admin", "build"], ROOT / "frontend"),
            ("客户端安装包", [tool("corepack"), "pnpm", "--filter", "@vimix/desktop", "dist"], ROOT / "frontend"),
        ])
    print(__doc__)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
