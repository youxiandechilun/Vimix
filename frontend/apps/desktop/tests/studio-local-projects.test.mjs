import assert from "node:assert/strict";
import { after, beforeEach, test } from "node:test";
import { resolve } from "node:path";
import { nextTick, ref } from "vue";
import { componentServer } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {useStudioLocalProjects}=await server.ssrLoadModule("/src/composables/use-studio-local-projects.ts");
const {emptyStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const storage=new Map(),previous=new Map();for(const [key,value]of Object.entries({localStorage:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value)},window:{}})){previous.set(key,Object.getOwnPropertyDescriptor(globalThis,key));Object.defineProperty(globalThis,key,{configurable:true,writable:true,value});}
after(()=>{for(const[key,descriptor]of previous){if(descriptor)Object.defineProperty(globalThis,key,descriptor);else delete globalThis[key];}});
beforeEach(()=>{storage.clear();storage.set("vimix.token","token-a");window.vimixDesktop=undefined;});
const settle=async()=>{for(let i=0;i<4;i++){await nextTick();await new Promise(resolve=>setImmediate(resolve));}};
const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return{promise,resolve,reject};};
const draft=script=>({...emptyStudio(),script});
const record=(script,time="2026-10-27T12:00:00Z",id=4)=>({version:1,savedAt:time,project:{id,title:"项目",document:draft(script)}});
function setup(context,overrides={}){
  const calls=[],callbacks=new Set(),quitCallbacks=new Set();let savedRecord=overrides.record??null;
  const native={settings:async()=>({directory:"E:\\project-tests",concurrency:3,retryCount:2}),readDraft:async id=>typeof savedRecord==="function"?savedRecord(id):savedRecord,
    saveDraft:async(id,title,document,token,directory)=>{calls.push({action:"draft",id,title,document:structuredClone(document),token,directory});return{savedAt:"2026-10-27T14:00:00Z"};},
    snapshots:async()=>[],pending:async()=>[],save:async(id,token,options)=>{calls.push({action:"snapshot",id,token,options});return{path:"snapshot",assets:2,shots:1,resumed:false,revision:"rev"};},open:async(id,revision)=>({path:`${id}/${revision}`}),saveCheckpoint:async()=>{},readCheckpoint:async()=>null,...overrides.native};
  window.vimixDesktop={localProjects:native,onLocalProjectSaveProgress:callback=>{callbacks.add(callback);return()=>callbacks.delete(callback);},onBeforeLocalProjectQuit:callback=>{quitCallbacks.add(callback);return()=>quitCallbacks.delete(callback);},chooseDirectory:async()=>"E:\\new-project-tests"};
  const options={projectId:ref(4),ownerId:ref(7),title:ref("项目"),document:ref(draft("云端当前稿")),revision:ref(3),updatedAt:ref("2026-10-27T11:00:00Z"),ready:ref(true),save:async()=>{calls.push({action:"sync"});return true;},...overrides.options};
  const host=mountComposableHost(context,()=>useStudioLocalProjects(options));return{...host.state,options,calls,native,callbacks,quitCallbacks,host};
}

test("仅较新且不同的本机草稿进入居中恢复候选，读取不修改当前稿或覆盖磁盘",async context=>{
  const s=setup(context,{record:record("未同步本机稿")});await settle();assert.equal(s.draftRecovery.value.document.script,"未同步本机稿");assert.equal(s.options.document.value.script,"云端当前稿");assert.equal(s.calls.filter(call=>call.action==="draft").length,0);
  assert.equal(await s.saveLocal(),null);assert.match(s.error.value,/先处理本地草稿/);
});

test("较旧的本机草稿不提示恢复，保留当前同步版本并保存本地",async context=>{
  const s=setup(context,{record:record("较旧的本机稿","2026-10-27T10:00:00Z")});await settle();assert.equal(s.draftRecovery.value,null);assert.equal(s.options.document.value.script,"云端当前稿");assert.equal(s.calls.at(-1).document.script,"云端当前稿");
});

test("明确恢复前先备份当前稿，备份成功才返回恢复内容；应用由调用方执行",async context=>{
  const s=setup(context,{record:record("未同步本机稿")});await settle();const restored=await s.resolveDraftRecovery(true);assert.equal(s.calls.at(-1).document.script,"云端当前稿");assert.equal(restored.script,"未同步本机稿");assert.equal(s.options.document.value.script,"云端当前稿");
  s.options.document.value=restored;await s.flushDraft();assert.equal(s.calls.at(-1).document.script,"未同步本机稿");assert.equal(s.draftRecovery.value,null);
});

test("备份失败不交出覆盖内容，取消恢复则主动保存当前版本",async context=>{
  let fail=true;const s=setup(context,{record:record("本机稿"),native:{saveDraft:async()=>{if(fail)throw Error("磁盘已满");return{savedAt:"saved"};}}});await settle();assert.equal(await s.resolveDraftRecovery(true),null);assert.equal(s.draftRecovery.value.document.script,"本机稿");assert.match(s.error.value,/磁盘已满/);
  fail=false;assert.equal(await s.resolveDraftRecovery(false),null);await settle();assert.equal(s.draftRecovery.value,null);assert.equal(s.options.document.value.script,"云端当前稿");
});

test("坏草稿和读取失败保留原文件，停止自动覆盖并阻止退出丢稿",async context=>{
  const s=setup(context,{native:{readDraft:async()=>{throw Error("本地草稿无法读取，请保留原文件");}}});await settle();s.options.document.value.script+="继续编辑";assert.equal(await s.flushDraft(),false);assert.equal(s.calls.filter(call=>call.action==="draft").length,0);
  await assert.rejects([...s.quitCallbacks][0](),/本机草稿未能保存/);
});

test("账号或项目切换后迟到本机读取不展示旧稿，订阅在卸载时清理",async context=>{
  const old=deferred();const s=setup(context,{record:id=>id===4?old.promise:record("项目乙云稿","2026-10-27T09:00:00Z",5)});await settle();storage.set("vimix.token","token-b");s.options.ownerId.value=8;s.options.projectId.value=5;s.options.document.value=draft("项目乙云稿");await settle();old.resolve(record("迟到的旧稿"));await settle();assert.equal(s.draftRecovery.value,null);assert.equal(s.options.document.value.script,"项目乙云稿");assert.ok(s.calls.filter(call=>call.action==="draft").every(call=>call.id===5&&call.token==="token-b"));
  s.host.unmount();assert.equal(s.callbacks.size,0);assert.equal(s.quitCallbacks.size,0);
});

test("保存到电脑先同步云稿，使用最新revision与用户选中媒体；等待不发生成请求",async context=>{
  const selectedMedia=ref([{shotId:"s1",imageCandidateId:21,videoCandidateId:22}]),s=setup(context,{options:{selectedMedia}});await settle();s.calls.length=0;
  s.options.save=async()=>{s.calls.push({action:"sync"});s.options.revision.value=4;return true;};const result=await s.saveLocal();assert.equal(result.assets,2);assert.equal(s.calls[0].action,"sync");const saved=s.calls.find(call=>call.action==="snapshot");assert.equal(saved.options.expectedRevision,4);assert.deepEqual(saved.options.selectedMedia,selectedMedia.value);assert.equal(saved.token,"token-a");
});

test("保存到电脑等待精确媒体解析，异步成功后只发送冻结稿的候选映射",async context=>{
  const gate=deferred(),s=setup(context,{options:{selectedMedia:()=>gate.promise}});await settle();s.calls.length=0;
  const saving=s.saveLocal();await settle();assert.equal(s.calls.filter(call=>call.action==="snapshot").length,0);
  const selected=[{shotId:"native-video",videoCandidateId:42}];gate.resolve(selected);assert.equal((await saving).assets,2);
  const call=s.calls.find(call=>call.action==="snapshot");assert.deepEqual(call.options.selectedMedia,selected);assert.equal(call.options.expectedRevision,3);
  selected[0].videoCandidateId=99;assert.equal(call.options.selectedMedia[0].videoCandidateId,42,"native request cannot retain the mutable resolver array");
});

test("媒体解析期间改稿或revision变化，不向本机保存混合版本也不返回成功",async context=>{
  for(const change of [s=>{s.options.document.value.script="解析期间新稿";},s=>{s.options.title.value="解析期间新标题";},s=>{s.options.revision.value++;}]){
    const gate=deferred(),s=setup(context,{options:{selectedMedia:()=>gate.promise}});await settle();s.calls.length=0;const saving=s.saveLocal();await settle();
    change(s);gate.resolve([{shotId:"old",videoCandidateId:21}]);assert.equal(await saving,null);assert.equal(s.calls.filter(call=>call.action==="snapshot").length,0);assert.match(s.error.value,/项目已变化/);s.host.unmount();
  }
});

test("媒体解析期间切项目、账号或目录，迟到解析不保存旧项目也不返回成功",async context=>{
  for(const change of [s=>{s.options.projectId.value=5;},s=>{storage.set("vimix.token","token-b");s.options.ownerId.value=8;},s=>{s.directory.value="E:\\other-backups";}]){
    const gate=deferred(),s=setup(context,{options:{selectedMedia:()=>gate.promise}});await settle();s.calls.length=0;const saving=s.saveLocal();await settle();
    change(s);await settle();gate.resolve([{shotId:"old",videoCandidateId:21}]);assert.equal(await saving,null);assert.equal(s.calls.filter(call=>call.action==="snapshot").length,0);assert.equal(s.saving.value,false);s.host.unmount();
  }
});

test("媒体解析失败保留错误，不以空媒体冒充完整备份",async context=>{
  const s=setup(context,{options:{selectedMedia:async()=>{throw Error("当前视频候选尚未完成映射");}}});await settle();s.calls.length=0;
  assert.equal(await s.saveLocal(),null);assert.equal(s.calls.filter(call=>call.action==="snapshot").length,0);assert.match(s.error.value,/候选尚未完成映射/);
});

test("退出握手立即flush最后一次编辑，清掉未到期防抖且卸载不重复写入",async context=>{
  const s=setup(context);await settle();s.calls.length=0;s.options.document.value.script="刚刚键入的最后一次编辑";await nextTick();await [...s.quitCallbacks][0]();assert.equal(s.calls.filter(call=>call.action==="draft").length,1);assert.equal(s.calls.at(-1).document.script,"刚刚键入的最后一次编辑");s.host.unmount();await settle();assert.equal(s.calls.filter(call=>call.action==="draft").length,1);
});

test("切换项目后旧保存结束不能清除新项目忙态，旧进度不能覆盖当前保存",async context=>{
  const first=deferred(),second=deferred();let saves=0;const s=setup(context,{native:{save:async()=>++saves===1?first.promise:second.promise}});await settle();
  const old=s.saveLocal();await settle();s.options.projectId.value=5;await settle();const newer=s.saveLocal();await settle();assert.equal(s.saving.value,true);
  for(const callback of s.callbacks)callback({projectId:4,completed:9,total:9,resumed:false});assert.equal(s.progress.value.projectId,5);
  first.resolve({path:"old",assets:1,shots:1,revision:"old",resumed:false});await old;assert.equal(s.saving.value,true);assert.equal(s.progress.value.projectId,5);
  second.resolve({path:"new",assets:1,shots:1,revision:"new",resumed:false});await newer;assert.equal(s.saving.value,false);
});

test("恢复前备份等待期间当前稿变化，不能返回旧恢复稿覆盖后稿",async context=>{
  const gate=deferred();const s=setup(context,{record:record("较早的待恢复稿"),native:{saveDraft:async()=>gate.promise}});await settle();
  const restoring=s.resolveDraftRecovery(true);await settle();s.options.document.value.script="备份等待期间产生的新稿";await settle();gate.resolve({savedAt:"2026-10-27T14:00:00Z"});
  assert.equal(await restoring,null,"source edit during backup must invalidate the old recovery application");assert.equal(s.options.document.value.script,"备份等待期间产生的新稿");
  assert.equal(s.draftRecovery.value.document.script,"较早的待恢复稿");assert.match(s.error.value,/原恢复稿未应用/);
});

test("恢复前备份等待期间改标题，保留后来的标题及恢复候选",async context=>{
  const gate=deferred(),s=setup(context,{record:record("待恢复原稿"),native:{saveDraft:async()=>gate.promise}});await settle();const restoring=s.resolveDraftRecovery(true);await settle();
  s.options.title.value="等待期间的新标题";gate.resolve({savedAt:"saved"});assert.equal(await restoring,null);assert.equal(s.options.title.value,"等待期间的新标题");assert.equal(s.draftRecovery.value.document.script,"待恢复原稿");
});

test("恢复前备份等待期间恢复候选变化，不能应用已过时的确认结果",async context=>{
  const gate=deferred(),s=setup(context,{record:record("待恢复原稿"),native:{saveDraft:async()=>gate.promise}});await settle();const restoring=s.resolveDraftRecovery(true);await settle();
  s.draftRecovery.value.document.script="后来换成的恢复候选";gate.resolve({savedAt:"saved"});assert.equal(await restoring,null);assert.equal(s.options.document.value.script,"云端当前稿");assert.equal(s.draftRecovery.value.document.script,"后来换成的恢复候选");
});
