import assert from "node:assert/strict";
import { test } from "node:test";
import { readFile } from "node:fs/promises";
import path from "node:path";
import ts from "typescript";
const compile=source=>ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2023,module:ts.ModuleKind.ESNext}}).outputText;
const moduleUrl=source=>`data:text/javascript;base64,${Buffer.from(source).toString("base64")}`;
const store=moduleUrl(compile(await readFile(path.resolve(import.meta.dirname,"../electron/localProjects.ts"),"utf8")));
const ipcSource=compile(await readFile(path.resolve(import.meta.dirname,"../electron/localProjectIpc.ts"),"utf8")).replace('"./localProjects.js"',JSON.stringify(store));
const {registerLocalProjectIpc,localProjectRendererAllowed}=await import(moduleUrl(ipcSource));
function fixture(){const handlers=new Map(),listeners=new Map(),sent=[];
  const ipc={handle:(channel,callback)=>handlers.set(channel,callback),on:(channel,callback)=>listeners.set(channel,callback)};
  const owner={getURL:()=>"http://127.0.0.1:18173",isDestroyed:()=>false,send:(channel,...args)=>sent.push({channel,args})};
  const event={sender:owner,senderFrame:{url:owner.getURL()}};
  const store=registerLocalProjectIpc(ipc,{apiBase:"http://127.0.0.1:18080",defaultDirectory:"E:\\projects",trustedRenderer:url=>url===owner.getURL(),openPath:async()=>""});
  return{handlers,listeners,sent,owner,event,store};
}
test("本地项目IPC拒绝外部frame，原生默认目录独立于下载文件夹",()=>{
  const f=fixture(),settings=f.handlers.get("project:local-settings");assert.deepEqual(settings(f.event),{directory:"E:\\projects",concurrency:3,retryCount:2});
  assert.throws(()=>settings({...f.event,senderFrame:{url:"https://outside.invalid"}}),/来源无效/);
  assert.throws(()=>f.handlers.get("project:local-save")(f.event,4,""),/先登录/);
});
test("打包窗口允许本文件hash路由，拒绝其他file和无效来源；开发仅同origin",()=>{
  const file="file:///E:/Vimix/dist/index.html";assert.equal(localProjectRendererAllowed(file+"#/studio/4",null,file),true);
  assert.equal(localProjectRendererAllowed("file:///E:/Vimix/other.html",null,file),false);assert.equal(localProjectRendererAllowed("about:blank",null,file),false);
  assert.equal(localProjectRendererAllowed("invalid url",null,file),false);assert.equal(localProjectRendererAllowed("http://127.0.0.1:18173/studio/4","http://127.0.0.1:18173",file),true);
  assert.equal(localProjectRendererAllowed("http://127.0.0.1:18174/studio/4","http://127.0.0.1:18173",file),false);
});
test("退出握手只接受当前窗口和正确requestId，renderer失败时不允许关闭",async()=>{
  const f=fixture();assert.equal(f.store.canFlush(f.owner),false);await f.store.beforeQuit(f.owner);assert.equal(f.sent.length,0);
  f.listeners.get("project:local-before-quit-ready")(f.event);assert.equal(f.store.canFlush(f.owner),true);
  const pending=f.store.beforeQuit(f.owner),request=f.sent.at(-1);assert.equal(request.channel,"project:local-before-quit");let completed=false;pending.then(()=>completed=true);
  f.listeners.get("project:local-before-quit-result")({...f.event,sender:{}},request.args[0],{ok:true});await new Promise(resolve=>setImmediate(resolve));assert.equal(completed,false);
  f.listeners.get("project:local-before-quit-result")(f.event,request.args[0],{ok:true});await pending;assert.equal(completed,true);
  const failed=f.store.beforeQuit(f.owner);f.listeners.get("project:local-before-quit-result")(f.event,f.sent.at(-1).args[0],{ok:false});await assert.rejects(failed,/本机草稿未能保存/);
});
