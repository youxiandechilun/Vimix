import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
import {makeStudioCalibrationFixture} from "./fixtures/studio-calibration-cases.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {parseScreenplay}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const {originalEditorFingerprint,originalProjectionCurrent}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {prepareStudioAiApplication}=await server.ssrLoadModule("/src/creation/studio-ai-result.ts");
const tr=await server.ssrLoadModule("/src/creation/studio-original-calibration.ts");
const {buildCompatibleStoryboard}=await server.ssrLoadModule("/src/creation/compatible-storyboard.ts");
const {patchCompatibleStudioShot}=await server.ssrLoadModule("/src/creation/compatible-shot-edit.ts");
const clone=value=>JSON.parse(JSON.stringify(value)),reverse=value=>Array.isArray(value)?value.map(reverse):value&&typeof value==="object"?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reverse(item)])):value;
function fixture(extra={}) {const d=makeStudioCalibrationFixture({emptyStudio,parseScreenplay,projectOriginalShots,originalEditorFingerprint},extra);d.settings.inference={template:"短剧专用15秒分镜",preferredDuration:15,stateReviewMode:"fast"};
  d.assets.push({id:"phone",kind:"prop",name:"手机",description:"黑色手机",assetId:51,imageUrl:"/actual-phone.png"},
    {id:"look",kind:"character",name:"林夏·蓝衣",identityId:"c1",lookStage:"蓝衣",description:"同一人物穿蓝衣",assetId:52,imageUrl:"/actual-look.png"});return d;}
function job(d,{operation="STORYBOARD",refine=false}={}) {const source=d.shots[0];return{taskId:801,projectId:12,operation,sourceRevision:4,sourceScript:d.script,status:"SUCCEEDED",textModelId:7,priceVersionId:9,isDev:false,errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z",
  ...(refine?{targetShots:clone(d.shots)}:{}),result:{shots:[{...(refine?{id:source.id}:{}),title:refine?"仅改标题":"兼容完整镜头",scene:source.sceneName,visual:source.visual,durationSeconds:source.durationSeconds,characters:[...source.characters],characterLooks:refine?clone(source.characterLooks):{"林夏":"look"},props:refine?[]:["手机"],linkedAssetIds:refine?[]:["phone"],startState:source.startState,endState:source.endState,transition:source.transition,shotSize:source.shotSize,camera:source.camera,
    sources:source.timeline.map(piece=>({beatId:piece.sourceBeatId,start:piece.sourceStart,end:piece.sourceEnd,startSeconds:piece.startSeconds,endSeconds:piece.endSeconds}))}],warnings:[],modelResponse:"真实兼容文字模型原始回包",compatibility:{version:1,origin:"VIMIX_COMPAT",operation,stage:refine?"REFINE":"DIRECT",planningDurationSeconds:15,maxShotDurationSeconds:15,videoCapabilityKnown:true,sourceScope:{assets:clone(d.assets),settings:clone(d.settings),shots:clone(d.shots)}}}};}
const applied=(d,r)=>readStudio({...d,assets:r.assets,beats:r.beats,shots:r.shots,storyboardSourceScript:d.script,originalStoryboard:r.originalStoryboard,storyboardGroups:r.storyboardGroups});

test("真实generic兼容结果保留角色造型/物品绑定，建立native后可进入原TR冻结",async()=>{
  const d=fixture(),before=clone(d),task=job(d),r=prepareStudioAiApplication(task,d),next=applied(d,r);
  assert.equal(r.originalStoryboard.provenance,"VIMIX_COMPAT");assert.equal(originalProjectionCurrent(next),true);const native=r.originalStoryboard.currentShots[0];assert.deepEqual(native.structuredPrompt.characters,["林夏"]);assert.ok(native.structuredPrompt.props.includes("手机"));assert.deepEqual(r.shots[0].characterLooks,{"林夏":"look"});assert.equal(native.structuredPrompt.characterLooks[0].assetName,"林夏·蓝衣");assert.ok(native.linkedAssetIds.includes("phone"));assert.deepEqual(d,before);assert.match(r.originalStoryboard.responseText,/真实兼容文字模型原始回包/);
  const request=await tr.freezeOriginalCalibrationRequest(next,12,7,"compatible_result_TR_001");assert.equal(request.mode,"original-storyboard-calibration-v1");assert.equal(request.input.project.storyboards[0].id,r.shots[0].id);assert.ok(request.input.project.storyboards[0].structuredPrompt.props.includes("手机"));
});

test("服务端sourceScope阻止后改定义/模板/原镜头覆盖，字典键序和后到媒体可保留",()=>{
  const d=fixture(),task=job(d);for(const mutate of[x=>x.assets[0].description="后来定义",x=>x.settings.visualStyle="新风格",x=>x.settings.inference.preferredDuration=30,x=>x.shots[0].title="后改旧镜头"]){const changed=clone(d);mutate(changed);assert.throws(()=>prepareStudioAiApplication(task,changed),/已变化/);}
  const current=clone(d);current.shots[0].imageUrl="/later.png";current.shots[0].videoCandidateId=900;current.assets[0].imageUrl="/later-asset.png";current.settings.video={duration:9};assert.doesNotThrow(()=>prepareStudioAiApplication(reverse(task),current));
  const bad=clone(task);bad.result.compatibility.sourceScope.assets.reverse();assert.throws(()=>prepareStudioAiApplication(bad,d),/已变化/);
});

test("compat所选优化仅标题可保手写全文与媒体，实际结构改动拒绝旧prompt覆盖",()=>{
  const source=fixture(),built=buildCompatibleStoryboard(source,{sourceRevision:4,maxShotDurationSeconds:15}),compatible=readStudio({...source,...built,storyboardSourceScript:source.script});
  compatible.shots[0].imageCandidateId=17;compatible.shots[0].imageUrl="/manual-compatible.png";compatible.shots[0].videoCandidateId=18;compatible.shots[0].videoUrl="/manual-compatible.mp4";
  const d=patchCompatibleStudioShot(compatible,compatible.shots[0].id,{prompt:"用户手写完整提示词\n逐字保持"}),task=job(d,{operation:"STORYBOARD_REFINE",refine:true}),r=prepareStudioAiApplication(task,d),next=applied(d,r);
  assert.equal(r.shots[0].title,"仅改标题");assert.equal(r.shots[0].prompt,d.shots[0].prompt);assert.equal(r.shots[0].promptOverride,true);assert.equal(r.shots[0].imageCandidateId,d.shots[0].imageCandidateId);assert.equal(r.shots[0].videoCandidateId,d.shots[0].videoCandidateId);assert.equal(r.originalStoryboard.currentShots[0].prompt,d.shots[0].prompt);assert.equal(originalProjectionCurrent(next),true);
  for(const mutate of[x=>x.visual="新动作",x=>x.camera="新运镜",x=>x.startState="新状态",x=>x.durationSeconds=16]){const changed=clone(task);mutate(changed.result.shots[0]);assert.throws(()=>prepareStudioAiApplication(changed,d),/手工修改|手写内容|20000|时长|时间轴/);}
});

test("兼容最大时长来自真实结果能力，长镜头、改对白来源或未知素材不静默截断",()=>{
  const d=fixture(),task=job(d),before=clone(d);const capped=clone(task);capped.result.compatibility.maxShotDurationSeconds=6;assert.throws(()=>prepareStudioAiApplication(capped,d),/不符合.*能力/);
  const badSource=clone(task);badSource.result.shots[0].sources[0].end--;assert.throws(()=>prepareStudioAiApplication(badSource,d),/原文|缺少|覆盖/);
  const missing=clone(task);missing.result.shots[0].linkedAssetIds=["unknown"];assert.throws(()=>prepareStudioAiApplication(missing,d),/不存在|素材/);assert.deepEqual(d,before);
});

test("DETAIL仅回填空作者字段，已有标题画面摄影造型和手工关联不被模型改写",()=>{
  const source=fixture(),built=buildCompatibleStoryboard(source,{sourceRevision:4,maxShotDurationSeconds:15});
  const d=patchCompatibleStudioShot(readStudio({...source,...built,storyboardSourceScript:source.script}),built.shots[0].id,
    {title:"作者原标题",visual:"作者原画面",shotSize:"作者原景别",camera:"作者原运镜",cameraPosition:"",characterLooks:{"林夏":"look"},linkedAssetIds:["phone"]});
  const task=job(d,{operation:"STORYBOARD_DETAIL",refine:true});Object.assign(task.result.shots[0],{title:"模型另写标题",visual:"模型另写画面",shotSize:"模型另写景别",camera:"模型另写运镜",cameraPosition:"模型回填侧面机位",characterLooks:{},linkedAssetIds:["s1"]});
  const before=clone(d),result=prepareStudioAiApplication(task,d),shot=result.shots[0];
  for(const field of["title","visual","shotSize","camera","characterLooks","linkedAssetIds","excludedAssetIds","prompt","promptOverride"])assert.deepEqual(shot[field],before.shots[0][field],field);
  assert.equal(shot.cameraPosition,"模型回填侧面机位");assert.equal(shot.durationSeconds,before.shots[0].durationSeconds);assert.equal(originalProjectionCurrent(applied(d,result)),true);assert.deepEqual(d,before);
});
