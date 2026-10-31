import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
import {speechDurationTicks,hasModifiedFullPrompt,renderStructuredPrompt} from "../src/creation/laoma-kernel.js";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const api=await server.ssrLoadModule("/src/creation/compatible-storyboard.ts"),state=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts"),algo=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts"),tr=await server.ssrLoadModule("/src/creation/studio-original-calibration.ts");
const clone=value=>JSON.parse(JSON.stringify(value)),options=extra=>({sourceRevision:1,taskId:"LOCAL",maxShotDurationSeconds:6,...extra});
function fixture(script="场景：客厅\n林夏：你好。\n林夏拿起手机。\n林夏：这件事已经解释清楚了，请保留全部原文。"){const d=emptyStudio();d.script=script;d.analysedScript=script;d.settings.inference={template:"短剧专用15秒分镜",preferredDuration:15,stateReviewMode:"fast"};d.assets=[{id:"c1",kind:"character",name:"林夏",description:"年轻女性，蓝色外套。",voiceDescription:"用户固定自然女声",imageUrl:"/actual-character.png",assetId:11},{id:"s1",kind:"scene",name:"客厅",description:"无人客厅。",imageUrl:"/actual-room.png",assetId:12},{id:"p1",kind:"prop",name:"手机",description:"黑色手机。",imageUrl:"/actual-phone.png",assetId:13}];d.beats=algo.parseScreenplay(script).beats;return d;}
const applied=(d,r)=>readStudio({...d,beats:r.beats,shots:r.shots,storyboardGroups:r.storyboardGroups,storyboardSourceScript:d.script,originalStoryboard:r.originalStoryboard});

function threePhaseShot(){
  const d=fixture("场景：客厅\n林夏保持面朝镜头的静止姿态。\n林夏缓慢转头看向窗外。\n林夏保持看向窗外，制作说明要求无字幕、不添加道具。"),local=algo.buildStoryboards(d.beats,{targetDurationSeconds:30}),pieces=local.flatMap(shot=>shot.timeline);
  assert.equal(pieces.length,3);const ranges=[[0,1],[1,5],[5,6]];
  const shot={...local[0],id:"three-phase-shot",durationSeconds:6,characters:["林夏"],sceneName:"客厅",dialogue:"",visual:"先静止，再缓慢转头，最后保持看向窗外。",
    startState:"林夏面向镜头，尚未转头",endState:"林夏已看向窗外并保持静止",timeline:pieces.map((piece,index)=>({...piece,startSeconds:ranges[index][0],endSeconds:ranges[index][1]})),sourceBeatIds:[...new Set(pieces.map(piece=>piece.sourceBeatId))]};
  return{d,shot};
}
test("三段兼容时间轴仅在全镜首尾描述全局状态，中段不反复回填起点或提前终态",()=>{
  const {d,shot}=threePhaseShot(),result=api.attachCompatibleStoryboardState(d,[shot],options()),native=result.originalStoryboard.currentShots[0];
  assert.ok(native.timeline.every(piece=>piece.continuityState===undefined));assert.equal(native.compatibleProvenance.boundaryStatesVersion,2);
  assert.equal(native.structuredPrompt.sceneState,shot.startState);assert.equal(native.structuredPrompt.continuity,shot.endState);
  assert.equal(native.prompt.split(shot.startState).length-1,1);assert.equal(native.prompt.split(shot.endState).length-1,1);
  assert.match(native.prompt,/制作说明要求无字幕、不添加道具/);assert.deepEqual(native.timeline.map(piece=>piece.action),shot.timeline.map(piece=>piece.action));
  for(const label of["[1–5秒]","[5–6秒]"]){const section=native.prompt.slice(native.prompt.indexOf(label));assert.doesNotMatch(section,/尚未转头/);}
});
test("同源同区间的三段明确局部状态优先，第三段沿已转头状态而不重置",()=>{
  const {d,shot}=threePhaseShot(),built=api.attachCompatibleStoryboardState(d,[shot],options()),current=applied(d,built),native=current.originalStoryboard.currentShots[0];
  const states=[{start:"保持面向镜头",end:"保持面向镜头",changeAt:"none"},{start:"保持面向镜头",end:"已看向窗外",changeAt:"end"},{start:"已看向窗外",end:"保持看向窗外",changeAt:"none"}].map(state=>({...state,domain:"客厅|林夏",evidence:"原文动作"}));
  native.timeline.forEach((piece,index)=>{piece.continuityState=states[index];});const result=api.attachCompatibleStoryboardState(current,current.shots,options()),next=result.originalStoryboard.currentShots[0];
  assert.deepEqual(next.timeline.map(piece=>piece.continuityState),states);assert.match(next.prompt,/本段起始状态：已看向窗外；本段结束状态：保持看向窗外/);
  const tail=next.prompt.slice(next.prompt.indexOf("[5–6秒]"));assert.doesNotMatch(tail,/尚未转头|起始状态：保持面向镜头/);
});
test("旧v1每段合成的全镜起止在主动重编译时清理，原草稿和原时间轴文本保留",()=>{
  const {d,shot}=threePhaseShot(),built=api.attachCompatibleStoryboardState(d,[shot],options()),current=applied(d,built),native=current.originalStoryboard.currentShots[0];
  delete native.compatibleProvenance.boundaryStatesVersion;native.structuredPrompt.continuity=`${shot.startState} → ${shot.endState}`;
  native.timeline.forEach(piece=>{piece.continuityState={start:shot.startState,end:shot.endState,domain:"客厅|林夏",changeAt:"end",evidence:"原文"};});native.prompt=renderStructuredPrompt(native);
  const before=clone(current),rebuilt=api.attachCompatibleStoryboardState(current,current.shots,options()).originalStoryboard.currentShots[0];
  assert.ok(rebuilt.timeline.every(piece=>piece.continuityState===undefined));assert.equal(rebuilt.prompt.split(shot.startState).length-1,1);assert.equal(rebuilt.prompt.split(shot.endState).length-1,1);
  assert.deepEqual(current,before);assert.deepEqual(rebuilt.timeline.map(piece=>piece.action),shot.timeline.map(piece=>piece.action));
});

test("15/30仅为规划偏好，6秒模型逐段完整分配对白且没有压缩到超速",()=>{
  const text="这是一段需要完整保留的长对白，不能丢字，不能重复，也不能为了六秒删掉后半句。".repeat(4),d=fixture(`场景：客厅\n林夏：${text}`),before=clone(d);
  for(const preferredDurationSeconds of[15,30]){const r=api.buildCompatibleStoryboard(d,options({preferredDurationSeconds}));assert.ok(r.shots.length>2);assert.ok(r.shots.every(shot=>shot.durationSeconds===6));assert.equal(r.shots.flatMap(shot=>shot.timeline).map(piece=>piece.dialogue).join(""),text);assert.equal(algo.validateDialogueCoverage(r.beats,r.shots).valid,true);for(const shot of r.shots)for(const piece of shot.timeline)if(piece.dialogue)assert.ok(speechDurationTicks(piece.dialogue)<=Math.round((piece.endSeconds-piece.startSeconds)*10));assert.ok(r.storyboardGroups.every(group=>group.targetDurationSeconds===preferredDurationSeconds));assert.equal(r.originalStoryboard.provenance,"VIMIX_COMPAT");assert.equal(state.originalProjectionCurrent(applied(d,r)),true);}
  assert.deepEqual(d,before);
});
test("视频能力与可选时长取交集，模板不会隐式覆盖模型上限或最小值",()=>{
  const d=fixture();assert.equal(api.compatibleStoryboardCapability(d,options()).clipDurationSeconds,6);assert.equal(api.compatibleStoryboardCapability(d,options({allowedDurationSeconds:[5,10,15]})).clipDurationSeconds,5);
  assert.equal(api.compatibleStoryboardCapability(d,options({maxShotDurationSeconds:30,preferredDurationSeconds:30,allowedDurationSeconds:[6,10,15,30]})).clipDurationSeconds,30);
  assert.equal(api.compatibleStoryboardCapability(d,options({maxShotDurationSeconds:20,minShotDurationSeconds:20,allowedDurationSeconds:[20]})).clipDurationSeconds,20);
  for(const input of[{maxShotDurationSeconds:0},{maxShotDurationSeconds:NaN},{minShotDurationSeconds:7},{allowedDurationSeconds:[]},{allowedDurationSeconds:[NaN]},{allowedDurationSeconds:[15]}])assert.throws(()=>api.compatibleStoryboardCapability(d,options(input)));
  const unknown=api.buildCompatibleStoryboard(d,{sourceRevision:1});assert.ok(unknown.warnings.some(text=>/尚未提供/.test(text)));assert.equal(unknown.originalStoryboard.currentShots[0].compatibleProvenance.videoCapabilityKnown,false);
});
test("同类重复对白以源ID和UTF16范围核验，表情字符不会从代理对中间拆开",()=>{
  const line="看😀这里，原句必须一模一样。",d=fixture(`场景：客厅\n林夏：${line}\n林夏：${line}`),r=api.buildCompatibleStoryboard(d,options());assert.equal(algo.validateDialogueCoverage(r.beats,r.shots).valid,true);assert.equal(r.shots.flatMap(s=>s.timeline).map(b=>b.dialogue).join(""),line+line);
  for(const piece of r.shots.flatMap(s=>s.timeline)){const source=r.beats.find(b=>b.id===piece.sourceBeatId);assert.equal(piece.dialogue,source.text.slice(piece.sourceStart,piece.sourceEnd));for(const offset of[piece.sourceStart,piece.sourceEnd])assert.ok(!(offset>0&&/[\uD800-\uDBFF]/u.test(source.text[offset-1]??"")&&/[\uDC00-\uDFFF]/u.test(source.text[offset]??"")));}
  const changed=clone(r.shots);changed[0].timeline[0].sourceBeatId=r.beats.at(-1).id;assert.throws(()=>api.attachCompatibleStoryboardState(d,changed,options()),/顺序|覆盖|区间/);
});
test("原动作只首段执行，超长动作续段保状态；真实原wr动作证明可进入TR",async()=>{
  const d=fixture("场景：客厅\n林夏：你好。\n林夏拿起手机。");d.beats.find(b=>b.kind==="action").durationSeconds=18;const r=api.buildCompatibleStoryboard(d,options());const pieces=r.shots.flatMap(s=>s.timeline).filter(b=>b.action);assert.equal(pieces[0].action,"林夏拿起手机。");assert.ok(pieces.slice(1).every(b=>b.actionContinuation));
  const native=r.originalStoryboard.currentShots.flatMap(s=>s.timeline),actual=native.filter(b=>b.verifiedSourceAction);assert.equal(actual.length,1);assert.equal(actual[0].continuityState.evidence,"林夏拿起手机。");assert.equal(actual[0].sourceEvidence.quote,"林夏拿起手机。");assert.equal(actual[0].continuityState.changeAt,"end");assert.ok(native.filter(b=>b.dialogue).every(b=>b.continuityState.changeAt==="none"));
  const request=await tr.freezeOriginalCalibrationRequest(applied(d,r),8,3,"compatible_calibration_001");assert.equal(request.mode,"original-storyboard-calibration-v1");assert.equal(request.attempt,1);assert.equal(request.input.project.storyboards.length,r.shots.length);
});
test("native绑定只用已有场景/物品/身份造型，固定声线和摄影保留，不造演员或媒体",()=>{
  const d=fixture();d.assets.push({id:"look",kind:"character",name:"林夏-夜装",identityId:"c1",lookStage:"夜装",description:"同一女性，深色外套。",voiceDescription:"原角色自然女声",imageUrl:"/real-look.png",assetId:14});d.beats.forEach(b=>{b.characterLooks={林夏:"林夏-夜装"};});const r=api.buildCompatibleStoryboard(d,options());
  const phoneShot=r.originalStoryboard.currentShots.find(s=>s.timeline.some(b=>b.action.includes("手机")));assert.deepEqual(phoneShot.structuredPrompt.props,["手机"]);assert.deepEqual(phoneShot.structuredPrompt.characterLooks,[{character:"林夏",assetName:"林夏-夜装"}]);assert.ok(phoneShot.structuredPrompt.voiceBindings.some(b=>b.voice==="原角色自然女声"));assert.ok(phoneShot.automaticAssetIds.every(id=>d.assets.some(a=>a.id===id)));
  for(const native of r.originalStoryboard.currentShots){assert.equal(native.videoTaskId,undefined);assert.equal(native.imageUrl,undefined);assert.equal(native.prompt,renderStructuredPrompt(native));assert.equal(hasModifiedFullPrompt(native),false);}
  const shots=clone(r.shots);shots[0].shotSize="远景";shots[0].camera="缓慢推近";shots[0].cameraPosition="门边看向桌面";shots[0].imageUrl="/actual-upload.png";shots[0].videoUrl="/actual-video.mp4";shots[0].videoCandidateId=71;const next=api.attachCompatibleStoryboardState(d,shots,options());assert.equal(next.originalStoryboard.currentShots[0].timeline[0].shotSize,"远景");assert.equal(next.originalStoryboard.currentShots[0].timeline[0].camera,"缓慢推近");assert.equal(next.originalStoryboard.currentShots[0].imageUrl,"/actual-upload.png");assert.equal(next.originalStoryboard.currentShots[0].videoTaskId,undefined);
});
test("不同场景/昼夜/身份造型边界不强行续尾，摄影默认没有index循环",()=>{
  const d=fixture("场景：客厅\n林夏：你好。\n场景：街道夜景\n林夏：现在回去。"),r=api.buildCompatibleStoryboard(d,options());assert.equal(r.shots[0].transition,"rebuild");assert.ok(r.shots.some(s=>s.sceneName==="街道夜景"&&s.transition==="rebuild"));assert.ok(r.shots.every(s=>s.shotSize==="中景"&&s.camera==="固定镜头"));
});
test("拆分文案PLAN只规划来源，不假称完成摄影或添加生图",()=>{
  const d=fixture(),r=api.buildCompatibleStoryboard(d,options({operation:"STORYBOARD_SPLIT"}));assert.ok(r.shots.every(s=>s.shotSize===undefined&&s.camera===undefined&&s.cameraPosition===undefined));assert.ok(r.originalStoryboard.currentShots.every(s=>s.compatibleProvenance.stage==="PLAN"));assert.equal(r.shots.flatMap(s=>s.timeline).filter(b=>b.dialogue).map(b=>b.dialogue).join(""),r.beats.filter(b=>b.kind==="dialogue").map(b=>b.text).join(""));
});
test("flat AI结果默认严格核对白/动作/顺序/实际说话时长/视频cap，不接受假来源",()=>{
  const d=fixture(),r=api.buildCompatibleStoryboard(d,options());for(const mutate of[rows=>{rows[0].timeline[0].dialogue+="加字";},rows=>{rows[0].timeline[0].speaker="陌生人";},rows=>{rows[0].timeline[0].sourceBeatId="missing";},rows=>{rows[0].timeline[0].sourceEnd=99999;},rows=>{rows[0].timeline[0].endSeconds=7;},rows=>{rows[0].durationSeconds=15;},rows=>{rows.reverse();},rows=>{rows[0].dialogue="伪造汇总";},rows=>{rows.push(clone(rows[0]));}]){const rows=clone(r.shots);mutate(rows);assert.throws(()=>api.attachCompatibleStoryboardState(d,rows,options()));}
  const long=fixture(`林夏：${"必须完整保留".repeat(30)}`),slow=api.buildCompatibleStoryboard(long,options()),first=clone(slow.shots[0]);first.timeline[0].endSeconds=.1;first.durationSeconds=.1;assert.throws(()=>api.attachCompatibleStoryboardState(long,[first],options({maxShotDurationSeconds:6})),/对白超出|时长/);
});
test("sourceRevision与快照provenance校验明确拒伪原版标记，旧原快照保持兼容",()=>{
  const d=fixture();assert.throws(()=>api.buildCompatibleStoryboard(d,options({sourceRevision:0})));const r=api.buildCompatibleStoryboard(d,options()),s=clone(r.originalStoryboard);assert.equal(api.isCompatibleStoryboardState(s),true);delete s.provenance;assert.doesNotThrow(()=>state.validateOriginalStoryboardState(s));assert.equal(api.isCompatibleStoryboardState(s),false);s.provenance="LAOMA_ORIGINAL";assert.doesNotThrow(()=>state.validateOriginalStoryboardState(s));s.provenance="private-server-v7";assert.throws(()=>state.validateOriginalStoryboardState(s));
});
test("原raw/packed/response和原稿不改写，兼容替换另产快照并交回完整旧记录供备份",()=>{
  const d=fixture(),first=api.buildCompatibleStoryboard(d,options()),current=applied(d,first);delete current.originalStoryboard.provenance;current.originalStoryboard.responseText="原模型原始JSON原文";const before=clone(current),next=api.buildCompatibleStoryboard(current,options({operation:"STORYBOARD_REGENERATE",taskId:81,responseText:'{"shots":"真实自研模型回包"}'}));assert.deepEqual(current,before);assert.deepEqual(next.previousOriginalStoryboard,before.originalStoryboard);assert.equal(next.originalStoryboard.responseText,'{"shots":"真实自研模型回包"}');assert.equal(next.originalStoryboard.provenance,"VIMIX_COMPAT");next.originalStoryboard.rawShots[0].title="后改新快照";assert.equal(current.originalStoryboard.rawShots[0].title,before.originalStoryboard.rawShots[0].title);assert.equal(next.originalStoryboard.packed.rawShots[0].title,before.originalStoryboard.rawShots[0].title);
});
test("编辑可以暂时删除/换序但不造证明，strict生成仍拒绝缺失；空稿删除可同步",()=>{
  const d=fixture("场景：客厅\n林夏：第一句话。\n林夏：第二句话。\n林夏拿起手机。"),r=api.buildCompatibleStoryboard(d,options({maxShotDurationSeconds:3})),current=applied(d,r),rows=clone(r.shots).reverse();assert.doesNotThrow(()=>api.attachCompatibleStoryboardState(current,rows,options({maxShotDurationSeconds:3,requireCompleteCoverage:false})));assert.throws(()=>api.attachCompatibleStoryboardState(current,rows,options({maxShotDurationSeconds:3})));const deleted=api.attachCompatibleStoryboardState(current,rows.slice(1),options({maxShotDurationSeconds:3,requireCompleteCoverage:false}));assert.equal(deleted.shots.length,rows.length-1);assert.throws(()=>api.attachCompatibleStoryboardState(current,deleted.shots,options({maxShotDurationSeconds:3})));assert.equal(api.attachCompatibleStoryboardState(current,[],options({requireCompleteCoverage:false})).shots.length,0);
});
test("旧original native无flat source定位只在编辑模式保留真实原字段，不反推假quote或task",()=>{
  const d=fixture("场景：客厅\n林夏：你好。"),first=api.buildCompatibleStoryboard(d,options()),current=applied(d,first);delete current.originalStoryboard.provenance;const shot=current.shots[0],native=current.originalStoryboard.currentShots[0];native.unknownOriginal={preserve:true};native.videoTaskId="actual-upstream-task";delete native.timeline[0].sourceEvidence;native.timeline[0].originalStageData="原未知字段";shot.timeline[0].sourceBeatId="";shot.timeline[0].sourceStart=0;shot.timeline[0].sourceEnd=0;current.originalStoryboard.editorFingerprint=state.originalEditorFingerprint(current.shots);const before=clone(current),rows=clone(current.shots);rows[0].camera="用户修改机位";
  const r=api.attachCompatibleStoryboardState(current,rows,options({requireCompleteCoverage:false})),next=r.originalStoryboard.currentShots[0];assert.deepEqual(next.unknownOriginal,{preserve:true});assert.equal(next.timeline[0].originalStageData,"原未知字段");assert.equal(next.timeline[0].sourceBeatId,"");assert.equal(next.timeline[0].sourceEvidence,undefined);assert.equal(next.timeline[0].verifiedSourceAction,undefined);assert.equal(next.videoTaskId,undefined);assert.deepEqual(current,before);assert.throws(()=>api.attachCompatibleStoryboardState(current,rows,options()),/原文范围/);
});
test("保留未变镜头真实上游task但修改内容后解除；视频URL/candidate永不伪造taskid",()=>{
  const d=fixture(),first=api.buildCompatibleStoryboard(d,options()),current=applied(d,first);current.originalStoryboard.currentShots[0].videoTaskId="true-native-task";current.shots[0].videoUrl="/actual.mp4";current.shots[0].videoCandidateId=999;const unchanged=api.attachCompatibleStoryboardState(current,current.shots,options());assert.equal(unchanged.originalStoryboard.currentShots[0].videoTaskId,"true-native-task");const rows=clone(current.shots);rows[0].visual+="用户改了画面";const changed=api.attachCompatibleStoryboardState({...current,shots:rows},rows,options());assert.equal(changed.originalStoryboard.currentShots[0].videoTaskId,undefined);
});
test("显式新ID→旧父native只在编辑模式继承，拆分无定位对白不制造source或证明",()=>{
  const d=fixture("场景：客厅\n林夏：这一句需要完整保留。"),first=api.buildCompatibleStoryboard(d,options()),current=applied(d,first),old=current.shots[0],native=current.originalStoryboard.currentShots[0];old.timeline[0].sourceBeatId="";old.timeline[0].sourceStart=0;old.timeline[0].sourceEnd=0;native.unknownOriginal={retain:true};native.timeline[0].originalStageData="真实旧字段";native.videoTaskId="actual-old-task";native.timeline[0].sourceEvidence={quote:"真实旧证据"};current.originalStoryboard.editorFingerprint=state.originalEditorFingerprint(current.shots);const before=clone(current),middle=Math.floor(old.timeline[0].dialogue.length/2),left=clone(old),right=clone(old);right.id="explicit-new-split-id";left.durationSeconds=3;right.durationSeconds=3;left.timeline[0].endSeconds=3;right.timeline[0].endSeconds=3;left.timeline[0].dialogue=old.timeline[0].dialogue.slice(0,middle);right.timeline[0].dialogue=old.timeline[0].dialogue.slice(middle);for(const row of[left,right])row.dialogue=`林夏：${row.timeline[0].dialogue}`;
  assert.throws(()=>api.attachCompatibleStoryboardState(current,[left,right],options({requireCompleteCoverage:false})),/原文范围/);
  const mapping={"explicit-new-split-id":old.id},r=api.attachCompatibleStoryboardState(current,[left,right],options({requireCompleteCoverage:false,nativeSourceShotIds:mapping})),next=r.originalStoryboard.currentShots[1];assert.deepEqual(next.unknownOriginal,{retain:true});assert.equal(next.timeline[0].originalStageData,"真实旧字段");assert.equal(next.timeline[0].sourceBeatId,"");assert.equal(next.timeline[0].sourceStart,0);assert.equal(next.timeline[0].sourceEnd,0);assert.equal(next.timeline[0].sourceEvidence,undefined);assert.equal(next.timeline[0].verifiedSourceAction,undefined);assert.equal(next.videoTaskId,undefined);assert.equal(r.shots.flatMap(s=>s.timeline).map(b=>b.dialogue).join(""),old.timeline[0].dialogue);assert.deepEqual(current,before);
  assert.throws(()=>api.attachCompatibleStoryboardState(current,[left,right],options({nativeSourceShotIds:mapping})),/继承关系/);assert.throws(()=>api.attachCompatibleStoryboardState(current,[left,right],options({requireCompleteCoverage:false,nativeSourceShotIds:{"explicit-new-split-id":"missing-parent"}})),/继承关系/);const other=clone(current);other.script+="\n新剧本";assert.throws(()=>api.attachCompatibleStoryboardState(other,[left,right],options({requireCompleteCoverage:false,nativeSourceShotIds:mapping})),/继承关系/);
});
test("补充提示词进入原生渲染一次，完整手写全文原样保留，不伪造为自动prompt",()=>{
  const d=fixture(),r=api.buildCompatibleStoryboard(d,options()),rows=clone(r.shots);rows[0].prompt="保持画面冷色";const a=api.attachCompatibleStoryboardState(d,rows,options());assert.match(a.originalStoryboard.currentShots[0].prompt,/用户补充：保持画面冷色/);assert.equal(hasModifiedFullPrompt(a.originalStoryboard.currentShots[0]),false);const current=applied(d,a),b=api.attachCompatibleStoryboardState(current,current.shots,options());assert.equal(b.originalStoryboard.currentShots[0].prompt,a.originalStoryboard.currentShots[0].prompt);rows[0].promptOverride=true;rows[0].prompt="用户完整提示词\n不能追加";const full=api.attachCompatibleStoryboardState(d,rows,options());assert.equal(full.originalStoryboard.currentShots[0].prompt,rows[0].prompt);assert.equal(hasModifiedFullPrompt(full.originalStoryboard.currentShots[0]),true);
});
test("同身份冲突造型、失效手动引用不转换为假素材；超过300镜原子保留",()=>{
  const d=fixture(),r=api.buildCompatibleStoryboard(d,options());d.assets.push({id:"look",kind:"character",name:"林夏-夜装",identityId:"c1",lookStage:"夜装",description:"同一人另一套衣服"});const before=clone(d),rows=clone(r.shots);rows[0].linkedAssetIds=["missing-id"];assert.throws(()=>api.attachCompatibleStoryboardState(d,rows,options()),/素材已不存在/);const conflict=clone(r.shots);conflict[0].characters=["林夏","林夏-夜装"];assert.throws(()=>api.attachCompatibleStoryboardState(d,conflict,options()),/同一人物/);const many=Array.from({length:301},(_,i)=>({...clone(r.shots[0]),id:`shot-${i}`}));assert.throws(()=>api.attachCompatibleStoryboardState(d,many,options({requireCompleteCoverage:false})),/300/);assert.deepEqual(clone(d),before);
});
