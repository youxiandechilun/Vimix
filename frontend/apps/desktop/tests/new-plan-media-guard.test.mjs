import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {effectScope,h,ref} from 'vue';
import {componentServer,mountComponent,click,textOf,settle} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});after(()=>server.close());
const {mediaBlockingTask,unfinishedTask}=await server.ssrLoadModule('/src/utils/generation-guard.ts');
const {usePlanEditorMedia}=await server.ssrLoadModule('/src/composables/use-plan-editor-media.ts');
const MessageList=(await server.ssrLoadModule('/src/components/workbench/MessageList.vue')).default;
const Confirm=(await server.ssrLoadModule('/src/components/workbench/ConfirmGenerateDialog.vue')).default;
const TaskCard=(await server.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
const {workbenchApi,modelApi}=await server.ssrLoadModule('/src/api/modules.ts');
const flush=async()=>{for(let i=0;i<5;i++)await settle();};
const button=(view,label)=>view.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
const stopped=(extra={})=>({id:127,taskType:'GENERATE',generationStage:'SMART',planVersionId:56,status:'PARTIAL',canAutoRepair:true,canResume:true,
  errorCode:'VIDEO_QUALITY_BLOCKED',steps:[{stepNo:1,stepType:'IMAGE',status:'SUCCEEDED'},{stepNo:2,stepType:'VIDEO',status:'FAILED',errorCode:'VIDEO_QUALITY_BLOCKED'}],candidates:[],qualityReviews:[],isDev:false,...extra});
const message=(id,extra={})=>({id,role:'AGENT',kind:'TASK',content:'原任务',status:'DONE',createdAt:'2026-10-29T00:00:00Z',task:null,chatTask:null,plan:null,...extra});
const summary={id:57,projectId:39,versionNo:2,title:'当前用户另行确认的新方案',status:'DRAFT',shotCount:3,totalDurationMs:11600,outputKind:'VIDEO',aspectRatio:'9:16',isDev:false};
const detail={plan:summary,shots:[6000,2030,3570].map((durationMs,i)=>({id:701+i,planVersionId:57,shotNo:i+1,durationMs,visual:'按已确认素材执行动作',copyText:'',prompt:'保持人物与场景',generationMethod:'IMAGE_TO_VIDEO',needsUpdate:false})),shotAssets:{},firstFrameAssets:{}};
function browser(context){
  const before=Object.getOwnPropertyDescriptor(globalThis,'localStorage');Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>key==='vimix.token'?'independent-plan-user':null}});
  context.after(()=>before?Object.defineProperty(globalThis,'localStorage',before):delete globalThis.localStorage);
  const observer=Object.getOwnPropertyDescriptor(globalThis,'ResizeObserver');Object.defineProperty(globalThis,'ResizeObserver',{configurable:true,value:class{
    constructor(){globalThis.HTMLElement.prototype.scrollTo=()=>{};globalThis.HTMLElement.prototype.scrollIntoView=()=>{};}observe(){}disconnect(){}
  }});context.after(()=>observer?Object.defineProperty(globalThis,'ResizeObserver',observer):delete globalThis.ResizeObserver);
}

test('新目标方案仅忽略有服务端证明的旧终态暂停，默认unfinished和原方案仍受保护',()=>{
  const old=stopped(),messages=[message(1,{task:old})];
  assert.equal(unfinishedTask(messages),old);assert.equal(mediaBlockingTask(messages,57),null);assert.equal(mediaBlockingTask(messages,56),old);
  for(const target of [0,-1,NaN,undefined])assert.equal(mediaBlockingTask(messages,target),old);
  for(const changed of [stopped({canAutoRepair:false}),stopped({canAutoRepair:undefined}),stopped({planVersionId:null}),stopped({steps:[]}),stopped({recoveryInProgress:true}),
    ...['QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN'].map(status=>stopped({status})),
    stopped({steps:[{status:'UNKNOWN',errorCode:'VIDEO_QUALITY_BLOCKED'}]}),stopped({steps:[{status:'RUNNING'}]}),
    stopped({errorCode:'UPSTREAM_UNAVAILABLE',steps:[{status:'FAILED',errorCode:'UPSTREAM_UNAVAILABLE'}]})]){
    assert.equal(mediaBlockingTask([message(1,{task:changed})],57),changed,JSON.stringify(changed));
  }
});

test('扫描全部任务与最新重复投影，不能忽略另一活动任务或同目标方案的失败',()=>{
  const old=stopped(),active={id:129,taskType:'CHAT',status:'UNKNOWN',steps:[],candidates:[]};
  assert.equal(mediaBlockingTask([message(1,{task:old}),message(2,{chatTask:active})],57),active);
  const same=stopped({id:131,planVersionId:57});assert.equal(mediaBlockingTask([message(1,{task:old}),message(2,{task:same})],57),same);
  assert.equal(mediaBlockingTask([message(1,{task:stopped({status:'RUNNING'})}),message(2,{task:old})],57),null);
  const latest=stopped({status:'UNKNOWN'});assert.equal(mediaBlockingTask([message(1,{task:old}),message(2,{task:latest})],57),latest);
  assert.equal(unfinishedTask([message(1,{task:old})],true),old);
});

test('失败返工子任务的只读终态证明允许独立新方案，原方案和缺证明子任务继续受保护',()=>{
  const parent=stopped({id:132,planVersionId:57}),child=stopped({id:135,planVersionId:58});
  const messages=[message(1,{task:parent}),message(2,{task:child})];
  assert.equal(unfinishedTask(messages),child);assert.equal(mediaBlockingTask(messages,59),null);assert.equal(mediaBlockingTask(messages,58),child);
  const unproved={...child,canAutoRepair:false};assert.equal(mediaBlockingTask([message(1,{task:parent}),message(2,{task:unproved})],59),unproved);
});

test('返工子任务只链接原根任务，不展示或提交新的子任务返工授权',async context=>{
  browser(context);const viewed=[],posts=[];
  context.mock.method(workbenchApi,'automaticRepair',async id=>{assert.equal(id,135);return{sourceTaskId:135,state:'NEEDS_CONFIRMATION',canStart:false,planTaskId:null,correctedPlanId:null,generationTaskId:132,composeTaskId:null,maxMicro:'10600000',spentMicro:'3300000',errorMessage:'本任务属于原自动返工链 132，请在原任务查看统一进度，不能另开费用上限'};});
  context.mock.method(workbenchApi,'startAutomaticRepair',async(...args)=>posts.push(args));
  const view=await mountComponent(context,TaskCard,{task:stopped({id:135,planVersionId:58}),onViewTask:id=>viewed.push(id)});await flush();
  assert.equal(button(view,'AI修复并继续'),undefined);assert.equal(button(view,'继续生成'),undefined);assert.match(textOf(view.host),/原自动返工链 132/);
  await click(button(view,'查看修复任务'));assert.deepEqual(viewed,[132]);assert.deepEqual(posts,[]);
});

test('PlanEditorMedia按当前plan保护原镜头，切到独立新版本才解除旧质检暂停',async context=>{
  browser(context);let task=stopped();context.mock.method(workbenchApi,'messages',async()=>[message(1,{task})]);
  const current=ref({...detail,shotAssets:{}}),scope=effectScope();context.after(()=>scope.stop());
  const media=scope.run(()=>usePlanEditorMedia(current,ref(1)));await flush();assert.equal(media.pendingTask.value,null);
  current.value={...detail,plan:{...summary,id:56}};await flush();assert.equal(media.pendingTask.value.id,127);
  current.value=detail;await flush();assert.equal(media.pendingTask.value,null);
  for(const change of [{canAutoRepair:false},{status:'UNKNOWN'},{status:'RUNNING'},{steps:[]}]){task=stopped(change);await media.reload();assert.equal(media.pendingTask.value.id,127);}
});

test('实际MessageList新方案按钮经正常报价确认独立生成，不重发旧任务或旧返工额度',async context=>{
  browser(context);const old=stopped(),snapshot=structuredClone(old),posts=[],quotes=[];
  const failedPlanning={id:129,taskType:'CHAT',status:'FAILED',planVersionId:null,errorCode:'PLAN_NOT_SAVED',steps:[],candidates:[],billingIntegrity:'MISSING'};
  const messages=[message(1,{task:old}),message(2,{kind:'TEXT',status:'FAILED',content:'原规划中断，计量仍单独核实',chatTask:failedPlanning}),message(3,{kind:'PLAN',plan:summary,content:'新方案已保存'})];
  const review={modelId:9,priceVersionId:4,unitBudgetMicro:'2000000',units:3,maxMicro:'6000000',reasoningEffort:'high',fingerprint:'new-current-quote',isDev:false};
  context.mock.method(workbenchApi,'plan',async id=>{assert.equal(id,57);return detail;});
  context.mock.method(modelApi,'preferences',async()=>[]);
  context.mock.method(workbenchApi,'quote',async(id,stage)=>{quotes.push([id,stage]);return{planVersionId:id,stage,totalMicro:'10600000',availableMicro:'20000000',shortfallMicro:'0',blockers:[],review,
    lines:[{kind:'IMAGE',modelId:10,modelName:'图片',priceVersionId:5,unitPriceMicro:'200000',units:2,subtotalMicro:'400000'},{kind:'VIDEO',modelId:11,modelName:'视频',priceVersionId:6,unitPriceMicro:'1400000',units:3,subtotalMicro:'4200000'}],
    units:detail.shots.map((shot,i)=>({stepNo:i+1,stepType:'VIDEO',shotId:shot.id,shotNo:shot.shotNo,durationMs:shot.durationMs,prompt:shot.prompt,referenceAssetIds:[],inputCandidateId:null}))};});
  context.mock.method(workbenchApi,'confirm',async(...args)=>{posts.push(args);return{id:140};});
  context.mock.method(workbenchApi,'generationResume',async()=>assert.fail('新方案不能续费旧task'));
  context.mock.method(workbenchApi,'generationResumeQuote',async()=>assert.fail('必须读取新plan报价'));
  context.mock.method(workbenchApi,'startAutomaticRepair',async()=>assert.fail('不能重新激活旧cap'));
  context.mock.method(workbenchApi,'automaticRepair',async()=>({sourceTaskId:127,state:'NEEDS_CONFIRMATION',canStart:false,planTaskId:129,correctedPlanId:null,generationTaskId:null,composeTaskId:null,maxMicro:'20800000',spentMicro:'1632386',errorMessage:'原请求计量仍待核实'}));
  const selected=ref(null);const Root={setup:()=>()=>[h(MessageList,{messages,userName:'用户',userAvatar:null,latestPlanId:57,focusMessageId:null,onConfirmPlan:id=>{selected.value=id;}}),h(Confirm,{open:selected.value!==null,planId:selected.value,stage:'SMART',onConfirmed:()=>{selected.value=null;}})]};
  const view=await mountComponent(context,Root,{});await flush();assert.ok(button(view,'生成完整视频'));assert.equal(posts.length,0);assert.deepEqual(quotes,[]);
  await click(button(view,'生成完整视频'));await flush();assert.deepEqual(quotes,[[57,'SMART']]);assert.equal(posts.length,0);
  assert.match(textOf(view.body),/确认并生成完整视频/);const submit=button(view,'确认费用并自动成片');assert.ok(submit,textOf(view.body));await click(submit);await flush();
  assert.equal(posts.length,1);assert.equal(posts[0][0],57);assert.equal(posts[0][2],'10600000');assert.equal(posts[0][3],'SMART');assert.equal(posts[0][5].expectedReview.fingerprint,'new-current-quote');assert.deepEqual(old,snapshot);assert.equal(failedPlanning.billingIntegrity,'MISSING');
});
