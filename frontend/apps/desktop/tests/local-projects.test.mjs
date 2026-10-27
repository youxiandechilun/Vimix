import assert from "node:assert/strict";
import { test } from "node:test";
import { createServer } from "node:http";
import { createHash } from "node:crypto";
import { mkdtemp, mkdir, readFile, readdir, rm, symlink, writeFile } from "node:fs/promises";
import path from "node:path";
import os from "node:os";
import ts from "typescript";
const source=await readFile(path.resolve(import.meta.dirname,"../electron/localProjects.ts"),"utf8");
const compiled=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2023,module:ts.ModuleKind.ESNext}}).outputText;
const {createLocalProjectStore}=await import(`data:text/javascript;base64,${Buffer.from(compiled).toString("base64")}`);
const digest=value=>createHash("sha256").update(value).digest("hex"),accountFolder=root=>path.join(root,digest("7").slice(0,32));
async function temporary(context){const root=await mkdtemp(path.join(os.tmpdir(),"vimix-local-project-"));context.after(async()=>{const resolved=path.resolve(root);assert.ok(resolved.startsWith(path.join(path.resolve(os.tmpdir()),"vimix-local-project-")));await rm(resolved,{recursive:true,force:true});});return root;}
async function fixture(context,extra={}){
  const directory=await temporary(context),requests=[],mediaCounts=new Map(),bytes=new Map([[1,Buffer.from("owned-image")],[2,Buffer.from("owned-video")]]);
  const project={id:4,title:'项目 <script>alert("x")</script>',scriptText:"原始剧本",characters:[{id:"c1",name:"人物",description:"设定",imageUrl:"asset:11"}],scenes:[],props:[],storyboards:[{id:"s1",title:"第一镜",durationSeconds:6,prompt:"<img src=x onerror=alert(1)>",videoTaskId:"22"}],document:{schemaVersion:1,script:"原始剧本",assets:[],shots:[]}};
  const state={failVideo:false,failures:0,badMime:false,mutateManifest:null,delay:0,...extra};let active=0,peak=0;
  const server=createServer((request,response)=>{requests.push({url:request.url,method:request.method,authorization:request.headers.authorization});
    if(state.offline){response.writeHead(503);response.end();return;}
    const json=data=>{response.writeHead(200,{"Content-Type":"application/json"});response.end(JSON.stringify({code:"OK",data}));};
    if(request.url==="/api/v1/me")return json({id:7});
    if(request.url==="/api/v1/projects/4/studio/local-snapshot"){
      const resources=[{key:"asset:11",name:"asset-11.png",mimeType:"image/png",id:1},{key:"candidate:22",name:"video-22.mp4",mimeType:"video/mp4",id:2}].map(item=>({key:item.key,name:item.name,mimeType:item.mimeType,size:bytes.get(item.id).length,sha256:digest(bytes.get(item.id)),url:`http://127.0.0.1:${server.address().port}/api/v1/public/files/${item.id}?sig=rotating-${requests.length}`}));
      const manifest={userId:7,projectId:4,revision:3,project,tasks:[{id:"22",status:"SUCCEEDED",resultUrl:"candidate:22"}],resources};state.mutateManifest?.(manifest);return json(manifest);
    }
    const id=Number(new URL(request.url,"http://local").pathname.split("/").at(-1));if(!bytes.has(id)){response.writeHead(404);response.end();return;}
    mediaCounts.set(id,(mediaCounts.get(id)??0)+1);
    if(id===2&&state.failVideo||state.failures-->0){response.writeHead(503);response.end();return;}
    active++;peak=Math.max(peak,active);setTimeout(()=>{active--;const body=bytes.get(id);response.writeHead(200,{"Content-Type":state.badMime?"text/html":id===1?"image/png":"video/mp4","Content-Length":body.length});response.end(body);},state.delay);
  });await new Promise(resolve=>server.listen(0,"127.0.0.1",resolve));context.after(()=>{server.closeAllConnections();return new Promise(resolve=>server.close(resolve));});
  const progress=[],opened=[];const store=createLocalProjectStore({apiBase:`http://127.0.0.1:${server.address().port}`,defaultDirectory:directory,retryDelayMs:1,onProgress:value=>progress.push(value),openPath:async file=>{opened.push(file);return "";}});
  return {directory,store,state,project,requests,mediaCounts,progress,opened,bytes,get peak(){return peak;}};
}

test("真实目录格式、离线HTML、转义、版本列表和受控打开；保存不调用生成接口",async context=>{
  const f=await fixture(context),result=await f.store.save(4,"opaque-session",{expectedRevision:3});assert.equal(result.assets,2);assert.equal(result.shots,1);assert.equal(result.resumed,false);
  assert.match(result.revision,/^\d{4}-\d{2}-\d{2}T.*Z-[0-9a-f]{8}$/);assert.equal(path.dirname(result.path),path.join(accountFolder(f.directory),"4"));
  const names=await readdir(result.path);for(const name of ["complete.json","project.json","tasks.json","media-index.json","查看项目.html","media","pending.json"])assert.ok(names.includes(name));
  const html=await readFile(path.join(result.path,"查看项目.html"),"utf8");assert.match(html,/&lt;script&gt;/);assert.doesNotMatch(html,/<script>/);assert.match(html,/default-src 'none'/);assert.match(html,/<video controls/);assert.doesNotMatch(html,/https?:\/\//);
  const index=JSON.parse(await readFile(path.join(result.path,"media-index.json"),"utf8"));assert.equal(Object.keys(index).length,2);assert.deepEqual(await readFile(path.join(result.path,index["asset:11"])),f.bytes.get(1));
  f.state.offline=true;assert.equal((await f.store.snapshots("opaque-session")).length,1);assert.deepEqual(await f.store.pending("opaque-session"),[]);
  await f.store.open(4,result.revision,"opaque-session");assert.deepEqual(f.opened,[path.join(result.path,"查看项目.html")]);
  assert.ok(f.requests.every(request=>request.authorization==="Bearer opaque-session"));assert.ok(f.requests.every(request=>request.url.startsWith("/api/v1/me")||request.url.startsWith("/api/v1/projects/4/studio/local-snapshot")||request.url.startsWith("/api/v1/public/files/")));
  assert.equal(f.progress.at(-1).completed,2);assert.equal(f.store.hasPending(),false);
});

test("失败保留partial，签名地址变化仍恢复同版，仅下载缺少素材，修改项目另存新版",async context=>{
  const f=await fixture(context,{failVideo:true});await assert.rejects(f.store.save(4,"session",{concurrency:1,retryCount:0}),/已保留完整素材/);
  assert.equal(f.mediaCounts.get(1),1);assert.equal((await f.store.pending("session")).length,1);assert.equal((await f.store.snapshots("session")).length,0);
  const result=await (f.state.failVideo=false,f.store.save(4,"session",{concurrency:1,retryCount:0}));assert.equal(result.resumed,true);assert.equal(f.mediaCounts.get(1),1);assert.equal(f.mediaCounts.get(2),2);
  f.project.scriptText+="新增内容";const next=await f.store.save(4,"session");assert.notEqual(next.revision,result.revision);assert.equal(next.resumed,false);assert.equal((await f.store.snapshots("session")).length,2);
});

test("恢复时校验已下载字节，损坏素材重新下载；旧稿与完成版本不覆盖",async context=>{
  const f=await fixture(context,{failVideo:true});await assert.rejects(f.store.save(4,"session",{concurrency:1,retryCount:0}));
  const project=path.join(accountFolder(f.directory),"4"),partial=(await readdir(project)).find(name=>name.startsWith(".partial-"));
  const mediaFolder=path.join(project,partial,"media"),image=(await readdir(mediaFolder)).find(name=>name.endsWith(".png"));await writeFile(path.join(mediaFolder,image),"corrupt");
  f.state.failVideo=false;const result=await f.store.save(4,"session",{concurrency:1,retryCount:0});assert.equal(result.resumed,true);assert.equal(f.mediaCounts.get(1),2);
});

test("限制并发、503默认重试两次，类型错误不重试",async context=>{
  const f=await fixture(context,{failures:2,delay:15});await f.store.save(4,"session",{concurrency:1});assert.equal(f.mediaCounts.get(1),3);assert.equal(f.peak,1);
  f.project.scriptText+="第二版";f.state.badMime=true;const before=f.mediaCounts.get(1);await assert.rejects(f.store.save(4,"session",{concurrency:1}));assert.equal(f.mediaCounts.get(1),before+1);
  await assert.rejects(f.store.save(4,"session",{concurrency:7}),/下载设置/);await assert.rejects(f.store.save(4,"session",{retryCount:6}),/下载设置/);
});

test("所有者、跨域地址、穿越文件名、256MiB和摘要不合法均拒绝，不能打开partial或任意路径",async context=>{
  const f=await fixture(context);f.state.mutateManifest=manifest=>manifest.userId=8;await assert.rejects(f.store.save(4,"session"),/项目响应无效/);assert.equal(f.mediaCounts.size,0);
  for(const mutate of [manifest=>manifest.resources[0].url="https://outside.invalid/api/v1/public/files/1",manifest=>manifest.resources[0].name="../outside.png",manifest=>manifest.resources[0].size=256*1024*1024+1,manifest=>manifest.resources[0].sha256="x".repeat(64)]){
    f.state.mutateManifest=mutate;await assert.rejects(f.store.save(4,"session",{concurrency:1,retryCount:0}));assert.equal(f.mediaCounts.size,0);
  }
  await assert.rejects(f.store.open(4,"../../outside","session"));await assert.rejects(f.store.save(-1,"session"));assert.deepEqual(f.opened,[]);
});

test("账户哈希隔离并阻止项目目录符号链接越界",async context=>{
  const f=await fixture(context),outside=path.join(f.directory,"outside"),root=accountFolder(f.directory);await mkdir(outside);await mkdir(root);
  await symlink(outside,path.join(root,"4"),"junction");await assert.rejects(f.store.save(4,"session"),/不能是链接/);assert.deepEqual(await readdir(outside),[]);
  await assert.rejects(f.store.readDraft(4,"session"),/原文件/);assert.deepEqual(await f.store.snapshots("session"),[]);
});

test("草稿原子写入、上版备份、损坏原稿保护，读取等待同一队列完成",async context=>{
  const f=await fixture(context),first={script:"原稿",assets:[],shots:[]};assert.equal(await f.store.readDraft(4,"session"),null);
  await f.store.saveDraft(4,"项目",first,"session");await f.store.saveDraft(4,"项目",{...first,script:"更新"},"session");
  const file=path.join(accountFolder(f.directory),"4","autosave","draft.json");assert.equal(JSON.parse(await readFile(file+".previous","utf8")).project.document.script,"原稿");
  const pending=f.store.saveDraft(4,"项目",{...first,script:"最后"},"session");await pending;assert.equal((await f.store.readDraft(4,"session")).project.document.script,"最后");
  await writeFile(file,"broken original");await assert.rejects(f.store.saveDraft(4,"项目",first,"session"),/原文件/);assert.equal(await readFile(file,"utf8"),"broken original");
});

test("分镜checkpoint任务切换保留历史，null墓碑区分未保存，项目与剧集不一致不覆盖",async context=>{
  const f=await fixture(context),checkpoint=task=>JSON.stringify({version:1,inputSignature:JSON.stringify({projectId:4,episodeId:null}),chunks:[],results:[],cache:[],shotsSignature:"shots",singleRequestKey:task});
  assert.equal(await f.store.readCheckpoint(4,null,"session"),null);const stringId=JSON.parse(checkpoint("first"));stringId.inputSignature=JSON.stringify({projectId:"4",episodeId:null});await f.store.saveCheckpoint(4,null,JSON.stringify(stringId),"session");await f.store.saveCheckpoint(4,null,checkpoint("second"),"session");
  assert.equal(await f.store.readCheckpoint(4,null,"session"),checkpoint("second"));const folder=path.join(accountFolder(f.directory),"4","autosave");assert.equal((await readdir(folder)).filter(name=>name.includes(".archive-")).length,1);
  await f.store.saveCheckpoint(4,null,"null","session");assert.equal(await f.store.readCheckpoint(4,null,"session"),"null");assert.equal((await readdir(folder)).filter(name=>name.includes(".archive-")).length,2);
  await assert.rejects(f.store.saveCheckpoint(4,null,checkpoint("third").replace('"projectId\\":4','"projectId\\":5'),"session"));
  await assert.rejects(f.store.saveCheckpoint(4,"../episode",checkpoint("third"),"session"));assert.equal(await f.store.readCheckpoint(4,null,"session"),"null");
});
