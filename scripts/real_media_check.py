"""P11 真实图片／视频联调：用当前默认的真实文本、图片、视频模型跑一条“用户商品图 → 方案 → 生成 → 合成”的完整链路。

前提：后台已新增并启用真实文本／图片／视频模型（设为默认），密钥写入 data\\secrets\\host.env 与 backend.env，
source/host/backend 已启动，开发账号已有博主（scripts\\local_e2e.py）。

商品图建成一份商品资料并选入项目，要求每个镜头都出现该商品：验证“资料图 → 图像编辑出本镜首帧 → 图生视频（资料图作参考图）”
后各镜商品外观一致。生成后对每镜抽帧（开头／中间／结尾），与商品图、编辑首帧拼成对比图。

用法：python scripts\\real_media_check.py --run --image <商品图片.jpg|png> [--shots 3]
输出：docs\\03_验收\\真实模型联调\\media-<日期>[-n].md 与同名 -frames.jpg（只含任务、计费与结果元数据，不含密钥）。
"""

from __future__ import annotations

import argparse
import datetime as dt
import shutil
import subprocess
import sys
import tempfile
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from demo_content import upload  # noqa: E402
from local_e2e import OPENER, Api, wait  # noqa: E402
from acceptance_support import add_run_flag, require_run, development_credentials

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "docs" / "03_验收" / "真实模型联调"


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    parser.add_argument("--image", required=True, type=Path)
    parser.add_argument("--shots", type=int, default=3)
    args = parser.parse_args(argv)
    require_run(parser, args)
    if not args.image.is_file() or not 1 <= args.shots <= 20:
        parser.error("--image 必须是现有文件，--shots 必须在 1—20 之间")

    api = Api()
    username, password = development_credentials()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    creators = api.ok("GET", "/creators")
    if not creators:
        raise SystemExit("开发账号还没有博主，请先运行 scripts\\local_e2e.py")
    started = dt.datetime.now().astimezone()
    lines = ["# 真实图片／视频联调", "", f"- 时间：{started.isoformat(timespec='seconds')}"]

    asset = upload(api, "IMAGE", args.image, "联调商品图")
    profile = api.ok("POST", "/assets/profiles", {"profileType": "PRODUCT", "name": "联调护手霜", "description": "绿色透明圆肩泵头瓶",
                                           "factsText": "绿色透明圆肩瓶身、黑色泵头、米白色标签（HAND CREAM），200 ml。",
                                           "items": [{"assetId": asset["id"], "angleLabel": "正面"}]})["profile"]
    project = api.ok("POST", "/projects", {"creatorId": creators[0]["id"], "mode": "SAME_STYLE", "title": "真实媒体联调"})["project"]
    pid = project["id"]
    api.ok("POST", f"/projects/{pid}/selections", {"itemType": "PROFILE", "itemId": profile["id"], "selected": True})
    lines.append(f"- 商品资料 #{profile['id']}（素材 {asset['id']}），项目 #{pid}")
    print("1) 方案（真实文本模型）")
    api.ok("POST", f"/projects/{pid}/messages", {
        "text": f"用我的商品资料（#{profile['id']}，商品图素材 {asset['id']}）做一条约 10 秒、{args.shots} 个镜头的种草短视频。"
                "每个镜头都要出现这款商品，但场景和动作各不相同（例如浴室台面、手拿起按压、床头柜）；"
                "商品外观必须和商品图完全一致。每镜 3—4 秒，每镜都要产出视频。",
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
    lines += ["", "生成单位：", "", "| 步骤 | 类型 | 镜头 | 输入 | 参考图 |", "|---|---|---|---|---|"]
    for u in quote["units"]:
        source = "本镜编辑首帧" if u["fromPreviousImage"] else (f"素材 {u['inputAssetId']}" if u["inputAssetId"] else "—")
        lines.append(f"| {u['stepNo']} | {u['stepType']} | {u['shotNo']} | {source} | {u.get('referenceAssetIds') or '—'} |")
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

    strip = report_path().with_name(report_path().stem + "-frames.jpg")
    try:
        made = frame_strip(args.image, done["candidates"], strip)
    except Exception as error:  # 抽帧失败不影响联调结论的记录
        print("抽帧对比失败：", error)
        made = False
    if made:
        lines.append(f"\n逐镜对比（每行：商品图｜编辑首帧｜开头｜中间｜结尾）：![frames]({strip.name})")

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


_REPORT: list[Path] = []


def report_path() -> Path:
    """当天已有报告时追加序号，不覆盖之前的联调记录。"""
    if not _REPORT:
        stem, n = f"media-{dt.date.today().isoformat()}", 1
        path = OUT / f"{stem}.md"
        while path.exists():
            n += 1
            path = OUT / f"{stem}-{n}.md"
        _REPORT.append(path)
    return _REPORT[0]


TILE_W, TILE_H = 270, 480


def frame_strip(product: Path, candidates: list[dict], out: Path) -> bool:
    """每镜一行：商品图、编辑首帧（无则留黑）、视频开头／中间／结尾帧，拼成一张对比图。"""
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        return False
    by_shot: dict[int, dict[str, dict]] = {}
    for c in candidates:
        if c.get("shotNo") and c.get("url"):
            by_shot.setdefault(c["shotNo"], {})[c["kind"]] = c
    fit = f"scale={TILE_W}:{TILE_H}:force_original_aspect_ratio=decrease,pad={TILE_W}:{TILE_H}:(ow-iw)/2:(oh-ih)/2"
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        tiles: list[Path] = []

        def tile(src: Path | None, at: float | None = None) -> None:
            dst = work / f"t{len(tiles)}.jpg"
            if src is None:
                cmd = [ffmpeg, "-y", "-loglevel", "error", "-f", "lavfi", "-i", f"color=c=black:s={TILE_W}x{TILE_H}"]
            else:
                cmd = [ffmpeg, "-y", "-loglevel", "error"] + (["-ss", f"{at:.2f}"] if at is not None else []) + ["-i", str(src)]
            subprocess.run(cmd + ["-frames:v", "1", "-vf", fit, str(dst)], check=True)
            tiles.append(dst)

        rows = 0
        for shot_no in sorted(by_shot):
            if "VIDEO" not in by_shot[shot_no]:
                continue
            files = {}
            for kind, c in by_shot[shot_no].items():
                files[kind] = work / f"s{shot_no}-{kind}"
                with OPENER.open(c["url"], timeout=300) as r:
                    files[kind].write_bytes(r.read())
            probe = subprocess.run([shutil.which("ffprobe") or "ffprobe", "-v", "error", "-show_entries", "format=duration",
                                    "-of", "csv=p=0", str(files["VIDEO"])], capture_output=True, text=True)
            seconds = float(probe.stdout.strip() or 1)
            tile(product)
            tile(files.get("IMAGE"))
            for at in (0.1, seconds / 2, max(0.0, seconds - 0.2)):
                tile(files["VIDEO"], at)
            rows += 1
        if not rows:
            return False
        layout = "|".join(f"{(i % 5) * TILE_W}_{(i // 5) * TILE_H}" for i in range(len(tiles)))
        cmd = [ffmpeg, "-y", "-loglevel", "error"]
        for t in tiles:
            cmd += ["-i", str(t)]
        out.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(cmd + ["-filter_complex", f"xstack=inputs={len(tiles)}:layout={layout}", "-frames:v", "1",
                              "-q:v", "3", str(out)], check=True)
    return True


def finish(lines: list[str], code: int) -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    report = report_path()
    report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    print(f"报告：{report}")
    return code


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
