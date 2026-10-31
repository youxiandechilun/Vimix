"""Shared local acceptance options; importing this module never logs in or sends requests."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]


def development_credentials(*, admin: bool = False) -> tuple[str, str]:
    prefix = "VIMIX_ADMIN" if admin else "VIMIX_STUDIO_TEST"
    username, password = os.getenv(prefix + "_USERNAME"), os.getenv(prefix + "_PASSWORD")
    if bool(username) != bool(password):
        raise ValueError(f"请同时设置 {prefix}_USERNAME 和 {prefix}_PASSWORD")
    if username and password:
        return username, password
    seed = (ROOT / "database/seed/002_development_seed.sql").read_text(encoding="utf-8")
    label = "管理员" if admin else "用户"
    match = re.search(label + r"\s+([^\s/]+)\s*/\s*([^\s。；;,，]+)", seed)
    if not match:
        raise ValueError(f"无法读取本机开发账号；请设置 {prefix}_USERNAME/PASSWORD")
    return match.groups()


def add_run_flag(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--run", action="store_true", help="显式执行本机验收写入；可能创建任务、产生模型费用或改变本机配置")


def require_run(parser: argparse.ArgumentParser, args: argparse.Namespace) -> None:
    if not args.run:
        parser.error("请先阅读 scripts/README.md；实际执行必须显式指定 --run")


def require_dev_preferences(api, kinds: tuple[str, ...]) -> dict[str, int]:
    """Validate existing preferences without selecting or changing a user's models."""
    preferences = {item["kind"]: item for item in api.ok("GET", "/models/preferences")}
    selected = {}
    for kind in kinds:
        effective = preferences.get(kind, {}).get("effective") or {}
        if effective.get("isDev") is not True:
            raise SystemExit(f"{kind} 当前不是明确的开发模拟模型；本脚本不会改选模型或调用真实供应商")
        selected[kind] = effective["id"]
    return selected


def require_dev_quote(quote: dict) -> None:
    if not quote.get("lines") or not all(line.get("isDev") is True for line in quote["lines"]) \
            or quote.get("review") and quote["review"].get("isDev") is not True:
        raise SystemExit("报价包含真实或未明确标记的模型，未提交生成")
