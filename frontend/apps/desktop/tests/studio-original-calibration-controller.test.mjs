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
    Object.assign(shot.timeline[0].continuityState,{start:place,end:place});Object.assign(shot.structuredPrompt,{characters:["林夏","陈舟"],voiceBindings:[{character:"林夏",voice:"自然女声"},{character:"陈舟",voice:"自然男声"}],sceneState:place,continuity:place});shot.prompt=kernel.renderStructuredPrompt(shot,"标准分镜");return shot;});
  document.shots=projectOriginalShots(document,shots,["shot-1","shot-2"]);Object.assign(document.shots[0],{imageUrl:"/actual-first.png",imageCandidateId:17,videoUrl:"/actual-first.mp4",videoCandidateId:18});
  document.originalStoryboard={version:1,sourceScript:script,sourceRevision:3,template:"标准分镜",responseText:"原模型原始回包",rawShots:plain(shots),packed:{version:1,durationSeconds:15,rawShots:plain(shots),shots:plain(shots)},shotIds:["shot-1","shot-2"],editorFingerprint:originalEditorFingerprint(document.shots)};
  return readStudio(document);
}
function reply(){return JSON.stringify({changes:[{shot:1,reason:"核对未知姿态",sourceRefs:[1],states:[{segment:1,start:"林夏与陈舟在客厅，姿态与持物均未知",end:"林夏与陈舟在客厅，姿态与持物均未知"}]}],reviews:[]});}
function quote(input){return{operation:input.operation,textModelId:3,reasoningEffort:"medium",maxPoints:50,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false,
  ...(input.parentTaskId?{parentTaskId:input.parentTaskId,continuationRequestId:`original_calibration_2_${input.parentTaskId}`,continuationBudgetMicro:49_000_000}:{})};}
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
  let host,ai;const mount=()=>{host=mountComposableHost(context,()=>useStudioAi({ownerId,projectId,revision,document,transport,pollIntervalMs:0,
    save:async()=>{calls.save++;revision.value++;return true;},apply:async(application,task)=>calls.apply.push({application:plain(application),task:plain(task)})}));ai=host.state;return ai;};mount();
  return{get ai(){return ai;},get host(){return host;},ownerId,projectId,revision,document,calls,storage,jobs,transport,
    remount(){host.unmount();return mount();},receipt(){const raw=storage.get("vimix.studio.ai.v1:101:8");return raw?JSON.parse(raw):null;},
    async start(){await ai.show("ORIGINAL_STORYBOARD_CALIBRATION");assert.equal(ai.operation.value,"ORIGINAL_STORYBOARD_CALIBRATION");await ai.start();await flush();}};
}

test("原全片校准显式启动保留真实A5/gC消息，自动唯一二轮共享父cap并仅修改原允许字段",async context=>{
  const s=await setup(context),before=plain(s.document.value);await s.start();await until(()=>s.ai.canApply.value,`${s.ai.error.value} ${s.ai.resultError.value}`);
  assert.equal(s.calls.run.length,2);const first=s.calls.run[0].input,child=s.calls.run[1].input;
  assert.equal(first.operation,"ORIGINAL_STORYBOARD_CALIBRATION");assert.equal(first.originalRequest.mode,"original-storyboard-calibration-v1");
  assert.match(first.originalRequest.system,/全片连续性与参考素材校准员/);assert.match(child.originalRequest.system,/correction 保存上次未通过/);
  assert.equal(child.parentTaskId,201);assert.equal(child.clientRequestId,"original_calibration_2_201");assert.equal(child.originalRequest.parentTaskId,201);
  assert.deepEqual(child.originalRequest.priorResponses,[FIRST_RAW]);assert.deepEqual(child.originalRequest.input,first.originalRequest.input);
  for(const field of["textModelId","priceVersionId","reasoningEffort","maxPoints"])assert.equal(child[field],first[field]);
  assert.deepEqual(s.calls.quote.filter(call=>call.input.parentTaskId).map(call=>call.input),[{operation:"ORIGINAL_STORYBOARD_CALIBRATION",textModelId:null,reasoningEffort:null,maxPoints:null,parentTaskId:201}]);
  const application=s.ai.application.value;assert.equal(application.calibration.attempts.length,2);assert.equal(application.calibration.changes.length,1);
  assert.equal(application.shots[0].videoUrl,before.shots[0].videoUrl);assert.equal(application.shots[0].videoCandidateId,before.shots[0].videoCandidateId);
  assert.deepEqual(plain(s.document.value),before);assert.equal(await s.ai.applyResult(),true);assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.apply.length,1);assert.equal(s.receipt(),null);
});

test("首轮已通过的全片校准直接就绪，不再创建无必要的第二轮",async context=>{
  const s=await setup(context,{run:input=>job(input,{result:{originalResponse:reply()}})});await s.start();await until(()=>s.ai.canApply.value,s.ai.resultError.value);
  assert.equal(s.calls.run.length,1);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,0);assert.equal(s.ai.application.value.calibration.changes.length,1);assert.equal(s.receipt(),null);
});

test("TR校准与旧重排guard不同：等待期间新图/视频/素材参考仍可修正并保留最新媒体",async context=>{
  const gate=deferred(),s=await setup(context,{quote:input=>input.parentTaskId?gate.promise:quote(input)});await s.start();await until(()=>s.calls.quote.some(call=>call.input.parentTaskId),"waiting parent budget");
  s.document.value.shots[0].imageUrl="/late-actual.png";s.document.value.shots[0].videoUrl="/late-actual.mp4";s.document.value.shots[0].videoCandidateId=999;
  s.document.value.assets[0].imageUrl="/new-asset-cover.png";s.document.value.assets[0].referenceImages=["/new-ref.png"];
  s.document.value.originalStoryboard.currentShots=plain(s.document.value.originalStoryboard.packed.shots).map((shot,index)=>({...shot,id:s.document.value.originalStoryboard.shotIds[index]}));s.document.value.originalStoryboard.currentShots[0].videoTaskId="latest-upstream-task";
  await flush();gate.resolve(quote({operation:"ORIGINAL_STORYBOARD_CALIBRATION",parentTaskId:201}));await until(()=>s.ai.canApply.value,`${s.ai.error.value} ${s.ai.resultError.value}`);
  assert.equal(s.calls.run.length,2);const application=s.ai.application.value;assert.equal(application.shots[0].imageUrl,"/late-actual.png");assert.equal(application.shots[0].videoUrl,"/late-actual.mp4");assert.equal(application.shots[0].videoCandidateId,999);
  assert.equal(application.originalStoryboard.currentShots[0].videoTaskId,"latest-upstream-task");assert.equal(application.assets[0].imageUrl,"/new-asset-cover.png");
});

test("全片校准不全局拒绝另一镜手工全文，不触发重排式清媒体",async context=>{
  const s=await setup(context,{run:input=>job(input,{result:{originalResponse:reply()}})}),document=s.document.value;
  document.originalStoryboard.currentShots=plain(document.originalStoryboard.packed.shots).map((shot,index)=>({...shot,id:document.originalStoryboard.shotIds[index]}));document.originalStoryboard.currentShots[1].prompt+="\n用户第二镜手工全文";
  document.shots[1].prompt=document.originalStoryboard.currentShots[1].prompt;document.shots[1].promptOverride=true;document.originalStoryboard.editorFingerprint=originalEditorFingerprint(document.shots);
  await s.start();await until(()=>s.ai.canApply.value,s.ai.resultError.value);assert.equal(s.calls.run.length,1);assert.match(s.ai.application.value.shots[1].prompt,/用户第二镜手工全文/);assert.equal(s.ai.application.value.shots[1].promptOverride,true);
});

test("校准父费用待核只查原父，关闭/重挂历史不自动付费，明确继续才发唯一子任务",async context=>{
  let waiting=true;const s=await setup(context,{quote:input=>{if(input.parentTaskId&&waiting)throw new ApiError("CONFLICT","待结清",409,null,"");return quote(input);}});
  await s.start();await until(()=>s.ai.continuationState.value==="waiting","await ledger");assert.equal(s.calls.run.length,1);s.ai.close();s.remount();waiting=false;
  await s.ai.show("ORIGINAL_STORYBOARD_CALIBRATION");await flush();assert.equal(s.ai.canResumeContinuation.value,true);assert.equal(s.calls.run.length,1);
  await s.ai.resume(201);await flush();assert.equal(s.calls.run.length,1);await s.ai.resumeContinuation();await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,2);
});

test("停止校准后续或改了来源结构，迟到预算报价不能新POST",async context=>{
  for(const action of[s=>s.ai.stopContinuation(),s=>{s.document.value.shots[0].visual+="用户新结构";},s=>{s.projectId.value=9;}]){
    const gate=deferred(),s=await setup(context,{quote:input=>input.parentTaskId?gate.promise:quote(input)});await s.start();await until(()=>s.calls.quote.some(call=>call.input.parentTaskId),"late budget");action(s);await flush();gate.resolve(quote({operation:"ORIGINAL_STORYBOARD_CALIBRATION",parentTaskId:201}));await flush();assert.equal(s.calls.run.length,1);assert.equal(s.calls.apply.length,0);s.host.unmount();
  }
});

test("校准child断线仅原key/body恢复，receipt丢失后的历史查看不再收费",async context=>{
  let dropped=false;const s=await setup(context,{run:input=>{if(input.parentTaskId&&!dropped){dropped=true;throw new ApiError("NETWORK","child acknowledged lost",0,null,"");}return job(input);}});
  await s.start();await until(()=>s.ai.uncertain.value,"unknown child");const frozen=plain(s.calls.run[1].input);assert.equal(s.receipt().submissionAttempted,true);assert.equal(s.ai.canStopContinuation.value,false);
  s.remount();await s.ai.show("ORIGINAL_STORYBOARD_CALIBRATION");await flush();assert.equal(s.calls.run.length,2);await s.ai.recover();await until(()=>s.ai.canApply.value,s.ai.error.value);assert.equal(s.calls.run.length,3);assert.deepEqual(s.calls.run[2].input,frozen);assert.equal(s.calls.quote.filter(call=>call.input.parentTaskId).length,1);
  s.storage.delete("vimix.studio.ai.v1:101:8");s.remount();await s.ai.show("ORIGINAL_STORYBOARD_CALIBRATION");await s.ai.resume(201);await flush();assert.equal(s.ai.canResumeContinuation.value,false);await s.ai.resumeContinuation();await flush();assert.equal(s.calls.run.length,3);
});

test("校准两轮失败保留两份原回包，不能第三轮或应用失败候选",async context=>{
  const s=await setup(context,{run:input=>job(input,{result:{originalResponse:input.parentTaskId?"second invalid calibration":FIRST_RAW}})}),before=plain(s.document.value);await s.start();await until(()=>s.calls.run.length===2,"second calibration");await flush();
  assert.equal(s.ai.canApply.value,false);assert.equal(await s.ai.applyResult(),false);assert.deepEqual(plain(s.document.value),before);assert.deepEqual(s.ai.activeJob.value.originalRequest.priorResponses,[FIRST_RAW]);assert.equal(s.ai.activeJob.value.result.originalResponse,"second invalid calibration");await s.ai.resume(202);await s.ai.resumeContinuation();await flush();assert.equal(s.calls.run.length,2);
});
