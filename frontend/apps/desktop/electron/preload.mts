import { contextBridge, ipcRenderer } from "electron";

const beforeLocalProjectQuit=new Set<()=>Promise<unknown>|unknown>();
ipcRenderer.on("project:local-before-quit",async(_event,requestId:string)=>{
  try{for(const callback of beforeLocalProjectQuit)await callback();ipcRenderer.send("project:local-before-quit-result",requestId,{ok:true});}
  catch{ipcRenderer.send("project:local-before-quit-result",requestId,{ok:false});}
});
window.addEventListener("DOMContentLoaded",()=>ipcRenderer.send("project:local-before-quit-ready"),{once:true});

/** 渲染层可用的最小 IPC 面：窗口控制、配置、下载、抖音会话交接。不暴露 Node 或任意通道。 */
const api = {
  minimize: (): Promise<void> => ipcRenderer.invoke("window:minimize"),
  toggleMaximize: (): Promise<boolean> => ipcRenderer.invoke("window:toggle-maximize"),
  close: (): Promise<void> => ipcRenderer.invoke("window:close"),
  config: (): Promise<{ apiBase: string; platform: string; version: string }> => ipcRenderer.invoke("app:config"),
  download: (url: string, fileName: string, directory?: string | null): Promise<{ ok: boolean; path?: string; message?: string }> =>
    ipcRenderer.invoke("file:download", url, fileName, directory ?? null),
  exportProject: (projectId: number, userToken: string, fileName: string, directory?: string | null): Promise<{ ok: boolean; path?: string; message?: string }> =>
    ipcRenderer.invoke("project:export", projectId, userToken, fileName, directory ?? null),
  localProjects: {
    settings: () => ipcRenderer.invoke("project:local-settings"),
    save: (projectId:number,token:string,options?:{directory?:string|null;concurrency?:number;retryCount?:number;expectedRevision?:number;selectedMedia?:{shotId:string;imageCandidateId?:number;videoCandidateId?:number}[]}) => ipcRenderer.invoke("project:local-save",projectId,token,options),
    pending: (token:string,directory?:string|null) => ipcRenderer.invoke("project:local-pending",token,directory),
    snapshots: (token:string,directory?:string|null) => ipcRenderer.invoke("project:local-snapshots",token,directory),
    open: (projectId:number,revision:string,token:string,directory?:string|null) => ipcRenderer.invoke("project:local-open",projectId,revision,token,directory),
    openDirectory: (token:string,directory?:string|null) => ipcRenderer.invoke("project:local-open-directory",token,directory),
    saveDraft: (projectId:number,title:string,document:unknown,token:string,directory?:string|null) => ipcRenderer.invoke("project:local-save-draft",projectId,title,document,token,directory),
    readDraft: (projectId:number,token:string,directory?:string|null) => ipcRenderer.invoke("project:local-read-draft",projectId,token,directory),
    saveCheckpoint: (projectId:number,episodeId:string|null,raw:string|null,token:string,directory?:string|null) => ipcRenderer.invoke("project:local-save-checkpoint",projectId,episodeId,raw,token,directory),
    readCheckpoint: (projectId:number,episodeId:string|null,token:string,directory?:string|null) => ipcRenderer.invoke("project:local-read-checkpoint",projectId,episodeId,token,directory),
  },
  onLocalProjectSaveProgress: (listener:(progress:{projectId:number;completed:number;total:number;resumed:boolean})=>void) => {
    const receive=(_event:unknown,progress:{projectId:number;completed:number;total:number;resumed:boolean})=>listener(progress);
    ipcRenderer.on("project:local-save-progress",receive);return ()=>ipcRenderer.removeListener("project:local-save-progress",receive);
  },
  onBeforeLocalProjectQuit: (callback:()=>Promise<unknown>|unknown) => {beforeLocalProjectQuit.add(callback);return ()=>beforeLocalProjectQuit.delete(callback);},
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
