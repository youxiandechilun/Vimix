import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { markRaw,ref } from "vue";
import { componentServer,mountComponent,click,textOf,settle } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."),{hoistStatic:false});after(()=>server.close());
const Panel=(await server.ssrLoadModule("/src/components/studio/StudioAiPanel.vue")).default;
const button=(view,label)=>view.nodes().find(node=>node.tag==="button"&&textOf(node).trim()===label);
function controller(extra={}){
  const calls=[],receipt={key:"parent-original-key",parentTaskId:12,request:{attempt:1}};
  const ai=markRaw({calls,receipt,open:ref(true),operation:ref("ORIGINAL_STORYBOARD_REORDER"),loading:ref(false),locked:ref(true),
    activeJob:ref({taskId:12,status:"SUCCEEDED",sourceScript:"原剧本",result:{originalResponse:"原始首轮回包"},createdAt:"2026-10-27T12:00:00Z"}),
    models:ref([]),descriptionTarget:ref(null),selectedModel:ref(null),modelId:ref(null),reasoningEffort:ref(null),maxPoints:ref(50),validBudget:ref(true),
    uncertain:ref(false),starting:ref(false),launching:ref(false),applying:ref(false),polling:ref(false),appliedTaskIds:ref(new Set()),application:ref(null),resultError:ref(""),sourceMatches:ref(true),
    error:ref(""),receiptBlocked:ref(false),recentJobs:ref([]),historyError:ref(""),canApply:ref(false),canStart:ref(false),
    close:()=>{calls.push("close");ai.open.value=false;},selectModel:()=>{},selectEffort:()=>{},setMaxPoints:()=>{},recover:async()=>calls.push("recover"),resume:async id=>calls.push(["resume",id]),
    newRequest:()=>calls.push("new"),refreshRecent:async()=>{},applyResult:async()=>calls.push("apply"),start:async()=>calls.push("start"),...extra});return ai;
}
function continuation(extra={}){
  const ai=controller({continuationState:ref("waiting"),continuationMessage:ref(""),canResumeContinuation:ref(false),canStopContinuation:ref(true),...extra});
  ai.resumeContinuation=async()=>{ai.calls.push("continue");ai.continuationState.value="quoting";ai.canResumeContinuation.value=false;};
  ai.stopContinuation=()=>{ai.calls.push("stop");ai.continuationState.value="stopped";ai.canStopContinuation.value=false;ai.canResumeContinuation.value=false;};return ai;
}
test("页内任务详情显示真实重连进展，终态隐藏原重试状态",async context=>{
 const ai=controller();ai.activeJob.value={...ai.activeJob.value,status:"RUNNING",progressText:"模型连接暂时中断，正在自动重连（第 1/3 次）"};
 const view=await mountComponent(context,Panel,{controller:ai});assert.match(textOf(view.host),/模型连接暂时中断，正在自动重连（第 1\/3 次）/);
 ai.activeJob.value={...ai.activeJob.value,status:"FAILED"};await settle();assert.doesNotMatch(textOf(view.host),/正在自动重连/);
});

test("旧controller没有续轮字段时保持可用，历史成功任务不凭状态出现收费恢复入口",async context=>{
  const ai=controller();ai.recentJobs.value=[{taskId:12,operation:"ORIGINAL_STORYBOARD_REORDER",status:"SUCCEEDED"}];const view=await mountComponent(context,Panel,{controller:ai});assert.match(textOf(view.host),/重排问题镜头/);assert.doesNotMatch(textOf(view.host),/#12|任务 #/);assert.match(textOf(view.host),/已完成，可查看结果/);assert.equal(button(view,"继续修正"),undefined);assert.equal(button(view,"停止后续修正"),undefined);assert.equal(view.nodes().some(node=>node.props["aria-label"]==="后续镜头修正"),false);
  await click(button(view,"刷新任务"));assert.deepEqual(ai.calls,[["resume",12]]);
});

test("全片校准使用真实专名并展示changes与未解决reviews，不冒充重排或全部修正",async context=>{
  const ai=controller({operation:ref("ORIGINAL_STORYBOARD_CALIBRATION"),canApply:ref(true)});
  ai.application.value={operation:"ORIGINAL_STORYBOARD_CALIBRATION",sourceScript:"原剧本",assets:[],beats:[],shots:[],warnings:[],addedAssets:0,updatedAssets:0,
    calibration:{shots:[],changes:[{shot:1,reason:"核对真实拍摄地点",sourceQuotes:["林夏站在门口。"]}],mediaAffected:[1],attempts:[{content:"原始回包"}],
      reviews:[{id:1,shot:1,status:"corrected",reason:"地点已修正",sourceQuotes:["原剧本"]},{id:2,shot:2,status:"unresolved",reason:"该段需要人工拆镜",sourceQuotes:["原剧本"]}],
      unresolved:[{id:2,shot:2,status:"unresolved",reason:"该段需要人工拆镜",sourceQuotes:["原剧本"]}]}};
  ai.activeJob.value={...ai.activeJob.value,operation:"ORIGINAL_STORYBOARD_CALIBRATION",originalRequest:{mode:"original-storyboard-calibration-v1"}};
  const view=await mountComponent(context,Panel,{controller:ai});assert.match(textOf(view.host),/校准全片素材与场景/);assert.match(textOf(view.host),/已校准 1 镜/);assert.match(textOf(view.host),/1 项仍需人工核对/);assert.match(textOf(view.host),/该段需要人工拆镜/);
  assert.ok(button(view,"导出全片校准记录"));assert.equal(button(view,"继续修正"),undefined);assert.equal(button(view,"停止后续修正"),undefined);assert.deepEqual(ai.calls,[]);
});

test("全片校准共预算等待沿用可暂停继续控制，只读原回包导出不需候选可应用",async context=>{
  const ai=continuation({operation:ref("ORIGINAL_STORYBOARD_CALIBRATION"),continuationState:ref("paused"),canResumeContinuation:ref(true)});
  ai.activeJob.value={...ai.activeJob.value,operation:"ORIGINAL_STORYBOARD_CALIBRATION",originalRequest:{mode:"original-storyboard-calibration-v1"}};
  const view=await mountComponent(context,Panel,{controller:ai});assert.ok(button(view,"导出全片校准记录"));assert.ok(button(view,"继续修正"));assert.equal(ai.canApply.value,false);
  await click(button(view,"继续修正"));assert.deepEqual(ai.calls,["continue"]);assert.equal(button(view,"继续修正"),undefined);assert.equal(button(view,"新建请求").props.disabled,true);
});

test("待首轮计量结清显示简短真实状态，可立即停止后续，保留父任务与原receipt",async context=>{
  const ai=continuation(),before=JSON.stringify(ai.receipt),view=await mountComponent(context,Panel,{controller:ai});
  assert.ok(view.nodes().some(node=>node.props.role==="status"&&textOf(node)==="等待首轮用量结清"));assert.equal(button(view,"新建请求").props.disabled,true);assert.equal(button(view,"继续修正"),undefined);
  assert.doesNotMatch(textOf(view.host),/获取报价|确认报价|确认费用|是否停止/);assert.equal(view.nodes().filter(node=>node.props.role==="dialog").length,0);
  await click(button(view,"停止后续修正"));assert.deepEqual(ai.calls,["stop"]);assert.equal(ai.activeJob.value.taskId,12);assert.equal(ai.activeJob.value.status,"SUCCEEDED");assert.equal(JSON.stringify(ai.receipt),before);assert.match(textOf(view.host),/后续修正已停止/);assert.equal(button(view,"停止后续修正"),undefined);assert.equal(button(view,"新建请求").props.disabled,false);
});

test("仅controller确认receipt可恢复时显示继续，点击只调用续轮动作且等待时不重复恢复",async context=>{
  const ai=continuation({continuationState:ref("paused"),canResumeContinuation:ref(true)}),view=await mountComponent(context,Panel,{controller:ai});assert.match(textOf(view.host),/后续修正已暂停/);
  await click(button(view,"继续修正"));assert.deepEqual(ai.calls,["continue"]);assert.equal(button(view,"继续修正"),undefined);assert.match(textOf(view.host),/正在修正剩余镜头/);assert.equal(button(view,"新建请求").props.disabled,true);
  ai.continuationState.value="blocked";ai.canResumeContinuation.value=false;ai.canStopContinuation.value=false;ai.continuationMessage.value="首轮用量仍待核实";await settle();assert.match(textOf(view.host),/首轮用量仍待核实/);assert.equal(button(view,"继续修正"),undefined);
});

test("已有child body提交或结果未知时不出现停止授权按钮，原请求核实入口仍保留",async context=>{
  const ai=continuation({continuationState:ref("submitted"),canStopContinuation:ref(false)});ai.activeJob.value={...ai.activeJob.value,taskId:13,status:"UNKNOWN"};ai.uncertain.value=true;
  const view=await mountComponent(context,Panel,{controller:ai});assert.equal(button(view,"停止后续修正"),undefined);assert.equal(button(view,"继续修正"),undefined);assert.ok(button(view,"核实原请求"));await click(button(view,"核实原请求"));assert.deepEqual(ai.calls,["recover"]);assert.equal(ai.activeJob.value.taskId,13);
});

test("收起详情只关闭视图并保留receipt，不直接调用继续、停止或新任务",async context=>{
  const ai=continuation({continuationState:ref("paused"),canResumeContinuation:ref(true)});ai.close=()=>{ai.calls.push("close");ai.open.value=false;ai.continuationState.value="paused";};
  const view=await mountComponent(context,Panel,{controller:ai}),before=JSON.stringify(ai.receipt);await click(button(view,"收起详情"));assert.deepEqual(ai.calls,["close"]);assert.equal(ai.open.value,false);assert.equal(JSON.stringify(ai.receipt),before);
});

test("其他AI操作不显示残留续轮控件，已有结果仍显示已完成可查看",async context=>{
  const ai=continuation({canResumeContinuation:ref(true)});ai.operation.value="ASSETS";const view=await mountComponent(context,Panel,{controller:ai});assert.equal(view.nodes().some(node=>node.props["aria-label"]==="后续镜头修正"),false);assert.equal(button(view,"继续修正"),undefined);assert.equal(button(view,"停止后续修正"),undefined);assert.equal(button(view,"新建请求").props.disabled,false);assert.match(textOf(view.host),/已完成，可查看结果/);
});

test("AI任务设置与结果始终在页面内，不创建遮罩或模态窗口",async context=>{
 const ai=controller(),view=await mountComponent(context,Panel,{controller:ai});
 assert.ok(view.nodes().some(node=>node.props.role==="region"&&node.props["aria-label"]==="创作任务设置与结果"));
 assert.equal(view.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
 assert.equal(textOf(view.body),"");
 await click(view.nodes().find(node=>node.props["aria-label"]==="收起任务详情"));
 assert.equal(ai.open.value,false);assert.equal(textOf(view.body),"");
});

test("原因和历史展开后查看原结果会先收起两者，候选直接可见且不提交或应用",async context=>{
 const ai=controller({operation:ref("STORYBOARD"),locked:ref(false),hasRecoveredResult:ref(true),recoveredPreviewOpen:ref(false),
  recoveredResult:ref({shots:[{title:"保留的第一镜",visual:"人物坐在书房，窗边暖光",durationSeconds:6,scene:"书房"}]}),
  recoveredResultError:ref("当前分镜已变化，请先比较原结果"),canApplyRecovered:ref(false)});
 ai.activeJob.value={...ai.activeJob.value,operation:"STORYBOARD",status:"FAILED",errorCode:"STUDIO_RESULT_INVALID",errorMessage:"原结果未通过当时的校验"};
 ai.recentJobs.value=[ai.activeJob.value];ai.previewRecoveredResult=()=>{ai.calls.push("preview");ai.recoveredPreviewOpen.value=true;};
 const view=await mountComponent(context,Panel,{controller:ai});
 await click(button(view,"查看原因"));await click(button(view,"任务历史"));
 assert.ok(view.nodes().some(node=>node.props["aria-label"]==="任务未完成原因"));assert.match(textOf(view.host),/最近任务/);
 await click(button(view,"查看原结果"));
 assert.equal(view.nodes().some(node=>node.props["aria-label"]==="任务未完成原因"),false);assert.doesNotMatch(textOf(view.host),/最近任务|原结果未通过当时的校验/);
 assert.ok(view.nodes().some(node=>node.props["aria-label"]==="原结果候选预览"));assert.match(textOf(view.host),/原结果候选 · 1 镜|保留的第一镜/);
 assert.equal(button(view,"查看原因").props["aria-expanded"],false);assert.equal(button(view,"任务历史").props["aria-expanded"],false);
 assert.deepEqual(ai.calls,["preview"]);assert.equal(ai.activeJob.value.status,"FAILED");assert.equal(button(view,"应用找回结果").props.disabled,true);
});
