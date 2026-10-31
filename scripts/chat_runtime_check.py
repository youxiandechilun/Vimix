"""Loopback chat acceptance, with an explicit --send flag for real text-model calls.

Uses the documented local test account or VIMIX_STUDIO_TEST_* credentials. Never
controls desktop input, confirms media generation, or prints tokens/content.
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
from pathlib import Path
import threading
import time
import urllib.request
import uuid

from creation_studio_check import Api, credentials


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--send", action="store_true")
    parser.add_argument("--plan", action="store_true")
    parser.add_argument("--quick-plan", action="store_true")
    parser.add_argument("--prompt-file", type=Path)
    parser.add_argument("--project", type=int)
    parser.add_argument("--attachment", type=int, action="append", default=[])
    parser.add_argument("--empty-text", action="store_true")
    parser.add_argument("--expect", action="append", default=[])
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if not args.send:
        parser.error("Real text calls require --send; media generation is never submitted")
    if args.plan and args.quick_plan:
        parser.error("Choose either a complete storyboard or a quick story outline")
    api = Api("http://127.0.0.1:18080")
    username, password = credentials()
    api.token = api.call("POST", "/api/v1/auth/login/password", {"identifier": username, "password": password})["token"]
    if args.project:
        project = api.call("GET", f"/api/v1/projects/{args.project}")["project"]
    else:
        project = api.call("POST", "/api/v1/projects", {"mode": "SAME_STYLE", "replaceMode": "NONE",
            "title": "聊天接口实测 " + dt.datetime.now().strftime("%m%d %H%M%S")})["project"]
    pid = project["id"]
    prompt = args.prompt_file.read_text(encoding="utf-8") if args.prompt_file else "延迟实测：只回复测试已收到，不调用工具、不生成方案。"
    if args.empty_text:
        prompt = ""
    summary = {"checkedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "projectId": pid,
        "modelId": 9, "reasoningEffort": "high", "firstContentMs": None, "snapshots": 0,
        "terminalEvent": False, "attachments": args.attachment, "mediaConfirmed": False,
        "firstProcessMs": None, "firstDraftPreviewMs": None, "firstSavedPreviewMs": None,
        "firstSavedOutlineMs": None,
        "maxPreviewShots": 0, "maxSavedPreviewShots": 0, "sawWritingBeforeSaved": False,
        "processSnapshots": 0, "publicActivityLabels": [], "terminalProcessSurvivesRefresh": False,
        "maxPublicCharacters": 0, "firstPublicReplyPreserved": None}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    def save():
        args.output.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    started = time.monotonic()
    stop = threading.Event()
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    first_public = [None]
    def observe_process(message):
        process = message.get("process")
        if not isinstance(process, dict): return
        now = round((time.monotonic()-started)*1000)
        summary["processSnapshots"] += 1
        if summary["firstProcessMs"] is None: summary["firstProcessMs"] = now
        for activity in process.get("activities", []):
            label = activity.get("label")
            if label and label not in summary["publicActivityLabels"]:
                summary["publicActivityLabels"].append(label)
        draft = process.get("draft") or {}
        shots = draft.get("shots", [])
        saved = draft.get("savedShots", 0)
        if shots:
            summary["maxPreviewShots"] = max(summary["maxPreviewShots"], len(shots))
            if summary["firstDraftPreviewMs"] is None:
                summary["firstDraftPreviewMs"] = now
                print("firstDraftPreviewMs", now, flush=True)
        if any(shot.get("state") == "WRITING" for shot in shots) and not saved:
            summary["sawWritingBeforeSaved"] = True
        if saved:
            summary["maxSavedPreviewShots"] = max(summary["maxSavedPreviewShots"], saved)
            if summary["firstSavedPreviewMs"] is None:
                summary["firstSavedPreviewMs"] = now
                print("firstSavedPreviewMs", now, flush=True)
    def stream():
        req = urllib.request.Request(f"http://127.0.0.1:18080/api/v1/projects/{pid}/messages/stream",
            headers={"Authorization": "Bearer " + api.token, "Accept": "text/event-stream"})
        try:
            with opener.open(req, timeout=35) as response:
                event = ""; data = []
                for raw in response:
                    if stop.is_set(): break
                    line = raw.decode("utf-8").rstrip("\r\n")
                    if line.startswith("event:"): event = line[6:].strip()
                    elif line.startswith("data:"): data.append(line[5:].lstrip())
                    elif not line and data:
                        value = json.loads("\n".join(data)); data = []
                        drafts = value.get("drafts", []) if event == "chat.sync" else [value] if event == "chat.snapshot" else []
                        for draft in drafts:
                            summary["snapshots"] += 1
                            observe_process(draft)
                            content = draft.get("content") or ""
                            summary["maxPublicCharacters"] = max(summary["maxPublicCharacters"], len(content))
                            if content and first_public[0] is None: first_public[0] = content
                            if draft.get("content") and summary["firstContentMs"] is None:
                                summary["firstContentMs"] = round((time.monotonic()-started)*1000)
                                print("firstContentMs", summary["firstContentMs"], flush=True)
                        if event == "chat.finished": summary["terminalEvent"] = True
        except Exception as error:
            summary["streamErrorType"] = type(error).__name__
    thread = threading.Thread(target=stream, daemon=True); thread.start()
    client_id = "accept-" + uuid.uuid4().hex
    body = {"text": prompt, "clientMessageId": client_id, "textModelId": 9,
        "reasoningEffort": "high", "maxPoints": 20, "audioAssetIds": [], "attachmentAssetIds": args.attachment}
    if args.plan: body["intent"] = "CANVAS_PLAN"
    if args.quick_plan: body["intent"] = "QUICK_PLAN"
    try:
        messages = api.call("POST", f"/api/v1/projects/{pid}/messages", body)
        user = next(m for m in messages if m.get("clientMessageId") == client_id) if any(m.get("clientMessageId") == client_id for m in messages) else next(m for m in reversed(messages) if m["role"] == "USER")
        summary["userMessageId"] = user["id"]
        summary["userTextEmpty"] = not user.get("content")
        summary["userAttachmentCount"] = len(user.get("attachments", []))
        agent = next(m for m in messages if m["id"] > user["id"] and m["role"] == "AGENT" and m["kind"] == "TEXT")
        summary["agentMessageId"] = agent["id"]; summary["taskId"] = (agent.get("chatTask") or {}).get("id")
        print("submitted", {"projectId":pid, "taskId":summary["taskId"]}, flush=True); save()
        deadline = started + 930; progress_at = started
        while time.monotonic() < deadline:
            messages = api.call("GET", f"/api/v1/projects/{pid}/messages")
            latest = next(m for m in messages if m["id"] == agent["id"])
            observe_process(latest)
            outlines = [m["outline"] for m in messages if m["id"] > user["id"]
                and m["kind"] == "OUTLINE" and m.get("outline")]
            if outlines and summary["firstSavedOutlineMs"] is None:
                summary["firstSavedOutlineMs"] = round((time.monotonic()-started)*1000)
                print("firstSavedOutlineMs", summary["firstSavedOutlineMs"], flush=True); save()
            if latest["status"] != "RUNNING":
                summary.update(status=latest["status"], elapsedMs=round((time.monotonic()-started)*1000),
                    contentCharacters=len(latest.get("content") or ""), chatTask=latest.get("chatTask"),
                    plans=[m["plan"] for m in messages if m["id"] > user["id"] and m["kind"] == "PLAN"],
                    outlines=[m["outline"] for m in messages if m["id"] > user["id"] and m["kind"] == "OUTLINE" and m.get("outline")],
                    attachmentsSurviveRefresh=len(next(m for m in messages if m["id"] == user["id"]).get("attachments",[])))
                summary["terminalProcessSurvivesRefresh"] = bool(latest.get("process"))
                if first_public[0]: summary["firstPublicReplyPreserved"] = first_public[0] in (latest.get("content") or "")
                if args.expect:
                    summary["expectedContentPresent"] = all(value in (latest.get("content") or "") for value in args.expect)
                save(); print("terminal", {k:summary[k] for k in ["status","elapsedMs","firstContentMs","contentCharacters"]},flush=True)
                return
            if time.monotonic()-progress_at >= 20:
                progress_at = time.monotonic(); print("waitingSeconds",round(progress_at-started),flush=True); save()
            time.sleep(.5)
        summary["status"] = "STILL_RUNNING"; save()
        raise RuntimeError("Bounded wait ended; the original task was not resubmitted")
    finally:
        stop.set(); save()


if __name__ == "__main__":
    main()
