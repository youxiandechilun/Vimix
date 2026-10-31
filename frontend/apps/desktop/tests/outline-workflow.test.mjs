import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { effectScope, ref } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const vite=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});after(()=>vite.close());
const OutlineCard=(await vite.ssrLoadModule('/src/components/workbench/OutlineCard.vue')).default;
const TaskCard=(await vite.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
const {useOutlineVideoPreparation}=await vite.ssrLoadModule('/src/composables/use-outline-video-preparation.ts');
const {useProjectElementCanvas}=await vite.ssrLoadModule('/src/composables/use-project-element-canvas.ts');
const {usePlanEditorMedia}=await vite.ssrLoadModule('/src/composables/use-plan-editor-media.ts');
const {workbenchApi,canvasApi,assetApi,modelApi}=await vite.ssrLoadModule('/src/api/modules.ts');
const {canRepairAudioPlan,planBlockingTask}=await vite.ssrLoadModule('/src/utils/generation-guard.ts');
const outline=(changes={})=>({id:20,projectId:8,title:'一封旧信',summary:'相遇、误会、重逢的完整故事',script:'完整原文',scriptSource:'INHERITED',targetDurationSec:30,aspectRatio:'9:16',
  segments:Array.from({length:4},(_,i)=>({title:`段落${i+1}`,content:`剧情${i+1}`,startSec:i*7.5,endSec:(i+1)*7.5})),keepNotes:'保留故事与节奏',changeNotes:'替换人物和咖啡店，商品保持一致',detailTaskId:null,detailedPlanId:null,detailStatus:'IDLE',...changes});
const autoPause=()=>({id:100,taskType:'GENERATE',planVersionId:42,generationStage:'SMART',status:'PARTIAL',canResume:true,candidates:[],
  steps:[{stepType:'SPEECH',status:'FAILED',errorCode:'AUDIO_TIMING_BLOCKED'}],audioTimingRepair:{shotNo:1,windowDurationMs:3100,actualDurationMs:3760,shotDurationMs:3170,startMs:0,endMs:3100,speed:1,suggestedSpeed:1.22,autoAdaptable:true}});
const button=(view,label)=>view.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
const flush=async()=>{await settle();await settle();};
let owner=21000;
function workflow(context,changes={}) {
  const opened=[],notices=[],tasks=[];const ownerId=ref(changes.owner??++owner),projectId=ref(8),messages=ref([]);
  const scope=effectScope();context.after(()=>scope.stop());
  const state=scope.run(()=>useOutlineVideoPreparation({ownerId,projectId,messages,
    model:ref({textModelId:41,reasoningEffort:'high',ready:true}),refresh:async()=>{},openConfirmation:id=>opened.push(id),viewTask:id=>tasks.push(id),notify:text=>notices.push(text)}));
  return {state,scope,ownerId,projectId,messages,opened,notices,tasks};
}

test('总体方案卡只展示故事、段落、时长与替换策略，生成视频只发准备事件',async context=>{
  const events=[];context.mock.method(workbenchApi,'confirm',async()=>assert.fail('卡片不能自动收费生成'));
  const view=await mountComponent(context,OutlineCard,{outline:outline(),onGenerate:value=>events.push(value.id)});
  assert.match(textOf(view.host),/总体方案|完整故事|替换人物和咖啡店/);assert.equal(view.nodes().some(node=>['input','textarea','select'].includes(node.tag)),false);
  assert.equal(view.nodes().filter(node=>node.tag==='li').length,3);await click(button(view,'查看全部 4 个段落'));assert.equal(view.nodes().filter(node=>node.tag==='li').length,4);
  await click(button(view,'生成视频'));assert.deepEqual(events,[20]);assert.equal(workbenchApi.confirm.mock.calls.length,0);
  view.props.value={...view.props.value,outline:outline({detailStatus:'RUNNING',detailTaskId:70})};await settle();
  assert.equal(button(view,'正在准备视频…').props.disabled,true);assert.match(textOf(view.host),/详细分镜与声音安排/);
});

test('后台细化完成后仅打开准确费用确认一次，不调用媒体confirm',async context=>{
  let remote=outline();const posts=[];
  context.mock.method(workbenchApi,'outline',async()=>remote);
  context.mock.method(workbenchApi,'prepareOutlineVideo',async(id,body)=>{posts.push([id,structuredClone(body)]);remote=outline({detailStatus:'RUNNING',detailTaskId:70});return remote;});
  context.mock.method(workbenchApi,'confirm',async()=>assert.fail('准备完成不得跳过费用确认'));
  const app=workflow(context);app.messages.value=[{task:autoPause(),chatTask:null}];await app.state.prepare(outline());assert.equal(posts.length,1);assert.equal(posts[0][1].reasoningEffort,'high');assert.equal(posts[0][1].maxPoints,20);
  assert.equal(app.state.preparingOutlineId.value,20);assert.deepEqual(app.opened,[]);
  remote=outline({detailStatus:'SUCCEEDED',detailTaskId:70,detailedPlanId:77});await app.state.refreshState();await app.state.refreshState();
  assert.deepEqual(app.opened,[77]);assert.equal(workbenchApi.confirm.mock.calls.length,0);
});

test('刷新和返回同账号项目只GET恢复原准备任务，确认已展示后不反复自动打开',async context=>{
  const id=++owner;let remote=outline();let posts=0;
  context.mock.method(workbenchApi,'outline',async()=>remote);
  context.mock.method(workbenchApi,'prepareOutlineVideo',async()=>{posts++;remote=outline({detailStatus:'RUNNING',detailTaskId:71});return remote;});
  const first=workflow(context,{owner:id});await first.state.prepare(outline());first.scope.stop();
  const restored=workflow(context,{owner:id});await flush();assert.equal(posts,1);assert.equal(restored.state.preparingOutlineId.value,20);
  remote=outline({detailStatus:'SUCCEEDED',detailTaskId:71,detailedPlanId:78});await restored.state.refreshState();assert.deepEqual(restored.opened,[78]);restored.scope.stop();
  const again=workflow(context,{owner:id});await flush();assert.equal(posts,1);assert.deepEqual(again.opened,[]);
});

test('提交超时后GET仍IDLE时重试保留原key与参数，明确失败后才新key续写',async context=>{
  let remote=outline(),fail=true;const posts=[];
  context.mock.method(workbenchApi,'outline',async()=>remote);
  context.mock.method(workbenchApi,'prepareOutlineVideo',async(id,body)=>{posts.push(structuredClone(body));if(fail)throw Error('连接中断');remote=outline({detailStatus:'RUNNING',detailTaskId:72});return remote;});
  const app=workflow(context);await app.state.prepare(outline());assert.match(app.state.error.value,/沿用本次请求/);
  await app.state.refreshState();fail=false;await app.state.prepare(outline());assert.deepEqual(posts[1],posts[0]);
  remote=outline({detailStatus:'FAILED',detailTaskId:72});await app.state.refreshState();await app.state.prepare(remote);
  assert.equal(posts.length,3);assert.notEqual(posts[2].clientMessageId,posts[1].clientMessageId);
});

test('切换账号或项目后旧准备响应不打开费用窗、不污染新项目',async context=>{
  let resolve;context.mock.method(workbenchApi,'outline',async()=>new Promise(yes=>{resolve=yes;}));
  context.mock.method(workbenchApi,'prepareOutlineVideo',async()=>assert.fail('旧请求不能向新项目提交'));
  const app=workflow(context);const pending=app.state.prepare(outline());await settle();app.ownerId.value++;app.projectId.value=9;
  resolve(outline({detailStatus:'SUCCEEDED',detailedPlanId:79}));await pending;await flush();
  assert.deepEqual(app.opened,[]);assert.equal(app.state.activeOutlineId.value,null);
});

test('可自动适配的旧配音任务只显示自动适配继续，仍发原resume事件',async context=>{
  const task={id:100,taskType:'GENERATE',planVersionId:42,generationStage:'SMART',status:'PARTIAL',canResume:true,steps:[{stepType:'SPEECH',status:'FAILED',errorCode:'AUDIO_TIMING_BLOCKED'}],candidates:[],
    audioTimingRepair:{shotNo:1,windowDurationMs:3100,actualDurationMs:3760,shotDurationMs:3170,startMs:0,endMs:3100,speed:1,suggestedSpeed:1.22,autoAdaptable:true}};
  const events=[];const view=await mountComponent(context,TaskCard,{task,onResume:()=>events.push('resume'),onAdjustPlan:()=>events.push('manual')});
  assert.equal(canRepairAudioPlan(task),false);assert.equal(button(view,'调整方案'),undefined);await click(button(view,'自动适配并继续'));assert.deepEqual(events,['resume']);
  assert.equal(planBlockingTask([{task,chatTask:null}]),null);
});

test('正常元素画布一键发QUICK_PLAN，超时刷新后仍复用原请求且不打开文字确认',async context=>{
  setActivePinia(createPinia());let fail=true;const posts=[],id=++owner;
  context.mock.method(canvasApi,'get',async()=>({projectId:8,projectTitle:'原项目',source:'CREATION',referenceId:null,analysis:null,revision:'quick-a',elements:[],shots:[]}));
  context.mock.method(workbenchApi,'messages',async()=>[{task:autoPause(),chatTask:null}]);context.mock.method(assetApi,'list',async()=>({list:[],total:0}));context.mock.method(assetApi,'profiles',async()=>[]);
  context.mock.method(modelApi,'preferences',async()=>[{kind:'TEXT',selectedModelId:41,reasoningEffort:'high',options:[{id:41,priceReady:true}]}]);
  context.mock.method(workbenchApi,'send',async(pid,body)=>{posts.push([pid,structuredClone(body)]);if(fail)throw Error('响应未确认');return [];});
  const create=()=>{const scope=effectScope();context.after(()=>scope.stop());return {scope,state:scope.run(()=>useProjectElementCanvas({projectId:ref(8),ownerId:ref(id),token:ref('quick'),refreshKey:ref(0),onGenerated:()=>{}}))};};
  const first=create();await flush();await first.state.prepareGenerate();assert.equal(first.state.generationDialogOpen.value,false);assert.equal(posts[0][1].intent,'QUICK_PLAN');assert.match(posts[0][1].text,/总体文字方案/);
  first.scope.stop();const restored=create();await flush();assert.equal(posts.length,1);fail=false;await restored.state.prepareGenerate();assert.deepEqual(posts[1],posts[0]);
});

test('新DRAFT不被旧自动适配暂停锁住，原方案与RUNNING/UNKNOWN任务仍受保护',async context=>{
  let task=autoPause();context.mock.method(workbenchApi,'messages',async()=>[{task,chatTask:null}]);
  const detail=ref({plan:{id:77,projectId:8},shots:[],shotAssets:{}}),scope=effectScope();context.after(()=>scope.stop());
  const media=scope.run(()=>usePlanEditorMedia(detail,ref(3)));await flush();assert.equal(media.pendingTask.value,null);
  detail.value={...detail.value,plan:{id:42,projectId:8}};await flush();assert.equal(media.pendingTask.value.id,100);
  detail.value={...detail.value,plan:{id:77,projectId:8}};
  for(const status of ['RUNNING','UNKNOWN']) {task={...autoPause(),status};await media.reload();assert.equal(media.pendingTask.value.id,100,status);}
  task={...autoPause(),audioTimingRepair:null,steps:[{stepType:'VIDEO',status:'FAILED',errorCode:'UPSTREAM_UNAVAILABLE'}]};
  await media.reload();assert.equal(media.pendingTask.value.id,100,'其它失败不能走音频暂停例外');
});
