import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {emptyStudio,readStudio}=await server.ssrLoadModule("/src/creation/studio-document.ts");
const {parseScreenplay,validateDialogueCoverage}=await server.ssrLoadModule("/src/creation/algorithms.ts");
const {buildCompatibleStoryboard}=await server.ssrLoadModule("/src/creation/compatible-storyboard.ts");
const {originalProjectionCurrent}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const edit=await server.ssrLoadModule("/src/creation/compatible-shot-edit.ts");
function source(){const doc=emptyStudio();doc.script="【场景：车站】\n林夏：我们现在出发。\n林夏转身走向站台。\n林夏：下一站见。";Object.assign(doc,parseScreenplay(doc.script),{analysedScript:doc.script,storyboardSourceScript:doc.script});const built=buildCompatibleStoryboard(doc,{sourceRevision:1,maxShotDurationSeconds:3});return {...doc,...built};}
test("兼容镜头静态首帧可编辑并随native存读保留，拆镜不把旧起点复制给后半镜",()=>{
 const doc=source(),target=doc.shots.find(shot=>shot.durationSeconds>=2),exact=" 第0秒，林夏站在站台左侧，冷色顶光，平视中景。 ";assert.ok(target);
 const next=edit.patchCompatibleStudioShot(doc,target.id,{firstFramePrompt:exact});
 assert.equal(readStudio(JSON.parse(JSON.stringify(next))).shots.find(shot=>shot.id===target.id).firstFramePrompt,exact);
 assert.equal(projectOriginalShots(next,next.originalStoryboard.currentShots,next.originalStoryboard.shotIds).find(shot=>shot.id===target.id).firstFramePrompt,exact);
 assert.equal(originalProjectionCurrent(next),true);
 const split=edit.splitCompatibleStudioShot(next,target.id).document,position=split.shots.findIndex(shot=>shot.id===target.id);
 assert.equal(split.shots[position].firstFramePrompt,exact);assert.equal(split.shots[position+1].firstFramePrompt,undefined);
 assert.equal(split.originalStoryboard.currentShots[position+1].firstFramePrompt,undefined);
 assert.equal(projectOriginalShots(split,split.originalStoryboard.currentShots,split.originalStoryboard.shotIds)[position+1].firstFramePrompt,undefined);
});
test("兼容镜头摄影和素材编辑保持native同步，原始生成证据不改",()=>{
 const doc=source(),raw=JSON.stringify(doc.originalStoryboard),id=doc.shots[0].id;
 const next=edit.patchCompatibleStudioShot(doc,id,{camera:"缓慢推进",shotSize:"近景"});
 assert.equal(next.shots[0].camera,"缓慢推进");assert.equal(next.originalStoryboard.currentShots[0].timeline[0].camera,"缓慢推进");
 assert.deepEqual(next.originalStoryboard.rawShots,doc.originalStoryboard.rawShots);assert.deepEqual(next.originalStoryboard.packed,doc.originalStoryboard.packed);
 assert.equal(JSON.stringify(doc.originalStoryboard),raw);assert.equal(originalProjectionCurrent(next),true);assert.doesNotThrow(()=>readStudio(next));
});
test("移动和删除保留实际媒体及原回包，同时更新native顺序",()=>{
 const doc=source();assert.ok(doc.shots.length>1);Object.assign(doc.shots[0],{videoUrl:"/delivered.mp4",videoCandidateId:700});
 const id=doc.shots[0].id,moved=edit.moveCompatibleStudioShot(doc,id,1);
 assert.equal(moved.shots[1].id,id);assert.equal(moved.shots[1].videoCandidateId,700);assert.equal(moved.originalStoryboard.currentShots[1].id,id);
 assert.equal(originalProjectionCurrent(moved),true);const removed=edit.deleteCompatibleStudioShot(moved,moved.shots[0].id).document;
 assert.ok(removed.shots.some(shot=>shot.id===id&&shot.videoUrl==="/delivered.mp4"));assert.equal(originalProjectionCurrent(removed),true);
 let empty=removed;for(const shot of [...empty.shots])empty=edit.deleteCompatibleStudioShot(empty,shot.id).document;
 assert.equal(empty.shots.length,0);assert.equal(empty.originalStoryboard.currentShots.length,0);assert.doesNotThrow(()=>readStudio(empty));
});
test("拆镜保留全文覆盖与总时长，手写全文禁止结构覆盖",()=>{
 const doc=source(),target=doc.shots.find(shot=>shot.durationSeconds>=2);assert.ok(target);
 const result=edit.splitCompatibleStudioShot(doc,target.id),next=result.document;
 assert.equal(next.shots.length,doc.shots.length+1);assert.equal(next.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),doc.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0));
 assert.equal(validateDialogueCoverage(next.beats,next.shots).valid,true);assert.equal(originalProjectionCurrent(next),true);
 const manual=edit.patchCompatibleStudioShot(doc,target.id,{prompt:"保留我手写的完整镜头"});
 assert.throws(()=>edit.splitCompatibleStudioShot(manual,target.id),/手工修改/);assert.throws(()=>edit.patchCompatibleStudioShot(manual,target.id,{camera:"推进"}),/手工修改/);
 const restored=edit.restoreCompatibleStudioPrompt(manual,target.id);assert.equal(restored.shots.find(shot=>shot.id===target.id).promptOverride,false);
 assert.doesNotThrow(()=>edit.patchCompatibleStudioShot(restored,target.id,{camera:"推进"}));assert.equal(manual.shots.find(shot=>shot.id===target.id).prompt,"保留我手写的完整镜头");
});
