"""本机演示内容（P09 截图用）：为开发账号补齐参考视频分析、创作规则、素材与人物／商品资料。

只在 local 环境运行；分析与规则走真实业务链路（开发模拟文本模型），素材为本机生成的测试媒体，均带开发标记。
可重复执行：已存在的内容不会重复创建。
用法：python scripts\\demo_content.py --run
"""

from __future__ import annotations

import json
import argparse
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from local_e2e import BASE, OPENER, Api, wait  # noqa: E402
from acceptance_support import add_run_flag, require_run, development_credentials, require_dev_preferences

ROOT = Path(__file__).resolve().parents[1]
HERO = ROOT / "frontend" / "apps" / "desktop" / "src" / "assets"


def upload(api: Api, asset_type: str, file: Path, name: str) -> dict:
    boundary = uuid.uuid4().hex
    mime = {".jpg": "image/jpeg", ".png": "image/png", ".mp4": "video/mp4", ".m4a": "audio/mp4"}[file.suffix]
    body = b"".join([
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"name\"\r\n\r\n{name}\r\n".encode("utf-8"),
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{file.name}\"\r\n"
        f"Content-Type: {mime}\r\n\r\n".encode("utf-8"), file.read_bytes(), f"\r\n--{boundary}--\r\n".encode("utf-8"),
    ])
    request = urllib.request.Request(f"{BASE}/assets/upload?type={asset_type}", data=body, method="POST")
    request.add_header("Content-Type", f"multipart/form-data; boundary={boundary}")
    request.add_header("Authorization", "Bearer " + str(api.token))
    with OPENER.open(request, timeout=300) as response:
        result = json.loads(response.read().decode("utf-8"))
    if result.get("code") != "OK":
        raise SystemExit(f"上传 {name} 失败：{result.get('code')} {result.get('message')}")
    return result["data"]["asset"]


def ffmpeg(*args: str) -> None:
    subprocess.run([shutil.which("ffmpeg") or "ffmpeg", "-y", "-loglevel", "error", *args], check=True)


def ensure_analyses(api: Api, creator_id: int, count: int, text_model_id: int) -> list[int]:
    refs = api.ok("GET", f"/references?creatorId={creator_id}&page=1&pageSize=20")["list"]
    done: list[int] = []
    for ref in refs:
        if len(done) >= count:
            break
        versions = api.ok("GET", f"/references/{ref['id']}/analyses")["versions"]
        if versions:
            done.append(versions[0]["id"])
            continue
        try:
            api.ok("POST", f"/references/{ref['id']}/media")
        except SystemExit as error:
            print(f"  参考视频 {ref['id']} 媒体获取失败，跳过：{error}")
            continue
        task = api.ok("POST", f"/references/{ref['id']}/analysis", {"idempotencyKey": uuid.uuid4().hex, "modelId": text_model_id})
        print(f"  参考视频 {ref['id']} 分析任务 {task['id']}")
        final = wait(lambda: (t := api.ok("GET", f"/tasks/{task['id']}"))["status"] in ("SUCCEEDED", "PARTIAL", "FAILED", "CANCELLED") and t,
                     timeout=600, interval=3)
        if final["status"] == "FAILED":
            print(f"  分析失败：{final.get('errorMessage')}")
            continue
        versions = api.ok("GET", f"/references/{ref['id']}/analyses")["versions"]
        if versions:
            done.append(versions[0]["id"])
    return done


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    args = parser.parse_args()
    require_run(parser, args)
    api = Api()
    username, password = development_credentials()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    models = require_dev_preferences(api, ("TEXT",))
    creators = api.ok("GET", "/creators")
    if not creators:
        raise SystemExit("开发账号还没有博主，请先运行 scripts\\local_e2e.py")
    creator = creators[0]

    print("0) 刷新博主目录与互动数据")
    job = api.ok("POST", f"/creators/{creator['id']}/sync", {"pages": 1})
    wait(lambda: next((j for j in api.ok("GET", f"/creators/{creator['id']}")["syncJobs"] if j["id"] == job["id"]), {"status": "?"})["status"]
         not in ("QUEUED", "RUNNING"), timeout=300, interval=3)

    print("1) 参考视频分析")
    analyses = ensure_analyses(api, creator["id"], 3, models["TEXT"])
    print(f"  已有分析 {len(analyses)} 份")

    print("1b) 评论")
    for ref in api.ok("GET", f"/references?creatorId={creator['id']}&analysisStatus=DONE&page=1&pageSize=3")["list"]:
        try:
            api.ok("POST", f"/references/{ref['id']}/comments/fetch")
        except SystemExit as error:
            print(f"  参考视频 {ref['id']} 评论获取失败：{error}")

    print("2) 创作规则")
    if not api.ok("GET", f"/creators/{creator['id']}/rules") and len(analyses) >= 2:
        task = api.ok("POST", f"/creators/{creator['id']}/rules/distill",
                      {"seriesName": "日常情感短片", "analysisIds": analyses, "modelId": models["TEXT"], "idempotencyKey": uuid.uuid4().hex})
        wait(lambda: api.ok("GET", f"/tasks/{task['id']}")["status"] in ("SUCCEEDED", "PARTIAL", "FAILED"), timeout=600, interval=3)
    rules = api.ok("GET", f"/creators/{creator['id']}/rules")
    print(f"  规则 {len(rules)} 条")

    print("3) 素材")
    made: dict[str, int] = {a["name"]: a["id"] for a in api.ok("GET", "/assets?page=1&pageSize=100")["list"]}
    existing = set(made)
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        images = [("洗面奶正面图", HERO / "hero-1.jpg"), ("咖啡饮品图", HERO / "hero-2.jpg"), ("服装陈列图", HERO / "hero-3.jpg")]
        for name, src in images:
            if name not in existing:
                made[name] = upload(api, "IMAGE", src, name)["id"]
        if "产品展示短片" not in existing:
            clip = work / "clip.mp4"
            ffmpeg("-loop", "1", "-i", str(HERO / "hero-1.jpg"), "-t", "6", "-vf", "scale=720:-2,zoompan=z='min(zoom+0.0015,1.2)':d=150:s=720x1280",
                   "-c:v", "libx264", "-pix_fmt", "yuv420p", "-r", "25", str(clip))
            made["产品展示短片"] = upload(api, "VIDEO", clip, "产品展示短片")["id"]
        if "轻快背景音乐" not in existing:
            audio = work / "bgm.m4a"
            ffmpeg("-f", "lavfi", "-i", "sine=frequency=523:duration=8", "-c:a", "aac", str(audio))
            made["轻快背景音乐"] = upload(api, "AUDIO", audio, "轻快背景音乐")["id"]
    if "洗面奶卖点" not in existing:
        api.ok("POST", "/assets/text", {"name": "洗面奶卖点", "content": "氨基酸配方，温和不紧绷；绵密泡沫，30 秒起泡；适合敏感肌日常洁面。"})
    print(f"  素材 {len(api.ok('GET', '/assets?page=1&pageSize=100')['list'])} 个")

    print("4) 人物与商品资料")
    if not api.ok("GET", "/assets/profiles?type=PRODUCT"):
        api.ok("POST", "/assets/profiles", {"profileType": "PRODUCT", "name": "温和氨基酸洗面奶", "description": "120ml 白色按压瓶",
                                            "factsText": "氨基酸表活；无皂基；适合敏感肌；早晚使用。",
                                            "items": [{"assetId": made["洗面奶正面图"], "angleLabel": "正面"},
                                                      {"assetId": made["产品展示短片"], "angleLabel": "使用演示"}]})
    if not api.ok("GET", "/assets/profiles?type=PERSON"):
        api.ok("POST", "/assets/profiles", {"profileType": "PERSON", "name": "出镜主播", "description": "日常护肤分享",
                                            "factsText": "短发，白色上衣，语速适中。",
                                            "items": [{"assetId": made["服装陈列图"], "angleLabel": "服装"}]})
    print("完成")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
