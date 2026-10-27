import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {defineComponent,h,ref} from "vue";
import {componentServer,mountComponent,click,textOf,settle} from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const {useStudioAi}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
const StudioAiDialog=(await server.ssrLoadModule("/src/components/studio/StudioAiDialog.vue")).default;
const {modelApi}=await server.ssrLoadModule("/src/api/modules.ts");
const {ApiError}=await server.ssrLoadModule("/src/api/http.ts");
const {emptyStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {freezeOriginalDescriptionRequest}=await server.ssrLoadModule("/src/creation/studio-original-description.ts");
const clone=value=>JSON.parse(JSON.stringify(value)),reverse=value=>Array.isArray(value)?value.map(reverse):value&&typeof value==="object"?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reverse(item)])):value;
const button=(host,label)=>host.nodes().find(node=>node.tag==="button"&&textOf(node).trim()===label);
const labelled=(host,label)=>host.nodes().find(node=>node.props["aria-label"]===label);
const flush=async()=>{for(let n=0;n<12;n++)await settle();};
const until=async(condition,message="expected description state")=>{for(let n=0;n<120;n++){if(condition())return;await settle();}assert.ok(condition(),message);};
const deferred=()=>{let resolve;const promise=new Promise(yes=>{resolve=yes;});return{promise,resolve};};
const reply=(name="手机",kind="props",description="  手机的完整静态外观。  ")=>JSON.stringify({characters:[],scenes:[],props:[],[kind]:[{name,description}]});
function fixture(){const document=emptyStudio();document.script="林夏拿出手机。";document.settings.visualStyle="国风3D动漫";
  document.assets=[{id:"phone",kind:"prop",name:"手机",description:"黑色手机。",imageUrl:"/uploaded.png",assetId:11,referenceImages:["/ref.png"],referenceAssetIds:[12],identityLocked:true,voiceDescription:"用户原声线",imagePrompt:"独立生图文字",imageSource:"UPLOAD",layoutStyle:"多宫格"},
    {id:"char",kind:"character",name:"林夏",description:"年轻女性。",voiceDescription:"自然女声"},{id:"room",kind:"scene",name:"客厅",description:"客厅布景。"}];return document;}
const quote=input=>({...input,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false});
function task(input,extra={}) {const target=input.originalRequest.input.target;return{taskId:90,projectId:8,operation:input.operation,sourceRevision:input.expectedRevision,sourceScript:input.originalRequest.sourceScript,
  status:"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,clientRequestId:input.clientRequestId,originalRequest:clone(input.originalRequest),
  targetAsset:{id:target.id,kind:({characters:"character",scenes:"scene",props:"prop"})[target.kind],name:target.name,description:target.description},
  result:{originalResponse:reply(target.name,target.kind)},errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z",...extra};}
async function setup(context,overrides={}){
  const previous=Object.getOwnPropertyDescriptor(globalThis,"localStorage"),storage=overrides.storage??new Map([["vimix.token","original-description-token"]]);
  Object.defineProperty(globalThis,"localStorage",{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)}});
  context.after(()=>{if(previous)Object.defineProperty(globalThis,"localStorage",previous);else delete globalThis.localStorage;});
  context.mock.method(modelApi,"preferences",async()=>[{kind:"TEXT",selectedModelId:3,reasoningEffort:"medium",options:[{id:3,code:"exact-description-model",kind:"TEXT",displayName:"隔离文字模型",isDev:false,priceReady:true,priceVersionId:7,reasoningEfforts:["medium"]}]}]);
  const ownerId=ref(101),projectId=ref(8),revision=ref(3),document=ref(overrides.document??fixture()),calls={quote:[],run:[],get:[],recent:[],save:0,apply:[]};let latest;
  const transport={quote:async(id,input,signal)=>{calls.quote.push([id,clone(input)]);return quote(input);},
    run:async(id,input,signal)=>{calls.run.push([id,clone(input)]);latest=overrides.run?await overrides.run(input,calls,signal):task(input);return latest;},
    get:async(id,taskId,signal)=>{calls.get.push([id,taskId]);return overrides.get?overrides.get(latest,calls,signal):latest;},recent:async(id,signal)=>{calls.recent.push(id);return overrides.recent?overrides.recent(latest,calls,signal):[];}};
  let ai;const Harness=defineComponent({setup(){ai=useStudioAi({ownerId,projectId,revision,document,transport,preferOriginalAssets:true,originalWorkflowOnly:true,pollIntervalMs:0,
    save:async()=>{calls.save++;revision.value++;return true;},apply:async(application,job)=>{calls.apply.push({application:clone(application),job:clone(job)});}});return()=>h(StudioAiDialog,{controller:ai});}});
  const view=await mountComponent(context,Harness,{});return{view,ai,ownerId,projectId,revision,document,calls,storage,async start(target="phone"){await ai.show("ASSET_DESCRIPTION",target);await ai.start();await flush();}};
}

test("严格实际优化用原VE单次任务与可编辑预览，明确应用前不写素材",async context=>{
  const s=await setup(context),before=clone(s.document.value);await s.ai.show("ASSET_DESCRIPTION","phone");assert.equal(s.ai.operation.value,"ORIGINAL_ASSET_DESCRIPTION");assert.equal(s.calls.run.length,0);assert.equal(s.ai.canStart.value,true);
  assert.doesNotMatch(textOf(s.view.body),/价格版本|百万 Token|获取当前报价/);await click(button(s.view,"优化描述"));await until(()=>s.ai.canApply.value,s.ai.resultError.value);
  assert.equal(s.calls.run.length,1);const input=s.calls.run[0][1];assert.equal(input.operation,"ORIGINAL_ASSET_DESCRIPTION");assert.equal(input.targetAssetId,"phone");assert.equal(input.originalRequest.maxOutputTokens,8192);assert.equal(input.originalRequest.mode,"original-asset-description-v1");assert.match(input.originalRequest.system,/你是短剧资产描述编辑/);assert.equal(input.originalRequest.singleRequestKey,input.clientRequestId);assert.deepEqual(input.originalRequest.input.target,{id:"phone",kind:"props",name:"手机",description:"黑色手机。"});
  const preview=labelled(s.view,"优化后的素材描述");assert.ok(preview);assert.equal(preview.props.readonly,false);assert.equal(preview.props.value,"手机的完整静态外观。");
  preview.props.onInput({target:{value:"  用户改好的手机外观  "}});await flush();assert.equal(s.ai.descriptionPreview.value,"  用户改好的手机外观  ");assert.deepEqual(s.document.value,before);assert.equal(s.calls.apply.length,0);
  await click(button(s.view,"应用描述"));await flush();assert.equal(s.calls.apply.length,1);assert.equal(s.calls.apply[0].application.assetDescription.description,"用户改好的手机外观");assert.deepEqual(s.calls.apply[0].application.assets[0],{...before.assets[0],description:"用户改好的手机外观"});assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.run.length,1);
});

test("角色场景物品精确目标，已固定有图和空剧本不套旧generic限制",async context=>{
  for(const [target,kind]of[["phone","props"],["char","characters"],["room","scenes"]]){
    await context.test(target,async context=>{
    const doc=fixture();doc.script="";const s=await setup(context,{document:doc});await s.start(target);await until(()=>s.ai.canApply.value,s.ai.resultError.value);
    assert.equal(s.calls.run[0][1].originalRequest.input.target.kind,kind);assert.equal(s.calls.run[0][1].originalRequest.sourceScript,"");assert.equal(s.calls.apply.length,0);assert.equal(s.calls.run.length,1);
    });
  }
});

test("预览不因后改script/style/非目标/上传固定重置，apply只CAS目标描述保留其它字段",async context=>{
  const s=await setup(context);await s.start();await until(()=>s.ai.canApply.value);s.ai.setDescriptionPreview("用户继续修改的预览");
  s.document.value.script="后来另外写的剧本";s.document.value.settings.visualStyle="新的纸雕风格";s.document.value.assets[1].description="后来人物描述";
  Object.assign(s.document.value.assets[0],{imageUrl:"/later.png",assetId:33,imageSource:"LIBRARY",voiceDescription:"后来原声线",referenceImages:["/later-ref.png"],referenceAssetIds:[34],identityLocked:true});
  s.document.value.assets.push({id:"later",kind:"prop",name:"后来新增",description:"用户补充"});await flush();assert.equal(s.ai.descriptionPreview.value,"用户继续修改的预览");assert.equal(labelled(s.view,"优化后的素材描述").props.value,"用户继续修改的预览");assert.equal(s.ai.canApply.value,true);assert.equal(s.ai.sourceMatches.value,true);assert.equal(labelled(s.view,"AI任务原文快照"),undefined);
  const before=clone(s.document.value);assert.equal(await s.ai.applyResult(),true);const assets=s.calls.apply[0].application.assets;assert.deepEqual(assets[0],{...before.assets[0],description:"用户继续修改的预览"});assert.deepEqual(assets.slice(1),before.assets.slice(1));assert.deepEqual(s.document.value,before);
});

test("目标CAS变更删除重ID或重复阻止应用，保留用户预览和原raw",async context=>{
  for(const mutate of[d=>d.assets[0].name="改名",d=>d.assets[0].description="用户新描述",d=>d.assets[0].kind="scene",d=>d.assets[0].id="new-id",d=>d.assets.shift(),d=>d.assets.push(clone(d.assets[0]))]){
    await context.test(String(mutate),async context=>{
    const s=await setup(context);await s.start();await until(()=>s.ai.canApply.value);s.ai.setDescriptionPreview("未应用的用户预览");const raw=s.ai.activeJob.value.result.originalResponse;mutate(s.document.value);await flush();
    assert.equal(s.ai.canApply.value,false);assert.match(s.ai.resultError.value,/目标设定/);assert.equal(s.ai.descriptionPreview.value,"未应用的用户预览");assert.equal(labelled(s.view,"优化后的素材描述").props.value,"未应用的用户预览");assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.apply.length,0);assert.equal(s.ai.activeJob.value.result.originalResponse,raw);
    });
  }
});

test("原长2000边界、空或过长预览禁apply，不截断不重发模型",async context=>{
  const s=await setup(context);await s.start();await until(()=>s.ai.canApply.value);
  for(const value of ["","   ","字".repeat(2001)]){s.ai.setDescriptionPreview(value);await flush();assert.equal(s.ai.descriptionPreview.value,value);assert.equal(s.ai.canApply.value,false);assert.equal(await s.ai.applyResult(),false);}
  s.ai.setDescriptionPreview("字".repeat(2000));await flush();assert.equal(s.ai.canApply.value,true);assert.equal(await s.ai.applyResult(),true);assert.equal(s.calls.apply[0].application.assetDescription.description.length,2000);assert.equal(s.calls.run.length,1);
});

test("同任务刷新/关闭保留用户预览，新task/项目/账号重置并拒迟到回包",async context=>{
  const s=await setup(context);await s.start();await until(()=>s.ai.canApply.value);s.ai.setDescriptionPreview("已编辑同任务预览");await s.ai.resume(90);await flush();assert.equal(s.ai.descriptionPreview.value,"已编辑同任务预览");
  s.ai.close();await flush();assert.equal(s.ai.descriptionPreview.value,"已编辑同任务预览");await s.ai.resume(90);await flush();assert.equal(s.ai.descriptionPreview.value,"已编辑同任务预览");
  s.ai.newRequest();await flush();assert.equal(s.ai.descriptionPreview.value,"");assert.equal(s.ai.descriptionPreviewAvailable.value,false);s.projectId.value=9;await flush();assert.equal(s.ai.descriptionPreview.value,"");
  for(const change of[state=>state.projectId.value=9,state=>state.ownerId.value=202]){
    await context.test(String(change),async context=>{
    const gate=deferred(),state=await setup(context,{run:input=>task(input,{status:"RUNNING",result:null}),get:()=>gate.promise});await state.start();const old=clone(state.ai.activeJob.value),reading=state.ai.resume(90);await flush();change(state);await flush();gate.resolve({...old,status:"SUCCEEDED",result:{originalResponse:reply()}});await reading;await flush();assert.equal(state.ai.activeJob.value,null);assert.equal(state.ai.descriptionPreview.value,"");assert.equal(state.calls.apply.length,0);assert.equal(state.calls.run.length,1);
    });
  }
});

test("UNKNOWN仅恢复原body/key/target，改script/媒体不新授权或二轮",async context=>{
  const s=await setup(context,{run:(input,calls)=>{if(calls.run.length===1)throw new ApiError("NETWORK","原回包断线",0,null,"");return task(input);}});await s.start();assert.equal(s.ai.uncertain.value,true);const first=clone(s.calls.run[0][1]);s.document.value.script="随后用户新剧本";s.document.value.assets[0].imageUrl="/later.png";await s.ai.recover();await until(()=>s.ai.canApply.value,s.ai.resultError.value);
  assert.equal(s.calls.run.length,2);assert.deepEqual(s.calls.run[1][1],first);assert.equal(s.calls.quote.length,1);assert.equal(s.calls.save,1);assert.equal(s.ai.continuationState.value,"idle");assert.equal(s.ai.canResumeContinuation.value,false);assert.equal(s.calls.apply.length,0);
});

test("未知收据重挂恢复原目标，DB键重排可预览，历史读取本身不收费",async context=>{
  let original,storage;
  await context.test("seed original unknown",async context=>{
  const s=await setup(context,{run:()=>{throw new ApiError("NETWORK","断线",0,null,"");}});await s.start();original=clone(s.calls.run[0][1]);storage=s.storage;s.ai.close();
  });
  await context.test("remount original receipt",async context=>{
  const restored=await setup(context,{storage,run:input=>task(input,{originalRequest:reverse(input.originalRequest)})});await restored.ai.show("ASSET_DESCRIPTION","room");assert.equal(restored.ai.descriptionTarget.value.id,"phone");assert.equal(restored.calls.run.length,0);assert.equal(restored.calls.quote.length,0);await restored.ai.recover();await until(()=>restored.ai.canApply.value,restored.ai.resultError.value);assert.deepEqual(restored.calls.run[0][1],original);assert.equal(restored.ai.descriptionPreview.value,"手机的完整静态外观。");
  });
  await context.test("readonly history",async context=>{
  const history=await setup(context,{get:()=>task(original)});await history.ai.show("ORIGINAL_ASSET_DESCRIPTION","phone");const quotes=history.calls.quote.length;await history.ai.resume(90);await until(()=>history.ai.canApply.value);assert.equal(history.calls.run.length,0);assert.equal(history.calls.quote.length,quotes);assert.equal(history.calls.apply.length,0);
  });
});

test("非法raw/错名/超长模型回复不进可编辑预览，不自动修复或应用",async context=>{
  for(const raw of ["not json",reply("错误素材名"),reply("手机","props","字".repeat(2001))]){
    await context.test(raw.slice(0,40),async context=>{
    const s=await setup(context,{run:input=>task(input,{result:{originalResponse:raw}})});await s.start();await flush();assert.equal(s.ai.canApply.value,false);assert.equal(s.ai.descriptionPreviewAvailable.value,false);assert.equal(labelled(s.view,"优化后的素材描述"),undefined);assert.ok(s.ai.resultError.value);assert.equal(s.calls.run.length,1);assert.equal(s.calls.apply.length,0);assert.equal(s.ai.activeJob.value.result.originalResponse,raw);
    });
  }
});

test("任务top目标与冻结目标不符被拒，伪收据不能串另一素材",async context=>{
  await context.test("wrong response target",async context=>{
  const s=await setup(context,{run:input=>task(input,{targetAsset:{id:"room",kind:"scene",name:"客厅",description:"客厅布景。"}})});await s.start();assert.equal(s.ai.activeJob.value,null);assert.equal(s.ai.canApply.value,false);assert.equal(s.calls.apply.length,0);
  });
  await context.test("tampered receipt",async context=>{
  const document=fixture(),frozen=freezeOriginalDescriptionRequest(document,8,3,"description_tampered_key","phone"),input={operation:"ORIGINAL_ASSET_DESCRIPTION",textModelId:3,priceVersionId:7,reasoningEffort:"medium",maxPoints:50,expectedRevision:4,clientRequestId:frozen.singleRequestKey,targetAssetId:"room",originalRequest:frozen};
  const storage=new Map([["vimix.token","original-description-token"],["vimix.studio.ai.v1:101:8",JSON.stringify({request:input,quote:quote(input),sourceScript:document.script,targetAsset:{id:"room",kind:"scene",name:"客厅",description:"客厅布景。"}})]]);
  const restored=await setup(context,{storage});await restored.ai.show("ASSET_DESCRIPTION","phone");assert.equal(restored.ai.receiptBlocked.value,true);await restored.ai.recover();assert.equal(restored.calls.run.length,0);
  });
});

test("原保留原描述只丢本次预览，原raw和稿件保留；运行中不清未知收据",async context=>{
  await context.test("discard completed preview",async context=>{
    const s=await setup(context),before=clone(s.document.value);await s.start();await until(()=>s.ai.canApply.value);s.ai.setDescriptionPreview("准备丢弃的编辑");const job=clone(s.ai.activeJob.value);
    await click(button(s.view,"保留原描述"));await flush();assert.equal(s.ai.open.value,false);assert.equal(s.ai.descriptionPreviewAvailable.value,false);assert.equal(s.ai.canApply.value,false);assert.deepEqual(s.document.value,before);assert.deepEqual(clone(s.ai.activeJob.value),job);assert.equal(s.calls.apply.length,0);assert.equal(s.calls.run.length,1);
    s.document.value.assets[0].imageUrl="/later-after-discard.png";await flush();assert.equal(s.ai.descriptionPreviewAvailable.value,false);
  });
  await context.test("running receipt retained",async context=>{
    const s=await setup(context,{run:input=>task(input,{status:"RUNNING",result:null})});await s.start();const key="vimix.studio.ai.v1:101:8",saved=s.storage.get(key);assert.ok(saved);s.ai.discardDescriptionPreview();await flush();assert.equal(s.storage.get(key),saved);assert.equal(s.ai.activeJob.value.status,"RUNNING");assert.equal(s.ai.open.value,true);assert.equal(s.calls.run.length,1);
  });
});
