import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { ref } from "vue";
import { componentServer,settle } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const bridge=await server.ssrLoadModule("/src/creation/studio-original-coverage.ts");
const {originalAssetProject}=await server.ssrLoadModule("/src/creation/studio-original-assets.ts");
const native=await server.ssrLoadModule("/src/creation/original-asset-coverage.ts");
const operation=await server.ssrLoadModule("/src/creation/studio-original-operation.ts");
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {SCRIPT_STYLE_PRESETS}=await server.ssrLoadModule("/src/creation/visual-presets.ts");
const {useStudioAi}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
const {useStudioSetupFlow}=await server.ssrLoadModule("/src/composables/use-studio-setup-flow.ts");
const {studioVideoPromptIsCurrent}=await server.ssrLoadModule("/src/creation/studio-video-prompt-source.ts");
const {modelApi}=await server.ssrLoadModule("/src/api/modules.ts");
const {ApiError}=await server.ssrLoadModule("/src/api/http.ts");
const plain=value=>JSON.parse(JSON.stringify(value));
const flush=async()=>{for(let n=0;n<12;n++)await settle();};
const until=async(condition,message)=>{for(let n=0;n<120;n++){if(condition())return;await settle();}assert.ok(condition(),message);};
const deferred=()=>{let resolve;const promise=new Promise(yes=>{resolve=yes;});return{promise,resolve};};
const firstQuote="林夏拿出手机，递给陈舟。",secondQuote="陈舟打开手机屏幕，显示出裂纹。";
function fixture(){const document=emptyStudio();document.script=`${firstQuote}\n\n${secondQuote}`;document.settings.visualStyle="国风3D动漫";
  document.assets=[{id:"c1",kind:"character",name:"林夏",description:"年轻女性，黑色短发。",voiceDescription:"用户固定原声线",imageUrl:"",referenceImages:[]},
    {id:"phone",kind:"prop",name:"手机",description:"黑色手机，屏幕完好。",imageUrl:"",referenceImages:[],layoutStyle:"多宫格",imagePrompt:"用户原生图要求"},
    {id:"c2",kind:"character",name:"陈舟",description:"年轻男性，蓝色外套。",voiceDescription:"自然男声",imageUrl:"",referenceImages:[]},
    {id:"cup",kind:"prop",name:"杯子",description:"白色杯子，白色背景。",imageUrl:"",referenceImages:[]}];return document;}
function patch(){return{propChecks:[{name:"手机",uses:[{sourceId:1,state:"林夏持有，初次出场屏幕完好"},{sourceId:2,state:"陈舟持有，屏幕出现裂纹"}],fitsAllUses:false,changeNames:["手机","手机-碎屏"]},{name:"杯子",uses:[],fitsAllUses:true,changeNames:[]}],
  coverage:[{sourceId:1,assets:[{kind:"characters",name:"林夏"},{kind:"characters",name:"陈舟"},{kind:"props",name:"手机"}]},{sourceId:2,assets:[{kind:"characters",name:"陈舟"},{kind:"props",name:"手机-碎屏"}]}],
  additions:[{kind:"props",name:"手机-碎屏",description:"黑色手机，屏幕出现细小裂纹，白色背景。",sourceQuote:secondQuote}],
  corrections:[{kind:"props",name:"手机",description:"黑色手机，首次出场屏幕完好，白色背景。",sourceQuote:firstQuote}]};}
const raw=()=>`\n ${JSON.stringify(patch())}\n `;
function job(request,extra={}){return{taskId:301,projectId:8,operation:request.operation,clientRequestId:request.clientRequestId,sourceRevision:request.expectedRevision,sourceScript:request.originalRequest.sourceScript,status:"SUCCEEDED",textModelId:request.textModelId,priceVersionId:request.priceVersionId,isDev:false,result:{originalResponse:raw()},originalRequest:plain(request.originalRequest),errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z",...extra};}
async function setup(context,overrides={}){
  const previous=Object.getOwnPropertyDescriptor(globalThis,"localStorage"),storage=new Map([["vimix.token","original-coverage-test"]]);Object.defineProperty(globalThis,"localStorage",{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)}});
  context.after(()=>{if(previous)Object.defineProperty(globalThis,"localStorage",previous);else delete globalThis.localStorage;});
  context.mock.method(modelApi,"preferences",async()=>[{kind:"TEXT",selectedModelId:3,reasoningEffort:"medium",options:[{id:3,code:"coverage-fixture",kind:"TEXT",displayName:"隔离文字模型",isDev:false,priceReady:true,priceVersionId:7,reasoningEfforts:["medium"]}]}]);
  const ownerId=ref(101),projectId=ref(8),revision=ref(3),document=ref(fixture()),calls={quote:[],run:[],get:[],recent:[],save:0,apply:[],images:[],ready:0};let latest;
  const transport={quote:async(id,input,signal)=>{calls.quote.push({id,input:plain(input),signal});return{...input,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};},
    run:async(id,input,signal)=>{calls.run.push({id,input:plain(input),signal});latest=overrides.run?await overrides.run(input,calls,signal):job(input);return latest;},
    get:async(id,taskId,signal)=>{calls.get.push({id,taskId,signal});return overrides.get?overrides.get(latest,calls,signal):latest;},recent:async(id,signal)=>{calls.recent.push({id,signal});return overrides.recent?overrides.recent(latest,calls):latest?[latest]:[];}};
  const host=mountComposableHost(context,()=>{const ai=useStudioAi({ownerId,projectId,revision,document,transport,preferOriginalAssets:true,pollIntervalMs:0,
    save:async()=>{calls.save++;revision.value++;return true;},apply:async(application,task)=>{calls.apply.push({application:plain(application),task:plain(task)});if(overrides.applyToDocument){
      const prompts=new Map((application.videoPrompts??[]).map(item=>[item.id,item]));
      document.value=readStudio({...document.value,assets:application.assets,beats:application.beats,analysedScript:application.sourceScript,
        shots:application.shots??document.value.shots.map(shot=>prompts.has(shot.id)?{...shot,...prompts.get(shot.id)}:shot)});
    }}});
    const images={running:ref(false),hasPending:ref(false),error:ref(""),start:async()=>{calls.images.push("start");return true;},resume:async()=>{calls.images.push("resume");return true;},stop:()=>calls.images.push("stop")};
    const flow=useStudioSetupFlow({ownerId,projectId,document,ready:ref(true),ai,images,onReady:()=>{calls.ready++;}});return{ai,flow};});
  return{...host.state,host,ownerId,projectId,revision,document,calls,storage,async start(){await host.state.ai.show("ASSET_AUDIT");assert.equal(host.state.ai.operation.value,"ORIGINAL_ASSET_COVERAGE");await host.state.ai.start();await flush();}};
}

test("完整性桥冻结原_E真实system/content/outputContract和全部原素材元数据，深拷贝不受后改影响",()=>{
  for(const preset of SCRIPT_STYLE_PRESETS.filter(value=>value.key!=="custom")){const document=fixture();document.settings.visualStyle=preset.value;const before=plain(document),request=bridge.freezeOriginalCoverageRequest(document,8,3,"coverage_request_001"),expected=native.buildOriginalAssetCoverageRequest(originalAssetProject(document,8));
    assert.equal(request.system,expected.system);assert.equal(request.content,expected.content);assert.deepEqual(request.outputContract,expected.outputContract);assert.equal(request.maxOutputTokens,8192);assert.equal(request.modelId,"3");assert.equal(request.input.project.visualStyle.presetId,preset.key);
    document.assets[1].imageUrl="/later.png";document.settings.visualStyle="后改风格";assert.deepEqual(request.sourceAssets,before.assets);assert.deepEqual(request.sourceSettings,before.settings);assert.equal(request.input.project.props[0].imageUrl,"");}
  const document=fixture();document.settings.visualStyle="  纸张墨线\n保留留白  ";const request=bridge.freezeOriginalCoverageRequest(document,8,3,"coverage_request_002");assert.deepEqual(request.input.project.visualStyle,{presetId:"custom",customPrompt:document.settings.visualStyle});
  const content=JSON.parse(request.content);assert.deepEqual(content.sourceRows,[{id:1,text:firstQuote},{id:2,text:secondQuote}]);assert.deepEqual(content.candidate.props.map(item=>item.name),["手机","杯子"]);assert.equal("voiceDescription"in content.candidate.characters[0],false);assert.equal("imageUrl"in content.candidate.props[0],false);
});

test("恢复admission拒绝scope/key/model和冻结消息/contract/源资料错配，JSON键顺序不改变原请求",()=>{
  const request=bridge.freezeOriginalCoverageRequest(fixture(),8,3,"coverage_request_003");bridge.validateFrozenOriginalCoverageRequest(request,{projectId:8,modelId:3,requestKey:"coverage_request_003",sourceScript:request.sourceScript});
  for(const expected of[{projectId:9},{modelId:4},{requestKey:"different_key"},{sourceScript:"另一份原稿"}])assert.throws(()=>bridge.validateFrozenOriginalCoverageRequest(request,expected));
  for(const mutate of[value=>{value.version=1.5;},value=>{value.system+="追加";},value=>{value.content+=" ";},value=>{value.maxOutputTokens++;},value=>{value.outputContract.kind="other";},value=>{value.outputContract.visualStyle.presetId="custom";},value=>{value.sourceAssets[1].imageUrl="/tampered.png";},value=>{value.sourceSettings.visualStyle="新风格";},value=>{value.input.project.props.reverse();},value=>{value.sourceScript+="新正文";}]){const changed=plain(request);mutate(changed);assert.throws(()=>bridge.validateFrozenOriginalCoverageRequest(changed));}
  const reversed=Object.fromEntries(Object.entries(request).reverse());assert.doesNotThrow(()=>bridge.validateFrozenOriginalCoverageRequest(reversed));
});

test("真实zE/LE/BE桥保持引文和逐道具顺序约束，invalid回包不改当前稿也不修补",()=>{
  const document=fixture(),before=plain(document),request=bridge.freezeOriginalCoverageRequest(document,8,3,"coverage_request_004");
  for(const mutate of[value=>{value.propChecks.reverse();},value=>{value.coverage.reverse();},value=>{value.additions[0].sourceQuote="林夏：虚构事件";},value=>{value.additions[0].sourceQuote=firstQuote+secondQuote;},value=>{value.corrections[0].voiceDescription="非法声线";}]){const value=patch();mutate(value);assert.throws(()=>bridge.applyOriginalCoverageResponse(document,request,JSON.stringify(value)),/素材补漏结果无效/);assert.deepEqual(document,before);}
  assert.throws(()=>bridge.applyOriginalCoverageResponse(document,request,'{"propChecks":['),error=>error.code==="INVALID_MODEL_JSON");assert.deepEqual(document,before);assert.equal(request.content,bridge.freezeOriginalCoverageRequest(document,8,3,"coverage_request_004").content);
});

test("应用只guard原文，允许后改style与其他设置；未生图描述按原BE改，原声线保留",()=>{
  const document=fixture(),request=bridge.freezeOriginalCoverageRequest(document,8,3,"coverage_request_005");document.settings.visualStyle="后来用户改成自定义纸雕";document.settings.aspectRatio="16:9";document.settings.durationSeconds=30;const before=plain(document);
  const result=bridge.applyOriginalCoverageResponse(document,request,raw());assert.equal(result.addedAssets,1);assert.equal(result.updatedAssets,1);assert.equal(result.assets.find(asset=>asset.id==="phone").description,patch().corrections[0].description);assert.equal(result.assets.find(asset=>asset.id==="c1").voiceDescription,"用户固定原声线");assert.equal(result.assets.find(asset=>asset.name==="手机-碎屏").layoutStyle,"多宫格");assert.deepEqual(document,before);assert.deepEqual(result.warnings,[]);
  const changed=plain(document);changed.script+="后写的新稿";assert.throws(()=>bridge.applyOriginalCoverageResponse(changed,request,raw()),/剧本已改变/);
});

test("后改description、锁定、参考图或成品图均跳过修正，后来新增和上传元数据完整保留",()=>{
  const source=fixture(),request=bridge.freezeOriginalCoverageRequest(source,8,3,"coverage_request_006");
  for(const change of[asset=>{asset.description="用户后来改的文字";},asset=>{asset.identityLocked=true;},asset=>{asset.referenceImages=["/library-ref.png"];asset.referenceAssetIds=[51];},asset=>{asset.imageUrl="/uploaded-final.png";asset.assetId=52;asset.imageSource="UPLOAD";},asset=>{asset.imageUrl="/library-final.png";asset.assetId=53;asset.imageSource="LIBRARY";}]){
    const document=plain(source),phone=document.assets.find(asset=>asset.id==="phone");change(phone);document.assets.push({id:"later-manual",kind:"prop",name:"用户后来新增",description:"不能被旧校对覆盖",assetId:54,imageUrl:"/manual.png",imageSource:"LIBRARY"});const before=plain(document),result=bridge.applyOriginalCoverageResponse(document,request,raw());
    assert.deepEqual(result.assets.find(asset=>asset.id==="phone"),before.assets.find(asset=>asset.id==="phone"));assert.deepEqual(result.assets.find(asset=>asset.id==="later-manual"),before.assets.find(asset=>asset.id==="later-manual"));assert.deepEqual(result.warnings,["手机"]);assert.equal(result.addedAssets,1);assert.equal(result.updatedAssets,0);assert.deepEqual(document,before);
  }
});

test("原operation实际调用完整性decoder，按原response重建应用而不走自创audit schema",async()=>{
  const document=fixture(),request=bridge.freezeOriginalCoverageRequest(document,8,3,"coverage_request_007"),task=job({operation:"ORIGINAL_ASSET_COVERAGE",expectedRevision:3,textModelId:3,priceVersionId:7,clientRequestId:request.singleRequestKey,originalRequest:request});
  const application=await operation.originalStudioApplication(document,task);assert.equal(application.operation,"ORIGINAL_ASSET_COVERAGE");assert.equal(application.sourceScript,document.script);assert.equal(application.addedAssets,1);assert.equal(application.updatedAssets,1);assert.equal(task.result.originalResponse,raw());assert.deepEqual(application.beats.map(beat=>beat.text).join(""),`${firstQuote}${secondQuote}`);
  const changed=plain(task);changed.originalRequest.system+="非原提示词";await assert.rejects(operation.originalStudioApplication(document,changed),/消息已改变/);
});

test("preferOriginalAssets实际ASSET_AUDIT直接启动ORIGINAL_ASSET_COVERAGE，仅一次真实任务和一次主动应用",async context=>{
  const s=await setup(context),before=plain(s.document.value);await s.ai.show("ASSET_AUDIT");assert.equal(s.ai.operation.value,"ORIGINAL_ASSET_COVERAGE");assert.equal(s.calls.run.length,0);await s.ai.start();await until(()=>s.ai.canApply.value,s.ai.resultError.value);assert.equal(s.calls.run.length,1);const input=s.calls.run[0].input;assert.equal(input.operation,"ORIGINAL_ASSET_COVERAGE");assert.equal(input.originalRequest.outputContract.kind,"asset-coverage");assert.equal(input.originalRequest.singleRequestKey,input.clientRequestId);assert.equal(input.originalRequest.maxOutputTokens,8192);assert.deepEqual(s.document.value,before);assert.equal(s.calls.apply.length,0);
  assert.equal(await s.ai.applyResult(),true);assert.equal(await s.ai.applyResult(),false);assert.equal(s.calls.apply.length,1);assert.equal(s.calls.run.length,1);assert.deepEqual(s.calls.apply[0].application.assets.find(asset=>asset.id==="c1"),before.assets.find(asset=>asset.id==="c1"));
});

test("实际轮询结果允许后来改style及上传/固定/新增，但改剧本保留原回复拒绝覆盖",async context=>{
  const s=await setup(context,{run:input=>job(input,{status:"RUNNING",result:null}),get:latest=>({...latest,status:"SUCCEEDED",result:{originalResponse:raw()}})});
  await s.start();const phone=s.document.value.assets.find(asset=>asset.id==="phone");
  Object.assign(phone,{imageUrl:"/later-library.png",assetId:41,imageSource:"LIBRARY",identityLocked:true,referenceImages:["/ref.png"],referenceAssetIds:[42]});
  s.document.value.settings.visualStyle="用户后来纸雕风格";s.document.value.assets.push({id:"later",kind:"prop",name:"用户后来物品",description:"新增设定"});
  await s.ai.resume(301);await until(()=>s.ai.canApply.value,s.ai.resultError.value);
  const originalScript=s.document.value.script;s.document.value.script+="用户后来改剧本";await flush();
  assert.equal(s.ai.canApply.value,false);assert.match(s.ai.resultError.value,/剧本已改变/);assert.equal(await s.ai.applyResult(),false);
  assert.equal(s.calls.apply.length,0);assert.equal(s.calls.run.length,1);assert.equal(s.ai.activeJob.value.result.originalResponse,raw());
  s.document.value.script=originalScript;await until(()=>s.ai.canApply.value,s.ai.resultError.value);
  assert.equal(await s.ai.applyResult(),true);assert.deepEqual(s.calls.apply[0].application.assets.find(asset=>asset.id==="phone"),plain(phone));
  assert.ok(s.calls.apply[0].application.assets.some(asset=>asset.id==="later"));
  s.document.value.script+="应用后继续改剧本";await flush();
  assert.equal(s.ai.resultError.value,"");assert.equal(s.ai.canApply.value,false);assert.equal(await s.ai.applyResult(),false);
  assert.equal(s.calls.apply.length,1);assert.equal(s.calls.run.length,1);assert.equal(s.ai.activeJob.value.result.originalResponse,raw());
});

test("完整性提交断线只恢复冻结原key/body，期间style变化不重新收费或改旧消息",async context=>{
  const s=await setup(context,{run:(input,calls)=>{if(calls.run.length===1)throw new ApiError("NETWORK","回包断线",0,null,"");return job(input);}});await s.start();assert.equal(s.ai.uncertain.value,true);const input=plain(s.calls.run[0].input);s.document.value.settings.visualStyle="等待期间新风格";await s.ai.recover();await until(()=>s.ai.canApply.value,s.ai.resultError.value);assert.equal(s.calls.run.length,2);assert.deepEqual(s.calls.run[1].input,input);assert.equal(new Set(s.calls.run.map(call=>call.input.clientRequestId)).size,1);assert.equal(s.calls.save,1);assert.equal(s.calls.apply.length,0);
});

test("完整性轮询迟到后切项目或账号，旧回复不能进入新任务或触发应用",async context=>{
  for(const change of[s=>{s.projectId.value=9;},s=>{s.ownerId.value=202;}]){const gate=deferred(),s=await setup(context,{run:input=>job(input,{status:"RUNNING",result:null}),get:()=>gate.promise});await s.start();const previous=s.ai.activeJob.value,reading=s.ai.resume(301);await flush();change(s);await flush();gate.resolve({...previous,status:"SUCCEEDED",result:{originalResponse:raw()}});await reading;await flush();assert.equal(s.ai.activeJob.value,null);assert.equal(s.ai.canApply.value,false);assert.equal(s.calls.apply.length,0);assert.equal(s.calls.run.length,1);s.host.unmount();}
});

test("全片校准先应用原完整性校对，再独立生成视频正文，完成不附加重排或图片任务",async context=>{
  let s;
  s=await setup(context,{applyToDocument:true,run:input=>{
    if(input.operation==="ORIGINAL_ASSET_COVERAGE")return job(input);
    assert.equal(input.operation,"VIDEO_PROMPT");assert.equal(s.calls.apply.length,1,"正文请求必须等待完整性结果应用");
    const source=plain(s.document.value),targetShots=source.shots.filter(shot=>input.targetShotIds.includes(shot.id));
    return{taskId:302,projectId:8,operation:"VIDEO_PROMPT",clientRequestId:input.clientRequestId,sourceRevision:input.expectedRevision,
      sourceScript:source.script,status:"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,targetShots,
      result:{shots:targetShots.map(shot=>({id:shot.id,videoPrompt:shot.timeline.map(piece=>`[${piece.startSeconds}–${piece.endSeconds}秒] ${piece.action||piece.dialogue}`).join("\n")})),warnings:[],
        compatibility:{version:1,origin:"VIMIX_COMPAT",operation:"VIDEO_PROMPT",stage:"VIDEO_PROMPT",videoPromptVersion:1,planningDurationSeconds:15,maxShotDurationSeconds:30,videoCapabilityKnown:false,
          sourceScope:{assets:source.assets,settings:source.settings,shots:source.shots}}},
      errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z"};
  }});
  s.document.value.analysedScript=s.document.value.script;s.document.value.storyboardSourceScript=s.document.value.script;
  s.document.value.beats=parseScreenplay(s.document.value.script).beats;s.document.value.shots=buildStoryboards(s.document.value.beats,{targetDurationSeconds:5});
  const originalShots=plain(s.document.value.shots);await s.flow.startCalibration();await until(()=>s.calls.ready===1||!!s.flow.error.value,s.flow.error.value);
  assert.equal(s.flow.error.value,"");assert.equal(s.calls.ready,1);assert.deepEqual(s.calls.run.map(call=>call.input.operation),["ORIGINAL_ASSET_COVERAGE","VIDEO_PROMPT"]);
  assert.deepEqual(s.calls.run[1].input.targetShotIds,originalShots.map(shot=>shot.id));assert.equal(s.calls.apply.length,2);assert.deepEqual(s.calls.images,[]);
  assert.deepEqual(plain(s.document.value.shots.map(({videoPrompt,videoPromptSourceKey,...shot})=>shot)),originalShots);
  assert.ok(s.document.value.shots.every(shot=>studioVideoPromptIsCurrent(s.document.value,shot)));assert.equal(s.flow.pending.value,false);
});
