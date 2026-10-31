"""P10 真实文本模型联调：用指定模型跑一次对话方案、一次参考视频分析、一次规则提炼，逐请求核对 usage 映射与积分结算。

前提：
1. 管理后台已新增该模型（协议、服务地址、上游模型 ID、密钥环境变量名）并发布价格（成本依据）、启用；
2. 密钥值写入 data\\secrets\\host.env（KEY=VALUE），并重启 host；
3. source/host/backend 已启动，开发账号已有博主与参考视频（scripts\\local_e2e.py）。

用法：python scripts\\real_model_check.py --run --model <模型代码> [--reference <参考视频ID>] [--skip-analysis]
输出：docs\\03_验收\\真实模型联调\\<模型代码>-<日期>.md（只含计量元数据，不含密钥与正文）。
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import math
import sys
import uuid
from decimal import Decimal
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from local_e2e import BASE, OPENER, Api, wait  # noqa: E402
from acceptance_support import add_run_flag, require_run, development_credentials

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "docs" / "03_验收" / "真实模型联调"
ADMIN = BASE.replace("/api/v1", "/api/admin")


class AdminApi(Api):
    def call(self, method: str, path: str, body: object | None = None) -> dict:
        import urllib.error
        import urllib.request
        data = None if body is None else json.dumps(body).encode("utf-8")
        request = urllib.request.Request(ADMIN + path, data=data, method=method)
        request.add_header("Content-Type", "application/json; charset=utf-8")
        if self.token:
            request.add_header("Authorization", "Bearer " + self.token)
        try:
            with OPENER.open(request, timeout=120) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            return json.loads(error.read().decode("utf-8"))


def expected_uncached(protocol: str, raw_in: int, read: int, write: int) -> int:
    """文档口径：OpenAI 类 U = input − cacheRead − cacheWrite；Anthropic U = input。"""
    return raw_in if protocol == "anthropic-messages" else raw_in - read - write


def check_unit(admin: AdminApi, auth_id: int, price: dict, label: str, lines: list[str]) -> bool:
    unit = admin.ok("GET", f"/billing-units/{auth_id}")
    auth = unit["authorization"]
    ok = True
    lines.append(f"\n### {label}（计费单元 #{auth_id}，状态 {auth['status']}）\n")
    lines.append("| 请求 | 原始 输入/输出/缓存读/缓存写 | 映射 未缓存/输出/读/写 | 精确积分 | 完整性 | 核对 |")
    lines.append("|---|---|---|---|---|---|")
    total = Decimal(0)
    for u in unit["usages"]:
        verdict = "—"
        if u["integrity"] == "COMPLETE":
            raw = [u["rawInput"] or 0, u["rawOutput"] or 0, u["rawCacheRead"] or 0, u["rawCacheWrite"] or 0]
            exp_u = expected_uncached(u["protocol"], raw[0], raw[2], raw[3])
            mapped_ok = (u["uncachedInputTokens"] == exp_u and u["outputTokens"] == raw[1]
                         and u["cacheReadTokens"] == raw[2] and u["cacheWriteTokens"] == raw[3])
            exact = (Decimal(exp_u) * Decimal(str(price["rateUncachedInput"])) + Decimal(raw[1]) * Decimal(str(price["rateOutput"]))
                     + Decimal(raw[2]) * Decimal(str(price["rateCacheRead"])) + Decimal(raw[3]) * Decimal(str(price["rateCacheWrite"]))) / Decimal(1_000_000)
            points_ok = abs(Decimal(str(u["exactPoints"])) - exact) < Decimal("0.000000000001")
            total += Decimal(str(u["exactPoints"]))
            verdict = "通过" if mapped_ok and points_ok else f"不符（映射{'✓' if mapped_ok else '✗'} 积分{'✓' if points_ok else '✗'}）"
            ok = ok and mapped_ok and points_ok
        else:
            ok = False
            verdict = "usage 不完整，待对账"
        lines.append(f"| `{u['businessRequestId'][-24:]}` | {u['rawInput']}/{u['rawOutput']}/{u['rawCacheRead']}/{u['rawCacheWrite']} | "
                     f"{u['uncachedInputTokens']}/{u['outputTokens']}/{u['cacheReadTokens']}/{u['cacheWriteTokens']} | {u['exactPoints']} | {u['integrity']} | {verdict} |")
    settled = int(auth["settledTextMicro"])
    expected_settle = math.ceil(total * 1_000_000) if auth["status"] == "SETTLED" else None
    settle_ok = expected_settle is None or settled == min(expected_settle, int(auth["maxMicro"]))
    lines.append(f"\n精确积分合计 {total}；已结算 {settled / 1_000_000} 积分（一次向上量化到 1e-6）：{'通过' if settle_ok else '不符'}。")
    return ok and settle_ok


HOST_LOG = ROOT / "logs" / "agent-host.log"


def check_rule_skill(api: Api, admin: AdminApi, model: dict, creator: dict, draft: dict, lines: list[str]) -> bool:
    """采用本次提炼的规则版本，在选用该版本的项目里对话一轮，从宿主 trace 核对规则 Skill 已安装并被 skill_load 读取。"""
    adopted = api.ok("POST", f"/rule-versions/{draft['id']}/adopt")
    skill = api.ok("GET", f"/rule-versions/{adopted['id']}/skill")
    offset = HOST_LOG.stat().st_size if HOST_LOG.exists() else 0
    project = api.ok("POST", "/projects", {"creatorId": creator["id"], "mode": "SAME_STYLE", "title": "规则 Skill 联调",
                                           "ruleVersionId": adopted["id"]})["project"]
    api.ok("POST", f"/projects/{project['id']}/messages", {"text": "按这个博主的规则，为我的保温杯准备一条 15 秒、3 个镜头的拍摄方案。",
                                                          "clientMessageId": uuid.uuid4().hex, "textModelId": model["id"],
                                                          "reasoningEffort": None, "maxPoints": 50})
    task = wait(lambda: next((t for t in admin.ok("GET", "/tasks?type=CHAT&page=1&pageSize=5")["list"]
                              if t["projectId"] == project["id"] and t["status"] not in ("QUEUED", "RUNNING")), None), timeout=600, interval=3)
    with HOST_LOG.open("rb") as log:
        log.seek(offset)
        traces = [line for line in log.read().decode("utf-8", "replace").splitlines() if " trace skills:" in line]
    installed = any(f"skills:vimix-reference-recreation,{skill['name']} " in line for line in traces)
    loaded = any(f"skill_load({skill['name']})" in line for line in traces)
    lines.append(f"\n## 规则 Skill 对话（规则版本 #{adopted['id']} 已采用，Skill `{skill['name']}`，"
                 f"{len(skill['source'].encode('utf-8'))} 字节；任务 #{task['id']}：{task['status']}）")
    lines.append(f"- 宿主安装规则 Skill：{'是' if installed else '否'}；模型 skill_load 读取规则 Skill：{'是' if loaded else '否'}")
    return task["status"] == "SUCCEEDED" and installed and loaded


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    parser.add_argument("--model", required=True)
    parser.add_argument("--reference", type=int, default=None)
    parser.add_argument("--skip-analysis", action="store_true")
    args = parser.parse_args(argv)
    require_run(parser, args)

    admin = AdminApi()
    username, password = development_credentials(admin=True)
    admin.token = admin.ok("POST", "/auth/login", {"username": username, "password": password})["token"]
    view = next((v for v in admin.ok("GET", "/models") if v["model"]["code"] == args.model), None)
    if view is None or view["model"]["kind"] != "TEXT":
        raise SystemExit(f"未找到文本模型 {args.model}，请先在管理后台新增并发布价格")
    model, price = view["model"], (view["prices"] or [None])[0]
    if not model["enabled"] or price is None:
        raise SystemExit("该模型未启用或没有价格版本")

    api = Api()
    username, password = development_credentials()
    api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
    creators = api.ok("GET", "/creators")
    if not creators:
        raise SystemExit("开发账号还没有博主，请先运行 scripts\\local_e2e.py")
    creator = creators[0]
    title = "联调脚本自检（开发模拟模型，非真实供应商调用）" if model["isDev"] else "真实文本模型联调"
    lines = [f"# {title}：{model['displayName']}（{model['code']}）", "",
             f"- 时间：{dt.datetime.now().astimezone().isoformat(timespec='seconds')}",
             f"- 协议：`{model['protocol']}`；上游模型：`{model['modelId']}`；SDK 原生 provider（未自写）",
             f"- 价格 v{price['versionNo']}（积分／百万 token）：未缓存输入 {price['rateUncachedInput']}、输出 {price['rateOutput']}、"
             f"缓存读 {price['rateCacheRead']}、缓存写 {price['rateCacheWrite']}", ""]
    results: list[tuple[str, bool]] = []

    print("1) 对话与方案")
    project = api.ok("POST", "/projects", {"creatorId": creator["id"], "mode": "SAME_STYLE", "title": "真实模型联调"})["project"]
    api.ok("POST", f"/projects/{project['id']}/messages", {"text": "参考这个博主的风格，为我的洗面奶准备一条 15 秒的拍摄方案，4 个镜头。",
                                                          "clientMessageId": uuid.uuid4().hex, "textModelId": model["id"],
                                                          "reasoningEffort": None, "maxPoints": 50})
    chat_task = wait(lambda: next((t for t in admin.ok("GET", "/tasks?type=CHAT&page=1&pageSize=5")["list"]
                                   if t["projectId"] == project["id"] and t["status"] not in ("QUEUED", "RUNNING")), None), timeout=600, interval=3)
    lines.append(f"## 对话（任务 #{chat_task['id']}：{chat_task['status']}{'，' + chat_task['errorMessage'] if chat_task['errorMessage'] else ''}）")
    plan = api.ok("GET", f"/projects/{project['id']}")["latestPlan"]
    lines.append(f"方案：{'已生成 v' + str(plan['versionNo']) + '，' + str(plan['shotCount']) + ' 个镜头' if plan else '未生成（模型未调用方案工具）'}")
    results.append(("对话", check_unit(admin, chat_task["authorizationId"], price, "对话轮次", lines)))

    if not args.skip_analysis:
        if not model["acceptsImages"]:
            lines.append("\n## 视频分析\n跳过：该模型未声明支持看图。")
        else:
            print("2) 视频分析")
            ref_id = args.reference or api.ok("GET", f"/references?creatorId={creator['id']}&analysisStatus=DONE&page=1&pageSize=1")["list"][0]["id"]
            task = api.ok("POST", f"/references/{ref_id}/analysis", {"idempotencyKey": uuid.uuid4().hex, "modelId": model["id"], "maxPoints": 100})
            final = wait(lambda: (t := api.ok("GET", f"/tasks/{task['id']}"))["status"] not in ("QUEUED", "RUNNING") and t, timeout=900, interval=5)
            lines.append(f"\n## 视频分析（参考视频 #{ref_id}，任务 #{task['id']}：{final['status']}{'，' + final['errorMessage'] if final.get('errorMessage') else ''}）")
            admin_task = next(t for t in admin.ok("GET", "/tasks?type=ANALYSIS&page=1&pageSize=10")["list"] if t["id"] == task["id"])
            results.append(("分析", check_unit(admin, admin_task["authorizationId"], price, "视频分析", lines)))
            versions = api.ok("GET", f"/references/{ref_id}/analyses")["versions"]
            latest = versions[0] if versions and versions[0].get("taskId") == task["id"] else None
            findings = (json.loads(latest["reportJson"] or "{}").get("findings") or []) if latest else []
            comment_findings = [f for f in findings if f.get("basis") == "COMMENT"]
            lines.append(f"评论依据：本次分析 {len(findings)} 条结论中 {len(comment_findings)} 条标注为 COMMENT"
                         + (f"（例：{comment_findings[0].get('claim', '')[:60]}）" if comment_findings else ""))
            results.append(("分析含评论依据", bool(comment_findings)))
            print("3) 规则提炼")
            ids = [v["id"] for v in versions[:1]] + [a["id"] for a in api.ok("GET", f"/creators/{creator['id']}/analyses")[:2]]
            ids = list(dict.fromkeys(ids))
            dtask = api.ok("POST", f"/creators/{creator['id']}/rules/distill", {"seriesName": "真实模型联调", "analysisIds": ids,
                                                                              "idempotencyKey": uuid.uuid4().hex, "modelId": model["id"], "maxPoints": 100})
            dfinal = wait(lambda: (t := api.ok("GET", f"/tasks/{dtask['id']}"))["status"] not in ("QUEUED", "RUNNING") and t, timeout=900, interval=5)
            lines.append(f"\n## 规则提炼（任务 #{dtask['id']}：{dfinal['status']}）")
            admin_d = next(t for t in admin.ok("GET", "/tasks?type=DISTILL&page=1&pageSize=10")["list"] if t["id"] == dtask["id"])
            results.append(("提炼", check_unit(admin, admin_d["authorizationId"], price, "规则提炼", lines)))
            print("4) 规则 Skill 对话")
            rule = next((r for r in api.ok("GET", f"/creators/{creator['id']}/rules") if r["rule"]["seriesName"] == "真实模型联调"), None)
            draft = max(rule["versions"], key=lambda v: v["id"]) if rule and rule["versions"] else None
            if dfinal["status"] != "SUCCEEDED" or draft is None:
                lines.append("\n## 规则 Skill 对话\n跳过：本次提炼没有产出规则版本。")
                results.append(("规则 Skill", False))
            else:
                results.append(("规则 Skill", check_rule_skill(api, admin, model, creator, draft, lines)))

    lines.append("\n## 结论\n")
    for name, ok in results:
        lines.append(f"- {name}：{'通过' if ok else '未通过，见上表'}")
    OUT.mkdir(parents=True, exist_ok=True)
    # 当天已有报告时追加序号，不覆盖之前的联调记录
    stem, n = f"{model['code']}-{dt.date.today().isoformat()}", 1
    report = OUT / f"{stem}.md"
    while report.exists():
        n += 1
        report = OUT / f"{stem}-{n}.md"
    report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"报告：{report}")
    return 0 if all(ok for _, ok in results) else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
