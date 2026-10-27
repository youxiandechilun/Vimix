import type { IpcMain, IpcMainInvokeEvent, WebContents } from "electron";
import { randomUUID } from "node:crypto";
import { createLocalProjectStore, type LocalProjectSaveOptions } from "./localProjects.js";

export function localProjectRendererAllowed(url:string,devServer:string|null,packagedFile:string){
  try{const source=new URL(url);if(devServer)return source.origin===new URL(devServer).origin;
    const expected=new URL(packagedFile);return source.protocol==="file:"&&source.host===expected.host&&source.pathname===expected.pathname&&!source.search;
  }catch{return false;}
}

/** The renderer can name an owned project or a revision; it cannot submit a download URL or file path to open. */
export function registerLocalProjectIpc(ipc:IpcMain,options:{apiBase:string;defaultDirectory:string;trustedRenderer:(url:string)=>boolean;openPath:(file:string)=>Promise<string>}){
  let current:{sender:IpcMainInvokeEvent["sender"];token:string}|null=null;
  const ready=new WeakSet<WebContents>(),quitRequests=new Map<string,{sender:WebContents;resolve:()=>void;reject:(error:Error)=>void}>();
  const store=createLocalProjectStore({...options,onProgress(progress,token){
    if(current?.token===token&&!current.sender.isDestroyed())current.sender.send("project:local-save-progress",progress);
  }});
  function checked(event:IpcMainInvokeEvent,token?:string){
    const url=event.senderFrame?.url??event.sender.getURL();
    if(!options.trustedRenderer(url))throw Error("项目操作来源无效");
    if(token!==undefined){if(typeof token!=="string"||!token)throw Error("请先登录");current={sender:event.sender,token};}
  }
  ipc.handle("project:local-settings",event=>{checked(event);return {directory:options.defaultDirectory,concurrency:3,retryCount:2};});
  ipc.handle("project:local-save",(event,id:number,token:string,settings?:LocalProjectSaveOptions)=>{checked(event,token);return store.save(id,token,settings);});
  ipc.handle("project:local-pending",(event,token:string,directory?:string|null)=>{checked(event,token);return store.pending(token,directory);});
  ipc.handle("project:local-snapshots",(event,token:string,directory?:string|null)=>{checked(event,token);return store.snapshots(token,directory);});
  ipc.handle("project:local-open",(event,id:number,revision:string,token:string,directory?:string|null)=>{checked(event,token);return store.open(id,revision,token,directory);});
  ipc.handle("project:local-open-directory",(event,token:string,directory?:string|null)=>{checked(event,token);return store.openDirectory(token,directory);});
  ipc.handle("project:local-save-draft",(event,id:number,title:string,document:unknown,token:string,directory?:string|null)=>{checked(event,token);return store.saveDraft(id,title,document,token,directory);});
  ipc.handle("project:local-read-draft",(event,id:number,token:string,directory?:string|null)=>{checked(event,token);return store.readDraft(id,token,directory);});
  ipc.handle("project:local-save-checkpoint",(event,id:number,episodeId:string|null,raw:string|null,token:string,directory?:string|null)=>{checked(event,token);return store.saveCheckpoint(id,episodeId,raw,token,directory);});
  ipc.handle("project:local-read-checkpoint",(event,id:number,episodeId:string|null,token:string,directory?:string|null)=>{checked(event,token);return store.readCheckpoint(id,episodeId,token,directory);});
  ipc.on("project:local-before-quit-ready",event=>{if(options.trustedRenderer(event.senderFrame?.url??event.sender.getURL()))ready.add(event.sender);});
  ipc.on("project:local-before-quit-result",(event,requestId:unknown,result:unknown)=>{
    if(typeof requestId!=="string")return;const pending=quitRequests.get(requestId);if(!pending||pending.sender!==event.sender)return;
    if(result&&typeof result==="object"&&"ok" in result&&result.ok===true)pending.resolve();else pending.reject(Error("本机草稿未能保存，请检查保存路径和磁盘空间"));
  });
  async function beforeQuit(sender:WebContents){
    if(!ready.has(sender))return;const requestId=randomUUID();let timer:ReturnType<typeof setTimeout>|undefined;
    try{await new Promise<void>((resolve,reject)=>{quitRequests.set(requestId,{sender,resolve,reject});timer=setTimeout(()=>reject(Error("本地项目仍在保存，请稍后再退出")),15_000);sender.send("project:local-before-quit",requestId);});}
    finally{clearTimeout(timer);quitRequests.delete(requestId);}
  }
  return {...store,beforeQuit,canFlush:(sender:WebContents)=>ready.has(sender)};
}
