import { app, BrowserWindow, dialog, ipcMain, session, shell } from "electron";
import { access, mkdir, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { runCapturePlan } from "./capture.js";

/**
 * Electron 主进程：无边框窗口、窗口控制、文件下载与抖音原站登录会话交接。
 * 渲染层只通过 preload 暴露的类型化 IPC 调用；采集会话 Cookie 由主进程直接交给业务后端，不回传渲染层。
 */
const here = path.dirname(fileURLToPath(import.meta.url));
const devServer = process.env.VIMIX_RENDERER_URL ?? (app.isPackaged ? null : "http://127.0.0.1:18173");
const apiBase = process.env.VIMIX_API_BASE ?? "http://127.0.0.1:18080";
let mainWindow: BrowserWindow | null = null;

function createWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 1586,
    height: 992,
    minWidth: 1200,
    minHeight: 760,
    frame: false,
    backgroundColor: "#f6faf7",
    show: false,
    webPreferences: {
      preload: path.join(here, "preload.mjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
    },
  });
  win.once("ready-to-show", () => win.show());
  win.on("maximize", () => win.webContents.send("window:state", { maximized: true }));
  win.on("unmaximize", () => win.webContents.send("window:state", { maximized: false }));
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith("https://")) void shell.openExternal(url);
    return { action: "deny" };
  });
  if (devServer) void win.loadURL(devServer);
  else void win.loadFile(path.join(here, "..", "dist", "index.html"));
  return win;
}

ipcMain.handle("window:minimize", (event) => BrowserWindow.fromWebContents(event.sender)?.minimize());
ipcMain.handle("window:toggle-maximize", (event) => {
  const win = BrowserWindow.fromWebContents(event.sender);
  if (!win) return false;
  if (win.isMaximized()) win.unmaximize();
  else win.maximize();
  return win.isMaximized();
});
ipcMain.handle("window:close", (event) => BrowserWindow.fromWebContents(event.sender)?.close());
ipcMain.handle("app:config", () => ({ apiBase, platform: process.platform, version: app.getVersion() }));

/** 下载受控签名地址到用户设置的下载目录；只接受业务后端地址。 */
ipcMain.handle("file:download", async (_event, url: unknown, fileName: unknown, directory: unknown) => {
  if (typeof url !== "string" || !url.startsWith(apiBase + "/api/v1/public/files/")) {
    return { ok: false, message: "下载地址无效" };
  }
  const safeName = String(fileName ?? "vimix-file").replace(/[\\/:*?"<>|]/g, "_").slice(0, 120) || "vimix-file";
  const dir = typeof directory === "string" && directory.trim() ? directory : app.getPath("downloads");
  try {
    const response = await fetch(url);
    if (!response.ok) return { ok: false, message: `下载失败（HTTP ${response.status}）` };
    await mkdir(dir, { recursive: true });
    const target = await uniquePath(dir, safeName);
    await writeFile(target, Buffer.from(await response.arrayBuffer()));
    return { ok: true, path: target };
  } catch {
    return { ok: false, message: "下载失败，请检查目录权限或磁盘空间" };
  }
});

/** 同名文件不覆盖：依次追加 (1)、(2)… */
async function uniquePath(dir: string, name: string): Promise<string> {
  const ext = path.extname(name);
  const base = name.slice(0, name.length - ext.length);
  for (let i = 0; i < 1000; i++) {
    const candidate = path.join(dir, i === 0 ? name : `${base} (${i})${ext}`);
    try {
      await access(candidate);
    } catch {
      return candidate;
    }
  }
  return path.join(dir, `${base}-${Date.now()}${ext}`);
}

ipcMain.handle("dialog:choose-directory", async (event, current: unknown) => {
  const win = BrowserWindow.fromWebContents(event.sender);
  const options = { properties: ["openDirectory", "createDirectory"] as Array<"openDirectory" | "createDirectory">,
    defaultPath: typeof current === "string" && current ? current : app.getPath("downloads") };
  const result = win ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options);
  return result.canceled ? null : result.filePaths[0] ?? null;
});

ipcMain.handle("app:default-download-dir", () => app.getPath("downloads"));

/** 本地缓存只含浏览器缓存（媒体预览等），不涉及素材、作品或服务端数据。 */
ipcMain.handle("cache:size", (event) => event.sender.session.getCacheSize());
ipcMain.handle("cache:clear", async (event) => {
  await event.sender.session.clearCache();
  return event.sender.session.getCacheSize();
});

/** 在系统浏览器打开支付页（只允许 http／https）。 */
ipcMain.handle("shell:open-external", async (_event, url: unknown) => {
  if (typeof url !== "string" || !/^https?:\/\//i.test(url)) return false;
  await shell.openExternal(url);
  return true;
});

ipcMain.handle("file:reveal", (_event, target: unknown) => {
  if (typeof target === "string") shell.showItemInFolder(target);
});

/**
 * 打开独立会话的抖音原站登录窗口；用户完成登录并关闭窗口后，主进程读取该会话 Cookie，
 * 携带当前用户令牌直接提交业务后端。渲染层只得到连接状态。
 */
ipcMain.handle("source:connect", async (event, userToken: unknown) => {
  if (typeof userToken !== "string" || !userToken) return { ok: false, message: "请先登录 Vimix" };
  const partition = `vimix-douyin-${Date.now()}`;
  const loginSession = session.fromPartition(partition, { cache: false });
  const parent = BrowserWindow.fromWebContents(event.sender) ?? undefined;
  const login = new BrowserWindow({
    width: 1100, height: 800, parent, modal: false, title: "连接抖音（在原站完成登录后关闭此窗口）",
    webPreferences: { session: loginSession, contextIsolation: true, nodeIntegration: false, sandbox: true },
  });
  const userAgent = login.webContents.getUserAgent();
  await login.loadURL("https://www.douyin.com/");
  await new Promise<void>((resolve) => login.once("closed", () => resolve()));
  const cookies = await loginSession.cookies.get({ domain: "douyin.com" });
  const cookie = cookies.map((c) => `${c.name}=${c.value}`).join("; ");
  await loginSession.clearStorageData();
  if (!cookies.some((c) => c.name === "sessionid" || c.name === "sessionid_ss")) {
    return { ok: false, message: "未检测到登录会话，请在原站完成扫码登录后再关闭窗口" };
  }
  try {
    const response = await fetch(`${apiBase}/api/v1/source-connection`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${userToken}` },
      body: JSON.stringify({ cookie, userAgent }),
    });
    return response.ok ? { ok: true } : { ok: false, message: "会话交接失败" };
  } catch {
    return { ok: false, message: "业务服务不可达" };
  }
});

app.whenReady().then(async () => {
  mainWindow = createWindow();
  const plan = process.env.VIMIX_CAPTURE_PLAN;
  if (plan) {
    await runCapturePlan(mainWindow, plan);
    app.quit();
  }
});

app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
