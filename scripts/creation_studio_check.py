r"""本机创作空间API核对；默认仅免费保存/报价，--generate-dev才提交开发模拟图片。

使用 .venv\Scripts\python.exe scripts\creation_studio_check.py [--generate-dev]。
账号从 VIMIX_STUDIO_TEST_USERNAME/PASSWORD 或本机开发seed读取，不输出或持久化凭据。
仅访问字面量loopback；创建带“创作空间验收”前缀的独立项目，保留结果供界面检查。
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]


class Api:
    def __init__(self, base: str):
        url = urllib.parse.urlsplit(base)
        if url.scheme != "http" or url.hostname not in {"127.0.0.1", "localhost", "::1"} or url.username or url.password:
            raise ValueError("验收脚本只允许本机HTTP服务")
        self.base, self.token = base.rstrip("/"), None

    def call(self, method: str, path: str, body=None, *, expected=200):
        headers = {"Content-Type": "application/json"}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
        request = urllib.request.Request(self.base + path, data, headers, method=method)
        try:
            with urllib.request.urlopen(request, timeout=35) as response:
                status, value = response.status, json.load(response)
        except urllib.error.HTTPError as error:
            status, value = error.code, json.load(error)
        if status != expected:
            raise AssertionError(f"{method} {path}: HTTP {status}, {value.get('code')}: {value.get('message')}")
        return value.get("data") if expected == 200 else value


def credentials():
    user, password = os.getenv("VIMIX_STUDIO_TEST_USERNAME"), os.getenv("VIMIX_STUDIO_TEST_PASSWORD")
    if bool(user) != bool(password):
        raise ValueError("请同时设置验收用户名和密码")
    if user and password:
        return user, password
    seed = (ROOT / "database/seed/002_development_seed.sql").read_text(encoding="utf-8")
    match = re.search(r"用户\s+([^\s/]+)\s*/\s*([^\s。]+)", seed)
    if not match:
        raise ValueError("无法读取本机开发seed；请使用验收账号环境变量")
    return match.groups()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--generate-dev", action="store_true", help="仅当报价全部为isDev时提交一张模拟图片，并保存转素材")
    parser.add_argument("--output", type=Path, default=ROOT / "logs/creation-studio-api-check.json")
    args = parser.parse_args()
    api = Api(args.base)
    username, password = credentials()
    api.token = api.call("POST", "/api/v1/auth/login/password", {"identifier": username, "password": password})["token"]
    summary = {"checkedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "checks": [], "generatedDev": False}

    def checked(name):
        summary["checks"].append(name)

    title = "创作空间验收 " + dt.datetime.now().strftime("%m%d %H%M%S")
    project = api.call("POST", "/api/v1/projects", {"creatorId": None, "mode": "SAME_STYLE", "replaceMode": "NONE", "title": title})
    project_id = project["project"]["id"]
    summary["projectId"] = project_id
    base = f"/api/v1/projects/{project_id}/studio"
    assert api.call("GET", base)["revision"] == 0
    checked("无博主独立项目与空创作空间")
    invalid = api.call("PUT", base, {"expectedRevision": 0, "document": {"schemaVersion": 1.2}}, expected=400)
    assert invalid["code"] == "BAD_REQUEST" and api.call("GET", base)["revision"] == 0
    checked("非法文档版本被拒绝且未写入")
    script = "场景：雨夜车站\n小林：到了吗？\n小周：马上。\n动作：小周收起雨伞。"
    document = {"schemaVersion": 1, "title": title, "script": script, "assets": [
        {"id": "lin", "kind": "character", "name": "小林", "description": "短发，深色外套"},
        {"id": "zhou", "kind": "character", "name": "小周", "description": "长发，浅色风衣"},
        {"id": "station", "kind": "scene", "name": "雨夜车站", "description": "雨夜的候车站台"},
    ], "shots": [], "settings": {"visualStyle": "写实电影", "aspectRatio": "9:16", "targetDurationSeconds": 5}}
    saved = api.call("PUT", base, {"expectedRevision": 0, "document": document})
    assert saved["revision"] == 1
    retry = api.call("PUT", base, {"expectedRevision": 0, "document": document})
    assert retry["revision"] == 1
    conflicting = {**document, "script": "另一处未同步编辑"}
    rejected = api.call("PUT", base, {"expectedRevision": 0, "document": conflicting}, expected=409)
    assert rejected["code"] == "VERSION_CONFLICT"
    assert api.call("GET", base)["document"]["script"] == script
    checked("文档保存、相同写恢复与不同写版本冲突保护")
    shot = {"durationMs": 5000, "visual": "雨夜车站两人相遇", "copyText": "到了吗？马上。", "subtitle": "", "audioNote": "雨声",
            "generationMethod": "TEXT_TO_VIDEO", "prompt": "小林望向小周，小周收起雨伞。保持原台词。", "sourceRange": "D1-D2", "assetIds": [],
            "execution": {"transition": "REBUILD", "scene": "雨夜车站", "camera": "中景固定机位", "firstFramePrompt": "两人站在站台边",
                          "startState": "小周撑着雨伞", "endState": "小周收起雨伞", "motionRequired": True, "effects": [], "acceptance": [],
                          "speech": [{"speaker": "小林", "text": "到了吗？", "startMs": 0, "endMs": 2000, "source": "NATIVE", "kind": "DIALOGUE"},
                                     {"speaker": "小周", "text": "马上。", "startMs": 2000, "endMs": 4000, "source": "NATIVE", "kind": "DIALOGUE", "speed": 1}]}}
    draft = {"title": title, "scriptText": script, "shots": [shot], "aspectRatio": "9:16"}
    published = api.call("POST", base + "/plan", {"expectedRevision": 1, "draft": draft})
    assert published["plan"]["status"] == "DRAFT" and published["shots"][0]["copyText"] == shot["copyText"]
    assert json.loads(published["shots"][0]["executionJson"])["speech"][1]["speaker"] == "小周"
    assert json.loads(published["shots"][0]["executionJson"])["speech"][0]["speed"] == 1
    checked("多角色原句与镜内声音时码发布到既有可编辑方案")
    preferences = api.call("GET", "/api/v1/models/preferences")
    dev_models = {}
    for preference in preferences:
        dev_models[preference["kind"]] = next((model for model in preference["options"] if model.get("isDev") is True and model.get("priceReady") is True), None)
    image = api.call("POST", base + "/media-plan", {"kind": "IMAGE", "prompt": "雨夜车站，空镜，写实电影感", "title": title + " 模拟图片", "aspectRatio": "1:1", "referenceAssetIds": [], "count": 1})
    assert image["plan"]["outputKind"] == "IMAGE" and image["plan"]["aspectRatio"] == "1:1"
    model_query = "" if not dev_models["IMAGE"] else "&imageModelId=" + str(dev_models["IMAGE"]["id"])
    quote = api.call("GET", f"/api/v1/plans/{image['plan']['id']}/quote?stage=IMAGES" + model_query)
    summary["imageQuote"] = {"planId": image["plan"]["id"], "blockers": quote["blockers"], "totalMicro": quote["totalMicro"], "allDev": bool(quote["lines"]) and all(line["isDev"] for line in quote["lines"])}
    checked("独立静态图片方案与既有图片报价")
    video = api.call("POST", base + "/media-plan", {"kind": "VIDEO", "prompt": "雨夜车站的静态空镜，雨滴落下", "title": title + " 视频方案", "aspectRatio": "16:9", "referenceAssetIds": [], "durationSeconds": 3})
    query = "?stage=SMART" + model_query
    if dev_models["VIDEO"]:
        query += "&videoModelId=" + str(dev_models["VIDEO"]["id"])
    video_quote = api.call("GET", f"/api/v1/plans/{video['plan']['id']}/quote" + query)
    summary["videoQuote"] = {"planId": video["plan"]["id"], "blockers": video_quote["blockers"], "totalMicro": video_quote["totalMicro"],
                             "unitKinds": [unit["stepType"] for unit in video_quote["units"]], "reviewIsDev": (video_quote.get("review") or {}).get("isDev")}
    assert {"IMAGE", "VIDEO"}.issubset(summary["videoQuote"]["unitKinds"])
    checked("独立视频复用SMART首帧、视频和验收完整报价")
    if args.generate_dev:
        if not summary["imageQuote"]["allDev"] or quote["blockers"] or int(quote["shortfallMicro"]) > 0 or not dev_models["IMAGE"]:
            summary["generationSkipped"] = "没有全部可用且明确isDev的图片报价，未提交生成"
        else:
            task = api.call("POST", f"/api/v1/plans/{image['plan']['id']}/confirm", {
                "idempotencyKey": "studio-check-" + uuid.uuid4().hex[:20], "imageModelId": dev_models["IMAGE"]["id"],
                "expectedTotalMicro": quote["totalMicro"], "stage": "IMAGES", "imageSelections": []})
            for _ in range(90):
                task = api.call("GET", f"/api/v1/tasks/{task['id']}")
                if task["status"] not in {"QUEUED", "RUNNING"}:
                    break
                time.sleep(1)
            assert task["status"] == "SUCCEEDED", task.get("errorMessage") or task["status"]
            messages = api.call("GET", f"/api/v1/projects/{project_id}/messages")
            view = next(message["task"] for message in messages if message.get("task") and message["task"]["id"] == task["id"])
            candidates = [candidate for candidate in view["candidates"] if candidate.get("kind") == "IMAGE" and candidate.get("isDev") is True]
            assert len(candidates) == 1
            work = api.call("POST", f"/api/v1/candidates/{candidates[0]['id']}/save")
            asset = api.call("POST", f"/api/v1/works/{work['id']}/move-to-assets")
            detail = api.call("GET", f"/api/v1/assets/{asset['id']}")
            assert detail["asset"]["width"] == detail["asset"]["height"] == 1024
            summary.update({"generatedDev": True, "taskId": task["id"], "workId": work["id"], "assetId": asset["id"], "imageDimensions": [1024,1024]})
            checked("明确开发模拟图片：提交、候选、保存作品、转素材与1比1实际尺寸")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
