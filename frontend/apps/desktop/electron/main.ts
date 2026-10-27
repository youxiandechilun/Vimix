import { app, BrowserWindow, dialog, ipcMain, shell } from "electron";
import { access, mkdir, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { runCapturePlan } from "./capture.js";
import { registerSourceAccountIpc } from "./sourceAccounts.js";
import { registerProjectExportIpc } from "./projectExport.js";
import { localProjectRendererAllowed, registerLocalProjectIpc } from "./localProjectIpc.js";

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
    backgroundColor: "#ffffff",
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

registerSourceAccountIpc(apiBase);
registerProjectExportIpc(ipcMain, apiBase, () => app.getPath("downloads"));

app.whenReady().then(async () => {
  const localProjects=registerLocalProjectIpc(ipcMain,{apiBase,defaultDirectory:path.join(app.getPath("documents"),"Vimix","项目"),
    trustedRenderer:url=>localProjectRendererAllowed(url,devServer,new URL("../dist/index.html",import.meta.url).href),
    openPath:file=>shell.openPath(file)});
  mainWindow = createWindow();
  // Finish the same queued writes before closing, as the source client's quit controller does.
  let flushing=false,closeAfterFlush=false;
  mainWindow.on("close",event=>{
    if(closeAfterFlush||(!localProjects.hasPending()&&!localProjects.canFlush(mainWindow!.webContents)))return;
    event.preventDefault();if(flushing)return;flushing=true;
    void (async()=>{try{
      let timeout:ReturnType<typeof setTimeout>|undefined;
      try{await Promise.race([(async()=>{if(mainWindow)await localProjects.beforeQuit(mainWindow.webContents);await localProjects.waitForWrites();})(),new Promise((_,reject)=>{timeout=setTimeout(()=>reject(Error("本地项目仍在保存，请稍后再退出")),15_000);})]);}
      finally{clearTimeout(timeout);}
      closeAfterFlush=true;mainWindow?.close();
    }catch(error){if(mainWindow&&!mainWindow.isDestroyed())await dialog.showMessageBox(mainWindow,{type:"error",title:"项目尚未保存完成",message:error instanceof Error?error.message:"本地项目保存失败，请重试后退出",buttons:["返回项目"]});}
    finally{flushing=false;}})();
  });
  const plan = process.env.VIMIX_CAPTURE_PLAN;
  if (plan) {
    await runCapturePlan(mainWindow, plan);
    app.quit();
  }
});

app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
