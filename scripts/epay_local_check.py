"""易支付本机联调（假网关）：验证跳转签名、主动查询到账、异步通知到账与篡改拒绝，结束后恢复原支付通道。

假网关实现通用 epay 协议的 submit.php／api.php 并按同一 MD5 规则签名；不代表任何真实平台已联调通过。
用法：python scripts\\epay_local_check.py --run（需 backend 已启动，仅 local）
"""

from __future__ import annotations

import hashlib
import argparse
import json
import sys
import threading
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from local_e2e import BASE, OPENER, Api  # noqa: E402
from real_model_check import AdminApi  # noqa: E402
from acceptance_support import add_run_flag, require_run, development_credentials

KEY = "local-epay-test-key"
PID = "1001"
PORT = 18099
paid: dict[str, str] = {}
submitted: dict[str, dict] = {}


def sign(params: dict) -> str:
    text = "&".join(f"{k}={params[k]}" for k in sorted(params) if k not in ("sign", "sign_type") and params[k] not in ("", None))
    return hashlib.md5((text + KEY).encode("utf-8")).hexdigest()


class Gateway(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        url = urllib.parse.urlparse(self.path)
        q = {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
        if url.path == "/submit.php":
            ok = q.get("sign") == sign(q) and q.get("pid") == PID
            submitted[q.get("out_trade_no", "")] = q | {"_sign_ok": ok}
            self._reply(200, "<html>fake epay</html>", "text/html")
        elif url.path == "/api.php" and q.get("act") == "order":
            if q.get("key") != KEY or q.get("pid") != PID:
                self._reply(200, json.dumps({"code": -1, "msg": "KEY校验失败"}))
                return
            no = q.get("out_trade_no", "")
            info = submitted.get(no, {})
            self._reply(200, json.dumps({"code": 1, "out_trade_no": no, "trade_no": paid.get(no, ""), "pid": PID,
                                         "money": info.get("money", "0"), "status": "1" if no in paid else "0"}))
        else:
            self._reply(404, "not found")

    def _reply(self, status, body, ctype="application/json"):
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", ctype + "; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def notify(order_no: str, money: str, tamper: bool = False) -> str:
    params = {"pid": PID, "trade_no": "N" + order_no, "out_trade_no": order_no, "type": "alipay", "name": "积分包",
              "money": money, "trade_status": "TRADE_SUCCESS"}
    params["sign"] = sign(params)
    params["sign_type"] = "MD5"
    if tamper:
        params["money"] = "0.01"
    url = BASE + "/payments/callback/epay/notify?" + urllib.parse.urlencode(params)
    with OPENER.open(urllib.request.Request(url, method="GET"), timeout=30) as r:
        return r.read().decode("utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    add_run_flag(parser)
    args = parser.parse_args()
    require_run(parser, args)
    sys.stdout.reconfigure(encoding="utf-8")
    admin = AdminApi()
    username, password = development_credentials(admin=True)
    admin.token = admin.ok("POST", "/auth/login", {"username": username, "password": password})["token"]
    before = next(c for c in admin.ok("GET", "/payment-channels") if c["channel"] == "ONLINE")
    # 密钥不会从接口返回，已存在的易支付配置不能在联调后无损恢复。
    if before["provider"] == "EPAY":
        print("当前已配置易支付，本机假网关联调不会覆盖该配置；请使用未配置或开发沙箱的本机环境。")
        return 1
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Gateway)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    results: list[tuple[str, bool, str]] = []
    try:
        admin.ok("PUT", "/payment-channels/ONLINE", {"provider": "EPAY", "status": "ACTIVE", "merchantId": PID,
                                                      "secret": KEY, "reason": "本机易支付假网关联调",
                                                      "config": {"gateway": f"http://127.0.0.1:{PORT}/", "payTypes": ["alipay", "wxpay"],
                                                                 "notifyBaseUrl": "http://127.0.0.1:18080"}})
        api = Api()
        username, password = development_credentials()
        api.token = api.ok("POST", "/auth/login/password", {"identifier": username, "password": password})["token"]
        overview = api.ok("GET", "/credits")
        results.append(("支付状态", overview["payment"]["provider"] == "EPAY" and overview["payment"]["payTypes"] == ["alipay", "wxpay"],
                        json.dumps(overview["payment"], ensure_ascii=False)))
        pkg = overview["packages"][0]
        before_avail = int(overview["summary"]["availableMicro"])

        # A：跳转支付 + 主动查询到账
        o1 = api.ok("POST", "/orders/credit-package", {"skuVersionId": pkg["id"], "returnContext": "/settings/membership"})
        start = api.ok("POST", f"/orders/{o1['orderNo']}/pay", {"type": "alipay"})
        urllib.request.urlopen(start["payUrl"], timeout=10).read()
        results.append(("跳转签名", submitted.get(o1["orderNo"], {}).get("_sign_ok") is True, start["payUrl"][:80] + "…"))
        results.append(("未付不到账", api.ok("GET", f"/orders/{o1['orderNo']}")["status"] == "PAYING", "查询返回 status=0"))
        paid[o1["orderNo"]] = "Q" + o1["orderNo"]
        import time
        time.sleep(6)  # 同一订单查询节流 5 秒
        s1 = api.ok("GET", f"/orders/{o1['orderNo']}")
        results.append(("主动查询到账", s1["status"] == "CREDITED", s1["status"]))

        # B：异步通知到账、篡改拒绝、重复通知幂等
        o2 = api.ok("POST", "/orders/credit-package", {"skuVersionId": pkg["id"], "returnContext": "/settings/membership"})
        api.ok("POST", f"/orders/{o2['orderNo']}/pay", {"type": "wxpay"})
        money = submitted.get(o2["orderNo"], {}).get("money") or f"{pkg['priceMinor'] / 100:.2f}"
        results.append(("篡改通知拒绝", notify(o2["orderNo"], money, tamper=True) == "fail", "money 改为 0.01"))
        results.append(("通知到账", notify(o2["orderNo"], money) == "success"
                        and api.ok("GET", f"/orders/{o2['orderNo']}")["status"] == "CREDITED", "trade_status=TRADE_SUCCESS"))
        results.append(("重复通知幂等", notify(o2["orderNo"], money) == "success", "返回 success 且不重复入账"))
        after_avail = int(api.ok("GET", "/credits")["summary"]["availableMicro"])
        expected = before_avail + 2 * int(pkg["creditMicro"])
        results.append(("到账金额", after_avail == expected, f"可用 {before_avail / 1e6} → {after_avail / 1e6}（应为 {expected / 1e6}）"))
    finally:
        try:
            admin.ok("PUT", "/payment-channels/ONLINE", {"provider": before["provider"], "status": before["status"],
                                                          "merchantId": before["merchantId"], "secret": None,
                                                          "config": json.loads(before["configJson"]) if before.get("configJson") else None,
                                                          "reason": "联调结束，恢复原支付通道"})
        finally:
            server.shutdown()
            server.server_close()
    for name, ok, detail in results:
        print(f"{'通过' if ok else '未通过'}  {name}：{detail}")
    return 0 if all(ok for _, ok, _ in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
