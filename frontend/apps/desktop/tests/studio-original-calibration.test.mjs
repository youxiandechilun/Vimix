import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
import {rawShot,project as baseProject} from "./fixtures/laoma-original-cases.mjs";
import {ORIGINAL_SHARED,renderStructuredPrompt} from "../src/creation/laoma-kernel.js";

const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const api=await server.ssrLoadModule("/src/creation/studio-original-calibration.ts");
const pure=await server.ssrLoadModule("/src/creation/original-storyboard-calibration.ts");
const state=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const clone=value=>JSON.parse(JSON.stringify(value));
const beforeState="林夏在客厅，姿态未知",afterState="林夏在客厅，姿态与持物未知";
const rawPatch=(extra={})=>JSON.stringify({changes:[{shot:1,reason:"只补清未明的状态",sourceRefs:[1],states:[{segment:1,start:afterState,end:afterState}]}],reviews:[],...extra});
function fixture({manual=false,second=false}={}) {
  const document=emptyStudio();document.script=baseProject.scriptText+(second?"\n林夏：再见。":"");
  document.analysedScript=document.script;document.storyboardSourceScript=document.script;
  document.assets=[...baseProject.characters.map(asset=>({...clone(asset),kind:"character"})),...baseProject.scenes.map(asset=>({...clone(asset),kind:"scene"}))];
  document.settings.inference={template:"标准分镜",preferredDuration:15,stateReviewMode:"same"};
  const native=[rawShot(),...(second?[rawShot("再见。")]:[])].map((shot,index)=>{
    Object.assign(shot,{id:`shot-${index+1}`,imageUrl:`/native-${index+1}.png`,videoTaskId:`upstream-${index+1}`,nativeEvidence:{preserved:true}});
    shot.visual=ORIGINAL_SHARED.Sn;shot.timeline[0].action=ORIGINAL_SHARED.Sn;
    Object.assign(shot.timeline[0].continuityState,{start:beforeState,end:beforeState});
    Object.assign(shot.structuredPrompt,{sceneState:beforeState,continuity:beforeState});
    shot.prompt=renderStructuredPrompt(shot,"标准分镜")+(manual&&index===(second?1:0)?"\n手工全文逐字保留":"");return shot;
  });
  document.shots=projectOriginalShots(document,native,native.map(shot=>shot.id));
  Object.assign(document.shots[0],{imageUrl:"/controlled.png",imageCandidateId:17,videoUrl:"/controlled.mp4",videoCandidateId:18,
    firstFrameAssetId:19,firstFrameUrl:"/first.png",firstFrameSignature:"a".repeat(64),firstFrameSignatureVersion:2,firstFrameSource:"MANUAL"});
  if(manual)document.shots[second?1:0].promptOverride=true;
  document.originalStoryboard={version:1,sourceScript:document.script,sourceRevision:3,template:"标准分镜",responseText:"原始模型回复逐字保留",
    rawShots:clone(native),packed:{version:1,durationSeconds:15,rawShots:clone(native),shots:clone(native)},shotIds:native.map(shot=>shot.id),editorFingerprint:state.originalEditorFingerprint(document.shots)};
  return document;
}
const freeze=(doc=fixture(),key="calibration_first_1")=>api.freezeOriginalCalibrationRequest(doc,12,7,key);
const reorder=value=>Array.isArray(value)?value.map(reorder):value&&typeof value==="object"?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reorder(item)])):value;

test("TR actual bridge冻结真实system/content及独立native源，不把flat时间轴回造原文",async()=>{
  const document=fixture(),before=clone(document),request=await freeze(document);
  assert.equal(request.mode,"original-storyboard-calibration-v1");assert.equal(request.attempt,1);assert.equal(request.parentTaskId,undefined);
  assert.match(request.system,/全片连续性与参考素材校准员/);assert.equal(request.maxOutputTokens,8192);
  assert.equal(request.input.project.id,"12");assert.equal(request.input.scope.modelId,"7");assert.equal(request.input.project.storyboards[0].id,"shot-1");
  assert.deepEqual(request.input.project.storyboards[0].nativeEvidence,{preserved:true});
  assert.deepEqual(document,before);document.assets[0].description="后来描述";assert.equal(request.sourceAssets[0].description,before.assets[0].description);
  await api.validateOriginalCalibrationMessages(request,{projectId:12,modelId:7,requestKey:request.singleRequestKey,sourceScript:before.script});
  const original=await pure.buildOriginalStoryboardCalibrationRequest(request.input);assert.equal(request.system,original.system);assert.equal(request.content,original.content);
});

test("scope精确采用LC模板时长规则和Q默认，普通/智能资产签名边界不同",async()=>{
  const document=fixture();document.settings.inference.preferredDuration=30;
  for(const [template,duration] of [["标准分镜",30],["短剧专用",15],["短剧15秒分镜专用",15],["智能导演分镜",30],["短剧专用15秒分镜",30]]) {
    document.settings.inference.template=template;const actual=api.originalCalibrationScope(document,7);
    assert.equal(actual.duration,duration);assert.deepEqual(actual.directorSettings,{duration:30,timingMode:"fixed",density:"compact"});
  }
  document.settings.inference.template="标准分镜";const ordinary=await freeze(document);document.assets[0].voiceDescription="后来声音";assert.equal(api.originalCalibrationSourceCurrent(document,ordinary),true);
  document.settings.inference.template="智能导演分镜";const intelligent=await freeze(document);document.assets[0].voiceDescription="新的身份声音";assert.equal(api.originalCalibrationSourceCurrent(document,intelligent),false);
  assert.equal(api.originalCalibrationScope(document,7,{stateReviewModelId:"actual-fast-model"}).stateReviewModelId,"actual-fast-model");
});

test("envelope拒绝错项目/模型/key/脚本/伪造源/非法父轮，异步admission拒改消息",async()=>{
  const request=await freeze();
  for(const expected of [{projectId:13},{modelId:8},{requestKey:"another_key"},{sourceScript:"新脚本"},{parentTaskId:10}])assert.throws(()=>api.validateFrozenOriginalCalibrationRequest(request,expected),/冻结请求/);
  for(const mutate of [x=>x.input.project.storyboards[0].title="伪造源",x=>x.sourceShots[0].title="flat只改标题",x=>x.sourceOriginalState.shotIds=["other"],x=>x.maxOutputTokens=9999,x=>x.parentTaskId=1]){
    const bad=clone(request);mutate(bad);assert.throws(()=>api.validateFrozenOriginalCalibrationRequest(bad),/冻结请求/);
  }
  for(const field of ["system","content"]){const bad=clone(request);bad[field]+="额外命令";await assert.rejects(api.validateOriginalCalibrationMessages(bad),/消息不属于/);}
});

test("ys/Od只容许媒体和非签名资产资料后改，结构/script/style/设定/素材定义改动拒绝",async()=>{
  const document=fixture(),request=await freeze(document);
  document.shots[0].imageUrl="/late.png";document.shots[0].videoCandidateId=88;document.shots[0].videoUrl="/late.mp4";
  document.originalStoryboard.currentShots=clone(document.originalStoryboard.packed.shots);document.originalStoryboard.currentShots[0].videoTaskId="late-upstream";
  Object.assign(document.assets[0],{imageUrl:"/uploaded-finished.png",referenceImages:["/new-ref.png"],locked:true});
  document.settings.aspectRatio="16:9";document.settings.video={duration:9};
  assert.equal(api.originalCalibrationSourceCurrent(document,request),true);
  for(const change of [x=>x.script+="新稿",x=>x.settings.visualStyle="新风格",x=>x.assets[0].description="新定义",x=>x.assets.push({id:"later",kind:"prop",name:"新道具",description:"定义"}),
    x=>x.originalStoryboard.currentShots[0].title="新标题",x=>x.originalStoryboard.currentShots[0].referenceImages=["/shot-ref.png"],x=>x.shots[0].visual="仅改显示"]){
    const changed=clone(document);change(changed);assert.equal(api.originalCalibrationSourceCurrent(changed,request),false);
  }
});

test("native mapper保留真实upstreamId，不把candidate ID/视频URL伪造成任务编号",()=>{
  const document=fixture();document.shots[0].videoCandidateId=99999;document.shots[0].videoUrl="/local-candidate.mp4";
  const native=api.nativeCalibrationProject(document,12);assert.equal(native.storyboards[0].videoTaskId,"upstream-1");assert.equal(native.storyboards[0].imageUrl,"/controlled.png");
  delete document.originalStoryboard;assert.throws(()=>api.nativeCalibrationProject(document,12),/原始分镜快照/);
});

test("packed原快照空prompt与旧native ID保持证据，映射只附editor ID不暗改prompt",async()=>{
  const document=fixture();document.originalStoryboard.packed.shots[0].prompt="";document.originalStoryboard.packed.shots[0].id="historical-native-id";
  document.shots[0].prompt="";document.originalStoryboard.editorFingerprint=state.originalEditorFingerprint(document.shots);
  const request=await freeze(document);assert.equal(request.input.project.storyboards[0].id,"shot-1");assert.equal(request.input.project.storyboards[0].prompt,"");
  assert.equal(request.sourceOriginalState.packed.shots[0].id,"historical-native-id");await api.validateOriginalCalibrationMessages(request);
});

test("TR安全apply只更新current+display+canonical指纹，raw/pack/reply和所有受控媒体保留",async()=>{
  const document=fixture(),request=await freeze(document),before=clone(document),result=await api.applyOriginalCalibrationResponse(document,request,rawPatch());
  assert.equal(result.changes.length,1);assert.equal(result.calibration.changes.length,1);assert.equal(result.nativeShots[0].timeline[0].continuityState.start,afterState);
  assert.equal(result.shots[0].startState,afterState);assert.equal(result.shots[0].dialogue,before.shots[0].dialogue);
  assert.deepEqual(result.originalStoryboard.rawShots,before.originalStoryboard.rawShots);assert.deepEqual(result.originalStoryboard.packed,before.originalStoryboard.packed);assert.equal(result.originalStoryboard.responseText,before.originalStoryboard.responseText);
  for(const key of ["imageUrl","videoUrl","imageCandidateId","videoCandidateId","firstFrameAssetId","firstFrameUrl","firstFrameSignature","firstFrameSignatureVersion","firstFrameSource"])assert.equal(result.shots[0][key],before.shots[0][key]);
  assert.deepEqual(result.localMediaAffectedShotIds,["shot-1"]);const applied={...document,shots:result.shots,originalStoryboard:result.originalStoryboard};
  assert.equal(state.originalProjectionCurrent(applied),true);assert.doesNotThrow(()=>readStudio(applied));assert.deepEqual(document,before);
});

test("未变化手写全文允许整次校准，一镜实际修改不覆盖另一镜的manual全文",async()=>{
  const manual=fixture({manual:true}),first=await freeze(manual),same=await api.applyOriginalCalibrationResponse(manual,first,JSON.stringify({changes:[],reviews:[]}));
  assert.deepEqual(same.shots,manual.shots);assert.deepEqual(same.originalStoryboard,manual.originalStoryboard);assert.deepEqual(same.changes,[]);
  const conflict=await api.decodeOriginalCalibrationResponse(manual,first,rawPatch());assert.equal(conflict.status,"retry");assert.match(conflict.receipts[0].validationError,/手工修改/);
  const document=fixture({manual:true,second:true}),request=await freeze(document),result=await api.applyOriginalCalibrationResponse(document,request,rawPatch());
  assert.deepEqual(result.shots[1],document.shots[1]);assert.equal(result.shots[1].promptOverride,true);assert.equal(result.changes.length,1);
});

test("原导演prefix全局禁止但模板名字本身不伪造额外拒绝",async()=>{
  const document=fixture();document.originalStoryboard.packed.shots[0].prompt="[出镜角色-物品-场景]：原导演设计";
  await assert.rejects(freeze(document),/导演设计/);
  const ordinary=fixture();ordinary.settings.inference.template="短剧专用15秒分镜";await freeze(ordinary);
});

test("唯一第二轮绑定服务端父ID和原raw，输入不改key、不串父、不产生第三轮",async()=>{
  const document=fixture(),first=await freeze(document),badRaw="原模型无效回复（逐字留存）",decoded=await api.decodeOriginalCalibrationResponse(document,first,badRaw);
  assert.equal(decoded.status,"retry");const second=await api.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_71",{request:first,priorResponse:badRaw,parentTaskId:71});
  assert.equal(second.parentTaskId,71);assert.equal(second.attempt,2);assert.deepEqual(second.input,first.input);assert.deepEqual(second.priorResponses,[badRaw]);
  assert.equal(second.system,decoded.nextRequest.system);assert.equal(second.content,decoded.nextRequest.content);
  await api.validateOriginalCalibrationMessages(second,{parentTaskId:71,projectId:12,modelId:7,requestKey:second.singleRequestKey});
  assert.throws(()=>api.validateFrozenOriginalCalibrationRequest(second,{parentTaskId:72}),/冻结请求/);
  await assert.rejects(api.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_72",{request:second,priorResponse:"bad",parentTaskId:72}),/最多两轮/);
  await assert.rejects(api.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_71"),/首轮/);
  const result=await api.applyOriginalCalibrationResponse(document,second,rawPatch());assert.equal(result.calibration.attempts.length,2);assert.equal(result.changes.length,1);
});

test("失败两轮与待修候选不部分apply，第三轮无入口",async()=>{
  const document=fixture(),request=await freeze(document),before=clone(document);
  await assert.rejects(api.applyOriginalCalibrationResponse(document,request,"bad first raw"),/需要修正/);
  const second=await api.freezeOriginalCalibrationRequest(document,12,7,"original_calibration_2_71",{request,priorResponse:"bad first raw",parentTaskId:71});
  const outcome=await api.decodeOriginalCalibrationResponse(document,second,"bad second raw");assert.equal(outcome.status,"failed");
  await assert.rejects(api.applyOriginalCalibrationResponse(document,second,"bad second raw"));assert.deepEqual(document,before);
});

test("freeze/decode/apply异步期间改源拒绝迟到覆盖，媒体迟到更新允许且留最新",async()=>{
  const document=fixture(),pendingFreeze=freeze(document);document.assets[0].description="冻结期间新定义";await assert.rejects(pendingFreeze,/已变化/);
  const newer=fixture(),request=await freeze(newer),pendingDecode=api.decodeOriginalCalibrationResponse(newer,request,rawPatch());newer.script+="改稿";await assert.rejects(pendingDecode,/已变化/);
  const edited=fixture(),frozen=await freeze(edited),pendingApply=api.applyOriginalCalibrationResponse(edited,frozen,rawPatch());
  edited.originalStoryboard.currentShots=clone(edited.originalStoryboard.packed.shots);edited.originalStoryboard.currentShots[0].title="期间改标题";await assert.rejects(pendingApply,/已变化/);
  const media=fixture(),f=await freeze(media),applying=api.applyOriginalCalibrationResponse(media,f,rawPatch());media.shots[0].imageUrl="/completed-during-decode.png";media.shots[0].videoCandidateId=333;
  media.originalStoryboard.currentShots=clone(media.originalStoryboard.packed.shots);media.originalStoryboard.currentShots[0].videoTaskId="completed-during-decode-task";
  const result=await applying;assert.equal(result.shots[0].imageUrl,"/completed-during-decode.png");assert.equal(result.shots[0].videoCandidateId,333);assert.equal(result.nativeShots[0].videoTaskId,"completed-during-decode-task");
});

test("MySQL JSON递归键重排能恢复原ys/Od顺序，原system/content/key/signature逐字保留",async()=>{
  const document=fixture(),first=await freeze(document),restored=reorder(first),current=reorder(document);
  const source=clone(restored);api.validateFrozenOriginalCalibrationRequest(restored,{projectId:12,modelId:7});await api.validateOriginalCalibrationMessages(restored);
  assert.equal(api.originalCalibrationSourceCurrent(current,restored),true);
  const result=await api.applyOriginalCalibrationResponse(current,restored,rawPatch());assert.equal(result.changes.length,1);
  assert.deepEqual(restored,source);assert.equal(restored.system,first.system);assert.equal(restored.content,first.content);assert.equal(restored.shotsSignature,first.shotsSignature);assert.equal(restored.inputSignature,first.inputSignature);assert.equal(restored.singleRequestKey,first.singleRequestKey);
  const second=await api.freezeOriginalCalibrationRequest(current,12,7,"original_calibration_2_71",{request:restored,priorResponse:"first invalid",parentTaskId:71});
  const secondRestored=reorder(second);await api.validateOriginalCalibrationMessages(secondRestored,{parentTaskId:71});
  const decoded=await api.decodeOriginalCalibrationResponse(current,secondRestored,rawPatch());assert.equal(decoded.status,"complete");assert.equal(decoded.result.attempts.length,2);
  for(const mutate of[x=>x.input.project.storyboards[0].timeline.push(clone(x.input.project.storyboards[0].timeline[0])),x=>x.input.project.storyboards[0].nativeEvidence.preserved=false,x=>x.sourceAssets[0].name="更名"]){
    const bad=reorder(first);mutate(bad);assert.throws(()=>api.validateFrozenOriginalCalibrationRequest(bad),/冻结请求/);
  }
});
