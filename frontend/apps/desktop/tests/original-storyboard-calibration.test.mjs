import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {readFile} from "node:fs/promises";
import {componentServer} from "./helpers/component-host.mjs";
import {hasOriginalAssetArtifacts,originalAssetPureHost} from "./helpers/laoma-original-assets-host.mjs";
import {rawShot,project as baseProject} from "./fixtures/laoma-original-cases.mjs";
import * as engine from "../src/creation/original-storyboard-calibration-engine.js";
import {ORIGINAL_SHARED,renderStructuredPrompt} from "../src/creation/laoma-kernel.js";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const api=await server.ssrLoadModule("/src/creation/original-storyboard-calibration.ts");
const available=await hasOriginalAssetArtifacts(false),original=available?await originalAssetPureHost("original-storyboard-calibration.manifest.json"):null;
const clone=value=>JSON.parse(JSON.stringify(value));
const reverseKeys=value=>Array.isArray(value)?value.map(reverseKeys):value&&typeof value==="object"?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reverseKeys(item)])):value;
const beforeState="林夏在客厅，姿态未知",afterState="林夏在客厅，姿态与持物未知";
const scope={modelId:"actual-text-model",duration:15,template:"标准分镜"};
function project(extra={}) {
  const p=clone(baseProject);p.id="calibration-1";p.visualStyle={presetId:"modern-realistic"};
  p.scenes.push({id:"s2",name:"厨房",description:"现代公寓厨房"});
  const shot=rawShot();Object.assign(shot,{id:"shot-1",imageUrl:"/first.png",videoTaskId:"upstream-video-1"});
  shot.visual=ORIGINAL_SHARED.Sn;shot.timeline[0].action=ORIGINAL_SHARED.Sn;
  Object.assign(shot.timeline[0].continuityState,{start:beforeState,end:beforeState});
  Object.assign(shot.structuredPrompt,{sceneState:beforeState,continuity:beforeState});shot.prompt=renderStructuredPrompt(shot);p.storyboards=[shot];
  return{...p,...extra};
}
const patch=(extra={})=>({changes:[{shot:1,reason:"只补清未明的状态",sourceRefs:[1],states:[{segment:1,start:afterState,end:afterState}]}],reviews:[],...extra});
const outcome=callback=>{try{return{value:clone(callback())};}catch(error){return{error:{message:error.message,...(error.code?{code:error.code}:{})}};}};

test("TR纯闭包锁定原发行hash/声明，gC仅移除默认网络transport",async()=>{
  const manifest=JSON.parse(await readFile(new URL("../src/creation/original-storyboard-calibration.manifest.json",import.meta.url),"utf8"));
  assert.equal(manifest.version,"0.1.219");assert.equal(manifest.mainBindings.length,21);assert.equal(manifest.sharedBindings.length,218);
  assert.equal(manifest.mainApi.buildCalibrationPrompt,"A5");assert.equal(manifest.mainApi.runCalibration,"gC");
  const text=await readFile(new URL("../src/creation/original-storyboard-calibration-engine.js",import.meta.url),"utf8");
  assert.doesNotMatch(text,/\b(?:fetch\(|localStorage\.|window\.|XMLHttpRequest|Authorization|apiKey)\b/u);assert.match(text,/async function gC\(e, t\)/);
});

test("A5发真实全片连续性提示词和逐镜beats，schema与asset-coverage不同",async()=>{
  const input={project:project(),scope},request=await api.buildOriginalStoryboardCalibrationRequest(input);
  assert.equal(request.maxOutputTokens,8192);assert.equal(request.attempt,1);assert.match(request.system,/全片连续性与参考素材校准员/);
  assert.match(request.system,/reviews/);assert.match(request.system,/无问题用空 changes/);assert.doesNotMatch(request.system,/^storyboard-segments/);
  const body=JSON.parse(request.content);assert.equal(body.source,input.project.scriptText);assert.equal(body.shots[0].beats[0].dialogue,"你好。");
  assert.equal(body.shots[0].shot,1);assert.deepEqual(body.sourceLines,[{id:1,text:"林夏：你好。"}]);assert.equal("outputContract"in request,false);
  assert.deepEqual(input,{project:project(),scope});
});

function originalContext(input,host) {
  const p=input.project,names=p.characters.map(asset=>asset.name),source=p.scriptText,cues=host.parseSourceCues(source,names);
  const plan=host.buildSourcePlan(source,names,cues,host.buildDialogueUnits(cues,input.scope.duration));
  const base={source,characters:names,props:p.props.map(asset=>asset.name),sourceCues:cues,requireState:true,
    sourceScope:{source,start:0,end:source.length},characterRelations:host.characterRelations(source,names),sourceSetupProofs:host.sourceSetupProofs(source,{characters:names,scenes:p.scenes.map(asset=>asset.name)})};
  const known={knownScenes:p.scenes.map(asset=>asset.name),knownCharacters:names,knownProps:p.props.map(asset=>asset.name),propAssets:p.props};
  let RealmError=Error;
  // TR and gC share one browser realm. Preserve that instanceof behavior when
  // this test injects the otherwise identical callback from the host realm.
  try{host.parseCalibrationPatch('{"changes":[],"unexpected":true}',p,p.storyboards);}catch(error){RealmError=error.constructor;}
  const issues=shots=>shots.flatMap((shot,index)=>host.shotIssues(shot,known).filter(item=>item.severity==="error").map(item=>`第${index+1}镜：${item.message}`));
  return{diagnostics:{issues:issues(p.storyboards),confirmedPreparations:host.confirmedPreparations(p.storyboards,{...base,sourceActionProofs:host.sourceActionProofs(plan,p.storyboards)}).map(item=>({shot:item.shotIndex,segment:item.segmentIndex,action:item.action}))},
    validate(shots){host.validateDialogue(cues,shots,names);const errors=[...issues(shots),...host.continuityIssues(shots,{...base,sourceActionProofs:host.sourceActionProofs(plan,shots)}).map(item=>`第${item.shotIndex+1}镜第${item.segmentIndex+1}段：${item.issue}；${item.suggestion}`)];if(errors.length)throw new RealmError(errors.join("\n"));for(const shot of shots)host.parseStructuredShots(JSON.stringify({shots:[shot]}),shot.durationSeconds,true);}};
}
async function originalEvaluate(input,responses,host=original) {
  const p=clone(input.project),checked=originalContext(input,host),captured=new Error("capture");let ordinal=0,next,receipts=[];
  try {return{status:"complete",result:clone(await host.runCalibration({project:p,shots:p.storyboards,modelId:input.scope.modelId,diagnostics:checked.diagnostics,signal:new AbortController().signal,onReceipt:value=>{receipts=clone(value);},validate:checked.validate},async(modelId,system,content)=>{
    if(ordinal<responses.length)return{content:responses[ordinal++]};next={modelId,system,content};throw captured;
  }))};}catch(error){if(error===captured)return{status:"retry",next,receipts};return{status:"failed",error:error.message,receipts};}
}
test("原A5完整prompt/诊断/questions和gC首轮请求与发行VM逐字一致",{skip:!available},async()=>{
  for(const p of[project(),project({scriptText:"  林夏：你好。\n\n陈舟：再见。",props:[{id:"p1",name:"手机-完好",description:"完好"},{id:"p2",name:"手机-碎屏",description:"碎屏"}]})]){
    const input={project:p,scope},actual=api.originalStoryboardCalibrationPrompt(input),checked=originalContext(input,original),expected=original.buildCalibrationPrompt(p,p.storyboards,checked.diagnostics);
    assert.deepEqual(clone(actual),clone(expected));const request=await api.buildOriginalStoryboardCalibrationRequest(input),captured=await originalEvaluate(input,[]);
    assert.equal(captured.status,"retry");assert.equal(request.system,captured.next.system);assert.equal(request.content,captured.next.content);
  }
});

test("I5白名单/原文编号/重复/未知素材/非法状态解析与原VM逐项差分",{skip:!available},()=>{
  const p=project(),cases=[patch(),{changes:[]},patch({extra:true})];
  for(const edit of[x=>x.changes[0].action="偷偷改动作",x=>x.changes[0].dialogue="改对白",x=>x.changes[0].sceneName="不存在",x=>x.changes[0].characters=["不存在"],x=>x.changes[0].props=["未知道具"],x=>x.changes.push(clone(x.changes[0])),x=>x.changes[0].sourceRefs=[99],x=>x.changes[0].sourceRefs=[1,1],x=>x.changes[0].sourceQuotes=["林夏：你好。"],x=>x.changes[0].states[0].domain="改domain",x=>x.changes[0].states[0].segment=2,x=>x.changes[0].states.push(clone(x.changes[0].states[0])),x=>x.changes[0].reason=" ",x=>x.changes[0].reason="字".repeat(1001)]){
    const value=patch();edit(value);cases.push(value);
  }
  for(const value of cases){const raw=JSON.stringify(value);assert.deepEqual(outcome(()=>engine.parseCalibrationPatch(raw,p,p.storyboards)),outcome(()=>original.parseCalibrationPatch(raw,p,p.storyboards)));}
});

test("C5逐question覆盖/任意返回顺序/降级verified与unresolved不虚报已修正",{skip:!available},()=>{
  const p=project(),questions=[{id:1,shot:1,question:"核对人物"},{id:2,shot:1,question:"核对状态"}],changes=engine.parseCalibrationPatch(JSON.stringify(patch()),p,p.storyboards).changes;
  const base={changes:[],reviews:[{id:2,status:"unresolved",sourceRefs:[1],reason:"待人工核对"},{id:1,status:"verified",sourceRefs:[1],reason:"对照原文"}]};
  const values=[base,{changes:[],reviews:base.reviews.map(item=>({...item,status:"corrected"}))},{changes:[{shot:1,states:[{segment:1,start:beforeState}]}],reviews:base.reviews.map(item=>({...item,status:"corrected"}))}];
  for(const edit of[x=>x.reviews.pop(),x=>x.reviews[0].id=1,x=>x.reviews[0].sourceRefs=[],x=>x.reviews[0].reason="字".repeat(501),x=>x.reviews[0].status="done"]){const value=clone(base);edit(value);values.push(value);}
  for(const value of values)assert.deepEqual(outcome(()=>engine.parseCalibrationReviews(JSON.stringify(value),p,questions,changes)),outcome(()=>original.parseCalibrationReviews(JSON.stringify(value),p,questions,changes)));
  assert.deepEqual(engine.parseCalibrationReviews(JSON.stringify(base),p,questions,[]).map(item=>item.id),[2,1]);
  const noChange=engine.parseCalibrationReviews(JSON.stringify(values[1]),p,questions,[]);assert.ok(noChange.every(item=>item.status==="unresolved"));
  const unchanged=engine.parseCalibrationReviews(JSON.stringify(values[2]),p,questions,[]);assert.ok(unchanged.every(item=>item.status==="verified"));
});

test("gC首轮错误只产生原唯一纠错消息，第二轮以原shots为基底，与发行VM完整差分",{skip:!available},async()=>{
  const input={project:project(),scope},first=await api.buildOriginalStoryboardCalibrationRequest(input),raw="not JSON original diagnostic";
  const actual=await api.decodeOriginalStoryboardCalibrationResponse(first,raw),expected=await originalEvaluate(input,[raw]);
  assert.equal(actual.status,"retry");assert.equal(expected.status,"retry");assert.deepEqual(actual.receipts,expected.receipts);
  assert.equal(actual.nextRequest.system,expected.next.system);assert.equal(actual.nextRequest.content,expected.next.content);assert.match(actual.nextRequest.system,/不得用空 changes/);
  const second=await api.decodeOriginalStoryboardCalibrationResponse(actual.nextRequest,JSON.stringify(patch())),originalSecond=await originalEvaluate(input,[raw,JSON.stringify(patch())]);
  assert.deepEqual(clone(second),clone(originalSecond));assert.equal(second.status,"complete");assert.equal(second.result.attempts.length,2);
  const failed=await api.decodeOriginalStoryboardCalibrationResponse(actual.nextRequest,"still invalid"),originalFailed=await originalEvaluate(input,[raw,"still invalid"]);
  assert.deepEqual(clone(failed),clone(originalFailed));assert.equal(failed.status,"failed");
});

test("原TR全局对话/完整状态校验不能省略，坏候选整体保留而不是局部覆盖",{skip:!available},async()=>{
  const p=project();p.storyboards[0].structuredPrompt.scenes=["厨房"];
  const input={project:p,scope},request=await api.buildOriginalStoryboardCalibrationRequest(input);
  const raw=JSON.stringify({changes:[],reviews:api.originalStoryboardCalibrationPrompt(input).context.reviewQuestions.map(item=>({id:item.id,status:"verified",sourceRefs:[1],reason:"核对原文"}))});
  const result=await api.decodeOriginalStoryboardCalibrationResponse(request,raw),baseline=await originalEvaluate(input,[raw]);
  assert.equal(result.status,"retry");assert.equal(baseline.status,"retry");assert.deepEqual(result.receipts,baseline.receipts);assert.equal(result.nextRequest.content,baseline.next.content);
  assert.match(result.receipts[0].validationError,/状态|场景|地点|动作|空间/);
  const wrongDialogue=project();wrongDialogue.storyboards[0].timeline[0].dialogue="偷偷改台词";
  await assert.rejects(api.buildOriginalStoryboardCalibrationRequest({project:wrongDialogue,scope}),/对白|原文游标/);
});

test("未变化手工提示词可保留，只有真正被校准修改的手工镜头拒绝覆盖",async()=>{
  const p=project();p.storyboards[0].prompt+="\n用户手工补充";const request=await api.buildOriginalStoryboardCalibrationRequest({project:p,scope});
  const unchanged=await api.decodeOriginalStoryboardCalibrationResponse(request,JSON.stringify({changes:[],reviews:[]}));assert.equal(unchanged.status,"complete",JSON.stringify(unchanged));assert.equal(unchanged.result.shots[0].prompt,p.storyboards[0].prompt);
  const changed=await api.decodeOriginalStoryboardCalibrationResponse(request,JSON.stringify(patch()));assert.equal(changed.status,"retry");assert.match(changed.receipts[0].validationError,/手工修改/);
});

test("TR允许已验证changes与unresolved并存，不能套重排的整次拒绝部分结果",{skip:!available},async()=>{
  const p=project();p.props=[{id:"p1",name:"鱼-活体",description:"活鱼"},{id:"p2",name:"鱼-熟食",description:"蒸熟鱼"}];
  p.storyboards[0].structuredPrompt.props=["鱼-活体"];p.storyboards[0].prompt=renderStructuredPrompt(p.storyboards[0]);
  const input={project:p,scope},request=await api.buildOriginalStoryboardCalibrationRequest(input),questions=api.originalStoryboardCalibrationPrompt(input).context.reviewQuestions;
  assert.ok(questions.length);const raw=JSON.stringify(patch({reviews:questions.map(item=>({id:item.id,status:"unresolved",sourceRefs:[1],reason:"原文未明确道具版本，保留人工核对"}))}));
  const result=await api.decodeOriginalStoryboardCalibrationResponse(request,raw);assert.deepEqual(clone(result),clone(await originalEvaluate(input,[raw])));
  assert.equal(result.status,"complete",JSON.stringify(result));assert.equal(result.result.changes.length,1);assert.equal(result.result.unresolved.length,questions.length);
  const merged=await api.mergeOriginalStoryboardCalibrationResult(p,scope,request,result.result);assert.equal(merged.storyboards[0].timeline[0].continuityState.start,afterState);
});

test("一镜安全改动不影响另一镜手工全文，ID/媒体与未变化镜头原字段完整保留",async()=>{
  const p=project();p.scriptText+="\n林夏：再见。";const other=clone(p.storyboards[0]);other.id="shot-2";other.timeline[0].dialogue="再见。";other.dialogue="再见。";
  other.prompt=renderStructuredPrompt(other)+"\n第二镜手工全文补充";other.imageUrl="/second.png";other.videoTaskId="second-task";p.storyboards.push(other);
  const request=await api.buildOriginalStoryboardCalibrationRequest({project:p,scope}),result=await api.decodeOriginalStoryboardCalibrationResponse(request,JSON.stringify(patch()));
  assert.equal(result.status,"complete",JSON.stringify(result));assert.deepEqual(result.result.shots[1],other);assert.deepEqual(result.result.mediaAffected,[1]);
});

test("I5场景domain只替换已知首token，保留原分隔符，旧sourceQuotes仍按原字符串校验",{skip:!available},()=>{
  for(const domain of ["客厅｜现实｜D1","未知位置|现实|D1"]){
    const p=project();p.storyboards[0].timeline[0].continuityState.domain=domain;p.storyboards[0].prompt=renderStructuredPrompt(p.storyboards[0]);
    const raw=JSON.stringify({changes:[{shot:1,reason:"核对真实地点",sourceQuotes:[p.scriptText],sceneName:"厨房"}]});
    const result=engine.parseCalibrationPatch(raw,p,p.storyboards);assert.deepEqual(clone(result),clone(original.parseCalibrationPatch(raw,p,p.storyboards)));
    assert.equal(result.shots[0].timeline[0].continuityState.domain,domain.startsWith("客厅")?"厨房｜现实｜D1":domain);
  }
  const p=project(),value=patch();delete value.changes[0].sourceRefs;value.changes[0].sourceQuotes=["林夏：你好。"];assert.equal(engine.parseCalibrationPatch(JSON.stringify(value),p,p.storyboards).changes.length,1);
  value.changes[0].sourceQuotes=["林夏：你 好。"];assert.throws(()=>engine.parseCalibrationPatch(JSON.stringify(value),p,p.storyboards),/不是原文片段/);
});

test("A5上下文容量按原完整数据拒绝，不截断原文或在本地生成替代候选",{skip:!available},()=>{
  const p=project({scriptText:"原文".repeat(40000)}),diagnostics={issues:[],confirmedPreparations:[]};
  assert.deepEqual(outcome(()=>engine.buildCalibrationPrompt(p,p.storyboards,diagnostics)),outcome(()=>original.buildCalibrationPrompt(p,p.storyboards,diagnostics)));
  assert.throws(()=>engine.buildCalibrationPrompt(p,p.storyboards,diagnostics),/容量/);assert.equal(p.scriptText.length,80000);
});

test("TR只用真实导演prompt前缀作全局guard，不能按选择模板或手工提示词泛化",async()=>{
  const p=project();p.storyboards[0].prompt="[出镜角色-物品-场景]：原导演设计";
  await assert.rejects(api.buildOriginalStoryboardCalibrationRequest({project:p,scope}),/导演设计/);
  const legacy=project();await api.buildOriginalStoryboardCalibrationRequest({project:legacy,scope:{...scope,template:"短剧专用15秒分镜"}});
});

test("安全merge按原ys/Od允许后来图和videoTask更新，保留最新媒体但拒绝源与结构变化",async()=>{
  const p=project(),input={project:p,scope},request=await api.buildOriginalStoryboardCalibrationRequest(input),decoded=await api.decodeOriginalStoryboardCalibrationResponse(request,JSON.stringify(patch()));assert.equal(decoded.status,"complete");
  const current=clone(p);current.storyboards[0].imageUrl="/late-image.png";current.storyboards[0].videoTaskId="late-upstream-task";current.characters[0].imageUrl="/new-character-cover.png";
  const before=clone(current),merged=await api.mergeOriginalStoryboardCalibrationResult(current,scope,request,decoded.result);
  assert.equal(merged.storyboards[0].imageUrl,"/late-image.png");assert.equal(merged.storyboards[0].videoTaskId,"late-upstream-task");assert.equal(merged.characters[0].imageUrl,"/new-character-cover.png");assert.deepEqual(current,before);
  for(const edit of[x=>x.scriptText+="新稿",x=>x.characters[0].description="新描述",x=>x.storyboards[0].title="新标题",x=>x.storyboards[0].timeline[0].action="用户新动作",x=>x.storyboards[0].referenceImages=["/later-ref.png"]]){
    const changed=clone(current);edit(changed);await assert.rejects(api.mergeOriginalStoryboardCalibrationResult(changed,scope,request,decoded.result),/已变化/);
  }
  await assert.rejects(api.mergeOriginalStoryboardCalibrationResult(current,{...scope,modelId:"other-model"},request,decoded.result),/已变化/);
  const tampered=clone(decoded.result);tampered.shots[0].timeline[0].dialogue="篡改";await assert.rejects(api.mergeOriginalStoryboardCalibrationResult(current,scope,request,tampered),/复验/);
});

test("坏冻结消息/第三轮/未变化结果不产生静默修复或多余模型请求",async()=>{
  const input={project:project(),scope},request=await api.buildOriginalStoryboardCalibrationRequest(input);
  const bad=clone(request);bad.system+="额外指令";await assert.rejects(api.decodeOriginalStoryboardCalibrationResponse(bad,JSON.stringify(patch())),/消息不属于/);
  await assert.rejects(api.buildOriginalStoryboardCalibrationRequest(input,["one","two"]),/最多两轮/);
  const same=await api.decodeOriginalStoryboardCalibrationResponse(request,JSON.stringify({changes:[],reviews:[]}));assert.equal(same.status,"complete");
  assert.strictEqual(await api.mergeOriginalStoryboardCalibrationResult(input.project,scope,request,same.result),input.project);
});

test("JSON数据库重排字典键后按冻结签名还原只读原顺序，首二轮消息/key字符串保持原字节",async()=>{
  const p=project();p.visualStyle={presetId:"custom",customPrompt:"  保留原风格 \n"};p.characters.push({id:"c2",name:"陈舟",description:"未入画角色"});
  const input={project:p,scope:{...scope,template:"智能导演分镜",directorSettings:{duration:15,timingMode:"fixed",density:"relaxed"}}};
  const first=await api.buildOriginalStoryboardCalibrationRequest(input),reordered=reverseKeys(first),before=clone(reordered);
  await api.validateOriginalStoryboardCalibrationRequest(reordered);const restored=api.calibrationReplayRequest(reordered);
  assert.equal(engine.calibrationShotSignature(restored.input.project.storyboards),first.shotsSignature);assert.equal(restored.inputSignature,first.inputSignature);assert.equal(restored.system,first.system);assert.equal(restored.content,first.content);assert.deepEqual(reordered,before);
  const originalRetry=await api.decodeOriginalStoryboardCalibrationResponse(first,"first invalid raw"),retry=await api.decodeOriginalStoryboardCalibrationResponse(reordered,"first invalid raw");
  assert.equal(retry.status,"retry");assert.equal(retry.nextRequest.system,originalRetry.nextRequest.system);assert.equal(retry.nextRequest.content,originalRetry.nextRequest.content);
  const second=reverseKeys(retry.nextRequest);await api.validateOriginalStoryboardCalibrationRequest(second);
  const result=await api.decodeOriginalStoryboardCalibrationResponse(second,JSON.stringify(patch()));assert.equal(result.status,"complete",JSON.stringify(result));
  const merged=await api.mergeOriginalStoryboardCalibrationResult(reverseKeys(p),reverseKeys(input.scope),second,reverseKeys(result.result));assert.equal(merged.storyboards[0].timeline[0].continuityState.start,afterState);
  const bad=clone(reordered);bad.input.project.characters.reverse();await assert.rejects(api.validateOriginalStoryboardCalibrationRequest(bad),/冻结来源/);
  const changed=clone(reordered);changed.input.project.storyboards[0].timeline[0].continuityState.end="篡改状态";await assert.rejects(api.validateOriginalStoryboardCalibrationRequest(changed),/冻结来源/);
});

test("gC原全局validate通过后安全改状态，保留ID/动作/对白/时长和媒体并报告影响",async()=>{
  const input={project:project(),scope},request=await api.buildOriginalStoryboardCalibrationRequest(input),before=clone(input);
  const result=await api.decodeOriginalStoryboardCalibrationResponse(request,JSON.stringify(patch()));
  assert.equal(result.status,"complete",JSON.stringify(result));assert.equal(result.result.changes.length,1);assert.deepEqual(result.result.mediaAffected,[1]);
  const shot=result.result.shots[0];assert.equal(shot.id,"shot-1");assert.equal(shot.timeline[0].continuityState.start,afterState);
  assert.equal(shot.timeline[0].dialogue,"你好。");assert.equal(shot.timeline[0].action,ORIGINAL_SHARED.Sn);assert.equal(shot.durationSeconds,15);
  assert.equal(shot.imageUrl,"/first.png");assert.equal(shot.videoTaskId,"upstream-video-1");assert.deepEqual(input,before);
});
