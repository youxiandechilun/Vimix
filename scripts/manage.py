"""Vimix 统一运行入口：数据库、各服务启停、检查与构建。

用法：python scripts\\manage.py <命令> [参数]
  db migrate|reset|status [--with-dev-seed]   数据库维护（reset 仅 local）
  start [服务...] / stop [服务...] / status    服务：source host backend admin renderer desktop speech
  check                                       后端编译测试、前端类型检查与构建、宿主类型检查
  check backend                               后端编译与回归测试
  check host                                  宿主类型检查、编译与 SDK 接入回归测试
  check source                                抖音源服务与媒体下载回归测试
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
import subprocess
import sys
import time
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LOGS = ROOT / "logs"
RUN = ROOT / "data" / "run"
VENV_PY = ROOT / ".venv" / "Scripts" / "python.exe"
IS_WIN = os.name == "nt"


@dataclass(frozen=True)
class ServiceSpec:
    name: str
    cwd: Path
    command: list[str]
    health_url: str | None
    env: dict[str, str] = field(default_factory=dict)


def tool(name: str) -> str:
    return f"{name}.cmd" if IS_WIN else name


def services() -> dict[str, ServiceSpec]:
    configured = {
        "source": ServiceSpec("source", ROOT / "integrations" / "douyin-source",
                              [str(VENV_PY), "source_service.py", "--log-file", str(LOGS / "source.log")], None,
                              {"PYTHONIOENCODING": "utf-8"}),
        "host": ServiceSpec("host", ROOT / "agent-host", ["node", "dist/main.js"], "http://127.0.0.1:18090/health"),
        "backend": ServiceSpec("backend", ROOT / "backend", [tool("mvn"), "-q", "spring-boot:run"],
                               "http://127.0.0.1:18080/api/v1/auth/options"),
        "admin": ServiceSpec("admin", ROOT / "frontend", [tool("pnpm"), "--filter", "@vimix/admin", "dev"],
                             "http://127.0.0.1:18174/"),
        "renderer": ServiceSpec("renderer", ROOT / "frontend", [tool("pnpm"), "--filter", "@vimix/desktop", "dev"],
                                "http://127.0.0.1:18173/"),
        "desktop": ServiceSpec("desktop", ROOT / "frontend", [tool("pnpm"), "--filter", "@vimix/desktop", "start"], None),
        "speech": ServiceSpec("speech", ROOT, [str(ROOT / "data" / "runtime" / "speech-venv" / "Scripts" / "python.exe"),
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
        if int(direct.get("interfaceIndex", 0)) > 0:
            settings["VIMIX_MEDIA_DIRECT_INTERFACE_INDEX"] = str(direct["interfaceIndex"])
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
    spec = services()[name]
    if running_pid(name):
        print(f"{name} 已在运行")
        return 0
    LOGS.mkdir(parents=True, exist_ok=True)
    RUN.mkdir(parents=True, exist_ok=True)
    log = (LOGS / f"{name}-console.log").open("ab")
    env = os.environ.copy() | spec.env
    flags = subprocess.CREATE_NEW_PROCESS_GROUP if IS_WIN else 0
    process = subprocess.Popen(spec.command, cwd=spec.cwd, stdout=log, stderr=subprocess.STDOUT, env=env,
                               creationflags=flags)
    pid_file(name).write_text(str(process.pid), encoding="utf-8")
    if spec.health_url:
        for _ in range(90):
            if process.poll() is not None:
                print(f"{name} 启动失败，退出码 {process.returncode}，见 {LOGS / (name + '-console.log')}")
                return 1
            if healthy(spec.health_url):
                break
            time.sleep(2)
        else:
            print(f"{name} 健康检查超时，见 {LOGS / (name + '-console.log')}")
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


def run_steps(steps: list[tuple[str, list[str], Path]]) -> int:
    for title, command, cwd in steps:
        print(f"== {title}")
        code = subprocess.run(command, cwd=cwd).returncode
        if code != 0:
            print(f"{title} 失败，退出码 {code}")
            return code
    return 0


def run_database(args: list[str]) -> int:
    return subprocess.run([str(VENV_PY), str(ROOT / "database" / "manage_db.py"), *args],
                          env=os.environ.copy() | {"PYTHONIOENCODING": "utf-8"}).returncode


def main(argv: list[str]) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    if not argv:
        print(__doc__)
        return 1
    command, rest = argv[0], argv[1:]
    order = ["source", "host", "backend", "admin", "renderer", "desktop", "speech"]
    if command == "db":
        return run_database(rest)
    if command == "start":
        targets = rest or ["source", "host", "backend"]
        # A configured local deployment participates in the normal startup. A fresh
        # checkout can still run without downloading multi-gigabyte voice weights.
        if not rest and (ROOT / "data" / "models" / "speech" / "Qwen3-TTS-12Hz-1.7B-CustomVoice" / "deployment-manifest.json").is_file():
            targets = [*targets, "speech"]
        if "backend" in targets:
            print("检查数据库升级", flush=True)
            code = run_database(["migrate"])
            if code != 0:
                return code
        if "desktop" in targets and "renderer" not in targets:
            targets = [*targets, "renderer"]  # 未打包的 Electron 加载本机 Vite 渲染层
        return max([start(n) for n in order if n in targets] or [0])
    if command == "stop":
        targets = rest or order
        return max([stop(n) for n in reversed(order) if n in targets] or [0])
    if command == "status":
        for name in order:
            pid = running_pid(name)
            print(f"{name:8} {'运行中 pid=' + str(pid) if pid else '未运行'}")
        return 0
    if command == "check":
        if rest == ["source"]:
            return run_steps([
                ("抖音源服务与下载回归测试", [str(VENV_PY), "-m", "unittest", "discover", "-p", "test_*.py"],
                 ROOT / "integrations" / "douyin-source"),
            ])
        if rest == ["host"]:
            return run_steps([
                ("宿主类型检查", [tool("npm"), "run", "check"], ROOT / "agent-host"),
                ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
                ("宿主 SDK 接入回归测试", [tool("npm"), "test"], ROOT / "agent-host"),
            ])
        if rest == ["backend"]:
            return run_steps([
                ("后端编译与测试", [tool("mvn"), "-q", "test"], ROOT / "backend"),
            ])
        if rest == ["frontend"]:
            return run_steps([
                ("后台回归测试", ["node", "--test", "--test-concurrency=2"], ROOT / "frontend" / "apps" / "admin"),
                ("客户端回归测试", ["node", "--test", "--test-concurrency=2"], ROOT / "frontend" / "apps" / "desktop"),
                ("前端类型检查", [tool("pnpm"), "-r", "typecheck"], ROOT / "frontend"),
                ("前端构建", [tool("pnpm"), "-r", "build"], ROOT / "frontend"),
            ])
        if rest == ["admin"]:
            return run_steps([
                ("后台回归测试", ["node", "--test", "--test-concurrency=2"], ROOT / "frontend" / "apps" / "admin"),
                ("后台类型检查", [tool("pnpm"), "--filter", "@vimix/admin", "typecheck"], ROOT / "frontend"),
                ("后台构建", [tool("pnpm"), "--filter", "@vimix/admin", "build"], ROOT / "frontend"),
            ])
        if rest == ["desktop"]:
            return run_steps([
                # Vue组件用例会各启一个esbuild进程，限制并发以避免Windows原生子进程启动失败。
                ("客户端回归测试", ["node", "--test", "--test-concurrency=2"], ROOT / "frontend" / "apps" / "desktop"),
                ("客户端类型检查", [tool("pnpm"), "--filter", "@vimix/desktop", "typecheck"], ROOT / "frontend"),
                ("客户端构建", [tool("pnpm"), "--filter", "@vimix/desktop", "build"], ROOT / "frontend"),
            ])
        return run_steps([
            ("后端编译与测试", [tool("mvn"), "-q", "test"], ROOT / "backend"),
            ("宿主类型检查", [tool("npm"), "run", "check"], ROOT / "agent-host"),
            ("前端类型检查", [tool("pnpm"), "-r", "typecheck"], ROOT / "frontend"),
            ("前端构建", [tool("pnpm"), "-r", "build"], ROOT / "frontend"),
        ])
    if command == "build":
        if rest == ["host"]:
            return run_steps([
                ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ])
        return run_steps([
            ("后端打包", [tool("mvn"), "-q", "-DskipTests", "package"], ROOT / "backend"),
            ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ("前端构建", [tool("pnpm"), "-r", "build"], ROOT / "frontend"),
        ])
    if command == "package":
        return run_steps([
            ("后端打包", [tool("mvn"), "-q", "-DskipTests", "package"], ROOT / "backend"),
            ("宿主构建", [tool("npm"), "run", "build"], ROOT / "agent-host"),
            ("后台构建", [tool("pnpm"), "--filter", "@vimix/admin", "build"], ROOT / "frontend"),
            ("客户端安装包", [tool("pnpm"), "--filter", "@vimix/desktop", "dist"], ROOT / "frontend"),
        ])
    print(__doc__)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
