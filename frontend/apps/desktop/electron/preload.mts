import { contextBridge, ipcRenderer } from "electron";

/** 渲染层可用的最小 IPC 面：窗口控制、配置、下载、抖音会话交接。不暴露 Node 或任意通道。 */
const api = {
  minimize: (): Promise<void> => ipcRenderer.invoke("window:minimize"),
  toggleMaximize: (): Promise<boolean> => ipcRenderer.invoke("window:toggle-maximize"),
  close: (): Promise<void> => ipcRenderer.invoke("window:close"),
  config: (): Promise<{ apiBase: string; platform: string; version: string }> => ipcRenderer.invoke("app:config"),
  download: (url: string, fileName: string, directory?: string | null): Promise<{ ok: boolean; path?: string; message?: string }> =>
    ipcRenderer.invoke("file:download", url, fileName, directory ?? null),
  reveal: (target: string): Promise<void> => ipcRenderer.invoke("file:reveal", target),
  openExternal: (url: string): Promise<boolean> => ipcRenderer.invoke("shell:open-external", url),
  chooseDirectory: (current?: string | null): Promise<string | null> => ipcRenderer.invoke("dialog:choose-directory", current ?? null),
  defaultDownloadDir: (): Promise<string> => ipcRenderer.invoke("app:default-download-dir"),
  cacheSize: (): Promise<number> => ipcRenderer.invoke("cache:size"),
  clearCache: (): Promise<number> => ipcRenderer.invoke("cache:clear"),
  connectDouyin: (userToken: string, options?: { accountId?: number; label?: string; mode?: "login" | "verify"; method?: "scan" | "password" }): Promise<{ ok: boolean; message?: string; accountId?: number; needsVerification?: boolean }> =>
    ipcRenderer.invoke("source:connect", userToken, options),
  disconnectDouyin: (userToken: string, accountId: number): Promise<{ ok: boolean; message?: string }> =>
    ipcRenderer.invoke("source:disconnect", userToken, accountId),
  onWindowState: (listener: (state: { maximized: boolean }) => void): void => {
    ipcRenderer.on("window:state", (_event, state: { maximized: boolean }) => listener(state));
  },
};

contextBridge.exposeInMainWorld("vimixDesktop", api);
