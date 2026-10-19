"""P11 真实图片／视频联调：用当前默认的真实文本、图片、视频模型跑一条“用户商品图 → 方案 → 生成 → 合成”的完整链路。

前提：后台已新增并启用真实文本／图片／视频模型（设为默认），密钥写入 data\\secrets\\host.env 与 backend.env，
source/host/backend 已启动，开发账号已有博主（scripts\\local_e2e.py）。

用法：python scripts\\real_media_check.py --image <商品图片.jpg|png> [--shots 3]
输出：docs\\03_验收\\真实模型联调\\media-<日期>.md（只含任务、计费与结果元数据，不含密钥）。
"""

from __future__ import annotations

import argparse
import datetime as dt
import sys
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from demo_content import upload  # noqa: E402
from local_e2e import Api, wait  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "docs" / "03_验收" / "真实模型联调"


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser()
    parser.add_argument("--image", required=True, type=Path)
    parser.add_argument("--shots", type=int, default=3)
    args = parser.parse_args(argv)

    api = Api()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": "demo", "password": "Vimix-Demo-2026"})["token"]
    creators = api.ok("GET", "/creators")
    if not creators:
        raise SystemExit("开发账号还没有博主，请先运行 scripts\\local_e2e.py")
    started = dt.datetime.now().astimezone()
    lines = ["# 真实图片／视频联调", "", f"- 时间：{started.isoformat(timespec='seconds')}"]

    asset = upload(api, "IMAGE", args.image, "联调商品图")
    project = api.ok("POST", "/projects", {"creatorId": creators[0]["id"], "mode": "SAME_STYLE", "title": "真实媒体联调"})["project"]
    pid = project["id"]
    api.ok("POST", f"/projects/{pid}/selections", {"itemType": "ASSET", "itemId": asset["id"], "selected": True})
    print("1) 方案（真实文本模型）")
    api.ok("POST", f"/projects/{pid}/messages", {
        "text": f"用我上传的商品图（素材 {asset['id']}）做一条约 10 秒、{args.shots} 个镜头的种草短视频。"
                "第 1 镜用这张商品图做图生视频（保持瓶身和标签不变）；第 2 镜做图生视频但不绑定素材（先生成关键帧图）；"
                "其余镜头用文生视频。每镜 3—4 秒，每镜都要产出视频。",
        "clientMessageId": uuid.uuid4().hex, "maxPoints": 50})
    messages = wait(lambda: (lambda ms: ms if all(m["status"] != "RUNNING" for m in ms) and any(
        m["role"] == "AGENT" and m["kind"] in ("TEXT", "PLAN") for m in ms) else None)(api.ok("GET", f"/projects/{pid}/messages")),
        timeout=600, interval=3)
    plan = next((m["plan"] for m in messages if m["kind"] == "PLAN"), None)
    if plan is None:
        raise SystemExit("模型没有保存方案：" + next((m["content"] for m in messages if m["role"] == "AGENT"), "")[:200])
    detail = api.ok("GET", f"/plans/{plan['id']}")
    lines.append(f"- 方案 v{plan['versionNo']}「{detail['plan']['title']}」，{plan['shotCount']} 个镜头")
    lines += ["", "| 镜头 | 时长 | 生成方式 | 素材 | 提示词（节选） |", "|---|---|---|---|---|"]
    for shot in detail["shots"]:
        assets = detail.get("shotAssets", {}).get(str(shot["id"]), [])
        lines.append(f"| {shot['shotNo']} | {shot['durationMs'] / 1000:g}s | {shot['generationMethod']} | {assets or '—'} | "
                     f"{shot['prompt'][:60].replace('|', '／')} |")

    quote = api.ok("GET", f"/plans/{plan['id']}/quote")
    lines.append("")
    lines.append("报价：" + "；".join(f"{l['kind']} {l['modelName']} × {l['units']} = {int(l['subtotalMicro']) / 1e6:g} 积分"
                                   for l in quote["lines"]))
    if quote["blockers"]:
        lines.append("阻断项：" + "；".join(quote["blockers"]))
        return finish(lines, 1)
    print("2) 生成（真实图片／视频模型）", [(l["kind"], l["units"]) for l in quote["lines"]])
    task = api.ok("POST", f"/plans/{plan['id']}/confirm", {"idempotencyKey": uuid.uuid4().hex,
                                                            "expectedTotalMicro": int(quote["totalMicro"])})

    def task_view(task_id: int):
        for m in api.ok("GET", f"/projects/{pid}/messages"):
            if m["kind"] == "TASK" and m["task"] and m["task"]["id"] == task_id:
                return m["task"] if m["task"]["status"] not in ("QUEUED", "RUNNING") else None
        return None

    done = wait(lambda: task_view(task["id"]), timeout=1800, interval=10)
    elapsed = (dt.datetime.now().astimezone() - started).total_seconds()
    lines += ["", f"## 生成任务 #{task['id']}：{done['status']}（自开始约 {elapsed / 60:.1f} 分钟）", "",
              "| 步骤 | 类型 | 镜头 | 状态 | 说明 |", "|---|---|---|---|---|"]
    for step in done.get("steps", []):
        lines.append(f"| {step.get('stepNo')} | {step.get('stepType')} | {step.get('shotNo', '')} | {step.get('status')} | "
                     f"{(step.get('errorMessage') or '').replace('|', '／')[:120]} |")
    videos = [c for c in done["candidates"] if c["kind"] == "VIDEO"]
    lines.append(f"\n候选 {len(done['candidates'])} 个（视频 {len(videos)}）。")
    if not videos:
        return finish(lines, 1)

    print("3) 合成")
    for c in videos:
        api.ok("POST", f"/candidates/{c['id']}/select", {"selected": True})
    compose = api.ok("POST", f"/projects/{pid}/compose", {"idempotencyKey": uuid.uuid4().hex})
    composed = wait(lambda: task_view(compose["id"]), timeout=600, interval=3)
    lines.append(f"\n## 合成任务 #{compose['id']}：{composed['status']}")
    if composed["candidates"]:
        work = api.ok("POST", f"/candidates/{composed['candidates'][0]['id']}/save")
        lines.append(f"已保存为作品 #{work['id']}。")
    return finish(lines, 0 if done["status"] == "SUCCEEDED" and composed["status"] == "SUCCEEDED" else 1)


def finish(lines: list[str], code: int) -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    report = OUT / f"media-{dt.date.today().isoformat()}.md"
    report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    print(f"报告：{report}")
    return code


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
