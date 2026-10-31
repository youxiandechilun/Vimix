"""Real reference replacement acceptance through the same public APIs as the client.

Requires --run; uses the documented demo account. Never writes the database,
calls providers directly, edits an AI plan, accepts a failed review, or composes
media outside Vimix. Business IDs and request keys persist across restarts.
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

from creation_studio_check import ROOT, credentials

STATE = ROOT / "logs/real-user-reference-flow.json"


class Client:
    def __init__(self):
        self.token = None
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def call(self, method, path, body=None, timeout=60):
        headers = {"Content-Type": "application/json"}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        request = urllib.request.Request("http://127.0.0.1:18080/api/v1" + path,
            None if body is None else json.dumps(body, ensure_ascii=False).encode(), headers, method=method)
        try:
            with self.opener.open(request, timeout=timeout) as response:
                value = json.load(response)
        except urllib.error.HTTPError as error:
            value = json.load(error)
            raise RuntimeError(f"{method} {path}: {value.get('code')}: {value.get('message')}") from None
        if value.get("code") != "OK":
            raise RuntimeError(f"{method} {path}: {value.get('code')}: {value.get('message')}")
        return value.get("data")


def main():
    global STATE
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", action="store_true")
    parser.add_argument("--journal", type=Path, default=STATE, help="保留各阶段业务ID和幂等键；续查必须使用原文件")
    parser.add_argument("--reference", type=int, help="新建验收收据时必填的参考视频ID；续查不能改变来源")
    parser.add_argument("--retry-failed", action="store_true", help="Retry a known terminal analysis failure through the normal entry")
    parser.add_argument("--reanalyze", action="store_true", help="Request a fresh platform analysis after a sampling fix")
    parser.add_argument("--new-user-plan", action="store_true", help="Explicitly request a new independently authorized plan after a known terminal media failure")
    parser.add_argument("--stage", choices=["source", "assets", "replacements", "outline", "detail", "replan", "generate", "repair", "delivery"], required=True)
    args = parser.parse_args()
    if not args.run:
        parser.error("--run is required for real model/media submissions")
    STATE = args.journal
    if not STATE.exists() and (args.reference is None or args.reference <= 0):
        parser.error("新的验收收据必须显式指定 --reference 正整数")
    state = json.loads(STATE.read_text(encoding="utf-8")) if STATE.exists() else {
        "startedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "referenceId": args.reference, "keys": {}, "stages": {}}
    if args.reference is not None and args.reference != state["referenceId"]:
        parser.error("续查不能改变原收据的参考视频ID；请先核实原请求")

    def save():
        state["updatedAt"] = dt.datetime.now(dt.timezone.utc).isoformat()
        STATE.parent.mkdir(parents=True, exist_ok=True)
        STATE.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")

    def key(name):
        if name not in state["keys"]:
            state["keys"][name] = "real-user-" + uuid.uuid4().hex
            save()
        return state["keys"][name]

    api = Client()
    username, password = credentials()
    api.token = api.call("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    state.setdefault("creditsBefore", api.call("GET", "/credits")["summary"]["availableMicro"])

    def task(task_id, deadline_seconds=2400):
        until = time.monotonic() + deadline_seconds
        progress = 0
        while time.monotonic() < until:
            row = api.call("GET", f"/tasks/{task_id}")
            if row["status"] not in {"QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"}:
                state.setdefault("tasks", {})[str(task_id)] = row
                save()
                return row
            if time.monotonic() > progress:
                print(json.dumps({"taskId": task_id, "status": row["status"], "completedSteps": row.get("completedSteps")}, ensure_ascii=False), flush=True)
                progress = time.monotonic() + 25
            time.sleep(2)
        raise RuntimeError(f"Task {task_id} still needs checking; original key retained")

    def successful(task_id):
        row = task(task_id)
        if row["status"] != "SUCCEEDED":
            raise RuntimeError(f"Platform task {task_id}: {row['status']} {row.get('errorCode')} {row.get('errorMessage')}")
        return row

    def candidate(project, task_id, kind):
        messages = api.call("GET", f"/projects/{project}/messages?studio=true&workshop=media")
        view = next(m["task"] for m in messages if (m.get("task") or {}).get("id") == task_id)
        return next(c for c in view["candidates"] if c["kind"] == kind and not c.get("isDev") and c["status"] in {"AVAILABLE", "SAVED"})

    try:
        if args.stage == "source":
            if (args.retry_failed or args.reanalyze) and state.get("analysisTaskId"):
                previous=api.call("GET",f"/tasks/{state['analysisTaskId']}")
                allowed={"FAILED","CANCELLED","SUCCEEDED","PARTIAL"} if args.reanalyze else {"FAILED","CANCELLED"}
                if previous["status"] not in allowed:
                    raise RuntimeError("Original analysis is not a confirmed failure; query it instead of creating another request")
                state.setdefault("analysisAttempts",[]).append({"taskId":state.pop("analysisTaskId"),"key":state["keys"].pop("analysis"),"status":previous["status"]});save()
            ref = state["referenceId"]
            media = api.call("GET", f"/references/{ref}")
            if media["mediaStatus"] != "FETCHED":
                print("Fetching real reference media through platform", flush=True)
                media = api.call("POST", f"/references/{ref}/media", {}, timeout=250)
            state["referenceDurationMs"] = media["durationMs"]
            versions = api.call("GET", f"/references/{ref}/analyses")["versions"]
            valid = next((v for v in versions if not v.get("isDev")), None)
            if not valid or args.reanalyze:
                if not state.get("analysisTaskId"):
                    row = api.call("POST", f"/references/{ref}/analysis", {"idempotencyKey": key("analysis"), "maxPoints": 30, "modelId": 9})
                    state["analysisTaskId"] = row["id"]; save()
                successful(state["analysisTaskId"])
                versions = api.call("GET", f"/references/{ref}/analyses")["versions"]
                valid = next(v for v in versions if not v.get("isDev"))
            state["analysisId"] = valid["id"]
            if args.reanalyze and state.get("projectId"):
                state.setdefault("priorSourceProjects",[]).append({"projectId":state.pop("projectId"),"outlineId":state.get("outlineId"),"reason":"Restart from the fresh platform analysis after temporal sampling was repaired"})
                for name in ["outlineTaskId","outlineId","detailTaskId","planId"]:state.pop(name,None)
                for name in ["outline","detail","generation"]:state["keys"].pop(name,None)
                save()
            if not state.get("projectId"):
                created = api.call("POST", "/projects", {"mode": "REFERENCE", "replaceMode": "NONE", "workspace": "WORKBENCH", "referenceVideoId": ref,
                    "title": "真实用户验收 · 人物与场景替换 " + dt.datetime.now().strftime("%m%d %H%M")})
                state["projectId"] = created["project"]["id"]; save()
            canvas = api.call("GET", f"/projects/{state['projectId']}/canvas")
            state["sourceElements"] = [{"id": e["element"]["id"], "type": e["element"]["type"], "name": e["element"]["name"]} for e in canvas["elements"]]
            if not any(e["type"] == "CHARACTER" for e in state["sourceElements"]) or not any(e["type"] == "SCENE" for e in state["sourceElements"]):
                raise RuntimeError("Real analysis failed to provide character and scene; fix platform evidence extraction")
            report = api.call("GET", f"/analyses/{state['analysisId']}")
            (ROOT / "logs/real-user-reference-analysis.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        elif args.stage in {"assets", "replacements"}:
            if not state.get("assetProjectId"):
                state["assetProjectId"] = api.call("POST", "/projects", {"mode": "SAME_STYLE", "replaceMode": "NONE", "workspace": "STUDIO", "title": "真实用户验收 · 替换素材"})["project"]["id"]; save()
            project = state["assetProjectId"]
            inputs = {
                "person": "写实摄影，全身人物设定照，一位25岁的成年东亚男性，黑色短发，清晰自然面容，穿白色短袖运动T恤和深色运动长裤，健康健壮的自然体态，双手放松站立，纯浅灰背景，无文字、无拼接、单人。",
                "scene": "写实摄影，明亮整洁的现代室内健身房，浅色木地板，落地窗自然日光，蓝色瑜伽垫和少量运动器械，空间关系清晰，没有人物，没有文字标志。"}
            for name, prompt in inputs.items():
                item = state.setdefault("replacements", {}).setdefault(name, {})
                if not item.get("planId"):
                    plan = api.call("POST", f"/projects/{project}/studio/media-plan", {"kind": "IMAGE", "title": "替换人物" if name == "person" else "替换场景", "prompt": prompt,
                        "referenceAssetIds": [], "firstFrameAssetId": None, "aspectRatio": "9:16" if name == "person" else "16:9", "count": 1, "durationSeconds": 1})
                    item["planId"] = plan["plan"]["id"]; save()
                if not item.get("taskId"):
                    quote = api.call("GET", f"/plans/{item['planId']}/quote?stage=IMAGES&imageModelId=10")
                    if quote["blockers"] or not quote["lines"] or any(x["isDev"] for x in quote["lines"]):
                        raise RuntimeError(f"Replacement image blocked: {quote['blockers']}")
                    item["taskId"] = api.call("POST", f"/plans/{item['planId']}/confirm", {"idempotencyKey": key(name), "expectedTotalMicro": quote["totalMicro"], "imageModelId": 10, "stage": "IMAGES", "imageSelections": []})["id"]; save()
                successful(item["taskId"])
                if not item.get("assetId"):
                    result = candidate(project, item["taskId"], "IMAGE")
                    work = api.call("POST", f"/candidates/{result['id']}/save")
                    item.update(candidateId=result["id"], workId=work["id"]); save()
                    item["assetId"] = api.call("POST", f"/works/{work['id']}/move-to-assets")["id"]; save()
            if args.stage == "replacements":
                pid = state["projectId"]
                for kind, name in [("CHARACTER", "person"), ("SCENE", "scene")]:
                    canvas = api.call("GET", f"/projects/{pid}/canvas")
                    element = next(e for e in canvas["elements"] if e["element"]["type"] == kind)
                    api.call("PUT", f"/projects/{pid}/canvas/elements/{element['element']['id']}", {"action": "REPLACE", "assetId": state["replacements"][name]["assetId"], "expectedRevision": canvas["revision"]})
        elif args.stage == "outline":
            pid = state["projectId"]
            if not state.get("outlineTaskId"):
                messages = api.call("POST", f"/projects/{pid}/messages", {"clientMessageId": key("outline"), "intent": "QUICK_PLAN", "textModelId": 9,
                    "reasoningEffort": "high", "maxPoints": 30, "text": "按已确认的元素画布复刻这条参考视频。替换人物和场景为画布指定素材，其余剧情、动作顺序、节奏和视频长度保持参考。先生成总体方案，随后生成视频。", "attachmentAssetIds": [], "audioAssetIds": []})
                state["outlineTaskId"] = next(m["chatTask"]["id"] for m in reversed(messages) if m.get("chatTask")); save()
            successful(state["outlineTaskId"])
            messages = api.call("GET", f"/projects/{pid}/messages")
            state["outlineId"] = next(m["outline"]["id"] for m in reversed(messages) if m.get("outline")); save()
        elif args.stage == "detail":
            outline = api.call("POST", f"/outlines/{state['outlineId']}/prepare-video", {"clientMessageId": key("detail"), "textModelId": 9, "reasoningEffort": "high", "maxPoints": 30})
            state["detailTaskId"] = outline["detailTaskId"]; save()
            successful(state["detailTaskId"])
            outline = api.call("GET", f"/outlines/{state['outlineId']}")
            state["planId"] = outline["detailedPlanId"]
            plan = api.call("GET", f"/plans/{state['planId']}")
            state["shotCount"] = len(plan["shots"]); state["plannedDurationMs"] = sum(s["durationMs"] for s in plan["shots"])
            (ROOT / "logs/real-user-reference-plan.json").write_text(json.dumps(plan, ensure_ascii=False, indent=2), encoding="utf-8")
        elif args.stage == "replan":
            # A new, explicitly invoked user turn has its own bounded quote. It does
            # not reopen an unresolved automatic-repair authorization or alter it.
            if args.new_user_plan and state.get("freshPlanTaskId"):
                failure_id = (state.get("automaticRepair") or {}).get("generationTaskId") or state.get("generationTaskId")
                if not failure_id:
                    raise RuntimeError("A new user plan requires a known previous media result")
                media = api.call("GET", f"/tasks/{failure_id}")
                if media["status"] not in {"FAILED", "PARTIAL", "CANCELLED"}:
                    raise RuntimeError("Previous media is active or unknown; no new planning request")
                state.setdefault("planningAttempts", []).append({"taskId": state.pop("freshPlanTaskId"), "key": state["keys"].pop("fresh-plan"), "reason": "new-explicit-user-plan", "mediaTaskId": failure_id})
                save()
            if args.retry_failed and state.get("freshPlanTaskId"):
                previous = api.call("GET", f"/tasks/{state['freshPlanTaskId']}")
                if previous["status"] not in {"FAILED", "CANCELLED"}:
                    raise RuntimeError("Original planning is not a known terminal failure")
                state.setdefault("planningAttempts", []).append({"taskId": state.pop("freshPlanTaskId"), "key": state["keys"].pop("fresh-plan"), "status": previous["status"]})
                save()
            if not state.get("freshPlanTaskId"):
                messages = api.call("POST", f"/projects/{state['projectId']}/messages", {
                    "clientMessageId": key("fresh-plan"), "intent": "CANVAS_PLAN", "textModelId": 9,
                    "reasoningEffort": "high", "maxPoints": 20,
                    "text": "按当前已替换好的人物和场景，重新生成这条参考视频的完整复刻方案。依据已经保存的真实验收意见修正问题，保留原片动作、顺序、节奏和总时长，保存可编辑分镜方案。",
                    "attachmentAssetIds": [], "audioAssetIds": []})
                state["freshPlanTaskId"] = next(m["chatTask"]["id"] for m in reversed(messages) if m.get("chatTask"))
                save()
            successful(state["freshPlanTaskId"])
            messages = api.call("GET", f"/projects/{state['projectId']}/messages")
            plan_id = next(m["plan"]["id"] for m in reversed(messages) if m.get("plan"))
            plan = api.call("GET", f"/plans/{plan_id}")
            if state.get("planId") != plan_id:
                state.setdefault("generationAttempts", []).append({"planId": state.get("planId"), "taskId": state.pop("generationTaskId", None), "key": state["keys"].pop("generation", None), "quote": state.get("mediaQuote")})
                state["planId"] = plan_id
                state["shotCount"] = len(plan["shots"])
                state["plannedDurationMs"] = sum(s["durationMs"] for s in plan["shots"])
            (ROOT / "logs/real-user-reference-fresh-plan.json").write_text(json.dumps(plan, ensure_ascii=False, indent=2), encoding="utf-8")
        elif args.stage == "generate":
            if not state.get("generationTaskId"):
                quote = api.call("GET", f"/plans/{state['planId']}/quote?stage=SMART&imageModelId=10&videoModelId=11&speechModelId=12")
                state["mediaQuote"] = quote; save()
                if quote["blockers"] or any(x["isDev"] for x in quote["lines"]):
                    raise RuntimeError(f"Generation blocked: {quote['blockers']}")
                state["generationTaskId"] = api.call("POST", f"/plans/{state['planId']}/confirm", {"idempotencyKey": key("generation"), "expectedTotalMicro": quote["totalMicro"],
                    "expectedReview": quote.get("review"), "imageModelId": 10, "videoModelId": 11, "speechModelId": 12, "stage": "SMART", "imageSelections": []})["id"]; save()
            successful(state["generationTaskId"])
        elif args.stage == "repair":
            root = state["generationTaskId"]
            route = f"/tasks/{root}/automatic-repair"
            view = api.call("GET", route)
            if view.get("canStart"):
                # The same inline client action confirms this exact original ceiling;
                # the platform alone plans, accounts for prior spend, generates and reviews.
                request = state.setdefault("automaticRepairRequests", {}).setdefault(str(root), {"expectedMaxMicro": str(view["maxMicro"])})
                if int(request["expectedMaxMicro"]) != int(view["maxMicro"]):
                    raise RuntimeError("Original repair cap changed; no automatic budget increase")
                save()
                view = api.call("POST", route, request)
            until = time.monotonic() + 3600
            previous = None
            while time.monotonic() < until:
                if state.get("automaticRepair", {}).get("sourceTaskId") not in {None, root}:
                    old = state["automaticRepair"]
                    state.setdefault("automaticRepairHistory", {})[str(old["sourceTaskId"])] = old
                state["automaticRepair"] = view; save()
                progress = {key: view.get(key) for key in ("sourceTaskId", "state", "planTaskId", "correctedPlanId",
                    "generationTaskId", "composeTaskId", "maxMicro", "spentMicro", "errorMessage")}
                if progress != previous:
                    print(json.dumps(progress, ensure_ascii=False), flush=True)
                    previous = progress
                if view["state"] == "SUCCEEDED":
                    state["repairedGenerationTaskId"] = view["generationTaskId"]
                    state["repairedPlanId"] = view["correctedPlanId"]
                    state["composeTaskId"] = view["composeTaskId"]
                    plan = api.call("GET", f"/plans/{view['correctedPlanId']}")
                    (ROOT / "logs/real-user-reference-repaired-plan.json").write_text(json.dumps(plan, ensure_ascii=False, indent=2), encoding="utf-8")
                    break
                if view["state"] in {"FAILED", "NEEDS_CONFIRMATION", "NOT_NEEDED", "READY"}:
                    raise RuntimeError(f"Platform automatic repair stopped: {view['state']} {view.get('errorMessage')}")
                time.sleep(3)
                view = api.call("GET", route)
            else:
                raise RuntimeError("Original platform repair is still pending; no new request or manual media fallback")
        elif args.stage == "delivery":
            until = time.monotonic() + 1200
            while time.monotonic() < until:
                messages = api.call("GET", f"/projects/{state['projectId']}/messages")
                composed = next((m["task"] for m in reversed(messages) if m.get("task") and m["task"]["taskType"] == "COMPOSE"
                    and (not state.get("composeTaskId") or m["task"]["id"] == state["composeTaskId"])), None)
                if composed and composed["status"] not in {"QUEUED", "RUNNING"}:
                    if composed["status"] != "SUCCEEDED":
                        raise RuntimeError(f"Platform composition failed: {composed.get('errorMessage')}")
                    result = next(c for c in composed["candidates"] if c["kind"] == "VIDEO" and not c.get("isDev"))
                    state["composeTaskId"] = composed["id"]; state["finalCandidateId"] = result["id"]
                    state["finalWorkId"] = api.call("POST", f"/candidates/{result['id']}/save")["id"]
                    save(); break
                time.sleep(3)
            else:
                raise RuntimeError("Platform automatic composition has not delivered; no manual composition fallback")
        state["stages"][args.stage] = {"status": "SUCCEEDED", "finishedAt": dt.datetime.now(dt.timezone.utc).isoformat()}
        save(); print(json.dumps({"stage": args.stage, "status": "SUCCEEDED", "projectId": state.get("projectId")}, ensure_ascii=False), flush=True)
    except Exception as error:
        state["stages"][args.stage] = {"status": "BLOCKED", "message": str(error), "at": dt.datetime.now(dt.timezone.utc).isoformat()}
        save(); print(json.dumps(state["stages"][args.stage], ensure_ascii=False), flush=True)
        raise


if __name__ == "__main__":
    main()
