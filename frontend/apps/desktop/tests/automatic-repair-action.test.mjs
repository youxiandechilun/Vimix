import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf,settle} from './helpers/component-host.mjs';
const server=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});after(()=>server.close());
const Action=(await server.ssrLoadModule('/src/components/workbench/AutomaticRepairAction.vue')).default;
const TaskCard=(await server.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
const {workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
const {ApiError}=await server.ssrLoadModule('/src/api/http.ts');
const {terminalQualityPause,planBlockingTask,unfinishedTask}=await server.ssrLoadModule('/src/utils/generation-guard.ts');
const button=(view,label)=>view.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
const flush=async()=>{for(let i=0;i<8;i++)await settle();};
const wait=async predicate=>{const end=Date.now()+1500;while(!predicate()&&Date.now()<end){await flush();await new Promise(resolve=>setTimeout(resolve,5));}assert.ok(predicate());};
const deferred=()=>{let resolve;return{promise:new Promise(yes=>resolve=yes),resolve};};
const task=(extra={})=>({id:127,taskType:'GENERATE',generationStage:'SMART',planVersionId:57,status:'PARTIAL',canAutoRepair:true,canResume:true,
  errorCode:'VIDEO_QUALITY_BLOCKED',steps:[{stepNo:1,stepType:'IMAGE',status:'SUCCEEDED'},{stepNo:2,stepType:'VIDEO',status:'FAILED',errorCode:'VIDEO_QUALITY_BLOCKED'}],candidates:[],qualityReviews:[],isDev:false,...extra});
const status=(extra={})=>({sourceTaskId:127,state:'READY',canStart:true,planTaskId:null,correctedPlanId:null,generationTaskId:null,composeTaskId:null,maxMicro:'20000000',spentMicro:'5000000',errorMessage:null,...extra});
async function setup(context,overrides={}){
  const prior=Object.getOwnPropertyDescriptor(globalThis,'localStorage'),storage=new Map([['vimix.token','repair-user']]);
  Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>storage.get(key)??null}});context.after(()=>prior?Object.defineProperty(globalThis,'localStorage',prior):delete globalThis.localStorage);
  const calls={get:[],start:[],view:[],changed:0};
  context.mock.method(workbenchApi,'automaticRepair',async id=>{calls.get.push(id);return overrides.get?overrides.get(id,calls):status({sourceTaskId:id});});
  context.mock.method(workbenchApi,'startAutomaticRepair',async(id,maximum)=>{calls.start.push([id,maximum]);return overrides.start?overrides.start(id,maximum,calls):status({state:'PLANNING',canStart:false,planTaskId:130});});
  const view=await mountComponent(context,overrides.card?TaskCard:Action,{task:overrides.task??task(),pollIntervalMs:overrides.pollIntervalMs??60000,
    onViewTask:id=>calls.view.push(id),onChanged:()=>calls.changed++,onRepairChanged:()=>calls.changed++});await flush();return{...view,calls,storage};
}
test('质检暂停只在服务端证明完整终态后放行文字方案，媒体入口始终保留原任务阻挡',()=>{
  const original=task();assert.equal(terminalQualityPause(original),true);assert.equal(planBlockingTask([{task:original}]),null);assert.equal(unfinishedTask([{task:original}]),original);
  for(const changed of [task({canAutoRepair:false}),task({canAutoRepair:undefined}),task({status:'UNKNOWN'}),task({status:'RUNNING'}),task({recoveryInProgress:true}),task({continuationTaskId:140}),task({steps:[]}),task({steps:[{status:'RUNNING',errorCode:'VIDEO_QUALITY_BLOCKED'}]})]){
    assert.equal(terminalQualityPause(changed),false);if(!changed.continuationTaskId)assert.equal(planBlockingTask([{task:changed}]),changed);
  }
  const child=task({id:131,taskType:'CHAT',generationStage:null,status:'RUNNING',canAutoRepair:false});assert.equal(planBlockingTask([{task:original},{chatTask:child}]),child);
});
test('真实任务卡点击AI修复沿用服务端原上限，不开任务弹窗或自动跳转',async context=>{
  const view=await setup(context,{card:true});assert.equal(button(view,'继续生成'),undefined);assert.ok(button(view,'AI修复并继续'));
  await click(button(view,'AI修复并继续'));await flush();
  assert.deepEqual(view.calls.start,[[127,'20000000']]);assert.match(textOf(view.host),/AI正在修复方案/);assert.equal(view.calls.changed,1);
  assert.deepEqual(view.calls.view,[]);assert.equal(view.nodes().some(node=>node.props.role==='dialog'),false);
  await click(button(view,'查看修复任务'));assert.deepEqual(view.calls.view,[130]);
});
test('已经有活动修复的任务只显示原进度，不另起一轮授权',async context=>{
  const view=await setup(context,{get:()=>status({state:'GENERATING',canStart:false,planTaskId:130,generationTaskId:131})});
  assert.equal(button(view,'AI修复并继续'),undefined);assert.match(textOf(view.host),/按修复方案继续生成/);assert.equal(view.calls.start.length,0);
});
test('重复点击和提交回包未知后只核实原修复状态，不再次POST',async context=>{
  let accepted=false;const reply=deferred();
  const view=await setup(context,{pollIntervalMs:5,get:()=>accepted?status({state:'PLANNING',canStart:false,planTaskId:130}):status(),start:async()=>{accepted=true;await reply.promise;throw Error('response lost');}});
  await click(button(view,'AI修复并继续'));await click(button(view,'AI修复并继续'));assert.equal(view.calls.start.length,1);reply.resolve();
  await wait(()=>textOf(view.host).includes('AI正在修复方案'));assert.equal(view.calls.start.length,1);assert.deepEqual(view.calls.view,[]);
});
test('需要另确认额度或明确失败只展示服务端原因，不自动扩大cap重试',async context=>{
  for(const phase of ['FAILED','NEEDS_CONFIRMATION']){
    const view=await setup(context,{get:()=>status({state:phase,canStart:false,errorMessage:'原额度内无法覆盖完整片段，结果已保留'})});
    assert.match(textOf(view.host),/原额度内无法覆盖完整片段/);assert.equal(button(view,'AI修复并继续'),undefined);assert.equal(view.calls.start.length,0);
    if(phase==='NEEDS_CONFIRMATION')assert.match(textOf(view.host),/自动修复已暂停，需要重新确认/);
  }
});
test('上限或任务不匹配的响应不能被用作费用授权',async context=>{
  const view=await setup(context,{get:()=>status({sourceTaskId:999,maxMicro:'-1'})});await click(button(view,'AI修复并继续'));await flush();
  assert.equal(view.calls.start.length,0);assert.match(textOf(view.host),/修复状态与当前任务不一致/);
  assert.doesNotMatch(textOf(view.host),/正在核实原修复请求/);
});
test('切换任务后的迟到状态不能覆盖新任务或触发提交',async context=>{
  const old=deferred();const view=await setup(context,{get:id=>id===127?old.promise:status({sourceTaskId:id,state:'NOT_NEEDED',canStart:false})});
  view.props.value={...view.props.value,task:task({id:128})};await flush();old.resolve(status({state:'GENERATING',canStart:false,generationTaskId:131}));await flush();
  assert.match(textOf(view.host),/原任务无需修复/);assert.doesNotMatch(textOf(view.host),/按修复方案继续生成/);assert.equal(view.calls.start.length,0);
});
test('明确设定冲突不被当作未知提交反复轮询或重新授权',async context=>{
  const view=await setup(context,{pollIntervalMs:5,start:()=>{throw new ApiError('VERSION_CONFLICT','设定已变化，请先核对当前方案',409,null,'');}});
  await click(button(view,'AI修复并继续'));await flush();await new Promise(resolve=>setTimeout(resolve,25));
  assert.equal(view.calls.start.length,1);assert.equal(view.calls.get.length,2);assert.match(textOf(view.host),/设定已变化/);
});
test('没有服务端修复证明的旧质检失败不擅自提供AI授权按钮或读取修复状态',async context=>{
  const view=await setup(context,{card:true,task:task({canAutoRepair:undefined,canResume:false})});assert.equal(button(view,'AI修复并继续'),undefined);assert.equal(view.calls.get.length,0);
});

test('服务端允许的暂停修复沿用同一根和原总cap，保留已花费用及真实原因',async context=>{
  const paused=Object.freeze(status({sourceTaskId:132,state:'NEEDS_CONFIRMATION',canStart:true,maxMicro:'10600000',spentMicro:'1636000',
    errorMessage:'原总额度保留，按剩余额度调整验收授权上限后可继续'}));
  const resumed=Object.freeze({...paused,state:'PLANNING',canStart:false,planTaskId:134,errorMessage:null});
  const view=await setup(context,{card:true,task:task({id:132}),get:()=>paused,start:()=>resumed});
  assert.match(textOf(view.host),/自动修复已暂停，需要重新确认/);
  assert.match(textOf(view.host),/按剩余额度调整验收授权上限后可继续/);
  assert.ok(button(view,'AI修复并继续'));assert.equal(view.calls.start.length,0,'pause is never retried automatically');
  await click(button(view,'AI修复并继续'));await flush();
  assert.deepEqual(view.calls.start,[[132,'10600000']],'echo original total, not remaining 8964000 or an increased budget');
  assert.equal(paused.spentMicro,'1636000');assert.equal(resumed.spentMicro,'1636000');
  assert.equal(paused.maxMicro,'10600000');assert.equal(resumed.maxMicro,'10600000');
  assert.match(textOf(view.host),/AI正在修复方案/);assert.deepEqual(view.calls.view,[]);
  assert.equal(view.nodes().some(node=>node.props.role==='dialog'),false);
});

test('暂停入口必须重新GET确认canStart，UNKNOWN旧链和失败状态不能借按钮解锁',async context=>{
  const view=await setup(context,{get:(_id,calls)=>status({state:'NEEDS_CONFIRMATION',canStart:calls.get.length===1,
    errorMessage:calls.get.length===1?'修复条件已满足':'原文字任务结果及费用UNKNOWN，不能继续'})});
  assert.ok(button(view,'AI修复并继续'));
  await click(button(view,'AI修复并继续'));await flush();
  assert.equal(view.calls.start.length,0);assert.equal(button(view,'AI修复并继续'),undefined);
  assert.match(textOf(view.host),/原文字任务结果及费用UNKNOWN/);
  const failed=await setup(context,{get:()=>status({state:'FAILED',canStart:true,errorMessage:'原请求明确失败'})});
  assert.equal(button(failed,'AI修复并继续'),undefined);assert.equal(failed.calls.start.length,0);
});

test('暂停修复的重复点击与回包未知仍只GET核实原根，不自动再次POST',async context=>{
  let submitted=false;const reply=deferred();
  const view=await setup(context,{task:task({id:132}),pollIntervalMs:5,
    get:()=>status({sourceTaskId:132,maxMicro:'10600000',spentMicro:'1636000',state:submitted?'PLANNING':'NEEDS_CONFIRMATION',
      canStart:!submitted,planTaskId:submitted?134:null,errorMessage:submitted?null:'在原总cap内恢复'}),
    start:async()=>{submitted=true;await reply.promise;throw Error('response lost');}});
  await click(button(view,'AI修复并继续'));await click(button(view,'AI修复并继续'));
  assert.deepEqual(view.calls.start,[[132,'10600000']]);reply.resolve();
  await wait(()=>textOf(view.host).includes('AI正在修复方案'));
  assert.deepEqual(view.calls.start,[[132,'10600000']]);assert.equal(button(view,'AI修复并继续'),undefined);
});
