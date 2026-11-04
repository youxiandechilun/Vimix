import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {studioTargetDurationSeconds,assertStudioTargetDuration}=await server.ssrLoadModule('/src/creation/studio-target-duration.ts');
const {emptyStudio,readStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
const {defaultScriptCreationBrief}=await server.ssrLoadModule('/src/creation/script-creation.ts');
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const {prepareStudioAiApplication,studioAiAuthoringKey}=await server.ssrLoadModule('/src/creation/studio-ai-result.ts');
const copy=value=>JSON.parse(JSON.stringify(value));
function fixture(){
 const d=emptyStudio();d.script='场景：客厅\n林夏：你好。\n场景：书店\n林夏：再见。';
 const parsed=parseScreenplay(d.script);d.beats=parsed.beats;d.assets=parsed.assets;d.analysedScript=d.script;d.storyboardSourceScript=d.script;
 d.shots=buildStoryboards(d.beats,{targetDurationSeconds:6});assert.equal(d.shots.length,2);
 d.scriptBrief={...defaultScriptCreationBrief(),idea:'相遇和告别',durationSeconds:12};d.scriptDraft=d.script;
 return d;
}
function job(d,operation='STORYBOARD'){
 const selected=operation==='STORYBOARD_REFINE'?[d.shots[0]]:d.shots;
 return {taskId:801,projectId:8,operation,sourceRevision:3,sourceScript:d.script,status:'SUCCEEDED',isDev:false,
  ...(operation==='STORYBOARD_REFINE'?{targetShots:copy(selected)}:{}),result:{shots:selected.map(shot=>({
   ...(operation==='STORYBOARD_REFINE'?{id:shot.id}:{}),title:shot.title,scene:shot.sceneName,visual:shot.visual,durationSeconds:shot.durationSeconds,
   characters:shot.characters,startState:shot.startState,endState:shot.endState,transition:shot.transition,
   sources:shot.timeline.map(piece=>({beatId:piece.sourceBeatId,start:piece.sourceStart,end:piece.sourceEnd,startSeconds:piece.startSeconds,endSeconds:piece.endSeconds}))
  })),warnings:[]}};
}

test('全片目标优先显式绑定，15秒导演段长不能覆盖12秒总目标',()=>{
 const d=fixture();assert.equal(d.settings.durationSeconds,15);assert.equal(studioTargetDurationSeconds(d),12);
 d.settings.targetDurationSeconds=20;assert.equal(studioTargetDurationSeconds(d),20);
 d.settings.targetDurationSourceScript=d.script;assert.equal(studioTargetDurationSeconds(d),20);
 d.settings.targetDurationSourceScript='旧剧本';assert.equal(studioTargetDurationSeconds(d),12);
 d.script='另一个剧本';assert.equal(studioTargetDurationSeconds(d),null);
});

test('旧记录仅当前采用剧本与合法brief匹配时恢复目标，没有目标的导入保持兼容',()=>{
 const d=fixture();d.scriptDraft=` \n${d.script}\n `;assert.equal(studioTargetDurationSeconds(d),12);
 d.scriptDraft='尚未采用的另一个草稿';assert.equal(studioTargetDurationSeconds(d),null);
 d.scriptDraft=d.script;d.scriptBrief.idea='';assert.equal(studioTargetDurationSeconds(d),null);
 delete d.scriptBrief;assert.equal(studioTargetDurationSeconds(d),null);assert.doesNotThrow(()=>assertStudioTargetDuration(d));
});

test('无效目标拒绝导入和提交检查，旧46秒分镜仍能读取且不被自动裁缩',()=>{
 const d=fixture();d.shots[0].durationSeconds=40;const before=structuredClone(d);
 assert.doesNotThrow(()=>readStudio(d));assert.throws(()=>assertStudioTargetDuration(d),/12 秒.*46 秒/);assert.deepEqual(d,before);
 for(const seconds of [0,3601,NaN,Infinity,'12']){
  const invalid=fixture();invalid.settings.targetDurationSeconds=seconds;
  assert.throws(()=>studioTargetDurationSeconds(invalid),/全片目标/);assert.throws(()=>readStudio(invalid),/全片目标/);
 }
});

test('12秒目标拒绝46秒完整AI结果，12秒结果可应用且原文不变',()=>{
 const d=fixture(),before=structuredClone(d),bad=job(d);bad.result.shots[0].durationSeconds=40;bad.result.shots[0].sources.at(-1).endSeconds=40;
 assert.throws(()=>prepareStudioAiApplication(bad,d),/12 秒.*46 秒/);assert.deepEqual(d,before);
 const result=prepareStudioAiApplication(job(d),d);assert.equal(result.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),12);
 assert.equal(result.shots.flatMap(shot=>shot.timeline).map(piece=>piece.dialogue).join(''),'你好。再见。');assert.deepEqual(d,before);
 delete d.scriptBrief;delete d.scriptDraft;assert.doesNotThrow(()=>prepareStudioAiApplication(bad,d));
});

test('局部优化保留选中镜头原总长，不把全片12秒错误套在6秒局部上',()=>{
 const d=fixture(),task=job(d,'STORYBOARD_REFINE');assert.doesNotThrow(()=>prepareStudioAiApplication(task,d));
 const changed=copy(task);changed.result.shots[0].durationSeconds=7;
 assert.throws(()=>prepareStudioAiApplication(changed,d),/所选分镜原总时长.*6 秒.*7 秒/);
});

test('等候AI期间只改旧brief总目标也改变authoring key且拒绝迟到旧结果',()=>{
 const d=fixture(),task=job(d),source=copy(d),key=studioAiAuthoringKey(d);
 task.result.compatibility={version:1,origin:'VIMIX_COMPAT',operation:'STORYBOARD',stage:'DIRECT',planningDurationSeconds:15,maxShotDurationSeconds:6,
  videoCapabilityKnown:true,targetDurationSeconds:12,sourceScope:{assets:copy(source.assets),settings:copy(source.settings),shots:copy(source.shots),targetDurationSeconds:12}};
 d.scriptBrief.durationSeconds=14;assert.notEqual(studioAiAuthoringKey(d),key);
 assert.throws(()=>prepareStudioAiApplication(task,d),/全片目标时长.*已变化/);assert.equal(d.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),12);
 d.scriptBrief.durationSeconds=12;assert.doesNotThrow(()=>prepareStudioAiApplication(task,d));
});
