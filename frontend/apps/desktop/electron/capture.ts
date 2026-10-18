import type { BrowserWindow } from "electron";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";

/**
 * P09 正式截图：按计划文件依次打开路由、等待渲染、在 1586×992 基准窗口截图保存。
 * 计划文件：{ "token": "...", "outDir": "...", "items": [{ "id": "UI-04", "route": "/workbench/1", "waitMs": 1500, "script": "可选的界面操作" }] }
 */
interface CaptureItem {
  id: string;
  route: string;
  waitMs?: number;
  script?: string;
  /** 以未登录状态打开（登录、注册页） */
  loggedOut?: boolean;
  /** 脚本执行后的等待时间（默认 900ms；脚本触发重新加载时需更长） */
  afterMs?: number;
}

interface CapturePlan {
  token: string;
  outDir: string;
  items: CaptureItem[];
}

function isPlan(value: unknown): value is CapturePlan {
  if (!value || typeof value !== "object") return false;
  const v = value as Record<string, unknown>;
  return typeof v.token === "string" && typeof v.outDir === "string" && Array.isArray(v.items);
}

export async function runCapturePlan(win: BrowserWindow, planFile: string): Promise<void> {
  const parsed: unknown = JSON.parse(await readFile(planFile, "utf8"));
  if (!isPlan(parsed)) throw new Error("截图计划格式错误");
  await mkdir(parsed.outDir, { recursive: true });
  win.setContentSize(1586, 992);
  await new Promise<void>((resolve) => win.webContents.once("did-finish-load", () => resolve()));
  const load = async (hash: string, loggedIn: boolean): Promise<void> => {
    // 加载事件可能因渲染进程异常丢失：最多等待 20 秒后继续，避免整轮截图卡死
    const loaded = Promise.race([new Promise<void>((resolve) => win.webContents.once("did-finish-load", () => resolve())),
      new Promise<void>((resolve) => setTimeout(resolve, 20_000))]);
    // 每张截图都重新加载，避免上一张的弹层、展开状态残留；令牌在启动时读取
    await win.webContents.executeJavaScript(loggedIn
      ? `localStorage.setItem("vimix.token", ${JSON.stringify(parsed.token)}); window.location.hash = ${JSON.stringify(hash)}; true`
      : `localStorage.removeItem("vimix.token"); window.location.hash = ${JSON.stringify(hash)}; true`);
    win.webContents.reload();
    await loaded;
  };
  for (const item of parsed.items) {
    await load("#" + item.route, !item.loggedOut);
    await new Promise((resolve) => setTimeout(resolve, item.waitMs ?? 1800));
    if (item.script) {
      await win.webContents.executeJavaScript(`(async () => { ${item.script} })()`).catch(() => undefined);
    }
    if (item.script || item.afterMs) await new Promise((resolve) => setTimeout(resolve, item.afterMs ?? 900));
    const image = await win.webContents.capturePage();
    // 统一输出 1586×992 基准尺寸，消除系统缩放差异，便于与设计图逐张对照
    const size = image.getSize();
    const normalized = size.width === 1586 ? image : image.resize({ width: 1586, height: 992, quality: "best" });
    await writeFile(path.join(parsed.outDir, `${item.id}.png`), normalized.toPNG());
  }
}
