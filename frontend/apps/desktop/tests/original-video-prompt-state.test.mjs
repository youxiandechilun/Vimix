import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {originalEditorFingerprint,originalProjectionCurrent}=await server.ssrLoadModule('/src/creation/original-storyboard-state.ts');
const clone=value=>JSON.parse(JSON.stringify(value));
function fixture(){
 const shots=[{id:'shot-1',order:1,title:'原镜头',sceneName:'书店',characters:['林夏'],characterLooks:{},durationSeconds:6,
  camera:'固定机位',visual:'林夏收起手机',dialogue:'',transition:'rebuild',startState:'手机在手中',endState:'手机收好',
  timeline:[{startSeconds:0,endSeconds:6,action:'林夏收起手机',dialogue:'',sourceBeatId:'b1',sourceStart:0,sourceEnd:6,actionContinuation:false}],sourceBeatIds:['b1']}];
 return{script:'林夏收起手机',shots,originalStoryboard:{version:1,sourceScript:'林夏收起手机',sourceRevision:1,template:'标准分镜',
  responseText:'原始回复',rawShots:clone(shots),packed:{version:1,durationSeconds:15,rawShots:clone(shots),shots:clone(shots)},
  shotIds:['shot-1'],editorFingerprint:originalEditorFingerprint(shots)}};
}

test('独立AI正文的新增和替换不改变native作者投影及原始快照',()=>{
 const document=fixture(),native=clone(document.originalStoryboard),fingerprint=originalEditorFingerprint(document.shots);
 document.shots[0].videoPrompt='[0–6秒] 林夏收起手机。';document.shots[0].videoPromptSourceKey='svps1:abc';
 assert.equal(originalEditorFingerprint(document.shots),fingerprint);assert.equal(originalProjectionCurrent(document),true);
 document.shots[0].videoPrompt='新优化正文';document.shots[0].videoPromptSourceKey='svps1:def';
 assert.equal(originalProjectionCurrent(document),true);assert.deepEqual(document.originalStoryboard,native);
});

test('曾包含旧AI正文的fingerprint忽略sidecar后仍能恢复，真实结构和顺序变化继续失效',()=>{
 const document=fixture();document.originalStoryboard.editorFingerprint=JSON.stringify(JSON.parse(document.originalStoryboard.editorFingerprint)
  .map(shot=>({...Object.fromEntries(Object.entries(shot).reverse()),videoPrompt:'旧正文',videoPromptSourceKey:'svps1:old'})));
 document.shots[0].videoPrompt='本次新正文';document.shots[0].videoPromptSourceKey='svps1:new';
 assert.equal(originalProjectionCurrent(document),true);
 for(const mutate of [shot=>{shot.camera='缓推';},shot=>{shot.visual='林夏离开';},shot=>{shot.durationSeconds=5;},
  shot=>{shot.timeline[0].action='挥手';},shot=>{shot.id='other';}]){
  const changed=clone(document);mutate(changed.shots[0]);assert.equal(originalProjectionCurrent(changed),false);
 }
 const changed=clone(document);changed.originalStoryboard.editorFingerprint='{}';assert.equal(originalProjectionCurrent(changed),false);
});
