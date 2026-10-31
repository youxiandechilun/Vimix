"""Register the verified loopback speech service through Vimix's normal APIs.

Uses the administrator credentials supplied through VIMIX_ADMIN_*.
Credentials remain in process memory; the service token is read from private data/.
"""
from __future__ import annotations

from pathlib import Path
import argparse
import json
import os
import urllib.error
import urllib.request
import sys

ROOT = Path(__file__).resolve().parents[2]
BASE = "http://127.0.0.1:18080"
CODE = "local-qwen3-speech"
MODEL = "qwen3-tts-1.7b-local"
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def local_bootstrap(key: str) -> tuple[int, int]:
    """Local development provisioning, using the repository's DB configuration.

    Creates only this fixed loopback model. No admin/user credentials or sessions
    are created or changed; the audit identifies a local deployment explicitly.
    """
    sys.path.insert(0, str(ROOT / "database"))
    import manage_db
    target = manage_db.load_target(None)
    if target.environment != "local" or target.host not in ("127.0.0.1", "localhost", "::1"):
        raise RuntimeError("本机部署只允许操作local环境的回环数据库")
    env_name = "VIMIX_LOCAL_SPEECH_KEY"
    env_file = ROOT / "data/secrets/backend.env"
    content = env_file.read_text(encoding="utf-8") if env_file.is_file() else ""
    values = [line.partition("=")[2].strip() for line in content.splitlines() if line.startswith(env_name + "=")]
    if values and values != [key]:
        raise RuntimeError("已有本机配音凭据与服务不一致，请检查配置；未覆盖旧凭据")
    if not values:
        env_file.parent.mkdir(parents=True, exist_ok=True)
        with env_file.open("a", encoding="utf-8") as stream:
            stream.write(("\n" if content and not content.endswith("\n") else "") + f"{env_name}={key}\n")
    connection = manage_db.connect(target, with_database=True)
    try:
        connection.begin()
        with connection.cursor() as cursor:
            cursor.execute("SELECT id FROM model_connection WHERE api_key_env=%s FOR UPDATE", (env_name,))
            rows = cursor.fetchall()
            if len(rows) > 1:
                raise RuntimeError("本机配音连接重复，请检查配置")
            if rows:
                connection_id = rows[0][0]
                cursor.execute("SELECT base_url FROM model_connection WHERE id=%s", (connection_id,))
                if cursor.fetchone()[0] != "http://127.0.0.1:18091/v1":
                    raise RuntimeError("已有同名连接指向其他服务，未修改")
            else:
                cursor.execute("INSERT INTO model_connection(display_name,base_url,api_key_env,created_at,updated_at) "
                    "VALUES(%s,%s,%s,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    ("本机GPU语音服务", "http://127.0.0.1:18091/v1", env_name))
                connection_id = cursor.lastrowid
            cursor.execute("SELECT id,kind,protocol,connection_id,model_id FROM model_config WHERE code=%s FOR UPDATE", (CODE,))
            existing = cursor.fetchone()
            if existing:
                model_id = existing[0]
                if existing[1:] != ("SPEECH", "openai-speech", connection_id, MODEL):
                    raise RuntimeError("已有模型代码被其他配置使用，未修改")
            else:
                cursor.execute("INSERT INTO model_config(code,display_name,kind,protocol,provider,connection_id,base_url,api_key_env,"
                    "model_id,accepts_images,input_types,supports_cancel,usage_mapping_version,enabled,is_default,is_dev,created_at,updated_at) "
                    "VALUES(%s,%s,'SPEECH','openai-speech',%s,%s,%s,%s,%s,0,'text',0,'local-speech-v1',0,0,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    (CODE, "本机 Qwen3-TTS 1.7B · GPU中文口播", "本机GPU语音服务", connection_id,
                     "http://127.0.0.1:18091/v1", env_name, MODEL))
                model_id = cursor.lastrowid
            cursor.execute("SELECT unit_price_micro FROM model_price_version WHERE model_config_id=%s ORDER BY version_no DESC LIMIT 1", (model_id,))
            price = cursor.fetchone()
            if price and price[0] != 0:
                raise RuntimeError("已有本机模型存在不同定价，未修改")
            if not price:
                cursor.execute("INSERT INTO model_price_version(model_config_id,version_no,unit_price_micro,cost_evidence,effective_at,enabled,created_at) "
                    "VALUES(%s,1,0,%s,UTC_TIMESTAMP(3),1,UTC_TIMESTAMP(3))", (model_id, "本机GPU配音，免积分，无云端调用"))
            cursor.execute("UPDATE model_config SET enabled=1,updated_at=UTC_TIMESTAMP(3) WHERE id=%s", (model_id,))
            cursor.execute("INSERT INTO audit_log(admin_id,action,target_type,target_id,reason,detail,created_at) "
                "VALUES(NULL,'LOCAL_SPEECH_DEPLOY','model',%s,%s,%s,UTC_TIMESTAMP(3))",
                (str(model_id), "按用户要求部署本机GPU语音模型", "本机部署脚本登记固定回环服务及0价；未修改用户、会话或其他模型"))
        connection.commit()
        return model_id, connection_id
    except BaseException:
        connection.rollback()
        raise
    finally:
        connection.close()


class Api:
    def __init__(self):
        self.token = None

    def ok(self, method, path, body=None):
        headers = {"Content-Type": "application/json; charset=utf-8"}
        if self.token:
            headers["Authorization"] = f"Bearer {self.token}"
        request = urllib.request.Request(BASE + path, method=method, headers=headers,
                    data=None if body is None else json.dumps(body, ensure_ascii=False).encode())
        try:
            with OPENER.open(request, timeout=30) as response:
                value = json.load(response)
        except urllib.error.HTTPError as error:
            value = json.load(error)
        if value.get("code") != "OK":
            raise RuntimeError(f"{method} {path}: {value.get('code')}: {value.get('message')}")
        return value.get("data")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", action="store_true", help="显式登记本机模型/价格配置；不启动生成任务")
    parser.add_argument("--select-demo", action="store_true", help="Select local ASR and TTS for the local development account")
    parser.add_argument("--local-bootstrap", action="store_true", help="Provision only the fixed loopback model through the existing local database configuration")
    args = parser.parse_args()
    if not args.run:
        parser.error("登记模型配置必须显式指定 --run，先阅读 integrations/speech/README.md")
    # The deployment must have completed an actual CUDA smoke test first.
    proof = ROOT / "data/temporary/local-speech-gpu-proof.json"
    if not proof.is_file() or json.loads(proof.read_text(encoding="utf-8")).get("device") != "cuda:0":
        raise RuntimeError("请先完成CUDA口播实际生成验证，再启用客户端模型")
    with OPENER.open("http://127.0.0.1:18091/health", timeout=5) as response:
        if json.load(response).get("model") != MODEL:
            raise RuntimeError("本机配音服务未就绪")
    key = (ROOT / "data/secrets/local-speech-token.txt").read_text(encoding="utf-8").strip()
    if args.local_bootstrap:
        model_id, connection_id = local_bootstrap(key)
        print(json.dumps({"configured": True, "modelId": model_id, "connectionId": connection_id,
                          "unitPriceMicro": 0, "userPreferencesChanged": False}, ensure_ascii=False))
        return
    admin = Api()
    password = os.environ.get("VIMIX_ADMIN_PASSWORD")
    if not password:
        raise RuntimeError("请通过 VIMIX_ADMIN_PASSWORD 提供管理员密码，或在本机开发环境显式使用 --local-bootstrap")
    admin.token = admin.ok("POST", "/api/admin/auth/login", {
        "username": os.environ.get("VIMIX_ADMIN_USERNAME", "admin"),
        "password": password})["token"]
    connection = next((item for item in admin.ok("GET", "/api/admin/model-connections")
                        if item["baseUrl"].rstrip("/") == "http://127.0.0.1:18091/v1"), None)
    if connection is None:
        connection = admin.ok("POST", "/api/admin/model-connections", {"id": 0, "displayName": "本机GPU语音服务",
            "baseUrl": "http://127.0.0.1:18091/v1", "apiKey": key, "reason": "部署本机Qwen3-TTS GPU配音"})
    all_models = admin.ok("GET", "/api/admin/models")
    existing = next((item for item in all_models if item["model"]["code"] == CODE), None)
    if existing is None:
        view = admin.ok("POST", "/api/admin/models", {"model": {"id": 0, "code": CODE,
            "displayName": "本机 Qwen3-TTS 1.7B · GPU中文口播", "kind": "SPEECH", "protocol": "openai-speech",
            "provider": "本机GPU语音服务", "baseUrl": "http://127.0.0.1:18091/v1", "modelId": MODEL,
            "connectionId": connection["id"], "acceptsImages": False, "inputTypes": "text", "supportsCancel": False,
            "usageMappingVersion": "local-speech-v1", "enabled": False, "isDev": False},
            "reason": "部署已通过CUDA实测的本机中文配音"})
        model_id = view["model"]["id"]
    else:
        model_id = existing["model"]["id"]
    view = next(item for item in admin.ok("GET", "/api/admin/models") if item["model"]["id"] == model_id)
    if not any(price.get("enabled") and price.get("unitPriceMicro") == 0 for price in view.get("prices", [])):
        admin.ok("POST", f"/api/admin/models/{model_id}/prices", {"unitPricePointsDecimal": 0,
            "costEvidence": "本机GPU模型，不调用收费云服务", "reason": "本机配音免积分"})
    if not view["model"].get("enabled"):
        admin.ok("POST", f"/api/admin/models/{model_id}/enabled", {"enabled": True, "reason": "启用本机GPU配音"})
    if args.select_demo:
        sys.path.insert(0, str(ROOT / "scripts"))
        from acceptance_support import development_credentials
        username, password = development_credentials()
        user = Api()
        user.token = user.ok("POST", "/api/v1/auth/login/password", {"identifier": username, "password": password})["token"]
        user.ok("PUT", "/api/v1/models/preferences/SPEECH", {"modelId": model_id, "reasoningEffort": None})
        user.ok("PUT", "/api/v1/models/preferences/TRANSCRIPTION", {"modelId": None, "reasoningEffort": None})
    print(json.dumps({"configured": True, "modelId": model_id, "connectionId": connection["id"],
                      "unitPriceMicro": 0, "selectedForDemo": args.select_demo}, ensure_ascii=False))


if __name__ == "__main__":
    main()
