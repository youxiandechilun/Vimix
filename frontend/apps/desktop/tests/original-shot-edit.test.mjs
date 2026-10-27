import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {readFile} from "node:fs/promises";
import {createHash} from "node:crypto";
import vm from "node:vm";
import ts from "typescript";
import {componentServer} from "./helpers/component-host.mjs";
import {hasOriginalArtifacts,originalPureHost} from "./helpers/laoma-original-host.mjs";
import {rawShot} from "./fixtures/laoma-original-cases.mjs";
import * as kernel from "../src/creation/laoma-kernel.js";

const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const edits=await server.ssrLoadModule("/src/creation/original-shot-edit.ts");
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {parseScreenplay}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const stateApi=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {originalRepairProject}=await server.ssrLoadModule("/src/creation/original-repair-workflow.ts");
const {studioVideoInput}=await server.ssrLoadModule("/src/creation/studio-video-input.ts");
const original=await hasOriginalArtifacts()?await originalPureHost():undefined;
const clone=value=>JSON.parse(JSON.stringify(value));
function fixture({timeline=true,manual=false}={}){
  const document=emptyStudio();document.script="林夏：你好。\n林夏：再见。";
  const parsed=parseScreenplay(document.script);document.beats=parsed.beats;document.analysedScript=document.script;document.storyboardSourceScript=document.script;
  document.assets=[{id:"c1",kind:"character",name:"林夏",description:"人物"},{id:"s1",kind:"scene",name:"客厅",description:"房间"},{id:"s2",kind:"scene",name:"走廊",description:"通道"}];
  const native=[rawShot("你好。"),rawShot("再见。")].map((shot,index)=>{
    if(!timeline)shot.timeline=[];
    else Object.assign(shot.timeline[0],{nativeProof:{sourceIds:[1,2],verbatim:"不从flat重建"},direction:{pauseSeconds:.4,originalCameraRule:"保留"}});
    Object.assign(shot,{id:`native-${index+1}`,referenceImages:["/original-reference.png"],linkedAssetIds:["c1","s1"],automaticAssetIds:["c1","s1"],excludedAssetIds:["s2"],nativeExtra:{original:true}});
    shot.prompt=manual?"保留手工完整提示词":kernel.renderStructuredPrompt(shot,"标准分镜");
    // Build the old no-timeline auto-rendered fixture with original tn via Xu.
    // This fixture construction grants explicit overwrite; the tested adapter never does.
    if(!timeline&&!manual)shot=kernel.patchOriginalShot(shot,{visual:shot.visual+"（旧稿）"},{overwriteManualPrompt:true});
    return shot;
  });
  document.shots=projectOriginalShots(document,native,["shot-1","shot-2"]);
  Object.assign(document.shots[0],{imageUrl:"/actual-first.png",imageCandidateId:11,videoUrl:"/actual-first.mp4",videoCandidateId:12,
    firstFrameAssetId:13,firstFrameUrl:"/controlled.png",firstFrameSignature:"a".repeat(64),firstFrameSignatureVersion:2,firstFrameSource:"MANUAL"});
  document.originalStoryboard={version:1,sourceScript:document.script,sourceRevision:3,template:"标准分镜",responseText:"原模型完整响应",
    rawShots:clone(native),packed:{version:1,durationSeconds:15,rawShots:clone(native),shots:clone(native)},shotIds:["shot-1","shot-2"],editorFingerprint:stateApi.originalEditorFingerprint(document.shots)};
  return document;
}
const apply=(document,result)=>({...document,shots:result.shots,originalStoryboard:result.originalState});
const outcome=action=>{try{return {value:clone(action())};}catch(error){return {message:error.message,code:error.code};}};
function nativeSource(document,index=0){return {...clone((document.originalStoryboard.currentShots??document.originalStoryboard.packed.shots)[index]),id:document.shots[index].id};}

test("native标题编辑只改current，原raw/pack/reply与未知时间轴字段及实际媒体ID保留",()=>{
  const document=fixture(),before=clone(document),result=edits.patchOriginalStudioShot(document,"shot-1",{title:"新的标题"});
  assert.deepEqual(document,before);assert.equal(result.nativeShots[0].title,"新的标题");
  assert.deepEqual(result.nativeShots[0].timeline,before.originalStoryboard.packed.shots[0].timeline);
  assert.deepEqual(result.nativeShots[0].nativeExtra,{original:true});assert.deepEqual(result.originalState.rawShots,before.originalStoryboard.rawShots);
  assert.deepEqual(result.originalState.packed,before.originalStoryboard.packed);assert.equal(result.originalState.responseText,before.originalStoryboard.responseText);
  for(const key of ["imageUrl","videoUrl","imageCandidateId","videoCandidateId","firstFrameAssetId","firstFrameSignature","firstFrameSignatureVersion"])
    assert.equal(result.shots[0][key],before.shots[0][key]);
  assert.equal(stateApi.originalProjectionCurrent(apply(document,result)),true);assert.doesNotThrow(()=>readStudio(apply(document,result)));
  assert.equal(originalRepairProject(apply(document,result),8).storyboards[0].title,"新的标题");
});

test("native场景编辑沿Xu替换场景素材和文字，保留未知细节，只有原Xu决定删除的证明字段被删除",()=>{
  const document=fixture(),result=edits.patchOriginalStudioShot(document,"shot-1",{sceneName:"走廊"});
  const expected=kernel.patchOriginalShot(nativeSource(document),{sceneName:"走廊"},{sceneAssets:document.assets.filter(asset=>asset.kind==="scene")});
  assert.deepEqual(result.nativeShots[0],expected);assert.deepEqual(result.nativeShots[0].linkedAssetIds,["c1","s2"]);
  assert.deepEqual(result.shots[0].linkedAssetIds,["c1","s2"]);assert.equal(result.nativeShots[0].timeline[0].continuityState,undefined);
  assert.deepEqual(result.nativeShots[0].timeline[0].nativeProof,{sourceIds:[1,2],verbatim:"不从flat重建"});
  assert.equal(stateApi.originalProjectionCurrent(apply(document,result)),true);
});

test("包含原时间轴时整体visual/dialogue沿原TIMELINE_REQUIRED拒绝，不从flat分配原文",()=>{
  for(const patch of [{visual:"整段换画面"},{dialogue:"整段换台词"}]){
    const document=fixture(),before=clone(document),result=outcome(()=>edits.patchOriginalStudioShot(document,"shot-1",patch));
    assert.equal(result.code,"TIMELINE_REQUIRED");assert.deepEqual(document,before);
  }
});

test("无时间轴旧native的visual/dialogue一对一交给Xu，手工完整prompt精确保留并进入原冲突状态",()=>{
  const document=fixture({timeline:false});
  for(const patch of [{visual:"林夏走到门口"},{dialogue:"保留原标点。"}]){
    const result=edits.patchOriginalStudioShot(document,"shot-1",patch),expected=kernel.patchOriginalShot(nativeSource(document),patch,{sceneAssets:document.assets.filter(asset=>asset.kind==="scene")});
    assert.deepEqual(result.nativeShots[0],expected);assert.equal(stateApi.originalProjectionCurrent(apply(document,result)),true);
  }
  const text="  手工完整prompt\n\n逐字保留！  ",result=edits.patchOriginalStudioShot(document,"shot-1",{prompt:text});
  assert.equal(result.shots[0].prompt,text);assert.equal(result.shots[0].promptOverride,true);assert.equal(result.nativeShots[0].prompt,text);
  assert.throws(()=>originalRepairProject(apply(document,result),8),/完整提示词覆盖/);
  assert.equal(outcome(()=>edits.patchOriginalStudioShot(apply(document,result),"shot-1",{sceneName:"走廊"})).code,"MANUAL_PROMPT_CONFLICT");
  assert.doesNotThrow(()=>edits.patchOriginalStudioShot(apply(document,result),"shot-1",{title:"手写后仍能改标题"}));
});

test("源剧本、flat指纹或镜头ID已变时拒绝，复杂摄影和flat时间轴不伪造native映射",()=>{
  for(const change of [document=>document.script+="改稿",document=>document.shots[0].visual="仅改flat",document=>document.shots.reverse()]){
    const document=fixture();change(document);assert.equal(outcome(()=>edits.patchOriginalStudioShot(document,"shot-1",{title:"标题"})).code,"ORIGINAL_SOURCE_MISMATCH");
  }
  const document=fixture();for(const patch of [{camera:"推进"},{cameraPosition:"侧后方"},{timeline:[]},{durationSeconds:10}])
    assert.equal(outcome(()=>edits.patchOriginalStudioShot(document,"shot-1",patch)).code,"UNSUPPORTED_NATIVE_EDIT");
  assert.throws(()=>edits.patchOriginalStudioShot(document,"不存在",{title:"标题"}),/编号/);
});

test("字段边界和prompt结构混改沿原Xu错误，不截断或推定覆盖授权",()=>{
  const document=fixture();for(const patch of [{title:"x".repeat(121)},{sceneName:"x".repeat(81)},{prompt:"x".repeat(20001)}])
    assert.equal(outcome(()=>edits.patchOriginalStudioShot(document,"shot-1",patch)).code,"TEXT_LIMIT");
  assert.equal(outcome(()=>edits.patchOriginalStudioShot(document,"shot-1",{prompt:"完整",sceneName:"走廊"})).code,"INVALID_EDIT");
  const manual=fixture({manual:true});assert.equal(outcome(()=>edits.patchOriginalStudioShot(manual,"shot-1",{sceneName:"走廊"})).code,"MANUAL_PROMPT_CONFLICT");
});

test("原可见时长入口只改1..300整数，不缩放时间轴、不改prompt、不清媒体或手写状态",()=>{
  const document=fixture({manual:true}),before=clone(document);
  for(const duration of [1,10,30,60,300]){
    const result=edits.resizeOriginalStudioShot(document,"shot-1",duration),native=nativeSource(document);
    assert.deepEqual(result.nativeShots[0],{...native,durationSeconds:duration});assert.deepEqual(result.shots[0],{...before.shots[0],durationSeconds:duration});
    assert.equal(stateApi.originalProjectionCurrent(apply(document,result)),true);assert.deepEqual(result.originalState.rawShots,before.originalStoryboard.rawShots);
  }
  for(const duration of [0,301,1.5,NaN,Infinity])assert.throws(()=>edits.resizeOriginalStudioShot(document,"shot-1",duration),/1–300/);
  assert.deepEqual(document,before);
});

test("编辑第二次只读取上次current原生结果，不回退immutable packed或推回flat",()=>{
  const document=fixture(),first=edits.patchOriginalStudioShot(document,"shot-1",{sceneName:"走廊"});
  const updated=apply(document,first),second=edits.patchOriginalStudioShot(updated,"shot-1",{title:"连续编辑"});
  assert.equal(second.nativeShots[0].sceneName,"走廊");assert.deepEqual(second.nativeShots[0].linkedAssetIds,["c1","s2"]);
  assert.equal(second.originalState.packed.shots[0].sceneName,"客厅");assert.equal(second.nativeShots[1].dialogue,"再见。");
});

test("nativeAuthoring保存空时间轴与短于原时间轴的时长，失去可信snapshot时仍严格拒绝",()=>{
  const empty=fixture({timeline:false});assert.doesNotThrow(()=>readStudio(empty));
  const edited=edits.patchOriginalStudioShot(empty,"shot-1",{visual:"无时间轴的原生场景动作"});assert.doesNotThrow(()=>readStudio(apply(empty,edited)));
  const document=fixture(),short=apply(document,edits.resizeOriginalStudioShot(document,"shot-1",10));assert.equal(short.shots[0].timeline[0].endSeconds,15);
  assert.doesNotThrow(()=>readStudio(short));assert.equal(short.shots[0].videoCandidateId,12);
  const flat=clone(short);delete flat.originalStoryboard;assert.throws(()=>readStudio(flat),/无效/);
  const stale=clone(short);stale.shots[0].title="只改显示而未同步native";assert.throws(()=>readStudio(stale),/无效/);
  const noProof=clone(empty);delete noProof.originalStoryboard;assert.throws(()=>readStudio(noProof),/无效/);
});

test("原300秒作者时长可保存但视频不能静默截短，时间轴和15秒固定前缀在提交前各自校验",()=>{
  const document=fixture();document.shots.forEach(shot=>{delete shot.firstFrameAssetId;delete shot.firstFrameUrl;delete shot.firstFrameSignature;delete shot.firstFrameSignatureVersion;delete shot.firstFrameSource;});
  document.originalStoryboard.editorFingerprint=stateApi.originalEditorFingerprint(document.shots);
  const short=apply(document,edits.resizeOriginalStudioShot(document,"shot-1",10));assert.throws(()=>studioVideoInput(short,short.shots[0]),/需要至少 15 秒/);
  const long=apply(document,edits.resizeOriginalStudioShot(document,"shot-1",300));assert.doesNotThrow(()=>readStudio(long));assert.throws(()=>studioVideoInput(long,long.shots[0]),/1至30秒/);
  assert.equal(long.shots[0].durationSeconds,300);assert.equal(long.originalStoryboard.currentShots[0].durationSeconds,300);assert.equal(long.shots[0].timeline[0].endSeconds,15);
  const exact=clone(document);exact.shots[0].prompt="【短剧专用｜15秒】原完整分镜";exact.shots[0].promptOverride=true;
  exact.originalStoryboard.currentShots=exact.originalStoryboard.packed.shots.map((shot,index)=>({...clone(shot),id:exact.originalStoryboard.shotIds[index]}));
  exact.originalStoryboard.currentShots[0].prompt=exact.shots[0].prompt;exact.originalStoryboard.editorFingerprint=stateApi.originalEditorFingerprint(exact.shots);
  assert.doesNotThrow(()=>studioVideoInput(exact,exact.shots[0]));exact.settings.video={duration:10};assert.throws(()=>studioVideoInput(exact,exact.shots[0]),/固定为15秒/);
  exact.settings.video={duration:15};const changed=apply(exact,edits.resizeOriginalStudioShot(exact,"shot-1",10));assert.throws(()=>studioVideoInput(changed,changed.shots[0]),/固定为15秒/);
  const fractional=clone(document);fractional.shots[0].durationSeconds=1.5;fractional.settings.video={referenceMode:"text"};assert.throws(()=>studioVideoInput(fractional,fractional.shots[0]),/1至30秒整数/);
});

test("与原shipped Xu及LC可见$y逐项差分，执行纯函数不运行客户端",{skip:!original},async()=>{
  for(const options of [{},{timeline:false},{manual:true}])for(const patch of [{title:"标题"},{sceneName:"走廊"},{visual:"新画面"},{dialogue:"新对白"},{prompt:"完整手写"}]){
    const document=fixture(options),native=nativeSource(document),scenes=document.assets.filter(asset=>asset.kind==="scene");
    const expected=outcome(()=>original.kernel.patchOriginalShot(native,patch,{sceneAssets:scenes}));
    const actual=outcome(()=>edits.patchOriginalStudioShot(document,"shot-1",patch).nativeShots[0]);assert.deepEqual(actual,expected);
  }
  const path=process.env.LAOMA_ORIGINAL_ROOT??"C:/Users/chilun/Desktop/老马/analysis/extracted/renderer-dist",buffer=await readFile(`${path}/main.js`);
  assert.equal(createHash("sha256").update(buffer).digest("hex"),"188a9d2d3ac0ee2367e20b63e51b84c6c6d4a07d0c558c315b41e29bd8a510a0");
  const source=ts.createSourceFile("main.js",buffer.toString("utf8"),ts.ScriptTarget.ESNext,true),fn=source.statements.find(node=>ts.isFunctionDeclaration(node)&&node.name?.text==="$y");assert.ok(fn);
  const duration=vm.runInNewContext(`(${fn.getText(source)})`),document=fixture();
  for(const seconds of [1,10,300,0,301,2.5])assert.deepEqual(outcome(()=>edits.resizeOriginalStudioShot(document,"shot-1",seconds).nativeShots[0]),outcome(()=>duration(nativeSource(document),seconds)));
});
