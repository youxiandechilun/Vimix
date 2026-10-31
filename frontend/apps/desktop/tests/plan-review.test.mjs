import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const PlanCard = (await server.ssrLoadModule("/src/components/workbench/PlanCard.vue")).default;
const PlanEditor = (await server.ssrLoadModule("/src/pages/workbench/PlanEditorPage.vue")).default;
const { workbenchApi, assetApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { useToast } = await server.ssrLoadModule("/src/stores/toast.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labeled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const shot = (no, durationMs = 1000) => ({ id: 50 + no, planVersionId: 6, shotNo: no, durationMs, visual: `用户指定第${no}秒画面`,
  copyText: `第${no}秒原定口播`, subtitle: `第${no}段字幕`, audioNote: "环境声", generationMethod: "IMAGE_TO_VIDEO", prompt: `第${no}段镜头提示词`, sourceRange: null, needsUpdate: false });
const detail = () => ({ plan: { id: 6, projectId: 8, versionNo: 1, status: "DRAFT", outputKind: "VIDEO", aspectRatio: "9:16",
  title: "逐秒创作方案", scriptText: "保留逐秒口播原文", voicePlan: "原定口播", subtitlePlan: "底部字幕", changeNotes: "", keepNotes: "保留原顺序" },
  shots: [1, 2, 3, 4].map(no => shot(no)), shotAssets: { "51": [901] } });
const summary = (overrides = {}) => ({ ...detail().plan, shotCount: 4, totalDurationMs: 4000, isDev: false, ...overrides });
const timingTask = () => ({ id:100,taskType:"GENERATE",planVersionId:6,generationStage:"SMART",status:"PARTIAL",canResume:false,
  steps:[{stepNo:1,stepType:"SPEECH",status:"FAILED",errorCode:"AUDIO_TIMING_BLOCKED"}],candidates:[],
  audioTimingRepair:{shotNo:1,windowDurationMs:3100,actualDurationMs:3760,shotDurationMs:3170,startMs:0,endMs:3100,speed:1,suggestedSpeed:1.22} });

async function confirmedEditor(context, options = {}) {
  const original = { ...detail(), plan: { ...detail().plan, status: "CONFIRMED" }, firstFrameAssets: { "51":902 } };
  const before = JSON.stringify(original), writes = [], errors = [];
  const pinia = createPinia(); setActivePinia(pinia); const session = useSession(pinia); session.profile = { id:1,nickname:"原账号" };
  let saved;
  context.mock.method(workbenchApi,"plan",async id=>{
    if(session.profile?.id!==1)throw Error("新账号不能读取原方案");
    return id===7&&saved?saved:original;
  });
  context.mock.method(workbenchApi,"messages",async()=>[{task:timingTask(),chatTask:null}]);
  context.mock.method(assetApi,"get",async id=>({asset:{id,assetType:"IMAGE",name:`素材${id}`,url:`/asset-${id}`}}));
  context.mock.method(modelApi,"preferences",async()=>[]);
  context.mock.method(workbenchApi,"quote",async()=>assert.fail("编辑或保存新版本不应自动报价"));
  context.mock.method(workbenchApi,"confirm",async()=>assert.fail("编辑或保存不能启动媒体生成"));
  context.mock.method(workbenchApi,"editPlan",async(id,body)=>{
    writes.push([id,JSON.parse(JSON.stringify(body))]);
    if(options.save)return options.save(id,body);
    saved={plan:{...original.plan,...body,id:7,status:"DRAFT",versionNo:2},
      shots:body.shots.map((item,index)=>({...item,id:71+index,shotNo:index+1,planVersionId:7})),
      shotAssets:{"71":[901]},firstFrameAssets:{"71":902}};return saved;
  });
  context.mock.method(useToast(pinia),"error",text=>errors.push(text));
  const router=createRouter({history:createMemoryHistory(),routes:[{path:"/workbench/:projectId/plan",component:{render:()=>null}}]});
  await router.push(options.path??"/workbench/8/plan?plan=6");
  const view=await mountComponent(context,PlanEditor,{}, {plugins:[pinia,router]});await settle();await settle();
  return {view,session,router,original,before,writes,errors};
}

test("确认版本先保持只读，显式编辑为新版本后保存保留素材与首帧，不改变原任务方案",async context=>{
  const app=await confirmedEditor(context);
  assert.equal(labeled(app.view,"本段字幕").props.readonly,true);
  await click(button(app.view,"编辑为新版本"));assert.equal(labeled(app.view,"本段字幕").props.readonly,false);
  labeled(app.view,"本段字幕").props["onUpdate:modelValue"]("新版本字幕");labeled(app.view,"本段字幕").props.onInput();
  await settle();
  await click(button(app.view,"保存为新版本"));await settle();await settle();
  assert.equal(app.writes.length,1);assert.equal(app.writes[0][0],6);
  assert.deepEqual(app.writes[0][1].shots[0].assetIds,[901]);assert.equal(app.writes[0][1].shots[0].firstFrameAssetId,902);
  assert.equal(app.writes[0][1].shots[0].copyText,"第1秒原定口播");assert.equal(app.writes[0][1].shots[0].subtitle,"新版本字幕");
  assert.equal(JSON.stringify(app.original),app.before);assert.equal(app.original.plan.status,"CONFIRMED");
  assert.equal(app.router.currentRoute.value.query.plan,"7");assert.ok(button(app.view,"生成完整视频"));
  assert.equal(workbenchApi.quote.mock.calls.length,0);assert.equal(workbenchApi.confirm.mock.calls.length,0);
});

test("调整配音入口可直接进入新版本编辑，过期保存保留本地修改且不替换原版",async context=>{
  const app=await confirmedEditor(context,{path:"/workbench/8/plan?plan=6&edit=new&shotNo=1",save:async()=>{throw new ApiError("VERSION_CONFLICT","方案已更新，请重新核对",409,null,"");}});
  assert.equal(labeled(app.view,"本段字幕").props.readonly,false);
  assert.match(textOf(app.view.host),/实际配音 3.76 秒/);assert.match(textOf(app.view.host),/保存后形成新方案版本/);
  labeled(app.view,"本段字幕").props["onUpdate:modelValue"]("保留的未保存调整");labeled(app.view,"本段字幕").props.onInput();
  await settle();
  await click(button(app.view,"保存为新版本"));
  assert.equal(app.router.currentRoute.value.query.plan,"6");assert.equal(labeled(app.view,"本段字幕").props.value,"保留的未保存调整");
  assert.match(app.errors.at(-1),/方案已更新/);assert.equal(JSON.stringify(app.original),app.before);
});

test("新版本保存期间切换账号，迟到结果不能打开旧账号新方案或恢复旧编辑",async context=>{
  let resolve;const pending=new Promise(yes=>{resolve=yes;});
  const app=await confirmedEditor(context,{path:"/workbench/8/plan?plan=6&edit=new",save:async()=>pending});
  labeled(app.view,"本段字幕").props["onUpdate:modelValue"]("旧账号编辑");labeled(app.view,"本段字幕").props.onInput();
  await settle();void click(button(app.view,"保存为新版本"));await settle();assert.equal(app.writes.length,1);
  app.session.profile={id:2,nickname:"新账号"};await settle();await settle();
  resolve({...app.original,plan:{...app.original.plan,id:7,status:"DRAFT",versionNo:2}});await settle();await settle();
  assert.equal(app.router.currentRoute.value.query.plan,"6");assert.match(textOf(app.view.host),/新账号不能读取原方案/);
  assert.doesNotMatch(textOf(app.view.host),/旧账号编辑/);assert.equal(JSON.stringify(app.original),app.before);
});

test("最新方案卡读取同一版本，展示逐段时间、画幅、画面和口播，查看或展开不提交生成", async context => {
  context.mock.method(workbenchApi, "plan", async id => { assert.equal(id, 6); return { ...detail(), plan: { ...detail().plan, aspectRatio: "16:9" } }; });
  context.mock.method(workbenchApi, "confirm", async () => { throw new Error("浏览不得提交生成"); });
  const events = [];
  const view = await mountComponent(context, PlanCard, { plan: summary({ aspectRatio: "16:9" }), latest: true,
    onOpen: () => events.push("open"), onConfirm: () => events.push("confirm") });
  assert.match(textOf(view.host), /横屏 16:9.*总时长 00:04/);
  assert.match(textOf(view.host), /00:00 – 00:01/); assert.match(textOf(view.host), /00:02 – 00:03/);
  assert.match(textOf(view.host), /第1秒原定口播/); assert.match(textOf(view.host), /第1段字幕/);
  assert.match(textOf(view.host), /图生视频/); assert.match(textOf(view.host), /第1段镜头提示词/);
  assert.doesNotMatch(textOf(view.host), /用户指定第4秒画面/);
  await click(button(view, "展开全部 4 段"));
  assert.match(textOf(view.host), /00:03 – 00:04/); assert.match(textOf(view.host), /用户指定第4秒画面/);
  await click(button(view, "查看并编辑方案"));
  assert.deepEqual(events, ["open"]); assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});

test("切换方案版本时取消旧时间轴读取，迟到内容不能混进新方案", async context => {
  let release; let oldSignal;
  context.mock.method(workbenchApi, "plan", async (id, signal) => id === 6 ? new Promise(resolve => { oldSignal = signal; release = resolve; })
    : { ...detail(), plan: { ...detail().plan, id }, shots: [{ ...shot(1, 2000), visual: "新方案内容" }] });
  const view = await mountComponent(context, PlanCard, { plan: summary(), latest: true });
  view.props.value = { ...view.props.value, plan: summary({ id: 7, totalDurationMs: 2000 }) }; await settle();
  assert.equal(oldSignal.aborted, true);
  release(detail()); await settle();
  assert.match(textOf(view.host), /新方案内容/); assert.doesNotMatch(textOf(view.host), /用户指定第1秒画面/);
});

test("旧方案卡不批量读取历史分镜，旧画幅缺省按竖屏展示", async context => {
  context.mock.method(workbenchApi, "plan", async () => { throw new Error("旧版本不应自动展开读取"); });
  const view = await mountComponent(context, PlanCard, { plan: summary({ aspectRatio: undefined }), latest: false });
  assert.match(textOf(view.host), /竖屏 9:16/); assert.match(textOf(view.host), /已有新版本/);
  assert.equal(workbenchApi.plan.mock.calls.length, 0);
});

test('原自动任务未完成时新草稿只提供查看原任务，浏览与编辑原方案仍可用', async context => {
  context.mock.method(workbenchApi, 'plan', async () => detail());
  const events = [];
  const view = await mountComponent(context, PlanCard, { plan: summary({ id: 9, versionNo: 2 }), latest: true,
    generationTask: { id: 7, planVersionId: 6, generationStage: 'CONTINUOUS', status: 'PARTIAL', canResume: true },
    onViewTask: id => events.push(['task', id]), onOpen: () => events.push(['open']), onConfirm: () => assert.fail('不能误启动新草稿') });
  assert.equal(button(view, '生成完整视频'), undefined);
  await click(button(view, '查看原任务与结果')); await click(button(view, '查看并编辑方案'));
  assert.deepEqual(events, [['task', 7], ['open']]);
  view.props.value = { ...view.props.value, generationTask: { ...view.props.value.generationTask, continuationTaskId: 12 } }; await settle();
  await click(button(view, '查看原任务与结果')); assert.deepEqual(events.at(-1), ['task', 12]);
});

test("编辑横竖、逐段时长和字幕保存同一方案的新版本，浏览与保存不报价或生成", async context => {
  const original = { ...detail(), firstFrameAssets: { "51": 902 } }; let saved; const writes = [];
  context.mock.method(workbenchApi, "plan", async id => id === 7 ? saved : original);
  context.mock.method(assetApi, "list", async () => ({ list: [] }));
  context.mock.method(assetApi, "get", async id => ({ asset: { id, assetType: "IMAGE", name: "参考图", url: null } }));
  context.mock.method(workbenchApi, "messages", async () => []);
  context.mock.method(workbenchApi, "editPlan", async (id, body) => {
    writes.push([id, JSON.parse(JSON.stringify(body))]);
    saved = { plan: { ...original.plan, ...body, id: 7, versionNo: 2 },
      shots: body.shots.map((value, index) => ({ ...value, id: 71 + index, shotNo: index + 1, planVersionId: 7 })), shotAssets: {} };
    return saved;
  });
  context.mock.method(workbenchApi, "quote", async (_id, stage) => ({ stage, lines: [], units: [], blockers: [], totalMicro: "0", shortfallMicro: "0", availableMicro: "0" }));
  context.mock.method(workbenchApi, "confirm", async () => { throw new Error("保存不得收费生成"); });
  context.mock.method(modelApi, "preferences", async () => []);
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/workbench/:projectId/plan", component: { render: () => null } }] });
  await router.push("/workbench/8/plan?plan=6&shot=51");
  const pinia = createPinia(); setActivePinia(pinia);
  const view = await mountComponent(context, PlanEditor, {}, { plugins: [pinia, router] });
  const aspect = view.nodes().find(node => node.props.id === "plan-aspect-ratio");
  assert.deepEqual(aspect.children.filter(node => node.tag === "option").map(node => node.props.value), ["9:16", "16:9"]);
  aspect.props["onUpdate:modelValue"]("16:9"); aspect.props.onChange();
  labeled(view, "本段字幕").props["onUpdate:modelValue"]("调整后的字幕"); labeled(view, "本段字幕").props.onInput();
  labeled(view, "本段时长（秒）").props.onInput({ target: { value: "2" } }); await settle();
  assert.match(textOf(view.host), /00:02 – 00:03/);
  assert.equal(workbenchApi.quote.mock.calls.length, 0); assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  await click(button(view, "保存修改")); await settle();
  assert.equal(writes[0][0], 6); assert.equal(writes[0][1].aspectRatio, "16:9");
  assert.equal(writes[0][1].shots[0].durationMs, 2000); assert.equal(writes[0][1].shots[0].subtitle, "调整后的字幕");
  assert.equal(writes[0][1].shots[0].copyText, "第1秒原定口播"); assert.deepEqual(writes[0][1].shots[0].assetIds, [901]);
  assert.equal(writes[0][1].shots[0].firstFrameAssetId, 902);
  assert.equal(writes[0][1].shots[1].firstFrameAssetId, null);
  assert.equal(router.currentRoute.value.query.plan, "7");
  assert.equal(workbenchApi.quote.mock.calls.length, 0); assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  await click(button(view, "生成完整视频"));
  assert.equal(workbenchApi.quote.mock.calls[0].arguments[0], 7);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});

test("普通方案的单张 INPUT 重建参考打开并保存后仍保留原角色，不转为指定首帧", async context => {
  const original = detail(); let savedBody;
  context.mock.method(workbenchApi, "plan", async () => original);
  context.mock.method(assetApi, "get", async id => ({ asset: { id, assetType: "IMAGE", name: "重建参考图", url: `/asset-${id}` } }));
  context.mock.method(workbenchApi, "messages", async () => []);
  context.mock.method(workbenchApi, "editPlan", async (_id, body) => { savedBody = body; return original; });
  context.mock.method(workbenchApi, "quote", async () => assert.fail("编辑保存不应报价"));
  context.mock.method(workbenchApi, "confirm", async () => assert.fail("编辑保存不应生成"));
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/workbench/:projectId/plan", component: { render: () => null } }] });
  await router.push("/workbench/8/plan?plan=6&shot=51");
  const pinia = createPinia(); setActivePinia(pinia);
  const view = await mountComponent(context, PlanEditor, {}, { plugins: [pinia, router] });
  assert.match(textOf(view.host), /参考素材/);
  assert.doesNotMatch(textOf(view.host), /指定首帧/);
  labeled(view, "本段字幕").props["onUpdate:modelValue"]("只调整字幕，不改变图片用途");
  labeled(view, "本段字幕").props.onInput(); await settle();
  await click(button(view, "保存修改"));
  assert.equal(savedBody.shots[0].generationMethod, "IMAGE_TO_VIDEO");
  assert.deepEqual(savedBody.shots[0].assetIds, [901]);
  assert.equal(savedBody.shots[0].firstFrameAssetId, null);
});
