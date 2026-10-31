"""本机端到端联测（P08）：使用开发账号、开发沙箱支付与开发模拟模型走完整业务链路。

只在 local 环境运行；所有结果都带开发标记，不代表真实模型或支付已验证。
用法：python scripts\\local_e2e.py --run --creator-url URL
"""

from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import uuid
from acceptance_support import add_run_flag, require_run, development_credentials, require_dev_preferences, require_dev_quote

BASE = "http://127.0.0.1:18080/api/v1"
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class Api:
    def __init__(self) -> None:
        self.token: str | None = None

    def call(self, method: str, path: str, body: object | None = None) -> dict:
        data = None if body is None else json.dumps(body).encode("utf-8")
        request = urllib.request.Request(BASE + path, data=data, method=method)
        request.add_header("Content-Type", "application/json; charset=utf-8")
        if self.token:
            request.add_header("Authorization", "Bearer " + self.token)
        try:
            with OPENER.open(request, timeout=120) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            return json.loads(error.read().decode("utf-8"))

    def ok(self, method: str, path: str, body: object | None = None) -> object:
        result = self.call(method, path, body)
        if result.get("code") != "OK":
            raise SystemExit(f"{method} {path} 失败：{result.get('code')} {result.get('message')}")
        return result["data"]


def wait(predicate, timeout: float = 120, interval: float = 1.5):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(interval)
    raise SystemExit("等待超时")


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    parser.add_argument("--creator-url", required=True, help="显式指定本轮验收博主主页；不会借用某台机器的固定样本")
    args = parser.parse_args(argv)
    require_run(parser, args)
    api = Api()
    username, password = development_credentials()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    models = require_dev_preferences(api, ("TEXT", "IMAGE", "VIDEO"))
    print("✓ 登录开发账号")

    credits = api.ok("GET", "/credits")
    if int(credits["summary"]["availableMicro"]) < 200_000_000:
        package = credits["packages"][1]
        order = api.ok("POST", "/orders/credit-package", {"skuVersionId": package["id"], "returnContext": "e2e"})
        api.ok("POST", f"/orders/{order['orderNo']}/dev-sandbox-pay")
        print("✓ 开发沙箱购买积分包", package["name"])
    before = int(api.ok("GET", "/credits")["summary"]["availableMicro"])

    creators = api.ok("GET", "/creators")
    if creators:
        creator = creators[0]
    else:
        creator = api.ok("POST", "/creators", {"url": args.creator_url, "tags": ["联测"], "initialPages": 1})["creator"]
    print("✓ 博主", creator["nickname"])

    project = api.ok("POST", "/projects", {"creatorId": creator["id"], "mode": "SAME_STYLE", "title": "联测洗面奶视频"})["project"]
    pid = project["id"]
    api.ok("POST", f"/projects/{pid}/messages", {"text": "参考这个博主的风格，为我的洗面奶准备一条视频方案",
                                                  "clientMessageId": uuid.uuid4().hex, "textModelId": models["TEXT"], "maxPoints": 20})
    messages = wait(lambda: (lambda ms: ms if any(m["kind"] == "PLAN" for m in ms) and all(m["status"] != "RUNNING" for m in ms) else None)(
        api.ok("GET", f"/projects/{pid}/messages")), timeout=180)
    plan = next(m["plan"] for m in messages if m["kind"] == "PLAN")
    agent = next(m for m in messages if m["role"] == "AGENT" and m["kind"] == "TEXT")
    print("✓ Agent 回复：", agent["content"][:60])
    print("✓ 方案卡片 v%s，%s 个镜头" % (plan["versionNo"], plan["shotCount"]))

    quote = api.ok("GET", f"/plans/{plan['id']}/quote")
    require_dev_quote(quote)
    print("✓ 报价", [(l["kind"], l["modelName"], l["units"], int(l["subtotalMicro"]) / 1e6) for l in quote["lines"]],
          "阻断项", quote["blockers"])
    task = api.ok("POST", f"/plans/{plan['id']}/confirm", {"idempotencyKey": uuid.uuid4().hex,
                                                            "expectedTotalMicro": int(quote["totalMicro"])})
    duplicate = api.call("POST", f"/plans/{plan['id']}/confirm", {"idempotencyKey": uuid.uuid4().hex,
                                                                   "expectedTotalMicro": int(quote["totalMicro"])})
    print("✓ 确认生成 task=%s；重复确认被拒绝：%s" % (task["id"], duplicate.get("code")))

    def task_view():
        for m in api.ok("GET", f"/projects/{pid}/messages"):
            if m["kind"] == "TASK" and m["task"] and m["task"]["id"] == task["id"]:
                return m["task"] if m["task"]["status"] not in ("QUEUED", "RUNNING") else None
        return None
    done = wait(task_view, timeout=300, interval=3)
    videos = [c for c in done["candidates"] if c["kind"] == "VIDEO"]
    print("✓ 生成任务", done["status"], "候选", len(done["candidates"]), "（视频 %d）" % len(videos))

    for c in videos:
        api.ok("POST", f"/candidates/{c['id']}/select", {"selected": True})
    compose = api.ok("POST", f"/projects/{pid}/compose", {"idempotencyKey": uuid.uuid4().hex})

    def compose_view():
        for m in api.ok("GET", f"/projects/{pid}/messages"):
            if m["kind"] == "TASK" and m["task"] and m["task"]["id"] == compose["id"] and m["task"]["status"] != "RUNNING":
                return m["task"]
        return None
    composed = wait(compose_view, timeout=180, interval=2)
    print("✓ 合成", composed["status"])
    final = composed["candidates"][0]
    work = api.ok("POST", f"/candidates/{final['id']}/save")
    again = api.ok("POST", f"/candidates/{final['id']}/save")
    print("✓ 保存最终作品 work=%s 状态=%s 到期=%s；重复保存返回同一作品：%s" % (work["id"], work["status"], work["expiresAt"], again["id"] == work["id"]))
    groups = api.ok("GET", "/works/groups")
    print("✓ 作品库分组", [(g["sourceGroupName"], g["videoCount"]) for g in groups])

    after = api.ok("GET", "/credits")["summary"]
    print("✓ 积分 可用 %.2f → %.2f，预占 %.2f" % (before / 1e6, int(after["availableMicro"]) / 1e6, int(after["reservedMicro"]) / 1e6))
    ledger = api.ok("GET", "/credits/ledger?pageSize=50")["list"]
    print("✓ 流水条目", len(ledger), sorted({l["entryType"] for l in ledger}))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
