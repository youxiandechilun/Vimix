"""元素画布真实联调：对一条已分析（含元素拆解）的参考视频，在画布上按类型设置替换，再走“生成复刻方案 → 生成 → 合成”。

按元素类型取第一个元素设置：人物 → 人物资料，商品 → 商品资料，场景 → 文字，剧情 → 文字，音乐 → 上传的音频。
前提同 real_media_check.py（真实模型已启用为默认、服务已启动）。会产生中转站费用（镜头数 × 视频＋必要的图片）。

用法：python scripts\\real_canvas_check.py --run --reference 20 --person-profile 2 --product-profile 3 --music bgm.m4a
输出：docs\\03_验收\\真实模型联调\\canvas-<日期>.md 与同名 -frames.jpg（成片抽帧）。
"""

from __future__ import annotations

import argparse
import datetime as dt
import os
import shutil
import subprocess
import sys
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from demo_content import upload  # noqa: E402
from local_e2e import Api, wait  # noqa: E402
from acceptance_support import add_run_flag, require_run, development_credentials

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "docs" / "03_验收" / "真实模型联调"


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__)
    add_run_flag(p)
    p.add_argument("--reference", type=int, required=True)
    p.add_argument("--person-profile", type=int)
    p.add_argument("--product-profile", type=int)
    p.add_argument("--music", type=Path)
    p.add_argument("--scene-text", default="明亮的浴室洗手台前，白色大理石台面，暖色镜前灯，干净整洁")
    p.add_argument("--plot-text", default="她洗完手觉得手很干，拿起护手霜挤一点涂开，看着镜头露出满意的笑")
    args = p.parse_args(argv)
    require_run(p, args)

    api = Api()
    username, password = development_credentials()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    pid = api.ok("POST", f"/references/{args.reference}/canvas")["projectId"]
    canvas = api.ok("GET", f"/projects/{pid}/canvas")
    if not canvas["elements"]:
        raise SystemExit("该参考视频的最新分析没有元素拆解，请先重新分析")
    first = {}
    for v in canvas["elements"]:
        first.setdefault(v["element"]["type"], v["element"])
    lines = ["# 元素画布真实联调", "", f"- 时间：{dt.datetime.now().astimezone().isoformat(timespec='seconds')}",
             f"- 参考视频 #{args.reference}，分析 v{canvas['analysis']['versionNo']}，项目 #{pid}，元素 {len(canvas['elements'])} 个", "",
             "## 画布替换", "", "| 元素 | 类型 | 原内容（节选） | 替换为 |", "|---|---|---|---|"]

    def bind(kind: str, body: dict, label: str) -> None:
        e = first.get(kind)
        if not e:
            return
        api.ok("PUT", f"/projects/{pid}/canvas/elements/{e['id']}", body)
        lines.append(f"| {e['id']} {e['name']} | {kind} | {e['description'][:40]} | {label} |")

    if args.person_profile:
        bind("CHARACTER", {"action": "REPLACE", "profileId": args.person_profile}, f"人物资料 #{args.person_profile}")
    if args.product_profile:
        bind("PRODUCT", {"action": "REPLACE", "profileId": args.product_profile}, f"商品资料 #{args.product_profile}")
    bind("SCENE", {"action": "REPLACE", "text": args.scene_text}, f"文字：{args.scene_text}")
    bind("PLOT", {"action": "REPLACE", "text": args.plot_text}, f"文字：{args.plot_text}")
    if args.music and "MUSIC" in first:
        audio = upload(api, "AUDIO", args.music, "联调背景音乐")
        bind("MUSIC", {"action": "REPLACE", "assetId": audio["id"]}, f"音频素材 #{audio['id']}")

    print("1) 方案（真实文本模型，按画布）")
    before = {m["id"] for m in api.ok("GET", f"/projects/{pid}/messages")}
    changed = "、".join(f"{v['element']['id']}{v['element']['name']}" for v in api.ok("GET", f"/projects/{pid}/canvas")["elements"]
                       if v["action"] != "KEEP")
    api.ok("POST", f"/projects/{pid}/messages", {
        "text": f"按元素画布生成复刻方案：沿用参考视频的镜头节奏，按画布替换 {changed}，其余元素保留。",
        "clientMessageId": uuid.uuid4().hex, "maxPoints": 30})
    msgs = wait(lambda: (lambda ms: ms if all(m["status"] != "RUNNING" for m in ms) and any(
        m["id"] not in before and m["role"] == "AGENT" and m["kind"] in ("TEXT", "PLAN") for m in ms) else None)(
        api.ok("GET", f"/projects/{pid}/messages")), timeout=900, interval=4)
    plan = next((m["plan"] for m in reversed(msgs) if m["kind"] == "PLAN" and m["id"] not in before), None)
    if plan is None:
        lines.append("\n模型没有保存方案：" + next((m["content"] for m in reversed(msgs) if m["role"] == "AGENT"), "")[:300])
        return finish(lines, None, 1)
    detail = api.ok("GET", f"/plans/{plan['id']}")
    lines += ["", f"## 方案 v{plan['versionNo']}「{detail['plan']['title']}」", "", f"替换说明：{detail['plan'].get('changeNotes') or '—'}", "",
              f"声音安排：{detail['plan'].get('voicePlan') or '—'}", "",
              "| 镜头 | 时长 | 方式 | 绑定素材 | 字幕 | 提示词（节选） |", "|---|---|---|---|---|---|"]
    for s in detail["shots"]:
        lines.append(f"| {s['shotNo']} | {s['durationMs'] / 1000:g}s | {s['generationMethod']} | "
                     f"{detail.get('shotAssets', {}).get(str(s['id']), []) or '—'} | {(s.get('subtitle') or '').replace('|', '／')[:30]} | "
                     f"{s['prompt'][:70].replace('|', '／')} |")
    quote = api.ok("GET", f"/plans/{plan['id']}/quote")
    lines.append("\n报价：" + "；".join(f"{l['kind']} × {l['units']} = {int(l['subtotalMicro']) / 1e6:g} 积分" for l in quote["lines"]))
    if quote["blockers"]:
        lines.append("阻断项：" + "；".join(quote["blockers"]))
        return finish(lines, None, 1)

    print("2) 生成（真实图片／视频模型）", [(l["kind"], l["units"]) for l in quote["lines"]])
    task = api.ok("POST", f"/plans/{plan['id']}/confirm", {"idempotencyKey": uuid.uuid4().hex, "expectedTotalMicro": int(quote["totalMicro"])})

    def task_view(task_id: int):
        for m in api.ok("GET", f"/projects/{pid}/messages"):
            if m["kind"] == "TASK" and m["task"] and m["task"]["id"] == task_id:
                return m["task"] if m["task"]["status"] not in ("QUEUED", "RUNNING") else None
        return None

    done = wait(lambda: task_view(task["id"]), timeout=2400, interval=10)
    lines += ["", f"## 生成任务 #{task['id']}：{done['status']}", ""]
    lines += [f"- 步骤 {s['stepNo']} {s['stepType']} 镜头 {s.get('shotNo')}：{s['status']} {s.get('errorMessage') or ''}" for s in done.get("steps", [])]
    videos = [c for c in done["candidates"] if c["kind"] == "VIDEO"]
    if len({c["shotNo"] for c in videos}) < len(detail["shots"]):
        return finish(lines, None, 1)

    print("3) 合成（原声＋画布音乐＋字幕）")
    for c in videos:
        api.ok("POST", f"/candidates/{c['id']}/select", {"selected": True})
    compose = api.ok("POST", f"/projects/{pid}/compose", {"idempotencyKey": uuid.uuid4().hex})
    composed = wait(lambda: task_view(compose["id"]), timeout=900, interval=3)
    lines.append(f"\n## 合成任务 #{compose['id']}：{composed['status']}")
    if composed["status"] != "SUCCEEDED" or not composed["candidates"]:
        return finish(lines, None, 1)
    work = api.ok("POST", f"/candidates/{composed['candidates'][0]['id']}/save")
    lines.append(f"已保存为作品 #{work['id']}。")
    return finish(lines, composed["candidates"][0]["url"], 0)


def finish(lines: list[str], video_url: str | None, code: int) -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    stem = f"canvas-{dt.date.today().isoformat()}"
    if video_url:
        ffmpeg, ffprobe = shutil.which("ffmpeg") or "ffmpeg", shutil.which("ffprobe") or "ffprobe"
        # 成片地址是本机后端的签名链接：去掉代理变量，避免 FFmpeg 经代理访问 127.0.0.1
        env = {k: v for k, v in os.environ.items() if k.lower() not in ("http_proxy", "https_proxy", "all_proxy")}
        probe = subprocess.run([ffprobe, "-v", "error", "-show_entries", "stream=codec_type:format=duration", "-of", "csv=p=0", video_url],
                               capture_output=True, text=True, env=env).stdout.split()
        lines.append(f"成片轨道与时长：{' / '.join(probe)}")
        subprocess.run([ffmpeg, "-y", "-loglevel", "error", "-i", video_url, "-vf", "fps=1,scale=240:-2,tile=8x1",
                        "-frames:v", "1", str(OUT / f"{stem}-frames.jpg")], check=False, env=env)
        lines.append(f"\n![成片抽帧]({stem}-frames.jpg)")
    report = OUT / f"{stem}.md"
    report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    print(f"报告：{report}")
    return code


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
