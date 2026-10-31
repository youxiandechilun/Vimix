import { existsSync, readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

/** 宿主运行配置：只来自环境变量与本机受控密钥文件，不接受业务请求修改。 */
export interface HostConfig {
  readonly port: number;
  readonly internalToken: string;
  readonly backendUrl: string;
  readonly unitsRoot: string;
  readonly environment: string;
  readonly skillsDir: string;
}

const here = path.dirname(fileURLToPath(import.meta.url));
const projectRoot = path.resolve(here, "..", "..");

/** 读取 data\secrets\host.env（KEY=VALUE），仅补充进程中尚未设置的变量；文件不入库、不打印。 */
function loadSecretFile(): void {
  const file = path.join(projectRoot, "data", "secrets", "host.env");
  if (!existsSync(file)) return;
  for (const line of readFileSync(file, "utf8").split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith("#")) continue;
    const eq = trimmed.indexOf("=");
    if (eq <= 0) continue;
    const key = trimmed.slice(0, eq).trim();
    const value = trimmed.slice(eq + 1).trim();
    if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(key) && process.env[key] === undefined) {
      process.env[key] = value;
    }
  }
}

export function loadConfig(): HostConfig {
  loadSecretFile();
  const environment = process.env.VIMIX_ENV ?? "local";
  const internalToken = process.env.VIMIX_INTERNAL_TOKEN ?? "local-internal-token-change-me";
  if (!internalToken.trim() || /[\r\n]/.test(internalToken)) throw new Error("VIMIX_INTERNAL_TOKEN 不能为空或含换行");
  if (environment !== "local" && internalToken.startsWith("local-")) {
    throw new Error("非本机环境必须配置独立的 VIMIX_INTERNAL_TOKEN");
  }
  const port = Number(process.env.VIMIX_AGENT_HOST_PORT ?? "18090");
  if (!Number.isSafeInteger(port) || port < 1 || port > 65535) throw new Error("VIMIX_AGENT_HOST_PORT 必须是有效端口");
  let backendUrl: URL;
  try { backendUrl = new URL(process.env.VIMIX_BACKEND_URL ?? "http://127.0.0.1:18080"); }
  catch { throw new Error("VIMIX_BACKEND_URL 必须是有效 HTTP 地址"); }
  if (!["http:", "https:"].includes(backendUrl.protocol) || backendUrl.username || backendUrl.password || backendUrl.search || backendUrl.hash) {
    throw new Error("VIMIX_BACKEND_URL 必须是无凭据、查询参数或片段的 HTTP 地址");
  }
  return {
    port,
    internalToken,
    backendUrl: backendUrl.href.replace(/\/+$/, ""),
    unitsRoot: path.resolve(process.env.VIMIX_DATA_DIR ?? path.join(projectRoot, "data"), "temporary", "agent-units"),
    environment,
    skillsDir: path.join(projectRoot, "agent-host", "skills"),
  };
}
