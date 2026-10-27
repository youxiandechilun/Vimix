/// <reference types="vite/client" />

declare module "*.vue" {
  import type { DefineComponent } from "vue";
  const component: DefineComponent<Record<string, never>, Record<string, never>, unknown>;
  export default component;
}

interface VimixDesktopApi {
  localProjects?: {
    settings():Promise<{directory:string;concurrency:number;retryCount:number}>;
    save(projectId:number,token:string,options?:{directory?:string|null;concurrency?:number;retryCount?:number;expectedRevision?:number;selectedMedia?:{shotId:string;imageCandidateId?:number;videoCandidateId?:number}[]}):Promise<{path:string;assets:number;shots:number;resumed:boolean;revision:string}>;
    pending(token:string,directory?:string|null):Promise<{projectId:number;title:string;createdAt:string}[]>;
    snapshots(token:string,directory?:string|null):Promise<{projectId:number;title:string;revision:string;shots:number}[]>;
    open(projectId:number,revision:string,token:string,directory?:string|null):Promise<{path:string}>;
    openDirectory(token:string,directory?:string|null):Promise<{path:string}>;
    saveDraft(projectId:number,title:string,document:unknown,token:string,directory?:string|null):Promise<{savedAt:string}>;
    readDraft(projectId:number,token:string,directory?:string|null):Promise<{version:1;savedAt:string;project:{id:number;title:string;document:unknown}}|null>;
    saveCheckpoint(projectId:number,episodeId:string|null,raw:string|null,token:string,directory?:string|null):Promise<void>;
    readCheckpoint(projectId:number,episodeId:string|null,token:string,directory?:string|null):Promise<string|null>;
  };
  onLocalProjectSaveProgress?(listener:(progress:{projectId:number;completed:number;total:number;resumed:boolean})=>void):()=>void;
  onBeforeLocalProjectQuit?(callback:()=>Promise<unknown>|unknown):()=>void;
  minimize(): Promise<void>;
  toggleMaximize(): Promise<boolean>;
  close(): Promise<void>;
  config(): Promise<{ apiBase: string; platform: string; version: string }>;
  download(url: string, fileName: string, directory?: string | null): Promise<{ ok: boolean; path?: string; message?: string }>;
  exportProject?(projectId: number, userToken: string, fileName: string, directory?: string | null): Promise<{ ok: boolean; path?: string; message?: string }>;
  reveal(target: string): Promise<void>;
  openExternal(url: string): Promise<boolean>;
  chooseDirectory(current?: string | null): Promise<string | null>;
  defaultDownloadDir(): Promise<string>;
  cacheSize(): Promise<number>;
  clearCache(): Promise<number>;
  connectDouyin(userToken: string, options?: { accountId?: number; label?: string; mode?: "login" | "verify"; method?: "scan" | "password" }): Promise<{ ok: boolean; message?: string; accountId?: number; needsVerification?: boolean }>;
  disconnectDouyin(userToken: string, accountId: number): Promise<{ ok: boolean; message?: string }>;
  onWindowState(listener: (state: { maximized: boolean }) => void): void;
}

interface Window {
  vimixDesktop?: VimixDesktopApi;
}
