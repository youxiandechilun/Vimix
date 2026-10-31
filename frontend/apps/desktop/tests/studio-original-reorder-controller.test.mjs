import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { ref } from "vue";
import { componentServer,settle } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";
import * as kernel from "../src/creation/laoma-kernel.js";
import { rawShot } from "./fixtures/laoma-original-cases.mjs";

const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {useStudioAi}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
const {modelApi}=await server.ssrLoadModule("/src/api/modules.ts");
const {ApiError}=await server.ssrLoadModule("/src/api/http.ts");
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {parseScreenplay}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const {originalEditorFingerprint}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {validateOriginalReorderMessages}=await server.ssrLoadModule("/src/creation/original-repair-workflow.ts");
const plain=value=>JSON.parse(JSON.stringify(value));
const flush=async()=>{for(let n=0;n<12;n++)await settle();};
const until=async(condition,message)=>{for(let n=0;n<120;n++){if(condition())return;await settle();}assert.ok(condition(),message);};
const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return{promise,resolve,reject};};
const FIRST_RAW=" \ninvalid original raw：首轮原始回复保持原字节\n ";
const place="林夏与陈舟在客厅，姿态与持物未知";
function fixture(){
  const script="林夏：你好。\n陈舟：再见。",parsed=parseScreenplay(script),document={...emptyStudio(),script,analysedScript:script,storyboardSourceScript:script,beats:parsed.beats,
    assets:[{id:"c1",kind:"character",name:"林夏",description:"年轻女性",voiceDescription:"自然女声",assetId:11,imageUrl:"/c1.png"},
      {id:"c2",kind:"character",name:"陈舟",description:"年轻男性",voiceDescription:"自然男声",assetId:12,imageUrl:"/c2.png"},
      {id:"s1",kind:"scene",name:"客厅",description:"客厅",assetId:13,imageUrl:"/s1.png"}],
    settings:{...emptyStudio().settings,visualStyle:"真人写实",inference:{template:"标准分镜",preferredDuration:15,stateReviewMode:"fast"}}};
  const shots=[["你好。","林夏"],["再见。","陈舟"]].map(([text,speaker])=>{const shot=rawShot(text);shot.visual=kernel.ORIGINAL_SHARED.Sn;shot.timeline[0].action=kernel.ORIGINAL_SHARED.Sn;shot.timeline[0].speaker=speaker;
    Object.assign(shot.timeline[0].continuityState,{start:place,end:place});Object.assign(shot.structuredPrompt,{characters:["林夏","陈舟"],voiceBindings:[{character:"林夏",voice:"自然女声"},{character:"陈舟",voice:"自然男声"}],sceneState:place,continuity:place});return shot;});
  document.shots=projectOriginalShots(document,shots,["shot-1","shot-2"]);Object.assign(document.shots[0],{imageUrl:"/actual-first.png",imageCandidateId:17,videoUrl:"/actual-first.mp4",videoCandidateId:18});
  document.originalStoryboard={version:1,sourceScript:script,sourceRevision:3,template:"标准分镜",responseText:"原模型原始回包",rawShots:plain(shots),packed:{version:1,durationSeconds:15,rawShots:plain(shots),shots:plain(shots)},shotIds:["shot-1","shot-2"],editorFingerprint:originalEditorFingerprint(document.shots)};
  return readStudio(document);
}
function reply(numbers=[1,2]){return JSON.stringify({repairs:numbers.map(number=>({shot:number,shots:[{title:`镜头${number}重排`,sceneName:"客厅",timeline:[{nodeId:1,shotSize:"中景",camera:"固定",continuityState:{start:place,end:place,domain:"客厅|现实|D1"}}],structuredPrompt:{characters:["林夏","陈舟"],scenes:["客厅"],props:[]}}]}))});}
function quote(input){return{operation:input.operation,textModelId:3,reasoningEffort:"medium",maxPoints:50,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false,
  ...(input.parentTaskId?{parentTaskId:input.parentTaskId,continuationRequestId:`original_reorder_2_${input.parentTaskId}`,continuationBudgetMicro:49_000_000}:{})};}
function job(input,extra={}){return{taskId:input.parentTaskId?202:201,projectId:8,clientRequestId:input.clientRequestId,operation:input.operation,sourceRevision:input.expectedRevision,sourceScript:input.originalRequest.sourceScript,status:"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,result:{originalResponse:input.parentTaskId?reply():FIRST_RAW},originalRequest:plain(input.originalRequest),...(input.parentTaskId?{parentTaskId:input.parentTaskId}:{}),createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z",errorCode:null,errorMessage:null,...extra};}
async function setup(context,overrides={}){
  const previous=Object.getOwnPropertyDescriptor(globalThis,"localStorage"),storage=new Map([["vimix.token","reorder-controller-token"]]);
  Object.defineProperty(globalThis,"localStorage",{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)}});
  context.after(()=>{if(previous)Object.defineProperty(globalThis,"localStorage",previous);else delete globalThis.localStorage;});
  context.mock.method(modelApi,"preferences",async()=>[{kind:"TEXT",selectedModelId:3,reasoningEffort:"medium",options:[{id:3,code:"original-fixture-model",kind:"TEXT",displayName:"隔离文字模型",isDev:false,priceReady:true,priceVersionId:7,reasoningEfforts:["medium"]}]}]);
  const ownerId=ref(101),projectId=ref(8),revision=ref(3),document=ref(fixture()),calls={quote:[],run:[],get:[],recent:[],save:0,apply:[]},jobs=new Map();
  const transport={
    async quote(id,input,signal){calls.quote.push({id,input:plain(input),signal});return overrides.quote?overrides.quote(input,calls,signal):quote(input);},
    async run(id,input,signal){calls.run.push({id,input:plain(input),signal});const response=overrides.run?await overrides.run(input,calls,signal):job(input);jobs.set(response.taskId,plain(response));return response;},
    async get(id,taskId,signal){calls.get.push({id,taskId,signal});return overrides.get?overrides.get(taskId,calls,signal,jobs):plain(jobs.get(taskId));},
    async recent(id,signal){calls.recent.push({id,signal});return overrides.recent?overrides.recent(calls,jobs):[...jobs.values()].map(plain);},
  };
  let host,ai;const mount=()=>{host=mountComposableHost(context,()=>useStudioAi({ownerId,projectId,revision,document,transport,pollIntervalMs:overrides.pollIntervalMs??0,
    save:async()=>{calls.save++;revision.value++;return true;},apply:async(application,task)=>calls.apply.push({application:plain(application),task:plain(task)})}));ai=host.state;return ai;};mount();
  return{get ai(){return ai;},get host(){return host;},ownerId,projectId,revision,document,calls,storage,jobs,transport,
    remount(){host.unmount();return mount();},receipt(){const raw=storage.get("vimix.studio.ai.v1:101:8");return raw?JSON.parse(raw):null;},
    async start(){await ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);assert.equal(ai.operation.value,"ORIGINAL_STORYBOARD_REORDER");await ai.start();await flush();}};
}

test("显式首轮启动按原yC自动只修正一次，第二轮共用父预算并通过全局decoder后才可一次应用",async context=>{
  const s=await setup(context),before=plain(s.document.value);await s.start();await until(()=>s.ai.canApply.value,`${s.ai.error.value} ${s.ai.resultError.value}`);
  assert.equal(s.calls.run.length,2);const first=s.calls.run[0].input,second=s.calls.run[1].input;
  assert.equal(first.originalRequest.attempt,1);assert.equal(second.originalRequest.attempt,2);assert.equal(second.parentTaskId,201);assert.equal(second.clientRequestId,"original_reorder_2_201");assert.deepEqual(second.originalRequest.priorResponses,[FIRST_RAW]);assert.equal(second.originalRequest.flowKey,first.originalRequest.flowKey);
  for(const field of["textModelId","priceVersionId","reasoningEffort","maxPoints"])assert.equal(second[field],first[field]);assert.equal(second.maxPoints,50);
  assert.deepEqual(s.calls.quote.filter(call=>call.input.parentTaskId).map(call=>call.input),[{operation:"ORIGINAL_STORYBOARD_REORDER",textModelId:null,reasoningEffort:null,maxPoints:null,parentTaskId:201}]);
  await validateOriginalReorderMessages(second.originalRequest,{projectId:8,modelId:3,requestKey:second.clientRequestId,sourceScript:before.script,parentTaskId:201});
  assert.deepEqual(s.document.value,before);assert.equal(s.calls.apply.length,0);assert.equal(s.ai.activeJob.value.taskId,202);assert.equal(await s.ai.applyResult(),true);assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.apply.length,1);assert.equal(s.calls.apply[0].task.parentTaskId,201);assert.equal(s.calls.apply[0].application.shots.length,2);assert.equal(s.calls.run.length,2);assert.equal(s.receipt(),null);
});

test("首轮部分通过只把失败task交第二轮，子结果到达前绝不部分应用",async context=>{
  const gate=deferred(),first=JSON.parse(reply());first.repairs[1].shots[0].timeline[0].nodeId=2;const firstRaw=JSON.stringify(first);
  const s=await setup(context,{run:input=>input.parentTaskId?gate.promise:job(input,{result:{originalResponse:firstRaw}})}),before=plain(s.document.value);await s.start();await until(()=>s.calls.run.length===2,"partial first response must continue");
  const second=s.calls.run[1].input;assert.deepEqual(JSON.parse(second.originalRequest.content).tasks.map(task=>task.shot),[2]);assert.deepEqual(second.originalRequest.priorResponses,[firstRaw]);assert.equal(s.ai.canApply.value,false);assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.apply.length,0);assert.deepEqual(s.document.value,before);
  gate.resolve(job(second,{result:{originalResponse:reply([2])}}));await until(()=>s.ai.canApply.value,s.ai.resultError.value);assert.equal(await s.ai.applyResult(),true);assert.equal(s.calls.apply.length,1);assert.equal(s.calls.apply[0].application.shots.length,2);assert.equal(s.calls.run.length,2);assert.deepEqual(s.document.value,before);
});

test("父费用CONFLICT只保留原请求，关闭后明确继续仅重查父预算且不重发首轮",async context=>{
  let pending=true;const s=await setup(context,{quote:input=>{if(input.parentTaskId&&pending)throw new ApiError("CONFLICT","首轮usage待核",409,null,"");return quote(input);}});await s.start();await until(()=>s.ai.continuationState.value==="waiting","should wait for closed billing");assert.equal(s.calls.run.length,1);assert.equal(s.ai.canApply.value,false);
  s.ai.close();assert.equal(s.ai.continuationState.value,"waiting");pending=false;await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await flush();assert.equal(s.calls.run.length,1);assert.equal(s.ai.canResumeContinuation.value,true);
  await s.ai.resumeContinuation();await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,2);assert.equal(s.calls.run.filter(call=>!call.input.parentTaskId).length,1);assert.ok(s.calls.get.some(call=>call.taskId===201));
});

test("离开并重新挂载恢复paused，show/历史读取不自动收费，明确继续才创建第二轮",async context=>{
  const gate=deferred();let delayed=true;const s=await setup(context,{quote:input=>input.parentTaskId&&delayed?gate.promise:quote(input)});await s.start();await until(()=>s.calls.quote.some(call=>call.input.parentTaskId),"child quote starts");s.host.unmount();
  gate.resolve(quote({operation:"ORIGINAL_STORYBOARD_REORDER",parentTaskId:201}));await flush();assert.equal(s.calls.run.length,1);assert.equal(s.receipt().request.parentTaskId,undefined);
  s.remount();delayed=false;await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await flush();assert.equal(s.ai.continuationState.value,"paused");assert.equal(s.ai.canResumeContinuation.value,true);assert.equal(s.calls.run.length,1);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,1);
  await s.ai.resume(201);await flush();assert.equal(s.calls.run.length,1,"history refresh cannot enable a paid continuation");await s.ai.resumeContinuation();await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,2);
});

test("收起页内详情不暂停已授权后续修正，后台完成且不抢焦点",async context=>{
  const gate=deferred(),s=await setup(context,{quote:input=>input.parentTaskId?gate.promise:quote(input)});
  await s.start();await until(()=>s.calls.quote.some(call=>call.input.parentTaskId),"child quote starts");
  s.ai.close();assert.equal(s.ai.open.value,false);assert.equal(s.ai.continuationState.value,"quoting");
  gate.resolve(quote({operation:"ORIGINAL_STORYBOARD_REORDER",parentTaskId:201}));
  await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,2);assert.equal(s.ai.open.value,false);
});

test("收起详情不会清掉等待首轮计量的后台定时器，结清后继续原授权修正",async context=>{
  let waiting=true;const s=await setup(context,{pollIntervalMs:5,quote:input=>{
    if(input.parentTaskId&&waiting)throw new ApiError("CONFLICT","首轮用量待核",409,null,"");return quote(input);
  }});
  await s.start();await until(()=>s.ai.continuationState.value==="waiting","billing wait starts");
  s.ai.close();waiting=false;await new Promise(resolve=>setTimeout(resolve,25));
  await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,2);assert.equal(s.ai.open.value,false);
});

test("没有本机receipt的历史父任务只能免费查看，不能凭成功回包获得继续授权",async context=>{
  const s=await setup(context);await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await s.ai.start();await until(()=>s.calls.run.length===2,"two initial rounds");await flush();s.storage.delete("vimix.studio.ai.v1:101:8");s.remount();
  await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await s.ai.resume(201);await flush();const runs=s.calls.run.length;assert.equal(s.ai.canResumeContinuation.value,false);assert.equal(s.ai.canStopContinuation.value,false);await s.ai.resumeContinuation();await flush();assert.equal(s.calls.run.length,runs);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,1);
});

test("停止等待中的第二轮报价阻止迟到child POST，父任务与原文不取消不覆盖",async context=>{
  const gate=deferred(),s=await setup(context,{quote:input=>input.parentTaskId?gate.promise:quote(input)}),before=plain(s.document.value);await s.start();await until(()=>s.ai.canStopContinuation.value&&s.calls.quote.some(call=>call.input.parentTaskId),"stop is available before child body");s.ai.stopContinuation();assert.equal(s.ai.continuationState.value,"stopped");gate.resolve(quote({operation:"ORIGINAL_STORYBOARD_REORDER",parentTaskId:201}));await flush();assert.equal(s.calls.run.length,1);assert.equal(s.ai.activeJob.value.taskId,201);assert.deepEqual(s.document.value,before);assert.equal(s.ai.canApply.value,false);assert.equal(s.receipt(),null);
});

test("第二轮报价等待期间改稿或切账号/项目，旧响应不能发child POST",async context=>{
  for(const change of [s=>{s.document.value.shots[0].visual+="新稿";},s=>{s.ownerId.value=202;},s=>{s.projectId.value=9;}]){
    const gate=deferred(),s=await setup(context,{quote:input=>input.parentTaskId?gate.promise:quote(input)});await s.start();await until(()=>s.calls.quote.some(call=>call.input.parentTaskId),"child quote begins");change(s);await flush();gate.resolve(quote({operation:"ORIGINAL_STORYBOARD_REORDER",parentTaskId:201}));await flush();assert.equal(s.calls.run.length,1);s.host.unmount();
  }
});

test("child POST断线保留已构建body，重新挂载后只按同key/body恢复且不再次取得子预算",async context=>{
  let dropped=false;const s=await setup(context,{run:input=>{if(input.parentTaskId&&!dropped){dropped=true;throw new ApiError("NETWORK","受理回包断线",0,null,"");}return job(input);}});await s.start();await until(()=>s.ai.uncertain.value,"child submit should be uncertain");const frozen=plain(s.calls.run[1].input),receipt=s.receipt();assert.equal(receipt.request.parentTaskId,201);assert.equal(receipt.quote.continuationBudgetMicro,49_000_000);assert.deepEqual(receipt.request,frozen);assert.equal(s.ai.canStopContinuation.value,false);
  s.remount();await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await flush();assert.equal(s.calls.run.length,2);assert.equal(s.ai.uncertain.value,true);await s.ai.recover();await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,3);assert.deepEqual(s.calls.run[2].input,frozen);assert.equal(new Set(s.calls.run.map(call=>call.input.clientRequestId)).size,2);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,1);assert.equal(s.calls.apply.length,0);
});

test("两轮都无法通过原校验时保留原分镜与两份原回包，不发第三轮也不部分应用",async context=>{
  const s=await setup(context,{run:input=>job(input,{result:{originalResponse:input.parentTaskId?"second invalid raw":FIRST_RAW}})}),before=plain(s.document.value);await s.start();await until(()=>s.calls.run.length===2,"second run must happen");await flush();assert.equal(s.ai.canApply.value,false);assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.apply.length,0);assert.deepEqual(s.document.value,before);assert.match(s.ai.resultError.value,/失败|无法|JSON|校验|结果/);assert.equal(s.ai.activeJob.value.result.originalResponse,"second invalid raw");assert.deepEqual(s.ai.activeJob.value.originalRequest.priorResponses,[FIRST_RAW]);
  await s.ai.resume(202);await s.ai.resumeContinuation();await flush();assert.equal(s.calls.run.length,2);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,1);
});

test("child持久body的system被修改后，原消息admission保留记录并拒绝任何POST",async context=>{
  const s=await setup(context,{run:input=>{if(input.parentTaskId)throw new ApiError("NETWORK","原请求断线",0,null,"");return job(input);}});await s.start();await until(()=>s.ai.uncertain.value,"second body persists");s.host.unmount();const receipt=s.receipt();receipt.request.originalRequest.system+="\n非原始额外指令";s.storage.set("vimix.studio.ai.v1:101:8",JSON.stringify(receipt));s.remount();await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await s.ai.recover();await flush();assert.equal(s.calls.run.length,2);assert.ok(s.ai.error.value||s.ai.resultError.value||s.ai.receiptBlocked.value);assert.match(s.storage.get("vimix.studio.ai.v1:101:8"),/非原始额外指令/);
});

test("child父任务核实等待期间编辑当前稿，不能迟到启动尚未POST的第二轮",async context=>{
  const gate=deferred();let blocked=false;const s=await setup(context,{get:(id,calls,signal,jobs)=>{if(id===201&&!blocked){blocked=true;return gate.promise;}return plain(jobs.get(id));}});await s.start();await until(()=>s.calls.get.length>0&&s.receipt()?.request.parentTaskId===201,"child preflight is waiting");s.document.value.shots[0].visual+="等待中用户新稿";await flush();gate.resolve(plain(s.jobs.get(201)));await flush();assert.equal(s.calls.run.length,1,"source edit before the first child POST must not start a new paid task");assert.equal(s.calls.apply.length,0);assert.equal(s.receipt().submissionAttempted,false);assert.match(s.ai.error.value,/尚未提交/);
  await s.ai.recover();await flush();assert.equal(s.calls.run.length,1);assert.equal(s.receipt().submissionAttempted,false);
});

test("已经尝试child POST的未知记录允许在后稿下按原body核实，但不能覆盖后稿",async context=>{
  let dropped=false;const s=await setup(context,{run:input=>{if(input.parentTaskId&&!dropped){dropped=true;throw new ApiError("NETWORK","原子提交回包丢失",0,null,"");}return job(input);}});await s.start();await until(()=>s.ai.uncertain.value,"child reply lost");const frozen=plain(s.calls.run[1].input);assert.equal(s.receipt().submissionAttempted,true);
  s.document.value.shots[0].visual+="未知任务期间用户继续编辑";const newer=plain(s.document.value);s.remount();await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"]);await s.ai.recover();await flush();assert.equal(s.calls.run.length,3);assert.deepEqual(s.calls.run[2].input,frozen);assert.equal(s.ai.activeJob.value.taskId,202);assert.equal(s.ai.canApply.value,false);assert.equal(await s.ai.applyResult(),false);assert.deepEqual(s.document.value,newer);assert.equal(s.calls.apply.length,0);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,1);
});

test("任务详情保持收起时仍按已授权父预算完成续轮，后台完成不打开任何任务窗口",async context=>{
 const s=await setup(context);
 await s.ai.show("STORYBOARD_REFINE",["shot-1","shot-2"],{background:true});
 assert.equal(s.ai.open.value,false);await s.ai.start();await until(()=>s.ai.canApply.value,s.ai.error.value||"后台续轮应完成");
 assert.equal(s.calls.run.length,2);assert.equal(s.ai.open.value,false);
 assert.equal(s.calls.run[1].input.parentTaskId,s.calls.run[0].input.parentTaskId??201);
 assert.equal(await s.ai.applyResult(),true);assert.equal(s.calls.apply.length,1);
});
