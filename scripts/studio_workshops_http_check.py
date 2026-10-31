r"""Free loopback HTTP acceptance for studio workshop APIs; never confirms media or starts a valid AI request.

Reuses Api and credentials from creation_studio_check. Credentials stay in memory.
All writes are confined to a new "创作工坊接口验收" project. The existing project 9 is read only.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import sys
import uuid

from creation_studio_check import Api, credentials, ROOT
from acceptance_support import add_run_flag, require_run


def digest(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True).encode("utf-8")).hexdigest()


def database_readonly():
    # Only metadata/counters are read; no credentials or foreign project contents are printed or written.
    sys.path.insert(0, str(ROOT / "database"))
    import manage_db
    target = manage_db.load_target(None)
    if target.host not in {"127.0.0.1", "localhost", "::1"}:
        return None
    return manage_db.connect(target, True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    parser.add_argument("--readonly-project", type=int, help="可选：只读核对一个本人既有项目在验收前后的摘要；不再固定项目9")
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--output", type=Path, default=ROOT / "logs/studio-workshops-http-check.json")
    args = parser.parse_args()
    require_run(parser, args)
    if args.readonly_project is not None and args.readonly_project <= 0:
        parser.error("--readonly-project 必须是正整数")
    api = Api(args.base)
    username, password = credentials()
    api.token = api.call("POST", "/api/v1/auth/login/password", {"identifier": username, "password": password})["token"]
    summary = {"checkedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "base": args.base,
               "checks": [], "aiStarted": False, "mediaConfirmed": False, "paidRequests": False}
    db = None

    def checked(name, **details):
        summary["checks"].append({"name": name, "passed": True, **details})

    try:
        before_preferences = api.call("GET", "/api/v1/models/preferences")
        before_credits = api.call("GET", "/api/v1/credits")["summary"]
        if args.readonly_project:
            original = api.call("GET", f"/api/v1/projects/{args.readonly_project}/studio")
            summary["readOnlyProjectBefore"] = digest(original)
        created = api.call("POST", "/api/v1/projects", {"creatorId": None, "mode": "SAME_STYLE", "replaceMode": "NONE",
                           "title": "创作工坊接口验收 " + dt.datetime.now().strftime("%Y%m%d %H%M%S")})["project"]
        project_id, user_id = created["id"], created["userId"]
        summary["projectId"] = project_id
        base = f"/api/v1/projects/{project_id}/studio"
        script = "【场景：雨夜的咖啡店】\n林夏：你真的决定离开了吗？\n陈默：等雨停了，我就走。\n林夏把一封信放在桌上。"
        document = {"schemaVersion": 1, "script": script, "analysedScript": script, "storyboardSourceScript": "",
                    "beats": [
                        {"id": "beat-2", "kind": "dialogue", "text": "你真的决定离开了吗？", "speaker": "林夏", "sceneName": "雨夜的咖啡店", "sourceOrder": 1},
                        {"id": "beat-3", "kind": "dialogue", "text": "等雨停了，我就走。", "speaker": "陈默", "sceneName": "雨夜的咖啡店", "sourceOrder": 2},
                        {"id": "beat-4", "kind": "action", "text": "林夏把一封信放在桌上。", "sceneName": "雨夜的咖啡店", "sourceOrder": 3, "characters": ["林夏", "陈默"]}],
                    "assets": [
                        {"id": "lin", "kind": "character", "name": "林夏", "description": "齐肩黑发，米白色风衣。"},
                        {"id": "chen", "kind": "character", "name": "陈默", "description": "黑色短发，深色外套。"},
                        {"id": "cafe", "kind": "scene", "name": "雨夜的咖啡店", "description": "临街咖啡店，窗外下雨，室内暖光。"},
                        {"id": "letter", "kind": "prop", "name": "信", "description": "一封信；原文未说明颜色和开合状态。"}],
                    "shots": [], "settings": {"visualStyle": "电影质感", "durationSeconds": 5, "aspectRatio": "16:9"}}
        saved = api.call("PUT", base, {"expectedRevision": 0, "document": document})
        assert saved["revision"] == 1 and saved["document"] == document
        checked("新独立项目保存完整剧本、原文段落和人物场景物品草稿", revision=1)

        text_preference = next(item for item in before_preferences if item["kind"] == "TEXT")
        models = [model for model in text_preference["options"] if not model["isDev"] and model["priceReady"]]
        models.sort(key=lambda model: model["id"] != text_preference.get("selectedModelId"))
        text_model = models[0] if models else None
        quotes = {}
        if text_model:
            effort = text_preference.get("reasoningEffort")
            if effort not in text_model.get("reasoningEfforts", []):
                effort = None
            for operation in ["ASSETS", "STORYBOARD"]:
                quote = api.call("POST", base + "/ai/quote", {"operation": operation, "textModelId": text_model["id"], "reasoningEffort": effort, "maxPoints": 500})
                assert quote["textModelId"] == text_model["id"] and quote["isDev"] is False and quote["maxPoints"] == 500
                assert quote["priceVersionId"] > 0
                quotes[operation] = quote
            checked("ASSETS和STORYBOARD显式真实文字模型免费报价", modelId=text_model["id"], modelName=text_model["displayName"],
                    isDev=False, priceVersionId=quotes["ASSETS"]["priceVersionId"], submitted=False)
        else:
            summary["textQuoteBoundary"] = "没有配置完成的非开发文字模型，未替换默认偏好；不提交AI任务。"
        summary["textQuotes"] = quotes
        invalid = api.call("POST", base + "/ai/quote", {"operation": "ASSETS", "textModelId": None, "maxPoints": 30}, expected=400)
        assert invalid["code"] == "BAD_REQUEST"
        checked("缺少明确文字模型时拒绝报价", http=400, code=invalid["code"])
        assert api.call("GET", base + "/ai") == []
        checked("新项目AI任务列表为空，可供刷新恢复且未因报价创建任务")
        missing = api.call("GET", base + "/ai/9007199254740991", expected=404)
        assert missing["code"] == "NOT_FOUND"
        checked("当前项目不可读取不存在或非所属AI任务", http=404)
        anonymous = Api(args.base).call("GET", base + "/ai", expected=401)
        assert anonymous["code"] == "UNAUTHENTICATED"
        checked("匿名不能读取AI任务列表", http=401)

        # Negative run checks are additionally protected by insufficient authorization balance.
        # If a validation guard regressed, the 500-point authorization still cannot start a model.
        budget_protected = int(before_credits["availableMicro"]) < 500_000_000
        if text_model and budget_protected:
            request = {"operation": "ASSETS", "expectedRevision": 999999, "clientRequestId": "free_check_" + uuid.uuid4().hex,
                       "textModelId": text_model["id"], "priceVersionId": quotes["ASSETS"]["priceVersionId"], "reasoningEffort": effort, "maxPoints": 500}
            stale = api.call("POST", base + "/ai", request, expected=409)
            assert stale["code"] == "VERSION_CONFLICT"
            checked("AI提交拒绝旧文档版本且未启动模型", http=409, code=stale["code"], secondaryGuard="授权上限高于当前可用积分")
            request["expectedRevision"] = 1
            request["priceVersionId"] = 9007199254740991
            changed_price = api.call("POST", base + "/ai", request, expected=409)
            assert changed_price["code"] == "AUTHORIZATION_CHANGED"
            checked("AI提交拒绝非当前报价价格版本", http=409, code=changed_price["code"])
            stale_document = {**document, "analysedScript": ""}
            api.call("PUT", base, {"expectedRevision": 1, "document": stale_document})
            request.update(operation="STORYBOARD", expectedRevision=2, priceVersionId=quotes["STORYBOARD"]["priceVersionId"], clientRequestId="free_check_" + uuid.uuid4().hex)
            stale_parse = api.call("POST", base + "/ai", request, expected=400)
            assert stale_parse["code"] == "BAD_REQUEST"
            saved = api.call("PUT", base, {"expectedRevision": 2, "document": document})
            checked("AI分镜拒绝未识别的当前剧本，并恢复有效展示草稿", http=400, revision=saved["revision"])
        else:
            summary["aiRunValidationBoundary"] = "未执行提交路径：没有真实可报价文字模型，或当前可用余额不足以额外确保不启动收费模型。版本与原文保护由私库专项覆盖。"

        revision = saved["revision"]
        items = [{"assetKey": "lin", "prompt": "角色设定图，头肩特写与正面、侧面、背面完整全身，同一人物同一套米白风衣，白底，无文字水印。", "referenceAssetIds": []},
                 {"assetKey": "chen", "prompt": "角色设定图，头肩特写与正面、侧面、背面完整全身，同一人物同一套深色外套，白底，无文字水印。", "referenceAssetIds": []}]
        batch = api.call("POST", base + "/asset-plans", {"expectedRevision": revision, "title": "角色三视图批量准备验收", "aspectRatio": "2:1", "items": items})
        assert batch["plan"]["outputKind"] == "IMAGE" and batch["plan"]["status"] == "DRAFT" and batch["plan"]["aspectRatio"] == "2:1"
        assert [shot["prompt"] for shot in batch["shots"]] == [item["prompt"] for item in items]
        assert len(batch["shots"]) == 2
        summary["batchPlanId"] = batch["plan"]["id"]
        checked("两项角色设定图保存同一横向IMAGE DRAFT方案，次序保持", planId=batch["plan"]["id"], shots=2)
        image_preference = next(item for item in before_preferences if item["kind"] == "IMAGE")
        image_model = next((model for model in image_preference["options"] if not model["isDev"] and model["priceReady"]), None)
        query = "?stage=IMAGES" + ("&imageModelId=" + str(image_model["id"]) if image_model else "")
        image_quote = api.call("GET", f"/api/v1/plans/{batch['plan']['id']}/quote" + query)
        summary["batchQuote"] = image_quote
        assert image_quote["stage"] == "IMAGES" and len(image_quote["units"]) == 2
        assert all(unit["stepType"] == "IMAGE" for unit in image_quote["units"])
        checked("批量方案复用真实IMAGES报价，未确认生成", totalMicro=image_quote["totalMicro"], shortfallMicro=image_quote["shortfallMicro"],
                blockers=image_quote["blockers"], lineModels=[line["modelName"] for line in image_quote["lines"]], confirmed=False)
        stale_batch = api.call("POST", base + "/asset-plans", {"expectedRevision": revision - 1, "aspectRatio": "2:1", "items": items}, expected=409)
        assert stale_batch["code"] == "VERSION_CONFLICT"
        checked("批量准备拒绝旧版本", http=409)
        for label, invalid_items in [("空批次", []), ("101项超限", [{**items[0], "assetKey": f"char-{i}"} for i in range(101)]), ("重复编号", [items[0], items[0]])]:
            rejected = api.call("POST", base + "/asset-plans", {"expectedRevision": revision, "aspectRatio": "16:9", "items": invalid_items}, expected=400)
            assert rejected["code"] == "BAD_REQUEST"
            checked("批量准备拒绝" + label, http=400)
        bad_ratio = api.call("POST", base + "/asset-plans", {"expectedRevision": revision, "aspectRatio": "4:3", "items": items}, expected=400)
        assert bad_ratio["code"] == "BAD_REQUEST"
        checked("未支持的4:3画幅明确拒绝，人物采用2:1标准布局", http=400)
        assert api.call("GET", base)["document"] == document
        assert api.call("GET", base + "/ai") == []
        checked("所有免费准备和拒绝请求均未改写有效文档或创建AI任务")

        db = database_readonly()
        if db is not None:
            with db.cursor() as cursor:
                cursor.execute("SELECT id FROM project WHERE user_id <> %s ORDER BY id LIMIT 1", (user_id,))
                foreign = cursor.fetchone()
                if foreign:
                    foreign_base = f"/api/v1/projects/{foreign[0]}/studio"
                    foreign_jobs = api.call("GET", foreign_base + "/ai", expected=404)
                    foreign_quote = api.call("POST", foreign_base + "/ai/quote", {"operation": "ASSETS", "textModelId": text_model["id"] if text_model else 1, "maxPoints": 30}, expected=404)
                    foreign_task = api.call("GET", foreign_base + "/ai/9007199254740991", expected=404)
                    foreign_batch = api.call("POST", foreign_base + "/asset-plans", {"expectedRevision": 0, "aspectRatio": "2:1", "items": items}, expected=404)
                    assert all(response["code"] == "NOT_FOUND" for response in [foreign_jobs, foreign_quote, foreign_task, foreign_batch])
                    checked("真实存在的他人项目拒绝AI列表、任务详情、报价及批量准备", http=404, privateContentsRead=False)
                else:
                    summary["ownershipBoundary"] = "日常库没有他人项目可复核；HTTP已核对匿名401和任务404，跨账号由随机私库专项覆盖。"
                counters = {}
                for table in ["business_task", "billing_authorization", "project_studio_ai"]:
                    cursor.execute(f"SELECT COUNT(*) FROM {table} WHERE project_id=%s", (project_id,))
                    counters[table] = int(cursor.fetchone()[0])
                assert all(value == 0 for value in counters.values())
                summary["newProjectExecutionCounters"] = counters
                checked("只读数据库复核新项目未创建执行任务、授权或AI快照", **counters)
        else:
            summary["databaseBoundary"] = "数据库不是字面量loopback，未做元数据只读核对。"
        after_credits = api.call("GET", "/api/v1/credits")["summary"]
        assert before_preferences == api.call("GET", "/api/v1/models/preferences")
        assert all(before_credits[key] == after_credits[key] for key in ["balanceMicro", "reservedMicro", "availableMicro"])
        if args.readonly_project:
            summary["readOnlyProjectAfter"] = digest(api.call("GET", f"/api/v1/projects/{args.readonly_project}/studio"))
            summary["readOnlyProjectUnchanged"] = summary["readOnlyProjectBefore"] == summary["readOnlyProjectAfter"]
            assert summary["readOnlyProjectUnchanged"]
        checked("默认模型偏好和积分余额未变化，既有项目按显式参数只读", readOnlyProjectUnchanged=summary.get("readOnlyProjectUnchanged"))
        summary["passed"] = True
    except Exception as failure:
        summary["passed"] = False
        summary["failure"] = str(failure)
        raise
    finally:
        if db is not None:
            db.close()
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"passed": summary.get("passed"), "projectId": summary.get("projectId"), "checks": len(summary["checks"]),
                          "aiStarted": False, "mediaConfirmed": False, "evidence": str(args.output)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
