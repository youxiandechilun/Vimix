"""P09 客户端 UI 截图：按 28 张设计图逐一打开对应界面，在 1586×992 基准窗口截图。

依赖：source/host/backend/renderer 已启动（python scripts\\manage.py start source host backend renderer），
开发账号已有演示内容（scripts\\local_e2e.py 与 scripts\\demo_content.py）。
输出：docs\\03_验收\\客户端UI对照\\实际\\UI-xx.png
用法：python scripts\\capture_ui.py --run [--generate-dev] [UI-04 UI-05 ...]
"""

from __future__ import annotations

import json
import argparse
import os
import subprocess
import sys
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from local_e2e import Api  # noqa: E402
from acceptance_support import add_run_flag, require_run, development_credentials, require_dev_preferences, require_dev_quote

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "docs" / "03_验收" / "客户端UI对照" / "实际"
DESKTOP = ROOT / "frontend" / "apps" / "desktop"

# 在页面内取得 Pinia store（仅截图模式使用，用于打开需要业务前置条件的弹窗）
STORE = "const pinia = document.querySelector('#app').__vue_app__.config.globalProperties.$pinia;"


def click(text: str) -> str:
    return ("{ const el = [...document.querySelectorAll('button, a')].find((b) => (b.getAttribute('aria-label') || b.textContent || '')"
            f".includes({json.dumps(text)})); if (el) el.click(); }}")


def discover(api: Api) -> dict[str, int | None]:
    projects = api.ok("GET", "/projects")
    same = next((p for p in projects if p["mode"] == "SAME_STYLE"), None)
    ref_project = next((p for p in projects if p["mode"] == "REFERENCE"), None)
    creators = api.ok("GET", "/creators")
    creator_id = creators[0]["id"] if creators else None
    analyzed = api.ok("GET", f"/references?creatorId={creator_id}&analysisStatus=DONE&page=1&pageSize=1")["list"] if creator_id else []
    reference_id = analyzed[0]["id"] if analyzed else None
    rules = api.ok("GET", "/rules")
    assets = api.ok("GET", "/assets?type=IMAGE&page=1&pageSize=1")["list"]
    profiles = api.ok("GET", "/assets/profiles?type=PRODUCT")
    works = api.ok("GET", "/works?page=1&pageSize=1&type=VIDEO")["list"]
    return {
        "project": same["id"] if same else None,
        "refProject": ref_project["id"] if ref_project else None,
        "creator": creator_id,
        "reference": reference_id,
        "rule": rules[0]["rule"]["id"] if rules else None,
        "asset": assets[0]["id"] if assets else None,
        "profile": profiles[0]["profile"]["id"] if profiles else None,
        "work": works[0]["id"] if works else None,
    }


def start_live_generation(api: Api, project_id: int) -> None:
    """UI-07 需要进行中的任务：把当前方案另存为新版本并确认生成（开发模拟模型，需后端设置 VIMIX_DEV_MEDIA_DELAY）。"""
    require_dev_preferences(api, ("IMAGE", "VIDEO"))
    latest = api.ok("GET", f"/projects/{project_id}")["latestPlan"]
    detail = api.ok("GET", f"/plans/{latest['id']}")
    plan = detail["plan"]
    shots = [{"durationMs": x["durationMs"], "visual": x["visual"], "copyText": x["copyText"] or "", "subtitle": x["subtitle"] or "",
              "audioNote": x["audioNote"] or "", "generationMethod": x["generationMethod"], "prompt": x["prompt"],
              "sourceRange": x["sourceRange"], "assetIds": detail["shotAssets"].get(str(x["id"]), [])} for x in detail["shots"]]
    draft = api.ok("PUT", f"/plans/{plan['id']}", {"title": plan["title"], "topic": plan["topic"], "scriptText": plan["scriptText"],
                                                  "voicePlan": plan["voicePlan"], "subtitlePlan": plan["subtitlePlan"],
                                                  "keepNotes": plan["keepNotes"], "changeNotes": plan["changeNotes"], "shots": shots})
    quote = api.ok("GET", f"/plans/{draft['plan']['id']}/quote")
    require_dev_quote(quote)
    api.ok("POST", f"/plans/{draft['plan']['id']}/confirm", {"idempotencyKey": uuid.uuid4().hex, "expectedTotalMicro": int(quote["totalMicro"])})


def plan_items(ids: dict[str, int | None]) -> list[dict]:
    p, rp = ids["project"], ids["refProject"]
    shortfall = (STORE + " const ui = pinia._s.get('ui'); ui.shortfall = { requiredMicro: '12500000', availableMicro: '3200000',"
                 " shortfallMicro: '9300000', returnTo: location.hash, retry: null };")
    items = [
        # UI-07 放在最前：启动截图前刚确认的生成任务仍在进行中
        {"id": "UI-07", "route": f"/workbench/{p}", "waitMs": 9000},
        {"id": "UI-03", "route": f"/workbench/new?creator={ids['creator']}"},
        {"id": "UI-04", "route": f"/workbench/{p}", "waitMs": 2500},
        {"id": "UI-05", "route": f"/workbench/{rp}", "waitMs": 2500},
        {"id": "UI-06", "route": f"/workbench/{p}/plan", "waitMs": 2500},
        {"id": "UI-08", "route": f"/workbench/{p}", "waitMs": 2500,
         "script": "const c = [...document.querySelectorAll('.tile')].pop(); if (c) c.scrollIntoView({ block: 'center' });"},
        {"id": "UI-09", "route": "/creators?add=1"},
        {"id": "UI-10", "route": f"/creators/{ids['creator']}", "waitMs": 2500},
        {"id": "UI-11", "route": "/references", "waitMs": 2500},
        {"id": "UI-12", "route": f"/references/{ids['reference']}", "waitMs": 3000},
        {"id": "UI-13", "route": f"/references/{ids['reference']}/analysis", "waitMs": 2500},
        {"id": "UI-14", "route": f"/rules/{ids['rule']}" if ids["rule"] else "/rules", "waitMs": 2500},
        {"id": "UI-15", "route": "/assets?type=IMAGE", "waitMs": 2500,
         "script": "document.querySelector('.ck')?.click(); document.querySelectorAll('.ck')[1]?.click();"},
        {"id": "UI-16", "route": f"/assets/{ids['asset']}", "waitMs": 2500},
        {"id": "UI-17", "route": f"/assets/profiles/{ids['profile']}?type=PRODUCT", "waitMs": 2500},
        {"id": "UI-18", "route": "/works?type=VIDEO", "waitMs": 2500},
        {"id": "UI-19", "route": f"/works/{ids['work']}", "waitMs": 2500},
        {"id": "UI-20", "route": "/settings/account"},
        {"id": "UI-21", "route": "/settings/general"},
        {"id": "UI-22", "route": "/settings/security"},
        {"id": "UI-23", "route": "/settings/models", "script": "document.querySelectorAll('.sel')[1]?.click();"},
        {"id": "UI-24", "route": "/settings/membership", "waitMs": 2500},
        {"id": "UI-25", "route": f"/workbench/{p}", "waitMs": 2500, "script": "document.querySelector('.mc .trigger')?.click();"},
        {"id": "UI-26", "route": f"/workbench/{p}", "waitMs": 2500, "script": click("更多操作") + " await new Promise((r) => setTimeout(r, 200)); " + click("重复任务配置")},
        {"id": "UI-27", "route": f"/workbench/{p}", "waitMs": 2500, "script": shortfall},
        {"id": "UI-28", "route": "/works/recovery", "waitMs": 2500},
        {"id": "UI-01", "route": "/login", "loggedOut": True},
        {"id": "UI-02", "route": "/register", "loggedOut": True},
        {"id": "UI-02b", "route": "/recover", "loggedOut": True},
    ]
    return items


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    parser.add_argument("--generate-dev", action="store_true", help="为UI-07显式提交已核验的开发模拟生成；默认不创建任何生成任务")
    parser.add_argument("pages", nargs="*", help="可选UI编号，例如UI-04 UI-05；省略则按既有数据截图全部页面")
    args = parser.parse_args(argv)
    require_run(parser, args)
    api = Api()
    username, password = development_credentials()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    ids = discover(api)
    print("界面数据：", ids)
    items = plan_items(ids)
    if args.pages:
        items = [i for i in items if i["id"] in args.pages]
        if not items:
            parser.error("没有匹配的UI编号")
    if args.generate_dev and any(i["id"] == "UI-07" for i in items) and ids["project"]:
        start_live_generation(api, int(ids["project"]))
    OUT.mkdir(parents=True, exist_ok=True)
    plan_file = ROOT / "data" / "temporary" / ("capture-plan-" + uuid.uuid4().hex + ".json")
    plan_file.parent.mkdir(parents=True, exist_ok=True)
    plan_file.write_text(json.dumps({"token": api.token, "outDir": str(OUT), "items": items}, ensure_ascii=False), encoding="utf-8")
    electron = DESKTOP / "node_modules" / ".bin" / ("electron.cmd" if os.name == "nt" else "electron")
    env = os.environ.copy() | {"VIMIX_CAPTURE_PLAN": str(plan_file)}
    try:
        subprocess.run(["corepack.cmd" if os.name == "nt" else "corepack", "pnpm", "run", "build:electron"], cwd=DESKTOP, check=True)
        subprocess.run([str(electron), "."], cwd=DESKTOP, env=env, check=True, timeout=600)
    finally:
        plan_file.unlink(missing_ok=True)
    print(f"已输出 {len(items)} 张截图到 {OUT}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
