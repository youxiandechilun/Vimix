import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { ref, markRaw } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});
after(()=>server.close());
const Progress=(await server.ssrLoadModule("/src/components/studio/StudioTaskProgress.vue")).default;
const {studioTaskSubject,studioTaskStatus}=await server.ssrLoadModule("/src/creation/studio-task-display.ts");
const button=(host,label)=>host.nodes().find(n=>n.tag==="button"&&textOf(n).trim()===label);
function aiFixture(){
 const calls={apply:0,reveal:0,discard:0,edited:""};
 const ai={operation:ref("ORIGINAL_ASSET_DESCRIPTION"),descriptionTarget:ref(null),activeJob:ref(null),loading:ref(false),starting:ref(false),preparingResult:ref(false),
  descriptionPreviewAvailable:ref(false),descriptionPreview:ref(""),sourceMatches:ref(true),
  appliedTaskIds:ref(new Set()),canApply:ref(true),applying:ref(false),error:ref(""),resultError:ref(""),
  reveal:()=>calls.reveal++,applyResult:()=>calls.apply++,discardDescriptionPreview:()=>calls.discard++,
  setDescriptionPreview:value=>{calls.edited=value;ai.descriptionPreview.value=value;}};
 return {ai:markRaw(ai),calls};
}
test("文字模型真实重连阶段无需展开即可显示，终态不会继续显示旧重试",async context=>{
 const {ai}=aiFixture();ai.activeJob.value={taskId:149,operation:"ORIGINAL_STORYBOARD",status:"RUNNING",sourceScript:"剧本",createdAt:"2026-10-30T05:31:20Z",updatedAt:"2026-10-30T05:31:20Z",progressText:"模型连接暂时中断，正在自动重连（第 1/3 次）"};
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:""});
 assert.match(textOf(host.host),/模型连接暂时中断，正在自动重连（第 1\/3 次）/);
 await click(button(host,"查看明细"));assert.match(textOf(host.host),/模型连接暂时中断/);
 ai.activeJob.value={...ai.activeJob.value,status:"FAILED",errorCode:"STUDIO_MODEL_TIMEOUT",errorMessage:"模型响应超时，本轮未保存新的创作结果"};await settle();
 assert.doesNotMatch(textOf(host.host),/正在自动重连|模型响应超时/);await click(button(host,"查看中断原因"));assert.match(textOf(host.host),/模型响应超时/);
});
test("制作进度逐项显示三类对象及排队处理中完成状态，详情由用户展开",async context=>{
 const {ai,calls}=aiFixture();
 const activity=[{id:"a",kind:"character",name:"苏宁",description:"灰色外套",state:"DONE"},
  {id:"s",kind:"scene",name:"实验室",description:"冷光实验台",state:"RUNNING"},
  {id:"p",kind:"prop",name:"样本盒",description:"密封盒",state:"QUEUED"}];
 const host=await mountComponent(context,Progress,{ai,activity,pipelineRunning:true,pipelineStatus:"1 / 3 · 正在生成设定",flowStatus:""});
 assert.equal(host.nodes().some(n=>n.props["aria-label"]==="设定图制作明细"),false);
 await click(button(host,"查看明细"));
 const text=textOf(host.host);
 for(const value of ["角色 · 苏宁","场景 · 实验室","物品 · 样本盒","已回填并固定","已提交，处理中","等待制作"])assert.ok(text.includes(value),value);
 await click(button(host,"任务设置与历史"));assert.equal(calls.reveal,1);
});

test("失败明细显示具体原因，核实仅说明结果未确认，已完成项不附旧错误",async context=>{
 const{ai}=aiFixture();
 const activity=[{id:'done',kind:'character',name:'小满',description:'已生成的人物',state:'DONE'},
  {id:'failed',kind:'scene',name:'舞台',description:'舞台设定',state:'FAILED',detail:'上游没有可用生成账号，有限重试后仍未受理'},
  {id:'waiting',kind:'prop',name:'工作证',description:'工作证设定',state:'VERIFYING',detail:'上游处理结果尚未确认，正在核实原请求'}];
 const host=await mountComponent(context,Progress,{ai,activity,pipelineRunning:false,pipelinePending:true,pipelineStatus:'1 / 3',flowStatus:''});
 await click(button(host,'查看明细'));
 assert.match(textOf(host.host),/上游没有可用生成账号，有限重试后仍未受理/);
 assert.match(textOf(host.host),/上游处理结果尚未确认/);
 assert.doesNotMatch(textOf(host.nodes().find(node=>node.props['data-state']==='DONE')),/上游|未受理|未确认/);
});
test("优化描述结果在页面内显示精确目标并可编辑应用，来源变化后只读",async context=>{
 const {ai,calls}=aiFixture();
 ai.activeJob.value={taskId:78,operation:"ORIGINAL_ASSET_DESCRIPTION",status:"SUCCEEDED",
  targetAsset:{id:"chen",kind:"character",name:"陈默",description:"原描述"},sourceScript:"原剧本",createdAt:"2026-10-28T05:18:31Z",updatedAt:"2026-10-28T05:19:02Z"};
 ai.descriptionPreviewAvailable.value=true;ai.descriptionPreview.value="陈默的新描述";
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:""});
 assert.match(textOf(host.host),/角色 · 陈默/);
 const input=host.nodes().find(n=>n.props["aria-label"]==="优化描述结果");
 input.props.onInput({target:{value:"用户调整后的描述"}});await settle();assert.equal(calls.edited,"用户调整后的描述");
 await click(button(host,"应用描述"));assert.equal(calls.apply,1);
 ai.sourceMatches.value=false;await settle();assert.equal(host.nodes().find(n=>n.props["aria-label"]==="优化描述结果").props.readonly,true);
 assert.equal(studioTaskStatus(ai.activeJob.value,true),"已完成并应用");
 assert.equal(studioTaskSubject(ai.activeJob.value),"角色 · 陈默");
});

test("没有文字模型而尚未提交时保留任务设置入口，不出现完成假状态或自动弹窗",async context=>{
 const {ai,calls}=aiFixture();ai.descriptionTarget.value={id:"a",name:"苏宁",kind:"character",description:"原描述"};
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:"等待选择文字模型"});
 assert.match(textOf(host.host),/等待选择文字模型/);assert.ok(button(host,"任务设置与历史"));
 await click(button(host,"任务设置与历史"));assert.equal(calls.reveal,1);
});

test("旧文字结果与当前本地分镜冲突时归属原任务详情，不冒充当前设定或视频失败",async context=>{
 const {ai}=aiFixture();ai.activeJob.value={taskId:105,operation:"STORYBOARD",status:"SUCCEEDED",sourceScript:"原剧本",createdAt:"2026-10-29T07:12:00Z",updatedAt:"2026-10-29T07:12:57Z"};
 ai.resultError.value="分镜生成期间剧本、设定、模板或镜头已变化，原结果已保留";ai.resultSourceChanged=ref(true);ai.canApply.value=false;
 const activity=Array.from({length:5},(_,id)=>({id:String(id),kind:"character",name:"设定"+id,description:"已经完成",state:"DONE"}));
 const host=await mountComponent(context,Progress,{ai,activity,pipelineRunning:false,pipelineStatus:"5 / 5 · 设定已完成",flowStatus:""});
 assert.doesNotMatch(textOf(host.host),/5 \/ 5.*设定已完成/);assert.match(textOf(host.host),/较早的文字任务结果待核对/);
 assert.doesNotMatch(textOf(host.host),/分镜生成期间/);assert.equal(host.nodes().some(node=>node.props.role==="alert"),false);
 await click(button(host,"较早的文字任务结果待核对"));
 assert.doesNotMatch(textOf(host.host),/#105/);assert.match(textOf(host.host),/分镜生成期间/);assert.equal(ai.canApply.value,false);
});

test("真实文字任务失败保留唯一可操作摘要，原因仅主动展开且不冒称历史成功",async context=>{
 const {ai}=aiFixture();ai.activeJob.value={taskId:106,operation:"STORYBOARD",status:"FAILED",sourceScript:"原剧本",createdAt:"2026-10-29T07:12:00Z",updatedAt:"2026-10-29T07:12:57Z"};
 ai.error.value="模型服务暂时不可用";ai.resultSourceChanged=ref(false);
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:""});
 assert.match(textOf(host.host),/编排分镜未完成/);assert.doesNotMatch(textOf(host.host),/模型服务暂时不可用|较早的文字任务/);
 await click(button(host,"查看原因"));assert.match(textOf(host.host),/模型服务暂时不可用/);
 assert.equal(host.nodes().some(node=>node.props.role==="alert"),true);
});

test("失败与已取消的分镜可显式重试，不自动提交，其他任务和未确认状态不显示重试",async context=>{
 const {ai,calls}=aiFixture();let retries=0;
 ai.locked=ref(false);ai.receiptBlocked=ref(false);ai.uncertain=ref(false);
 ai.activeJob.value={taskId:149,operation:"STORYBOARD",status:"FAILED",sourceScript:"当前剧本",createdAt:"2026-10-30T05:31:20Z",updatedAt:"2026-10-30T05:41:20Z"};
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:"",onRetryStoryboard:()=>retries++});
 assert.equal(retries,0);assert.ok(button(host,"重试生成分镜"));
 const previousRetry=button(host,"重试生成分镜");await click(previousRetry);assert.equal(retries,1);
 assert.equal(calls.reveal,0);assert.equal(calls.apply,0);
 for(const status of ["RUNNING","UNKNOWN","CANCEL_REQUESTED","SUCCEEDED"]){
  ai.activeJob.value={...ai.activeJob.value,status};await settle();
  assert.equal(button(host,"重试生成分镜"),undefined,status);
  await click(previousRetry);assert.equal(retries,1,"旧按钮回调也不能重提活动任务");
 }
 ai.activeJob.value={...ai.activeJob.value,status:"CANCELLED"};await settle();
 await click(button(host,"重试生成分镜"));assert.equal(retries,2);
 for(const operation of ["ASSETS","SCRIPT_CREATE","STORYBOARD_DETAIL"]){
  ai.activeJob.value={...ai.activeJob.value,operation,status:"FAILED"};await settle();
  assert.equal(button(host,"重试生成分镜"),undefined,operation);
 }
 for(const operation of ["STORYBOARD_REGENERATE","ORIGINAL_STORYBOARD"]){
  ai.activeJob.value={...ai.activeJob.value,operation};await settle();
  assert.ok(button(host,"重试生成分镜"),operation);
 }
 for(const field of ["loading","starting","preparingResult","applying","locked","receiptBlocked","uncertain"]){
  ai[field].value=true;await settle();assert.equal(button(host,"重试生成分镜"),undefined,field);
  ai[field].value=false;await settle();assert.ok(button(host,"重试生成分镜"),field);
 }
 host.props.value={...host.props.value,pipelineRunning:true};await settle();
 assert.equal(button(host,"重试生成分镜"),undefined);assert.equal(retries,2);
});

test("同一失败原因默认不占正文，展开只展示一次且保留不同可行动错误",async context=>{
 const {ai}=aiFixture();const message="本轮文字任务未完成，原草稿未修改；已产生的用量按实际结算";
 ai.activeJob.value={taskId:149,operation:"STORYBOARD",status:"FAILED",errorMessage:message,sourceScript:"原剧本",createdAt:"2026-10-30T05:31:20Z",updatedAt:"2026-10-30T05:41:20Z"};
 ai.error.value=message;ai.resultError.value=` ${message} `;
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:""});
 const errors=()=>host.nodes().find(node=>node.props["aria-label"]==="任务未完成原因")?.children.filter(node=>node.tag==="p").map(textOf)??[];
 assert.deepEqual(errors(),[]);assert.equal(host.nodes().filter(node=>node.props.role==="alert").length,1);await click(button(host,"查看原因"));
 assert.deepEqual(errors(),[message]);
 ai.error.value="本机保存不可用，请恢复存储后再重试";await settle();
 assert.deepEqual(errors(),[message,"本机保存不可用，请恢复存储后再重试"]);
 await click(button(host,"收起原因"));assert.equal(errors().length,0);
});

const assetActivity=state=>Array.from({length:6},(_,index)=>({id:`setting-${index}`,kind:index<2?"character":index<4?"scene":"prop",
 name:`设定 ${index+1}`,description:"当前剧本的设定",state:index<4?"DONE":state}));

test("4/6设定待核实时显示原请求状态与只读核实入口，不借旧文字任务时间和阶段",async context=>{
 const {ai,calls}=aiFixture();let verified=0;
 ai.activeJob.value={taskId:150,operation:"STORYBOARD",status:"SUCCEEDED",sourceScript:"旧剧本",createdAt:"2026-10-30T05:00:00Z",updatedAt:"2026-10-30T05:01:00Z",progressText:"正在接收旧文字结果"};
 const host=await mountComponent(context,Progress,{ai,activity:assetActivity("VERIFYING"),pipelineRunning:true,pipelinePending:true,
  pipelineStatus:"4 / 6 · 正在生成设定",flowStatus:"正在生成设定图",pipelineStatusDetails:"两项正在核实原请求，暂未收到上游受理确认。",onVerifyAssets:()=>verified++});
 const heading=host.nodes().find(node=>node.props.class==="progress-heading");
 assert.match(textOf(heading),/正在核实设定图结果.*已完成 4 \/ 6/);
 assert.doesNotMatch(textOf(heading),/当前剧本的分镜|已等待/);
 assert.doesNotMatch(textOf(host.host),/正在接收旧文字结果/);
 assert.equal(host.nodes().filter(node=>node.props["aria-label"]==="设定图任务状态").length,1);
 assert.equal(verified,0);await click(button(host,"核实原设定任务"));assert.equal(verified,1);assert.equal(calls.reveal,0);assert.equal(calls.apply,0);
 await click(button(host,"查看明细"));assert.equal(host.nodes().filter(node=>node.props["data-state"]==="VERIFYING").length,2);
 assert.match(textOf(host.host),/正在核实原请求/);assert.doesNotMatch(textOf(host.host),/已提交，处理中/);
 assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

test("4/6设定已结束且无法找回时直接提供两项重试，旧按钮不能重提运行或待核实任务",async context=>{
 const {ai,calls}=aiFixture();let retries=0;
 const host=await mountComponent(context,Progress,{ai,activity:assetActivity("FAILED"),pipelineRunning:false,pipelinePending:true,
  pipelineStatus:"4 / 6 · 等待处理",flowStatus:"",pipelineStatusDetails:"两项未收到上游受理确认，已结束并保留已完成设定。",onRetryAssets:()=>retries++});
 assert.match(textOf(host.host),/部分设定图未完成/);assert.match(textOf(host.host),/已完成 4 \/ 6/);
 const retry=button(host,"重试未完成的 2 项");assert.ok(retry);assert.equal(retries,0);
 await click(retry);assert.equal(retries,1);assert.equal(calls.apply,0);assert.equal(calls.reveal,0);
 for(const change of [{pipelineRunning:true},{pipelineRecovering:true},{pipelineRecoverable:true},{activity:assetActivity("VERIFYING")}]){
  host.props.value={...host.props.value,pipelineRunning:false,pipelineRecovering:false,pipelineRecoverable:false,activity:assetActivity("FAILED"),...change};await settle();
  assert.equal(button(host,"重试未完成的 2 项"),undefined);await click(retry);assert.equal(retries,1);
 }
 host.props.value={...host.props.value,activity:assetActivity("DONE"),pipelinePending:false};await settle();
 assert.equal(button(host,"重试未完成的 2 项"),undefined);
});

test("设定原结果可找回时提供免费找回入口，执行中防重且不显示收费重试",async context=>{
 const {ai}=aiFixture();let recovered=0;
 const host=await mountComponent(context,Progress,{ai,activity:assetActivity("FAILED"),pipelineRunning:false,pipelinePending:true,pipelineRecoverable:true,
  pipelineStatus:"4 / 6 · 等待处理",flowStatus:"",onRecoverAssets:()=>recovered++});
 const recover=button(host,"核实并找回设定图");assert.ok(recover);assert.equal(button(host,"重试未完成的 2 项"),undefined);assert.equal(recovered,0);
 await click(recover);assert.equal(recovered,1);
 host.props.value={...host.props.value,pipelineRecovering:true};await settle();
 assert.ok(button(host,"正在找回设定图…"));assert.equal(button(host,"正在找回设定图…").props.disabled,true);
 await click(recover);assert.equal(recovered,1);assert.match(textOf(host.host),/正在找回设定图/);
 host.props.value={...host.props.value,pipelineRecovering:false,pipelineRecoverable:false,pipelinePending:false,activity:assetActivity("DONE")};await settle();
 assert.equal(button(host,"核实并找回设定图"),undefined);assert.equal(button(host,"核实原设定任务"),undefined);
});

test("终态网络中断中性显示、原因按需查看，不改变失败状态；凭据和版本错误仍明确报错",async context=>{
  const {ai}=aiFixture();ai.activeJob.value={taskId:199,operation:"STORYBOARD",status:"FAILED",sourceScript:"原稿",errorCode:"STUDIO_MODEL_TIMEOUT",errorMessage:"上游响应超时，尚未保存新分镜"};
  ai.error.value="上游响应超时，尚未保存新分镜";
  const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:"",flowStatus:""});
  assert.match(textOf(host.host),/本次生成暂时中断/);assert.match(textOf(host.host),/查看中断原因/);assert.doesNotMatch(textOf(host.host),/上游响应超时/);await click(button(host,"查看中断原因"));assert.match(textOf(host.host),/上游响应超时/);
  assert.equal(ai.activeJob.value.status,"FAILED");assert.equal(host.nodes().some(n=>n.props.role==="alert"),false);
  for(const errorCode of ["UPSTREAM_AUTH_FAILED","PRICE_NOT_READY","INSUFFICIENT_CREDITS","TEXT_BUDGET_EXHAUSTED","VERSION_CONFLICT"]){
    ai.activeJob.value={...ai.activeJob.value,errorCode,errorMessage:"需要修正配置或当前版本"};ai.error.value="需要修正配置或当前版本";await settle();
    assert.equal(host.nodes().some(n=>n.props.role==="alert"),true,errorCode);assert.doesNotMatch(textOf(host.host),/本次生成暂时中断/);
  }
});


test('分镜失败页内原因展示具体镜号及模型时长提示，不展示原始JSON或重复结算模板',async context=>{
 const{ai,calls}=aiFixture(),generic='模型结果未通过结构或原文校验，原草稿未修改；本轮已产生的文字用量按实际结算';
 ai.activeJob.value={taskId:186,operation:'STORYBOARD',status:'FAILED',errorCode:'STUDIO_RESULT_INVALID',errorMessage:generic,sourceScript:'当前剧本',createdAt:'2026-11-04T08:00:00Z',updatedAt:'2026-11-04T08:01:00Z',
  result:{diagnostics:[{severity:'error',code:'COMPATIBLE_STORYBOARD_INVALID',shot:5,message:'原文结束位置26超过第3段的24个字符'},
   {severity:'warning',code:'MODEL_TIMING_WARNING',message:'目标12秒与完整对白预算冲突 <button>重新生成</button>'}],warnings:['目标12秒与完整对白预算冲突 <button>重新生成</button>'],
   modelResponse:'{"shots":["RAW_PRIVATE_RESPONSE"]}',modelResponseTruncated:true}};
 ai.error.value=generic;ai.resultError.value='原文结束位置26超过第3段的24个字符，原草稿未修改；本轮已产生的文字用量按实际结算';
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:'',flowStatus:''});
 assert.doesNotMatch(textOf(host.host),/结束位置26|预算冲突|RAW_PRIVATE_RESPONSE/);await click(button(host,'查看原因'));
 const details=host.nodes().find(node=>node.props['aria-label']==='任务未完成原因'),messages=details.children.filter(node=>node.tag==='p').map(textOf);
 assert.deepEqual(messages,['第5镜：原文结束位置26超过第3段的24个字符','模型提示：目标12秒与完整对白预算冲突 <button>重新生成</button>','原模型回复只保留了部分内容，无法据此还原完整回复。']);
 assert.doesNotMatch(textOf(details),/费用|结算|RAW_PRIVATE_RESPONSE/);assert.equal(details.children.some(node=>node.tag==='button'||node.tag==='script'),false);
 assert.equal(host.nodes().some(node=>node.props.role==='dialog'||node.props['aria-modal']),false);assert.equal(calls.apply,0);assert.equal(calls.reveal,0);
});

test('切换失败任务收起旧原因，打开后只显示新任务诊断且不提供无凭据的原结果应用',async context=>{
 const{ai,calls}=aiFixture();ai.activeJob.value={taskId:185,operation:'STORYBOARD',status:'FAILED',errorCode:'STUDIO_RESULT_INVALID',result:{diagnostics:[{severity:'error',shot:2,message:'旧任务对白区间失败'}]}};
 const host=await mountComponent(context,Progress,{ai,activity:[],pipelineRunning:false,pipelineStatus:'',flowStatus:''});await click(button(host,'查看原因'));assert.match(textOf(host.host),/旧任务对白区间失败/);
 ai.activeJob.value={taskId:186,operation:'STORYBOARD',status:'FAILED',errorCode:'STUDIO_RESULT_INVALID',result:{diagnostics:[{severity:'error',shot:6,message:'新任务原文范围失败'}]}};await settle();
 assert.doesNotMatch(textOf(host.host),/旧任务对白区间失败|新任务原文范围失败/);await click(button(host,'查看原因'));assert.match(textOf(host.host),/第6镜：新任务原文范围失败/);
 assert.equal(button(host,'查看原结果'),undefined);assert.equal(button(host,'应用找回结果'),undefined);assert.equal(calls.apply,0);
});
