import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { h, ref } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
// VueFlow checks this browser constructor during setup. This fixture exercises events, not pixel geometry.
const previousSvg = Object.getOwnPropertyDescriptor(globalThis, 'SVGElement');
Object.defineProperty(globalThis, 'SVGElement', { configurable: true, value: class SVGElement {} });
after(() => { if (previousSvg) Object.defineProperty(globalThis, 'SVGElement', previousSvg); else delete globalThis.SVGElement; });
const Canvas = (await server.ssrLoadModule('/src/components/canvas/ProjectElementCanvas.vue')).default;
const TaskCard = (await server.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
const { canvasApi, assetApi, modelApi, workbenchApi, referenceApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { canRepairAudioPlan, terminalAudioPause, planBlockingTask, unfinishedTask } = await server.ssrLoadModule('/src/utils/generation-guard.ts');
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const flush = async () => { for (let i=0;i<5;i++) await settle(); };
const deferred = () => { let resolve, reject; const promise = new Promise((yes,no)=>{resolve=yes;reject=no;});return {promise,resolve,reject}; };
const element = (id,type='CHARACTER') => ({ element: { id,type,name:id,description:`原${id}`,shots:[] },action:'KEEP',replacement:null,assets:[],origin:'USER' });
const snapshot = (elements=[element('人物甲'),element('剧情甲','PLOT')],revision='r1') => ({ projectId:8,projectTitle:'原项目',source:'CREATION',projectMode:'SAME_STYLE',
  referenceId:null,referenceTitle:null,analysis:null,report:null,planId:null,planVersionNo:null,shots:[],elements,revision,selectedMaterials:[] });
const audioTask = (changes={}) => ({ id:100,taskType:'GENERATE',planVersionId:6,generationStage:'SMART',status:'PARTIAL',canResume:false,
  candidates:[],progressDone:246,progressTotal:246,errorMessage:'配音超出窗口',resumeUnavailableReason:'调整配音时码或语速后保存新方案',
  steps:[{stepNo:1,stepType:'SPEECH',shotNo:1,status:'FAILED',errorCode:'AUDIO_TIMING_BLOCKED'},
    {stepNo:2,stepType:'VIDEO',shotNo:1,status:'FAILED',errorCode:'DEPENDENCY_FAILED'}],
  audioTimingRepair:{shotNo:1,windowDurationMs:3100,actualDurationMs:3760,shotDurationMs:3170,startMs:0,endMs:3100,speed:1,suggestedSpeed:1.22},...changes });
function findVNode(node, predicate) {
  if (!node) return null;
  if (Array.isArray(node)) { for (const child of node) { const match=findVNode(child,predicate);if(match)return match; }return null; }
  if (predicate(node)) return node;
  return findVNode(node.component?.subTree,predicate) || (Array.isArray(node.children) ? findVNode(node.children,predicate) : null);
}
async function mountCanvas(context, options={}) {
  const before=Object.getOwnPropertyDescriptor(globalThis,'ResizeObserver');
  Object.defineProperty(globalThis,'ResizeObserver',{configurable:true,value:class{ observe(){} unobserve(){} disconnect(){} }});
  context.after(()=>{if(before)Object.defineProperty(globalThis,'ResizeObserver',before);else delete globalThis.ResizeObserver;});
  const pinia=createPinia();setActivePinia(pinia);const session=useSession(pinia);session.profile={id:2,nickname:'画布测试'};
  let current=options.initial??snapshot(), revision=1;const calls=[];
  context.mock.method(canvasApi,'get',async()=>structuredClone(current));
  context.mock.method(canvasApi,'bind',async(pid,id,body)=>{
    calls.push([pid,id,body]); if(options.bind)return options.bind(pid,id,body);
    current={...current,revision:`r${++revision}`,elements:current.elements.map(view=>view.element.id===id?{...view,action:body.action,replacement:null}:view)};
    return structuredClone(current);
  });
  context.mock.method(assetApi,'list',async()=>({list:[],total:0}));context.mock.method(assetApi,'profiles',async()=>[]);
  context.mock.method(assetApi,'remove',async()=>assert.fail('画布移除不能删除素材文件'));
  context.mock.method(referenceApi,'frames',async()=>[]);context.mock.method(workbenchApi,'messages',async()=>options.messages??[]);
  context.mock.method(modelApi,'preferences',async()=>[{kind:'TEXT',selectedModelId:3,options:[{id:3,priceReady:true,displayName:'文字模型'}]}]);
  context.mock.method(workbenchApi,'send',async()=>assert.fail('浏览/移除画布不能启动模型'));
  const router=createRouter({history:createMemoryHistory(),routes:[{path:'/workbench/:projectId',component:{render:()=>null}}]});await router.push('/workbench/8');
  let child;
  const view=await mountComponent(context,{setup(){globalThis.document.querySelector=()=>null;child=ref();return()=>h(Canvas,{ref:child,projectId:8,embedded:true,refreshKey:options.refreshKey??'same'});}}, {},{plugins:[pinia,router]});
  await flush();
  const flow=()=>findVNode(child.value.$.subTree,node=>node.props?.onNodeClick && Array.isArray(node.props?.nodes));
  return { view,session,calls,flow, setCurrent(value){current=value;},async select(id){flow().props.onNodeClick({node:{type:'element',id:`el-${id}`}});await flush();} };
}

test('移除需居中确认，取消不写入，PLOT和人物移除后主图隐藏且全部移除仍可恢复原元素',async context=>{
  const app=await mountCanvas(context);
  await app.select('剧情甲');await click(button(app.view,'从画布移除'));
  assert.equal(app.calls.length,0);assert.ok(app.view.nodes().find(node=>node.props.role==='dialog'&&node.props['aria-label']==='从当前画布移除元素'));
  assert.match(textOf(app.view.body),/之后的新方案不再使用此剧情元素/);
  await click(button(app.view,'取消'));assert.equal(app.calls.length,0);
  for(const id of ['剧情甲','人物甲']) {
    await app.select(id);await click(button(app.view,'从画布移除'));await click(button(app.view,'确认移除'));await flush();
    assert.equal(app.flow().props.nodes.some(node=>node.id===`el-${id}`),false);
  }
  assert.deepEqual(app.calls.map(call=>[call[0],call[1],call[2].action]),[[8,'剧情甲','REMOVE'],[8,'人物甲','REMOVE']]);
  assert.equal(app.calls[0][2].expectedRevision,'r1');assert.ok(button(app.view,'已移除 2 项'));
  assert.match(textOf(app.view.host),/当前元素已全部移除/);
  await click(button(app.view,'已移除 2 项'));assert.match(textOf(app.view.host),/之前的替换内容需重新选择/);
  await click(button(app.view,'恢复原元素'));await flush();
  assert.equal(app.calls.at(-1)[2].action,'KEEP');assert.equal(app.flow().props.nodes.filter(node=>node.type==='element').length,1);
  assert.ok(button(app.view,'已移除 1 项'));assert.equal(assetApi.remove.mock.calls.length,0);assert.equal(workbenchApi.send.mock.calls.length,0);
});

test('移除失败保留节点与确认信息，账号切换后的旧响应不能移除新账号节点',async context=>{
  let fail=true;const pending=deferred();
  const app=await mountCanvas(context,{bind:async()=>{if(fail)throw Error('画布保存失败');return pending.promise;}});
  await app.select('人物甲');await click(button(app.view,'从画布移除'));await click(button(app.view,'确认移除'));await flush();
  assert.match(textOf(app.view.body),/画布保存失败/);assert.equal(app.flow().props.nodes.some(node=>node.id==='el-人物甲'),true);
  fail=false;void click(button(app.view,'确认移除'));await flush();
  app.setCurrent(snapshot([element('新账号人物')],'new'));app.session.profile={id:3,nickname:'新账号'};await flush();
  pending.resolve(snapshot([],'old'));await flush();
  assert.equal(app.flow().props.nodes.some(node=>node.id==='el-新账号人物'),true);
  assert.equal(app.view.nodes().some(node=>node.props.role==='dialog'&&node.props['aria-label']==='从当前画布移除元素'),false);
});

test('配音修复例外严格匹配后端：仅失败/部分完成且所有步骤已终态，UNKNOWN不可因找回标记跳过',()=>{
  const original=audioTask();assert.equal(canRepairAudioPlan(original),true);
  assert.equal(unfinishedTask([{task:original,chatTask:null}]).id,100);assert.equal(planBlockingTask([{task:original,chatTask:null}]),null);
  const auto=audioTask({canResume:true,audioTimingRepair:{...original.audioTimingRepair,autoAdaptable:true}});
  assert.equal(terminalAudioPause(auto),true);assert.equal(canRepairAudioPlan(auto),false);
  assert.equal(planBlockingTask([{task:auto,chatTask:null}]),null,'自动适配的旧配音暂停不阻塞新方案');
  assert.equal(unfinishedTask([{task:auto,chatTask:null}]).id,100,'原媒体任务仍保留原恢复状态');
  for(const status of ['CANCELLED','RUNNING','QUEUED','UNKNOWN','CANCEL_REQUESTED'])assert.equal(canRepairAudioPlan(audioTask({status})),false,status);
  for(const status of ['RUNNING','QUEUED','UNKNOWN','CANCEL_REQUESTED'])assert.equal(planBlockingTask([{task:{...auto,status},chatTask:null}]).id,100,status);
  assert.equal(canRepairAudioPlan(audioTask({steps:[]})),false);
  for(const status of ['RUNNING','QUEUED','UNKNOWN','CANCEL_REQUESTED','PENDING']) {
    const task=audioTask({steps:[...original.steps,{stepNo:3,stepType:'VIDEO',status,resultRecovered:true}]});
    assert.equal(canRepairAudioPlan(task),false,status);assert.equal(planBlockingTask([{task,chatTask:null}]).id,100);
  }
  const other={...original,id:101,audioTimingRepair:null,steps:[{stepType:'IMAGE',status:'FAILED',errorCode:'UPSTREAM_UNAVAILABLE'}]};
  assert.equal(planBlockingTask([{task:original,chatTask:null},{task:other,chatTask:null}]).id,101);
});

test('配音窗口失败显示精确时长和估算语速，旧canResume=true也只引导调整新方案',async context=>{
  const events=[];
  const view=await mountComponent(context,TaskCard,{task:audioTask({canResume:true}),onAdjustPlan:()=>events.push('adjust'),onResume:()=>events.push('resume')});
  assert.match(textOf(view.host),/实际配音 3.76 秒/);assert.match(textOf(view.host),/窗口 0–3.1 秒（3.1 秒）/);
  assert.match(textOf(view.host),/镜头时长 3.17 秒/);assert.match(textOf(view.host),/建议语速约 1.22 倍/);
  assert.match(textOf(view.host),/实际生成后仍需重新校验/);assert.match(textOf(view.host),/同时调整镜头时长和配音结束时码/);
  assert.equal(button(view,'继续生成'),undefined);await click(button(view,'调整方案'));assert.deepEqual(events,['adjust']);
});
