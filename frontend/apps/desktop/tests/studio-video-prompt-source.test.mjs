import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {ref} from 'vue';
import {componentServer,settle} from './helpers/component-host.mjs';
import {mountComposableHost} from './helpers/composable-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {emptyStudio,readStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
const {parseScreenplay,buildStoryboards,compileShotPrompt}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const {prepareStudioAiApplication,appliedStudioAiStoryboardMatches}=await server.ssrLoadModule('/src/creation/studio-ai-result.ts');
const {bindStudioVideoPrompts,studioVideoPromptIsCurrent,videoPromptSourceKey}=await server.ssrLoadModule('/src/creation/studio-video-prompt-source.ts');
const edits=await server.ssrLoadModule('/src/creation/compatible-shot-edit.ts');
const {resizeCreationShot}=await server.ssrLoadModule('/src/creation/shot-editing.ts');
const {originalEditorFingerprint,originalProjectionCurrent}=await server.ssrLoadModule('/src/creation/original-storyboard-state.ts');
const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
const {http}=await server.ssrLoadModule('/src/api/http.ts');
const copy=value=>JSON.parse(JSON.stringify(value));
function fixture(){
 const d=emptyStudio();d.script='场景：客厅\n林夏：你好，我们出发。\n场景：书店\n林夏：再见，下次见。';
 const parsed=parseScreenplay(d.script);d.beats=parsed.beats;
 d.assets=parsed.assets.map((asset,index)=>({...asset,description:`${asset.name}的作者设定`,assetId:20+index,imageUrl:`/asset-${index}.png`}));
 d.analysedScript=d.script;d.storyboardSourceScript=d.script;d.shots=buildStoryboards(d.beats,{targetDurationSeconds:6});
 assert.equal(d.shots.length,2);return d;
}
function job(d,{operation='STORYBOARD',selected}={}){
 const targets=selected?d.shots.filter(shot=>selected.includes(shot.id)):d.shots;
 const incoming=targets.map((shot,index)=>({...(selected?{id:shot.id}:{}),title:shot.title,scene:shot.sceneName,visual:shot.visual,
  videoPrompt:`  ${shot.sceneName}专属导演正文 ${index+1}：${shot.dialogue}\n保持本镜作者动作。  `,
  videoPromptSourceKey:'svps1:model-forged',durationSeconds:shot.durationSeconds,characters:shot.characters,
  startState:shot.startState,endState:shot.endState,transition:shot.transition,
  sources:shot.timeline.map(piece=>({beatId:piece.sourceBeatId,start:piece.sourceStart,end:piece.sourceEnd,startSeconds:piece.startSeconds,endSeconds:piece.endSeconds}))}));
 return {taskId:801,projectId:8,operation,sourceRevision:3,sourceScript:d.script,status:'SUCCEEDED',isDev:false,
  ...(selected?{targetShots:copy(targets)}:{}),result:{shots:incoming,warnings:[],compatibility:{version:1,origin:'VIMIX_COMPAT',operation,
   stage:selected?'REFINE':'DIRECT',planningDurationSeconds:15,maxShotDurationSeconds:6,videoCapabilityKnown:true,videoPromptVersion:1,
   sourceScope:{assets:copy(d.assets),settings:copy(d.settings),shots:copy(d.shots)}}}};
}
function apply(d,task=job(d)){
 const r=prepareStudioAiApplication(task,d);return readStudio({...d,assets:r.assets,beats:r.beats,shots:r.shots,
  storyboardSourceScript:d.script,originalStoryboard:r.originalStoryboard,storyboardGroups:r.storyboardGroups});
}

test('接受AI结果后逐字保存专属正文并由程序绑定紧凑来源，native prompt不被替换',()=>{
 const d=fixture(),before=copy(d),task=job(d),current=apply(d,task);
 for(let i=0;i<current.shots.length;i++){
  const shot=current.shots[i];assert.equal(shot.videoPrompt,task.result.shots[i].videoPrompt);
  assert.match(shot.videoPromptSourceKey,/^svps1:[0-9a-z]{1,11}$/);assert.notEqual(shot.videoPromptSourceKey,'svps1:model-forged');
  assert.equal(studioVideoPromptIsCurrent(current,shot),true);
  assert.notEqual(current.originalStoryboard.currentShots[i].prompt,shot.videoPrompt);
 }
 assert.equal(originalProjectionCurrent(current),true);assert.deepEqual(copy(d),before);
 const reopened=readStudio(copy(current));assert.equal(studioVideoPromptIsCurrent(reopened,reopened.shots[0]),true);
});

test('专属正文经真实文档保存与重开保留原字节和来源，不触发媒体请求',async context=>{
 const original=Object.getOwnPropertyDescriptor(globalThis,'localStorage'),storage=new Map([['vimix.token','owner-session']]);
 Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value)}});
 context.after(()=>original?Object.defineProperty(globalThis,'localStorage',original):delete globalThis.localStorage);
 let stored={projectId:8,revision:1,document:fixture(),updatedAt:null},puts=0;
 context.mock.method(http,'get',async()=>copy(stored));
 context.mock.method(http,'put',async(_path,body)=>{puts++;stored={...stored,revision:stored.revision+1,document:copy(body.document)};return copy(stored);});
 const owner=ref(1),id=ref(8),first=mountComposableHost(context,()=>useStudioDocument(id,owner));await settle();
 const authored=apply(first.state.document.value);first.state.replace(authored);assert.equal(await first.state.save(),true);first.unmount();
 const second=mountComposableHost(context,()=>useStudioDocument(id,owner));await settle();
 assert.equal(second.state.document.value.shots[0].videoPrompt,authored.shots[0].videoPrompt);
 assert.equal(second.state.document.value.shots[0].videoPromptSourceKey,authored.shots[0].videoPromptSourceKey);
 assert.equal(studioVideoPromptIsCurrent(second.state.document.value,second.state.document.value.shots[0]),true);assert.equal(puts,1);
});

test('局部REFINE只绑定选中镜的新正文，不重绑未选中已经失效的旧正文',()=>{
 const d=apply(fixture()),untouched=d.shots[1],oldBody=untouched.videoPrompt,oldKey=untouched.videoPromptSourceKey;
 untouched.videoPromptSourceKey='svps1:old';d.originalStoryboard.editorFingerprint=originalEditorFingerprint(d.shots);
 const task=job(d,{operation:'STORYBOARD_REFINE',selected:[d.shots[0].id]});task.result.shots[0].videoPrompt='本次仅第一镜的新导演正文';
 const next=apply(d,task);assert.equal(next.shots[0].videoPrompt,'本次仅第一镜的新导演正文');assert.equal(studioVideoPromptIsCurrent(next,next.shots[0]),true);
 assert.equal(next.shots[1].videoPrompt,oldBody);assert.equal(next.shots[1].videoPromptSourceKey,'svps1:old');
 assert.equal(studioVideoPromptIsCurrent(next,next.shots[1]),false);assert.notEqual(oldKey,'svps1:old');
});

test('结构、源区间、风格、画幅与匹配素材的作者定义变化均使旧正文失效但不删除',()=>{
 const d=apply(fixture()),body=d.shots[0].videoPrompt,key=d.shots[0].videoPromptSourceKey;
 for(const mutate of[x=>x.shots[0].visual+='改变动作',x=>x.shots[0].camera='左移',x=>x.shots[0].durationSeconds=5,
  x=>x.shots[0].timeline[0].sourceEnd--,x=>x.beats[0].text='改变源对白',x=>x.settings.visualStyle='水墨',x=>x.settings.aspectRatio='16:9',
  x=>x.assets.find(asset=>asset.name==='林夏').description='不同外观',x=>x.assets.find(asset=>asset.name==='林夏').voiceDescription='新声线',
  x=>x.assets.find(asset=>asset.name==='林夏').assetId=999]){
  const changed=copy(d);mutate(changed);assert.equal(studioVideoPromptIsCurrent(changed,changed.shots[0]),false);
  assert.equal(changed.shots[0].videoPrompt,body);assert.equal(changed.shots[0].videoPromptSourceKey,key);
 }
 const edited=edits.patchCompatibleStudioShot(d,d.shots[0].id,{camera:'侧向跟随'});
 assert.equal(studioVideoPromptIsCurrent(edited,edited.shots[0]),false);assert.equal(edited.shots[0].videoPrompt,body);
});

test('刷新媒体、自动首帧绑定、标题顺序和手写覆盖不误伤AI正文来源，恢复后仍有效',()=>{
 const d=apply(fixture()),shot=d.shots[0],key=shot.videoPromptSourceKey;
 Object.assign(shot,{title:'改显示标题',order:9,imageUrl:'/new-signed.png',videoUrl:'/video.mp4',imageAssetId:800,videoAssetId:801,
  imageCandidateId:802,videoCandidateId:803,firstFrameAssetId:804,firstFrameUrl:'/tail.png',firstFrameSignature:'a'.repeat(64),
  firstFrameSignatureVersion:2,firstFrameSource:'PREVIOUS_TAIL',firstFrameSourceCandidateId:805,prompt:'用户手写覆盖',promptOverride:true});
 for(const asset of d.assets){asset.imageUrl='/new-url.png';asset.imageCandidateId=700;}
 assert.equal(videoPromptSourceKey(d,shot),key);assert.equal(studioVideoPromptIsCurrent(d,shot),true);
 const source=apply(fixture()),manual=edits.patchCompatibleStudioShot(source,source.shots[0].id,{prompt:'人工正文'});
 const restored=edits.restoreCompatibleStudioPrompt(manual,manual.shots[0].id);
 assert.equal(restored.shots[0].videoPrompt,source.shots[0].videoPrompt);assert.equal(studioVideoPromptIsCurrent(restored,restored.shots[0]),true);
});

test('resize与split保留旧正文和旧key而不为新结构重新认证，continue依赖前镜终态',()=>{
 const d=apply(fixture()),shot=d.shots[0],resized=resizeCreationShot(shot,5,6),next={...d,shots:[resized,d.shots[1]]};
 assert.equal(resized.videoPrompt,shot.videoPrompt);assert.equal(resized.videoPromptSourceKey,shot.videoPromptSourceKey);assert.equal(studioVideoPromptIsCurrent(next,resized),false);
 const split=edits.splitCompatibleStudioShot(d,shot.id).document;
 for(const part of split.shots.slice(0,2)){assert.equal(part.videoPrompt,shot.videoPrompt);assert.equal(part.videoPromptSourceKey,shot.videoPromptSourceKey);assert.equal(studioVideoPromptIsCurrent(split,part),false);}
 const continuous=fixture();continuous.shots[1].transition='continue';continuous.shots=continuous.shots.map(row=>({...row,videoPrompt:'连续动作的AI正文'}));
 continuous.shots=bindStudioVideoPrompts(continuous,continuous.shots);assert.equal(studioVideoPromptIsCurrent(continuous,continuous.shots[1]),true);
 continuous.shots[0].endState='手中的物品已交给另一人';assert.equal(studioVideoPromptIsCurrent(continuous,continuous.shots[1]),false);
 const moved={...continuous,shots:[continuous.shots[1],continuous.shots[0]]};assert.equal(studioVideoPromptIsCurrent(moved,moved.shots[0]),false);
});

test('新协议必须有有效正文，SPLIT和缺新字段的历史结果保持兼容且不冒充AI',()=>{
 const d=fixture();for(const body of [undefined,'','   ',16000,'字'.repeat(16001)]){
  const task=job(d);task.result.shots[0].videoPrompt=body;assert.throws(()=>prepareStudioAiApplication(task,d),/视频提示词/);
 }
 const legacy=job(d);delete legacy.result.compatibility.videoPromptVersion;for(const shot of legacy.result.shots)delete shot.videoPrompt;
 const old=apply(d,legacy);assert.equal(Object.hasOwn(old.shots[0],'videoPrompt'),false);assert.equal(Object.hasOwn(old.shots[0],'videoPromptSourceKey'),false);
 const before=JSON.stringify(d),prompt=compileShotPrompt(d.shots[0],d.assets,d.settings.visualStyle);
 assert.equal(bindStudioVideoPrompts(d,d.shots)[0],d.shots[0]);assert.equal(JSON.stringify(d),before);assert.equal(compileShotPrompt(d.shots[0],d.assets,d.settings.visualStyle),prompt);
 legacy.operation='STORYBOARD_SPLIT';legacy.result.compatibility.operation='STORYBOARD_SPLIT';legacy.result.compatibility.videoPromptVersion=1;
 assert.doesNotThrow(()=>prepareStudioAiApplication(legacy,d));
 for(const field of [{videoPrompt:''},{videoPrompt:'字'.repeat(16001)},{videoPromptSourceKey:'not-a-key'}]){
  const invalid=copy(d);Object.assign(invalid.shots[0],field);assert.throws(()=>readStudio(invalid),/无效/);
 }
});

test('AI迟到结果不能覆盖后来编辑的正文或结构，来源key不会接受模型自报',()=>{
 const d=apply(fixture()),task=job(d,{operation:'STORYBOARD_REFINE',selected:[d.shots[0].id]});
 for(const update of [{videoPrompt:'后来接受的另一份正文'},{camera:'后来更改机位'},{prompt:'用户刚输入',promptOverride:true}]){
  const changed=copy(d);Object.assign(changed.shots[0],update);assert.throws(()=>prepareStudioAiApplication(task,changed),/目标分镜已变化/);
 }
 assert.notEqual(apply(fixture()).shots[0].videoPromptSourceKey,'svps1:model-forged');
});


function independentPromptJob(d,ids=[d.shots[0].id]){
 const task=job(d,{operation:'VIDEO_PROMPT',selected:ids});task.result.compatibility.stage='VIDEO_PROMPT';
 task.result.shots=task.targetShots.map(shot=>({id:shot.id,videoPrompt:`  ${shot.title}独立生成的完整正文\n保留原字节。  `}));return task;
}
function mergeIndependentPrompts(d,task){
 const app=prepareStudioAiApplication(task,d),updates=new Map(app.videoPrompts.map(row=>[row.id,row]));
 assert.equal(app.shots,undefined);assert.equal(app.originalStoryboard,undefined);
 return readStudio({...d,shots:d.shots.map(shot=>{
  const update=updates.get(shot.id);return update?{...shot,...update,firstFrameDecision:update.firstFrameDecision}:shot;
 })});
}

test('VIDEO_PROMPT仅写选中正文与来源key，手写覆盖、结构、媒体与native原件全部逐字保留',()=>{
 const source=apply(fixture()),d=edits.patchCompatibleStudioShot(source,source.shots[0].id,{prompt:'人工完整提示词优先'});
 Object.assign(d.shots[0],{imageAssetId:90,videoAssetId:91,imageCandidateId:92,videoCandidateId:93,imageUrl:'/i.png',videoUrl:'/v.mp4'});
 const before=copy(d),task=independentPromptJob(d),next=mergeIndependentPrompts(d,task);
 assert.equal(next.shots[0].videoPrompt,task.result.shots[0].videoPrompt);assert.equal(studioVideoPromptIsCurrent(next,next.shots[0]),true);
 const strip=shot=>{const {videoPrompt,videoPromptSourceKey,...rest}=shot;return rest;};
 assert.deepEqual(strip(next.shots[0]),strip(before.shots[0]));assert.deepEqual(next.shots[1],before.shots[1]);
 assert.deepEqual(next.originalStoryboard,before.originalStoryboard);assert.equal(originalProjectionCurrent(next),true);
 const reopened=readStudio(copy(next));assert.equal(reopened.shots[0].videoPrompt,task.result.shots[0].videoPrompt);
 assert.equal(reopened.shots[0].prompt,'人工完整提示词优先');assert.equal(reopened.shots[0].promptOverride,true);
});

test('VIDEO_PROMPT按作者实际来源拒绝过时结果，匹配素材换图和连续前镜终态也受保护',()=>{
 const d=fixture();d.shots[1].transition='continue';const task=independentPromptJob(d,[d.shots[1].id]);
 for(const mutate of[x=>x.shots[1].visual+='改变动作',x=>x.shots[1].camera='新运镜',x=>x.shots[1].timeline[0].sourceEnd--,
  x=>x.shots[1].durationSeconds=5,x=>x.settings.visualStyle='新风格',x=>x.settings.aspectRatio='16:9',
  x=>x.assets.find(a=>a.name==='林夏').assetId=999,x=>x.assets.find(a=>a.name==='林夏').mainReferenceAssetId=998,
  x=>x.assets.find(a=>a.name==='林夏').description='新的人物描述',x=>x.shots[0].endState='前镜新终态',
  x=>x.shots[1].videoPrompt='另一任务后来写入的正文']){
  const changed=copy(d);mutate(changed);assert.throws(()=>prepareStudioAiApplication(task,changed),/已变化/);
 }
 const unrelated=copy(d);unrelated.shots[0].visual+='无关非终态细节';unrelated.shots[1].title='显示标题';
 unrelated.shots[1].prompt='期间新增的人工覆盖';unrelated.shots[1].promptOverride=true;
 unrelated.assets.push({id:'unrelated',kind:'prop',name:'未入镜物件',description:'新描述',assetId:700});
 Object.assign(unrelated.shots[1],{imageUrl:'/signed-new.png',imageAssetId:900,videoCandidateId:901,firstFrameAssetId:902,firstFrameUrl:'/tail.png'});
 assert.doesNotThrow(()=>prepareStudioAiApplication(task,unrelated));
});

test('VIDEO_PROMPT结果只接受冻结目标的完整逐镜正文，不接受结构字段或模型来源key',()=>{
 const d=fixture(),task=independentPromptJob(d,d.shots.map(shot=>shot.id));
 for(const mutate of[x=>x.result.shots.reverse(),x=>x.result.shots.pop(),x=>x.result.shots[0].id='foreign',
  x=>x.result.shots[1].id=x.result.shots[0].id,x=>x.result.shots[0].videoPrompt=' ',x=>x.result.shots[0].videoPrompt='字'.repeat(16001),
  x=>x.result.shots[0].durationSeconds=9,x=>x.result.shots[0].videoPromptSourceKey='svps1:forged',
  x=>delete x.result.compatibility.videoPromptVersion,x=>delete x.targetShots]){
  const invalid=copy(task);mutate(invalid);assert.throws(()=>prepareStudioAiApplication(invalid,d),/视频提示词/);
 }
 const exact=copy(task);exact.result.shots[0].videoPrompt='字'.repeat(16000);
 assert.equal(prepareStudioAiApplication(exact,d).videoPrompts[0].videoPrompt.length,16000);
});

test('逐镜首帧策略随正文保存，保留原生分镜与已选首帧',()=>{
 const d=apply(fixture()),shot=d.shots[0],task=independentPromptJob(d);
 Object.assign(shot,{firstFrameAssetId:991,firstFrameUrl:'/manual.png',firstFrameSignature:'a'.repeat(64),firstFrameSignatureVersion:3,firstFrameSource:'MANUAL'});
 task.result.compatibility.frameDecisionVersion=1;
 task.result.shots[0].firstFrameDecision={mode:'GENERATE',reason:'本镜重新建立人物空间。'};
 const next=mergeIndependentPrompts(d,task),reopened=readStudio(copy(next)),updated=reopened.shots[0];
 assert.deepEqual(updated.firstFrameDecision,task.result.shots[0].firstFrameDecision);
 assert.equal(updated.videoPrompt,task.result.shots[0].videoPrompt);
 assert.equal(updated.firstFrameAssetId,991);assert.equal(updated.firstFrameSignature,shot.firstFrameSignature);
 assert.deepEqual(reopened.originalStoryboard,d.originalStoryboard);assert.equal(originalProjectionCurrent(reopened),true);
 assert.deepEqual(reopened.shots[1],d.shots[1]);assert.equal(studioVideoPromptIsCurrent(reopened,updated),true);

 const malformed=copy(reopened);delete malformed.shots[0].videoPromptSourceKey;
 assert.throws(()=>readStudio(malformed),/无效的素材或分镜/);
 const textMode=copy(reopened);textMode.settings.video={referenceMode:'text'};
 assert.equal(studioVideoPromptIsCurrent(textMode,textMode.shots[0]),false);
 const legacy=independentPromptJob(reopened),oldResult=mergeIndependentPrompts(reopened,legacy);
 assert.equal(oldResult.shots[0].firstFrameDecision,undefined);assert.equal(oldResult.shots[0].videoPromptSourceKey,shot.videoPromptSourceKey);
 oldResult.settings.video={referenceMode:'text'};
 assert.equal(studioVideoPromptIsCurrent(oldResult,oldResult.shots[0]),true);
});

test('逐镜首帧结果要求受支持的版本、参考模式和真实相邻连续性',()=>{
 const d=fixture(),[previous,next]=d.shots;
 Object.assign(previous,{sceneName:'客厅',cameraPosition:'正面',shotSize:'中景',endState:'林夏停在门前'});
 Object.assign(next,{sceneName:'客厅',cameraPosition:'正面',shotSize:'中景',startState:previous.endState,transition:'continue'});
 const task=independentPromptJob(d,[next.id]);task.result.compatibility.frameDecisionVersion=1;
 task.result.shots[0].firstFrameDecision={mode:'PREVIOUS_TAIL',reason:'继续同一机位的动作。'};
 assert.equal(prepareStudioAiApplication(task,d).videoPrompts[0].firstFrameDecision.mode,'PREVIOUS_TAIL');

 for(const mutate of [x=>delete x.result.shots[0].firstFrameDecision,
  x=>x.result.shots[0].firstFrameDecision.reason='字'.repeat(301),x=>x.result.shots[0].firstFrameDecision.reason='跨\n行',
  x=>x.result.shots[0].firstFrameDecision.imageAssetId=99,x=>x.result.compatibility.frameDecisionVersion=3,
  x=>delete x.result.compatibility.frameDecisionVersion]){
  const invalid=copy(task);mutate(invalid);assert.throws(()=>prepareStudioAiApplication(invalid,d),/首帧策略/);
 }
 const mismatch=copy(d);mismatch.settings.video={referenceMode:'text'};
 assert.throws(()=>prepareStudioAiApplication(task,mismatch),/视频参考模式已变化/);
 const cut=copy(d);cut.shots[0].cameraPosition='侧面';
 assert.throws(()=>prepareStudioAiApplication(task,cut),/前一镜已变化/);
 const newer=copy(d);newer.shots[1].firstFrameDecision={mode:'GENERATE',reason:'另一任务先保存了决策。'};
 assert.throws(()=>prepareStudioAiApplication(task,newer),/已变化/);
});

test('首帧策略第二版允许历史纯文本草稿改用真实首帧，旧回包仍可恢复',()=>{
 const d=fixture();d.settings.video={referenceMode:'text'};
 const task=independentPromptJob(d);
 task.result.shots[0].firstFrameDecision={mode:'GENERATE',reason:'以独立构图开始本镜。'};
 task.result.compatibility.frameDecisionVersion=2;
 assert.equal(prepareStudioAiApplication(task,d).videoPrompts[0].firstFrameDecision.mode,'GENERATE');
 task.result.shots[0].firstFrameDecision={mode:'DIRECT',reason:'旧版独立开场。'};
 assert.throws(()=>prepareStudioAiApplication(task,d),/首帧策略/);
 task.result.compatibility.frameDecisionVersion=1;
 assert.equal(prepareStudioAiApplication(task,d).videoPrompts[0].firstFrameDecision.mode,'DIRECT');
});


test('独立视频正文不会使已应用分镜的结构证明失效，结构编辑仍会失效',()=>{
 const d=fixture(),storyboard=job(d),current=apply(d,storyboard);
 current.calibrationRecords=[{taskId:storyboard.taskId,operation:storyboard.operation,sourceScript:storyboard.sourceScript,createdAt:'2026-11-03T12:00:00Z',warnings:[]}];
 assert.equal(appliedStudioAiStoryboardMatches(storyboard,current),true);
 const next=mergeIndependentPrompts(current,independentPromptJob(current));
 assert.equal(appliedStudioAiStoryboardMatches(storyboard,next),true);
 next.shots[0].camera='作者后来改变运镜';assert.equal(appliedStudioAiStoryboardMatches(storyboard,next),false);
});
