import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {defineComponent,ref} from 'vue';
import {componentServer,mountComponent,settle} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));
after(()=>server.close());
const {useStudioVideoPromptFlow,studioVideoPromptTargets}=await server.ssrLoadModule('/src/composables/use-studio-video-prompt-flow.ts');
const {emptyStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const {bindStudioVideoPrompts}=await server.ssrLoadModule('/src/creation/studio-video-prompt-source.ts');
const flush=async()=>{for(let i=0;i<8;i++)await settle();};
const waitFor=async check=>{for(let i=0;i<100&&!check();i++)await flush();assert.equal(!!check(),true);};
const defer=()=>{let resolve;return{promise:new Promise(done=>resolve=done),resolve:value=>resolve(value)};};
async function setup(context,options={}){
 const prior=Object.getOwnPropertyDescriptor(globalThis,'localStorage');
 Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>key==='vimix.token'?'prompt-flow-test':null}});
 context.after(()=>prior?Object.defineProperty(globalThis,'localStorage',prior):delete globalThis.localStorage);
 const script='【场景：书店】\n林夏：这本书还在。',parsed=parseScreenplay(script);
 const document=ref({...emptyStudio(),script,analysedScript:script,storyboardSourceScript:script,beats:parsed.beats,
  assets:parsed.assets.map((asset,index)=>({...asset,assetId:index+1,imageUrl:`/setting-${index}.png`,imageSource:'GENERATED',identityLocked:true})),
  shots:buildStoryboards(parsed.beats,{targetDurationSeconds:6})});
 const ownerId=ref(1),projectId=ref(8),calls={show:[],start:0,apply:0,media:0,errors:[]};
 let targetIds=[],flow,taskSequence=70;
 const ai={activeJob:ref(null),canStart:ref(true),canApply:ref(true),preparingResult:ref(false),applying:ref(false),
  error:ref(''),resultError:ref(''),appliedTaskIds:ref(new Set()),
  async show(operation,ids,presentation){calls.show.push({operation,ids,presentation});targetIds=ids;ai.activeJob.value=null;if(options.show)await options.show(ai);},
  async start(){calls.start++;ai.activeJob.value={taskId:++taskSequence,operation:'VIDEO_PROMPT',projectId:8,sourceScript:script,status:'RUNNING',
    targetShots:JSON.parse(JSON.stringify(document.value.shots.filter(shot=>targetIds.includes(shot.id))))};},
  reveal(){},
  async applyResult(){calls.apply++;const targets=new Set(targetIds);
    const updated=document.value.shots.map(shot=>targets.has(shot.id)?{...shot,videoPrompt:'[0–6秒] 林夏在书店抬眼说：『这本书还在。』',
      firstFrameDecision:{mode:options.decisionForShot?.(shot.id) ?? 'DIRECT',reason:'已核对本镜起始状态。'}}:shot);
    document.value={...document.value,shots:bindStudioVideoPrompts({...document.value,shots:updated},updated)};
    ai.appliedTaskIds.value=new Set([...ai.appliedTaskIds.value,ai.activeJob.value.taskId]);return true;}
 };
 const view=await mountComponent(context,defineComponent({setup(){flow=useStudioVideoPromptFlow({ownerId,projectId,document,ai,videos:options.videos,onError:message=>calls.errors.push(message)});return()=>null;}}),{});
 const ids=()=>document.value.shots.map(shot=>shot.id);
 const complete=(status='SUCCEEDED')=>{ai.activeJob.value={...ai.activeJob.value,status,errorMessage:status==='FAILED'?'提示词生成失败':null};};
 return{flow,document,ownerId,projectId,calls,ai,view,ids,complete};
}

test('独立AI正文完成并应用后才允许图片驱动视频，正文生成不修改镜头结构',async context=>{
 const state=await setup(context),before=JSON.parse(JSON.stringify(state.document.value.shots));
 const request=state.flow.prepare(state.ids()).then(success=>{if(success)state.calls.media++;return success;});
 await waitFor(()=>state.calls.start===1);assert.equal(state.calls.media,0);assert.equal(state.calls.apply,0);
 assert.deepEqual(state.calls.show,[{operation:'VIDEO_PROMPT',ids:state.ids(),presentation:{background:true}}]);
 state.complete();assert.equal(await request,true);assert.equal(state.calls.apply,1);assert.equal(state.calls.media,1);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.shots.map(({videoPrompt,videoPromptSourceKey,firstFrameDecision,...shot})=>shot))),before);
 assert.match(state.document.value.shots[0].videoPrompt,/林夏/);assert.equal(state.flow.running.value,false);
});

test('已有效正文与手写正文不重复调用AI，缺少人物成品图时阻止新任务',async context=>{
 const state=await setup(context);
 state.document.value.shots=state.document.value.shots.map(shot=>({...shot,prompt:'完整手写正文',promptOverride:true}));
 assert.equal(await state.flow.prepare(state.ids()),true);assert.equal(state.calls.start,0);
 const person=state.document.value.assets.find(asset=>asset.kind==='character');person.assetId=undefined;
 assert.equal(await state.flow.prepare(state.ids()),false);assert.match(state.calls.errors.at(-1),/缺少成品图.*林夏/);
 assert.equal(state.calls.start,0);
});

test('旧镜长短于原时间轴时在文字任务和媒体任务前拒绝',async context=>{
 const state=await setup(context);state.document.value.shots[0].durationSeconds=1;
 assert.equal(await state.flow.prepare(state.ids()),false);
 assert.match(state.calls.errors.at(-1),/该分镜需要至少/);assert.equal(state.calls.start,0);assert.equal(state.calls.show.length,0);
 assert.equal(state.calls.media,0);assert.equal(state.document.value.shots[0].durationSeconds,1);
});

test('从后镜连续生成时先为所有缺少前镜视频的实际入队镜头准备正文',async context=>{
 const state=await setup(context),shot=state.document.value.shots[0];
 state.document.value.shots=[1,2,3].map(index=>({...shot,id:`tail-${index}`,order:index,
   cameraPosition:'门边平视',shotSize:'中景',transition:index===1?'rebuild':'continue',
   startState:'林夏站在桌边',endState:'林夏站在桌边'}));
 state.document.value.settings.video={...state.document.value.settings.video,referenceMode:'all',carryTail:true};
 assert.deepEqual(studioVideoPromptTargets(state.document.value,['tail-3'],{}),['tail-1','tail-2','tail-3']);
 const delivered={candidateId:40,kind:'VIDEO',isDev:false,status:'SAVED',previewUrl:'/clip.mp4'};
 assert.deepEqual(studioVideoPromptTargets(state.document.value,['tail-3'],{'tail-1':delivered}),['tail-2','tail-3']);
 assert.deepEqual(studioVideoPromptTargets(state.document.value,['tail-3'],{'tail-2':delivered}),['tail-3']);
 state.document.value.settings.video.referenceMode='text';
 assert.deepEqual(studioVideoPromptTargets(state.document.value,['tail-3'],{}),['tail-1','tail-2','tail-3']);
});

test('普通视频复用有效正文，主动优化仅生成正文时允许设定图尚未完成',async context=>{
 const state=await setup(context);let request=state.flow.prepare(state.ids());await waitFor(()=>state.calls.start===1);state.complete();assert.equal(await request,true);
 assert.equal(await state.flow.prepare(state.ids()),true);assert.equal(state.calls.start,1);
 state.document.value.assets=state.document.value.assets.map(({assetId,imageUrl,...asset})=>asset);
 state.ai.activeJob.value=null;
 request=state.flow.prepare(state.ids(),{force:true,forVideo:false});await waitFor(()=>state.calls.start===2);state.complete();assert.equal(await request,true);
 assert.equal(state.calls.media,0);
});

test('后镜使用独立首帧时，无需补齐前镜提示词',async context=>{
 const state=await setup(context,{videos:()=>({}),decisionForShot:id=>id==='later'?'GENERATE':'DIRECT'});
 const first=state.document.value.shots[0];
 state.document.value.shots=[first,{...first,id:'later',order:2,transition:'rebuild'}];
 const request=state.flow.prepare(['later']);
 await waitFor(()=>state.calls.start===1);
 assert.deepEqual(state.calls.show[0].ids,['later']);
 state.complete();
 assert.equal(await request,true);
 assert.equal(state.calls.start,1);
 assert.equal(state.document.value.shots[1].firstFrameDecision.mode,'GENERATE');
});

test('提示词失败或镜头改稿后保留结果，不进入视频生成也不重复启动AI',async context=>{
 for(const boundary of ['failed','changed']){
  const state=await setup(context),request=state.flow.prepare(state.ids());await waitFor(()=>state.calls.start===1);
  assert.equal(await state.flow.prepare(state.ids()),false);assert.equal(state.calls.start,1);
  if(boundary==='changed')state.document.value.shots[0].camera='改为固定机位';
  state.complete(boundary==='failed'?'FAILED':'SUCCEEDED');assert.equal(await request,false);
  assert.equal(state.calls.apply,0);assert.equal(state.calls.media,0);assert.ok(state.ai.activeJob.value);
 }
});

test('切换项目与停止后不启动后续视频；模型加载时停止也不发出文字任务',async context=>{
 const loading=defer(),state=await setup(context,{show:()=>loading.promise});
 const request=state.flow.prepare(state.ids());await waitFor(()=>state.calls.show.length===1);state.flow.stop();loading.resolve();
 assert.equal(await request,false);assert.equal(state.calls.start,0);
 const next=await setup(context),pending=next.flow.prepare(next.ids());await waitFor(()=>next.calls.start===1);
 next.projectId.value=9;await flush();assert.equal(await pending,false);next.complete();await flush();assert.equal(next.calls.apply,0);
});
