import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
import {rawShot} from "./fixtures/laoma-original-cases.mjs";
import {makeStudioCalibrationFixture,calibrationReply,calibrationAfterState} from "./fixtures/studio-calibration-cases.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const StudioPage = (await server.ssrLoadModule("/src/pages/studio/StudioPage.vue")).default;
const { ApiError, http } = await server.ssrLoadModule("/src/api/http.ts");
const { assetApi, modelApi, workApi, workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { creativeApi } = await server.ssrLoadModule("/src/api/creative.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { useLibrary } = await server.ssrLoadModule("/src/stores/library.ts");
const { useToast } = await server.ssrLoadModule("/src/stores/toast.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards, compileFirstFramePrompt, compileShotPrompt, resolveShotAssets } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { IMAGE_STYLE_PRESETS } = await server.ssrLoadModule("/src/creation/visual-presets.ts");
const { studioGenerationTransport } = await server.ssrLoadModule("/src/composables/use-studio-generation.ts");
const {compileAssetDesignPrompt}=await server.ssrLoadModule("/src/creation/asset-design.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const {originalEditorFingerprint,originalProjectionCurrent}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {renderStructuredPrompt}=await server.ssrLoadModule("/src/creation/laoma-kernel.js");
const button = (host, label) => host.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labeled = (host, label) => host.nodes().find(node => node.props["aria-label"] === label);
const flush = async () => { for (let i = 0; i < 5; i++) await settle(); };
let diagnosticPageHost;
const waitFor = async predicate => {
  const until = Date.now() + 5000;
  while (!predicate() && Date.now() < until) { await flush(); await new Promise(resolve => setTimeout(resolve, 5)); }
  assert.ok(predicate(), "expected studio page state was not rendered in time: "+(diagnosticPageHost?textOf(diagnosticPageHost.body).slice(-2500):""));
};
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
let ownerSequence = 50000;
function documentFixture() {
  const document = emptyStudio(); document.script = "【场景：咖啡店】\n林夏：你好。\n林夏把杯子放回桌面。";
  const parsed = parseScreenplay(document.script); document.beats = parsed.beats; document.assets = parsed.assets;
  document.analysedScript = document.script; document.storyboardSourceScript = document.script;
  document.shots = buildStoryboards(parsed.beats, { targetDurationSeconds: 5 });
  return document;
}
function nativeDocumentFixture(multiple=false){
  const document=documentFixture();if(multiple){document.script+="\n【场景：车站】\n林夏：再见。";const parsed=parseScreenplay(document.script);document.beats=parsed.beats;document.assets=parsed.assets;document.analysedScript=document.script;document.storyboardSourceScript=document.script;document.shots=buildStoryboards(parsed.beats,{targetDurationSeconds:5});}
  const native=document.shots.map(shot=>{
    const raw=rawShot(shot.dialogue,{title:shot.title,sceneName:shot.sceneName,durationSeconds:5});raw.timeline[0].endSeconds=5;
    raw.structuredPrompt.scenes=[shot.sceneName];raw.timeline[0].nativeProof={sourceId:7,keep:"原时间轴细节"};raw.prompt=renderStructuredPrompt(raw,"标准分镜");return raw;
  });
  document.shots=projectOriginalShots(document,native,native.map((_,index)=>`native-edit-${index+1}`));
  Object.assign(document.shots[0],{imageUrl:"/before-edit.png",imageCandidateId:901,videoUrl:"/before-edit.mp4",videoCandidateId:902});
  document.originalStoryboard={version:1,sourceScript:document.script,sourceRevision:3,template:"标准分镜",responseText:"原模型响应不可变",
    rawShots:structuredClone(native),packed:{version:1,durationSeconds:15,rawShots:structuredClone(native),shots:structuredClone(native)},
    shotIds:document.shots.map(shot=>shot.id),editorFingerprint:originalEditorFingerprint(document.shots)};
  return document;
}
function planFixture(projectId = 8, draft) {
  const { shots = [], ...fields } = draft ?? {};
  return { plan: { id: 200, projectId, outputKind: "VIDEO", aspectRatio: "9:16", status: "DRAFT", title: "测试方案", scriptText: "原始剧本", versionNo: 1, ...fields },
    shots: shots.map((shot, index) => ({ ...structuredClone(shot), id: 20000 + index + 1, planVersionId: 200, shotNo: index + 1 })),
    shotAssets: Object.fromEntries(shots.map((shot, index) => [20000 + index + 1, [...(shot.assetIds ?? [])]])) };
}
function batchPlanFixture(projectId, items, planId = 501) {
  const shots = items.map((item,index) => ({id:planId*100+index+1,planVersionId:planId,shotNo:index+1,prompt:item.prompt,durationMs:item.durationSeconds*1000}));
  return {plan:{id:planId,projectId,outputKind:"VIDEO",aspectRatio:items[0].aspectRatio,status:"DRAFT"},shots,
    shotAssets:Object.fromEntries(shots.map((shot,index)=>[shot.id,[...items[index].referenceAssetIds]])),
    firstFrameAssets:Object.fromEntries(shots.filter((_,index)=>items[index].firstFrameAssetId).map(shot=>[shot.id,items[shot.shotNo-1].firstFrameAssetId]))};
}
function quoteFixture(id, stage, shots = [{id:1}]) {
  return {planVersionId:id,stage,lines:[{kind:stage==="IMAGES"?"IMAGE":"VIDEO",modelId:stage==="IMAGES"?11:12}],
    units:shots.map(shot=>({stepType:stage==="IMAGES"?"IMAGE":"VIDEO",shotId:shot.id})),totalMicro:"100",availableMicro:"1000",shortfallMicro:"0",blockers:[]};
}
const shotJournalKey = (host, projectId = 8) => `vimix.studio.shot-runs.v1:${host.session.profile.id}:${projectId}`;
const shotJournal = (host, projectId = 8) => JSON.parse(host.storage.get(shotJournalKey(host,projectId)));

async function setup(context, options = {}) {
  const observer = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class { observe() {} disconnect() {} } });
  context.after(() => { if (observer) Object.defineProperty(globalThis, "ResizeObserver", observer); else delete globalThis.ResizeObserver; });
  const storage = new Map([["vimix.token", "studio-page-user"]]);
  const originalStorage = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) } });
  context.after(() => { if (originalStorage) Object.defineProperty(globalThis, "localStorage", originalStorage); else delete globalThis.localStorage; });
  const records = new Map([8, 9].map(id => [id, { projectId: id, revision: 3, document: structuredClone(options.document ?? emptyStudio()) }]));
  const calls = { put: [], post: [], links: [], assetPlans: [], quotes: [], confirm: 0, confirmArgs: [], history: [], messages: [], saveCandidate: [], move: [], asset: [] };
  const mediaPlans = new Map(), mediaResults = [];
  context.mock.method(http, "get", async path => {
    if (/\/projects\/\d+\/studio$/.test(path)) return structuredClone(records.get(Number(path.split("/")[4])));
    throw Error(`Unexpected GET ${path}`);
  });
  context.mock.method(http, "put", async (path, body) => {
    calls.put.push([path, structuredClone(body)]);
    if (options.put) return options.put(path, body, records);
    const id = Number(path.split("/")[4]); const next = { projectId: id, revision: body.expectedRevision + 1, document: structuredClone(body.document) };
    records.set(id, next); return next;
  });
  context.mock.method(http, "post", async (path, body) => {
    if(path.endsWith("/studio/candidate-links/resolve")){
      calls.links.push([path,structuredClone(body)]);
      const rows=options.history?(await options.history(Number(path.split("/")[4]),"CANDIDATE",1)).candidates:mediaResults;
      return body.items.map(item=>({...item,candidate:rows.filter(row=>row.planVersionId===item.planVersionId&&row.shotId===item.shotId&&row.kind===item.kind&&(!item.candidateId||item.candidateId===row.candidateId)).sort((a,b)=>b.candidateId-a.candidateId)[0]??null,unavailableReason:null}));
    }
    calls.post.push([path, structuredClone(body)]);
    if (options.post) return options.post(path, body);
    if(path.endsWith("/studio/media-plans")) {
      const detail=batchPlanFixture(Number(path.split("/")[4]),body.items,500+calls.post.length);
      mediaPlans.set(detail.plan.id,detail);return detail;
    }
    if (path.endsWith("/studio/media-plan")) {
      const planId = 500 + calls.post.length, shotId = planId * 100 + 1;
      const detail = { plan: { id: planId, projectId: Number(path.split("/")[4]), outputKind: body.kind, aspectRatio: body.aspectRatio, status: "DRAFT" },
        shots: [{ id: shotId, planVersionId: planId, shotNo: 1, prompt: body.prompt, durationMs: body.durationSeconds * 1000 }],
        shotAssets: { [shotId]: [...body.referenceAssetIds] }, firstFrameAssets: body.firstFrameAssetId ? { [shotId]: body.firstFrameAssetId } : {} };
      mediaPlans.set(planId, detail); return detail;
    }
    return planFixture(Number(path.split("/")[4]), body.draft);
  });
  context.mock.method(workbenchApi, "create", async input => { if(options.create)return options.create(input);records.set(55,{projectId:55,revision:0,document:emptyStudio()});return { project: { id: 55, title: input.title }, selections: [], latestPlan: null }; });
  context.mock.method(workbenchApi, "get", async id => options.lookup ? options.lookup(id) : { project: { id, title: `项目${id}` } });
  context.mock.method(workbenchApi, "messages", async () => []);
  context.mock.method(workbenchApi, "studioMessages", async (...args) => { calls.messages.push(args); return options.messages ? options.messages(...args) : []; });
  context.mock.method(workbenchApi, "plan", async id => mediaPlans.get(id) ?? planFixture());
  context.mock.method(workbenchApi, "quote", async (id, stage) => { calls.quotes.push([id,stage]); return options.quote ? options.quote(id,stage) : quoteFixture(id,stage,mediaPlans.get(id)?.shots); });
  context.mock.method(workbenchApi, "confirm", async (...args) => {
    calls.confirm++; calls.confirmArgs.push(JSON.parse(JSON.stringify(args)));
    if (options.confirm) return options.confirm(...args);
    const plan = mediaPlans.get(args[0]);
    if (options.mediaResults && plan) for(const [index,shot] of plan.shots.entries())mediaResults.push({ candidateId: 7000 + calls.confirm + index*100, kind: plan.plan.outputKind, title: "本镜实际候选", status: "AVAILABLE", taskStatus: "SUCCEEDED",
      planVersionId: plan.plan.id, shotId: shot.id, shotNo: shot.shotNo, previewUrl: `/actual-${plan.plan.outputKind.toLowerCase()}-${calls.confirm}${index?`-${index+1}`:""}.${plan.plan.outputKind === "VIDEO" ? "mp4" : "png"}`,
      thumbnailUrl: null, generatedAt: "2026-10-27T12:00:00Z", expiresAt: "2099-01-01T00:00:00Z", isDev: false });
    return {id:800,projectId:8,planVersionId:args[0],status:"QUEUED"};
  });
  context.mock.method(workbenchApi, "saveCandidate", async id => { calls.saveCandidate.push(id); return { id: 8000 + id, workType: "IMAGE", projectId: 8, isDev: false, status: "SAVED" }; });
  context.mock.method(workApi, "move", async id => { calls.move.push(id); return { id: 9001 }; });
  context.mock.method(assetApi, "get", async id => { calls.asset.push(id); return options.asset ? options.asset(id) : { asset: { id, name: `实际图片${id}`, assetType: "IMAGE", url: `/controlled-asset-${id}.png` } }; });
  context.mock.method(studioGenerationTransport, "prepare", async (id,input) => { calls.assetPlans.push([id,structuredClone(input)]); return {plan:{id:201,projectId:id,outputKind:"IMAGE",aspectRatio:input.aspectRatio,status:"DRAFT"},shots:input.items.map((item,index)=>({id:300+index,shotNo:index+1,planVersionId:201,prompt:item.prompt})),shotAssets:Object.fromEntries(input.items.map((item,index)=>[300+index,item.referenceAssetIds]))}; });
  context.mock.method(modelApi, "preferences", async () => options.preferences ?? []);
  context.mock.method(creativeApi, "history", async () => ({ candidates: [], total: 0 }));
  context.mock.method(creativeApi, "studioHistory", async (...args) => { calls.history.push(args); return options.history ? options.history(...args) : { candidates: mediaResults, total: mediaResults.length, page: args[2] ?? 1, pageSize: 12 }; });
  context.mock.method(assetApi, "list", async () => ({ list: [], total: 0 }));
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: "/studio/:projectId?", component: StudioPage }, { path: "/workbench/:projectId", component: { render: () => null } },
  ] });
  await router.push(options.path ?? "/studio/8?tab=script");
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: ++ownerSequence, nickname: "测试用户" };
  const library = useLibrary(pinia); library.loaded = true; library.projects = options.workbenchProjects ?? [{id:88,title:"工作台专属会话",workspace:"WORKBENCH"}]; library.studioProjects = options.projects ?? [8, 9].map(id => ({ id, title: `项目${id}`,workspace:"STUDIO" }));
  context.mock.method(library, "refresh", async () => {});
  const notices = []; context.mock.method(useToast(pinia), "success", text => notices.push(text));
  const host = await mountComponent(context, StudioPage, {}, { plugins: [pinia, router] });
  Object.assign(Object.getPrototypeOf(host.host), { pause() {}, load() {}, removeAttribute(name) { delete this.props[name]; } });
  await flush();
  diagnosticPageHost=host;
  return { ...host, router, session, records, storage, calls, notices, mediaPlans, mediaResults };
}

test("从管理页打开侧栏未加载的旧项目仍显示真实名称和当前选项", async context => {
  const host = await setup(context, { projects: [], lookup: async id => ({ project: { id, title: "更早的项目" } }) });
  const selector = labeled(host, "当前创作项目");
  assert.ok(selector.children.some(node => node.tag === "option" && node.props.value === 8 && textOf(node) === "更早的项目"));
  assert.equal(selector.props.value, 8);
});

test("创作总览和项目下拉只读创作空间缓存，新建项目明确归属创作空间", async context => {
  const host = await setup(context, { path: "/studio?section=overview" });
  assert.match(textOf(host.host), /项目8/);
  assert.doesNotMatch(textOf(host.host), /工作台专属会话/);
  await host.router.push("/studio/8?section=creative&tab=script"); await flush();
  const selector = labeled(host, "当前创作项目");
  assert.ok(selector.children.some(node => node.tag === "option" && node.props.value === 8));
  assert.equal(selector.children.some(node => node.tag === "option" && node.props.value === 88), false);
  assert.equal(button(host, "打开项目对话"), undefined);
  await click(button(host, "新建项目")); await click(button(host, "创建项目")); await flush();
  assert.equal(workbenchApi.create.mock.calls[0].arguments[0].workspace, "STUDIO");
});

test("误用工作台深链接进入工坊只提示原来源，不展示创作表单或转换项目", async context => {
  const host = await setup(context, { lookup: async id => ({ project: { id, title: "工作台原会话", workspace: "WORKBENCH" } }) });
  assert.match(textOf(host.host), /此会话属于工作台/);
  assert.equal(labeled(host, "剧本文本"), undefined);
  assert.equal(button(host, "保存草稿"), undefined);
  assert.equal(host.router.currentRoute.value.path, "/studio/8");
  assert.equal(host.calls.post.length, 0);
  assert.equal(host.calls.confirm, 0);
});

test("示例剧本本地识别后按已授权兼容流程编排，原生快照保存并可继续生成", async context => {
  const host = await setup(context);
  await click(button(host, "载入示例"));
  assert.match(labeled(host, "剧本文本").value, /林夏/);
  await click(button(host, "本地标记识别")); await flush();
  assert.equal(host.router.currentRoute.value.query.tab, "cast");
  assert.ok(textOf(host.host).includes("林夏"));
  await click(button(host, "进入分镜制作")); await flush();
  await click(button(host, "开始编排")); await flush();
  assert.ok(button(host, "生成视频"));
  assert.equal(button(host, "生成视频").props.disabled, false);
  assert.equal(host.nodes().some(node => node.props["aria-label"] === "当前镜头时长"), true);
  await host.router.replace("/studio/8?tab=script");await flush();await click(button(host,"保存草稿"));await flush();
  const saved=host.records.get(8).document;assert.equal(saved.originalStoryboard.provenance,"VIMIX_COMPAT");assert.equal(originalProjectionCurrent(saved),true);assert.ok(saved.shots.length>0);assert.equal(saved.shots.length,saved.originalStoryboard.shotIds.length);
  assert.equal(host.calls.post.length, 0);
  assert.equal(host.calls.confirm, 0);
});

test("搜索状态下添加资产保留新项选择，窄屏有当前素材下拉可切换", async context => {
  const host = await setup(context, { path: "/studio/8?tab=cast", document: documentFixture() });
  const search = labeled(host, "搜索设定"); search.props["onUpdate:modelValue"]("不匹配的搜索"); await flush();
  await click(labeled(host, "添加素材设定")); await flush();
  assert.equal(labeled(host, "搜索设定").value, "");
  assert.match(textOf(host.host), /未命名人物/);
  const selector = labeled(host, "当前素材设定");
  assert.ok(selector);
  assert.equal(textOf(selector.children.filter(child => child.tag === "option").at(-1)), "未命名人物");
  assert.ok(host.nodes().some(node => node.tag === "input" && node.props.maxlength === "100" && node.value === "未命名人物"));
  labeled(host, "搜索设定").props["onUpdate:modelValue"]("林夏"); await flush();
  const nameInput = host.nodes().find(node => node.tag === "input" && node.props.maxlength === "100" && node.value === "林夏");
  nameInput.props.onInput({ target: { value: "改名后的主角" } }); await flush();
  assert.ok(host.nodes().some(node => node.tag === "input" && node.props.maxlength === "100" && node.value === "改名后的主角"));
});

test("单张设定点击后在本页直接生成，不打开报价或改变影像草稿", async context => {
  const host = await setup(context, { path: "/studio/8?tab=cast", document: documentFixture() });
  await click(button(host, "创作设定图")); await flush();
  await waitFor(() => host.calls.confirm === 1);
  assert.equal(host.router.currentRoute.value.query.tab, "cast");
  assert.equal(host.calls.assetPlans.length, 1);
  const input = host.calls.assetPlans[0][1];
  const saved=host.records.get(8).document, target=saved.assets.find(asset=>asset.id===input.items[0].assetKey);
  assert.equal(input.items[0].prompt,compileAssetDesignPrompt(target,saved.assets,saved.settings.visualStyle));
  assert.match(input.items[0].prompt, /林夏/);assert.match(input.items[0].prompt,/正面、侧面、背面三个完整全身视图/);
  assert.match(input.items[0].prompt, /清晰面部特写/);assert.equal(input.aspectRatio,"2:1");assert.equal(input.items[0].aspectRatio,"2:1");
  assert.equal(host.calls.confirm,1); assert.equal(host.calls.confirmArgs[0][3],"IMAGES");
  assert.equal(labeled(host,"确认设计并生成图片"),undefined);
  assert.equal(host.storage.has(`vimix.studio.media.v1:${host.session.profile.id}:8:image`),false);
});

test("角色造型三视图合并主身份、主图和辅助引用，沿用项目风格与横向画幅，不混入配音说明", async context => {
  const document = documentFixture();
  document.settings.visualStyle = "日系动画";
  document.assets = [
    { id: "main", kind: "character", name: "林夏", description: "齐肩黑发，灰色外套", assetId: 41, imageUrl: "/main.png" },
    { id: "look", kind: "character", name: "林夏雨夜造型", identityId: "main", description: "深蓝色雨衣", lookStage: "雨夜雨衣", voiceDescription: "低沉声线", assetId: 42, imageUrl: "/old-look.png",
      referenceAssetIds: [42, 43, 44], referenceImages: ["/old-look.png", "/43.png", "/44.png"] },
  ];
  context.mock.method(assetApi, "get", async id => ({ asset: { id, assetType: "IMAGE", name: "主身份参考", url: "/main.png" } }));
  const host = await setup(context, { path: "/studio/8?tab=cast", document });
  labeled(host, "当前素材设定").props["onUpdate:modelValue"]("look"); await flush();
  await click(button(host, "创作设定图")); await flush();
  await waitFor(() => host.calls.confirm === 1);
  assert.equal(host.router.currentRoute.value.query.tab, "cast");
  assert.equal(host.calls.assetPlans.length,1);
  const submitted=host.calls.assetPlans[0][1], description=submitted.items[0].prompt;
  assert.equal(description,compileAssetDesignPrompt(document.assets[1],document.assets,document.settings.visualStyle));
  assert.match(description, /正面、侧面、背面三个完整全身视图/);assert.match(description, /日系动画/);
  assert.doesNotMatch(description, /低沉声线/);
  assert.match(description, /第一张参考图为主角色/);assert.match(description, /本造型适用阶段：雨夜雨衣/);
  assert.deepEqual(submitted.items[0].referenceAssetIds,[41,42,43,44]); assert.equal(submitted.aspectRatio,"2:1");
  assert.equal(submitted.items[0].identitySourceKey,undefined,"已有受控主身份按第一张参考提交，不额外生成主身份");
  assert.equal(host.calls.confirm,1);
});

test("图片页从本机新稿创建项目，云端文档读取不卸载或清空已有媒体描述", async context => {
  const host = await setup(context, { path: "/studio?tab=image" });
  const description = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-image");
  description.props["onUpdate:modelValue"]("新建前已写好的图片描述"); await flush();
  await click(button(host,"新建项目")); await click(button(host,"创建项目")); await flush();
  assert.equal(host.router.currentRoute.value.params.projectId,"55");
  const carried = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-image");
  assert.equal(carried.value,"新建前已写好的图片描述");
  assert.equal(host.calls.confirm,0);
});

test("先填图片视频再切分镜创建项目，非活跃媒体稿完整带入且原本机稿保留", async context => {
  const host = await setup(context, { path: "/studio?tab=image" });
  const imageInput = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-image");
  imageInput.props["onUpdate:modelValue"]("跨模块保留的图片灵感"); await flush();
  await click(button(host,"视频创作")); await flush();
  const videoInput = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-video");
  videoInput.props["onUpdate:modelValue"]("跨模块保留的视频镜头"); await flush();
  await host.router.push("/studio?section=creative&tab=script"); await flush();
  const native=nativeDocumentFixture();for(const shot of native.shots)for(const key of ["imageUrl","imageCandidateId","videoUrl","videoCandidateId"])delete shot[key];
  const importer=host.nodes().find(node=>node.tag==="input"&&node.props.accept===".json,application/json");
  await importer.props.onChange({target:{files:[{size:1000,text:async()=>JSON.stringify(native)}],value:"native.json"}});await flush();
  assert.ok(labeled(host,"导入创作项目"));await click(button(host,"替换当前草稿"));await flush();
  await host.router.push("/studio?section=creative&tab=storyboard");await flush();
  await click(button(host,"生成视频")); await click(button(host,"创建项目")); await flush();
  await waitFor(() => host.calls.confirm === 1);
  assert.equal(host.router.currentRoute.value.params.projectId,"55");
  const owner = host.session.profile.id;
  assert.equal(JSON.parse(host.storage.get(`vimix.studio.media.v1:${owner}:new:image`)).description,"跨模块保留的图片灵感");
  assert.equal(JSON.parse(host.storage.get(`vimix.studio.media.v1:${owner}:55:image`)).preparedPlanId,null);
  await host.router.push("/studio/55?section=media&tab=image"); await flush();
  assert.equal(host.nodes().find(node=>node.tag==="textarea"&&node.props.id==="studio-prompt-image").value,"跨模块保留的图片灵感");
  await click(button(host,"视频创作")); await flush();
  assert.equal(host.nodes().find(node=>node.tag==="textarea"&&node.props.id==="studio-prompt-video").value,"跨模块保留的视频镜头");
  assert.equal(host.calls.confirm,1);
  assert.ok(host.records.get(55).document.originalStoryboard);assert.equal(host.calls.confirmArgs[0][3],"DIRECT_VIDEO");
});

test("导入JSON读取期间切项目，迟到文件不在新项目打开替换确认", async context => {
  const host = await setup(context, { document: documentFixture() });
  const file = deferred();
  const input = host.nodes().find(node => node.tag === "input" && node.props.accept === ".json,application/json");
  const pending = input.props.onChange({ target: { files: [{ size: 100, text: () => file.promise }], value: "file.json" } });
  await host.router.push("/studio/9?tab=script"); await flush();
  file.resolve(JSON.stringify(documentFixture())); await pending; await flush();
  assert.equal(labeled(host, "导入创作项目"), undefined);
  assert.equal(host.router.currentRoute.value.params.projectId, "9");
});

test("TXT导入替换已有正文前在居中弹窗确认，取消不改变原剧本", async context => {
  const host = await setup(context, { document: documentFixture() });
  const before = labeled(host, "剧本文本").value;
  const input = host.nodes().find(node => node.tag === "input" && node.props.accept?.includes(".txt"));
  await input.props.onChange({ target: { files: [{ name: "new.txt", size: 100, text: async () => "【场景：车站】\n陈默：再见。" }], value: "new.txt" } }); await flush();
  assert.ok(labeled(host, "替换当前剧本"));
  assert.equal(labeled(host, "剧本文本").value, before);
  await click(button(host, "取消")); await flush();
  assert.equal(labeled(host, "剧本文本").value, before);
});

test("改动作后旧镜头不能生成，重新识别后可明确选择本地重新编排", async context => {
  const host = await setup(context, { document: documentFixture() });
  const script = labeled(host, "剧本文本");
  script.props.onInput({ target: { value: script.value.replace("把杯子放回桌面", "转身走向门口") } }); await flush();
  await host.router.push("/studio/8?tab=storyboard"); await flush();
  assert.equal(button(host, "AI 编排分镜").props.disabled, true);
  await host.router.push("/studio/8?tab=script"); await flush();
  await click(button(host, "本地标记识别")); await flush();
  const tab = host.nodes().find(node => node.props.role === "tab" && textOf(node).includes("分镜生成"));
  await click(tab); await flush();
  assert.equal(button(host, "AI 编排分镜").props.disabled, false);
  assert.equal(button(host, "生成视频").props.disabled, true);
  assert.equal(button(host,"重新编排"),undefined);assert.ok(button(host,"本地重新编排"));assert.equal(labeled(host,"重新编排分镜"),undefined);
  assert.match(textOf(host.host),/分镜待重新编排/);assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);
});

test("生成保存期间继续编辑不混用旧draft与新revision，不提交旧内容", async context => {
  const gate = deferred(); let first = true;
  const host = await setup(context, { path: "/studio/8?tab=storyboard", document: documentFixture(), put: async (path, body, records) => {
    if (first) { first = false; await gate.promise; }
    const result = { projectId: 8, revision: body.expectedRevision + 1, document: structuredClone(body.document) }; records.set(8, result); return result;
  } });
  const visual = host.nodes().find(node => node.tag === "textarea" && node.props.maxlength === "1000");
  visual.props.onInput({ target: { value: "发布时的画面" } }); await flush();
  await click(button(host, "生成视频"));
  await waitFor(() => host.calls.put.length === 1);
  assert.equal(host.calls.put.length, 1);
  visual.props.onInput({ target: { value: "保存期间继续修改的画面" } }); await flush();
  gate.resolve(); await flush();
  await waitFor(() => /已变化|草稿已更新/.test(textOf(host.host)));
  assert.equal(host.calls.quotes.length, 0); assert.equal(host.calls.confirm, 0);
  assert.equal(labeled(host,"分镜画面描述").value,"保存期间继续修改的画面");
  assert.match(textOf(host.host), /已变化|草稿已更新/);
});

test("旧项目发布响应与旧账号创建响应不导航或弹出当前项目确认", async context => {
  const published = deferred();
  const host = await setup(context, { path: "/studio/8?tab=storyboard", document: documentFixture(), post: () => published.promise });
  await click(button(host, "生成视频")); await flush();
  await waitFor(() => host.calls.post.length === 1);
  assert.equal(host.calls.post.length, 1);
  await host.router.push("/studio/9?tab=storyboard"); await flush();
  published.resolve(planFixture(8)); await flush();
  assert.equal(labeled(host, "确认并生成完整视频"), undefined);
  assert.equal(host.router.currentRoute.value.params.projectId, "9");
  const created = deferred(); context.mock.method(workbenchApi, "create", () => created.promise);
  await click(button(host, "新建项目")); await click(button(host, "创建项目"));
  host.storage.set("vimix.token", "other-account"); host.session.profile = { id: ++ownerSequence, nickname: "另一账号" }; await flush();
  created.resolve({ project: { id: 99 } }); await flush();
  assert.equal(host.router.currentRoute.value.params.projectId, "9");
});

test("手动出镜人物只修改画面资产，发布沿同revision保存并不强制旁白入画", async context => {
  const document = documentFixture();
  const actor = document.assets.find(asset => asset.kind === "character" && asset.name === "林夏"); actor.assetId = 99;
  document.shots[0].characters = []; document.shots[0].characterLooks = {};
  const host = await setup(context, { path: "/studio/8?tab=storyboard", document });
  const checkbox = labeled(host, "出镜人物 林夏"); assert.equal(checkbox.props.checked, false);
  checkbox.props.onChange(); await flush();
  assert.equal(labeled(host, "出镜人物 林夏").props.checked, true);
  await click(button(host, "提示词"));
  const shownPrompt = labeled(host, "分镜完整提示词").value;
  await click(button(host, "生成视频")); await flush();
  await waitFor(() => host.calls.confirm === 1);
  const submission = host.calls.post.find(([path]) => path.endsWith("/studio/media-plans"));
  assert.ok(submission);
  assert.equal(host.records.get(8).revision, 4);
  assert.ok(submission[1].items[0].referenceAssetIds.includes(99));
  assert.equal(submission[1].items[0].prompt, shownPrompt);
  assert.equal(host.calls.confirmArgs[0][3],"DIRECT_VIDEO");
  assert.equal(host.calls.confirm, 1);
});

test("/studio无tab默认真实项目总览，旧tab链接仍进入对应工坊", async context => {
  const host = await setup(context, { path: "/studio" });
  assert.ok(button(host, "新建创作项目")); assert.ok(labeled(host, "搜索创作项目"));
  assert.equal(labeled(host, "剧本文本"), undefined);
  assert.equal(host.nodes().some(node => node.props.id === "studio-prompt-image"), false);
  assert.match(textOf(host.host), /项目8/); assert.match(textOf(host.host), /项目9/);
  await host.router.push("/studio/8?tab=image"); await flush();
  assert.ok(host.nodes().find(node => node.props.id === "studio-prompt-image"));
  await host.router.push("/studio/8?tab=script"); await flush(); assert.ok(labeled(host, "剧本文本"));
  assert.equal(host.calls.confirm, 0);
});

test("总览创作和影像三个section共享当前项目与草稿，跨工坊保留两类输入", async context => {
  const document = documentFixture(), host = await setup(context, { path: "/studio/8?section=overview", document });
  const enterCreative = host.nodes().filter(node => node.tag === "button" && textOf(node).startsWith("进入工坊"))[0];
  await click(enterCreative); await flush();
  assert.equal(host.router.currentRoute.value.params.projectId, "8"); assert.equal(host.router.currentRoute.value.query.section, "creative");
  const revisedScript = document.script + "\n林夏望向门外。";
  labeled(host, "剧本文本").props.onInput({ target: { value: revisedScript } }); await flush();
  await host.router.push("/studio/8?section=overview"); await flush();
  const enterMedia = host.nodes().filter(node => node.tag === "button" && textOf(node).startsWith("进入工坊"))[1];
  await click(enterMedia); await flush();
  assert.equal(host.router.currentRoute.value.params.projectId, "8"); assert.equal(host.router.currentRoute.value.query.section, "media");
  const image = host.nodes().find(node => node.props.id === "studio-prompt-image"); image.props["onUpdate:modelValue"]("项目8的独立影像草稿"); await flush();
  await host.router.push("/studio/8?section=creative&tab=script"); await flush(); assert.equal(labeled(host, "剧本文本").value, revisedScript);
  await host.router.push("/studio/8?section=media&tab=image"); await flush();
  assert.equal(host.nodes().find(node => node.props.id === "studio-prompt-image").value, "项目8的独立影像草稿");
  assert.equal(host.calls.confirm, 0);
});

test("本页单镜首帧实际生成并固定后驱动视频，静态与运动提示词及参考输入独立", async context => {
  const document = documentFixture();
  document.settings.visualStyle = "国风3D动漫"; document.settings.aspectRatio = "16:9"; document.settings.durationSeconds = 15;
  document.shots = buildStoryboards(document.beats, { targetDurationSeconds: 15 });
  document.shots[0].startState = "林夏坐在桌前，手尚未碰杯"; document.shots[0].endState = "林夏已经走出咖啡店";
  document.assets = document.assets.map((asset, index) => ({ ...asset, assetId: index + 21, imageUrl: "/actual-asset-" + (index + 21) + ".png" }));
  const host = await setup(context, { path: "/studio/8?section=creative&tab=storyboard", document, mediaResults: true });
  const journalKey = `vimix.studio.shot-runs.v1:${host.session.profile.id}:8`;
  await click(button(host, "生成本镜图片"));
  await waitFor(() => host.calls.saveCandidate.length === 1 && host.records.get(8).document.shots[0].firstFrameAssetId === 9001
    && JSON.parse(host.storage.get(journalKey)).queue === null);
  assert.equal(host.router.currentRoute.value.query.section, "creative"); assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  const expectedFrame = compileFirstFramePrompt(document.shots[0], document.assets, document.settings.visualStyle);
  const imageInput = host.calls.post.find(([path, body]) => path.endsWith("/media-plan") && body.kind === "IMAGE")[1];
  assert.equal(imageInput.prompt, expectedFrame); assert.equal(imageInput.firstFrameAssetId, null); assert.equal(imageInput.aspectRatio, "16:9");
  assert.match(expectedFrame, /0 秒|0秒/); assert.match(expectedFrame, /动作尚未开始/); assert.doesNotMatch(expectedFrame, /已经走出咖啡店/);
  const refs = resolveShotAssets(document.shots[0], document.assets).map(binding => binding.assetId);
  assert.deepEqual(imageInput.referenceAssetIds, refs); assert.deepEqual(host.calls.saveCandidate, [7001]); assert.deepEqual(host.calls.move, [15001]);
  const savedShot = host.records.get(8).document.shots[0];
  assert.equal(savedShot.firstFrameUrl, "/controlled-asset-9001.png"); assert.match(savedShot.firstFrameSignature, /^[a-f0-9]{64}$/); assert.equal(savedShot.durationSeconds, 15);
  await click(labeled(host, "显示分镜视频")); await click(button(host, "生成本镜视频"));
  await waitFor(() => host.calls.confirm === 2 && JSON.parse(host.storage.get(journalKey)).queue === null);
  const videoInput = host.calls.post.find(([path]) => path.endsWith("/media-plans"))[1].items[0];
  assert.equal(videoInput.prompt, compileShotPrompt(document.shots[0], document.assets, document.settings.visualStyle));
  assert.match(videoInput.prompt, /已经走出咖啡店/); assert.equal(videoInput.durationSeconds, 15); assert.equal(videoInput.aspectRatio, "16:9");
  assert.equal(videoInput.firstFrameAssetId, 9001); assert.deepEqual(videoInput.referenceAssetIds, refs); assert.equal(videoInput.referenceAssetIds.includes(9001), false);
  assert.equal(host.calls.post.length, 2); assert.equal(host.calls.saveCandidate.length, 1);
  assert.deepEqual(host.calls.confirmArgs.map(args => args[3]), ["IMAGES", "DIRECT_VIDEO"]);
  assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  assert.equal(host.storage.has(`vimix.studio.media.v1:${host.session.profile.id}:8:image`), false);
  assert.equal(host.storage.has(`vimix.studio.media.v1:${host.session.profile.id}:8:video`), false);
});

test("影像工坊显示8种原风格且选择写入真实媒体草稿", async context => {
  const host = await setup(context, { path: "/studio/8?section=media&tab=image" });
  const radios = host.nodes().filter(node => node.props.role === "radio"); assert.equal(radios.length, 8);
  assert.deepEqual(radios.map(node => node.props["aria-label"]), IMAGE_STYLE_PRESETS.map(style => style.label));
  await click(radios[0]); await flush();
  const stored = JSON.parse(host.storage.get(`vimix.studio.media.v1:${host.session.profile.id}:8:image`));
  assert.equal(stored.style, IMAGE_STYLE_PRESETS[0].value);
  assert.equal(radios[0].children.find(node => node.tag === "img").props.src, IMAGE_STYLE_PRESETS[0].cover);
  assert.equal(host.calls.confirm, 0);
});

test("移除v2受控首帧同时清除签名版本，草稿可保存并重新读取",async context=>{
  const document=documentFixture();Object.assign(document.shots[0],{firstFrameAssetId:9001,firstFrameUrl:"/first.png",firstFrameSignature:"a".repeat(64),firstFrameSignatureVersion:2,firstFrameSource:"MANUAL"});
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document});
  await click(button(host,"移除首帧"));await flush();
  assert.equal(button(host,"移除首帧"),undefined);
  await click(button(host,"保存草稿"));await waitFor(()=>host.calls.put.length===1);
  const saved=host.records.get(8).document,shot=saved.shots[0];
  assert.equal(shot.firstFrameAssetId,undefined);assert.equal(shot.firstFrameSignature,undefined);assert.equal(shot.firstFrameSignatureVersion,undefined);
  assert.doesNotThrow(()=>readStudio(JSON.parse(JSON.stringify(saved))));assert.equal(host.calls.confirm,0);
});

test("本页native时长改短保存current但不缩原时间轴或清媒体，视频在准备/报价前明确拒绝",async context=>{
  const document=nativeDocumentFixture(),snapshot=structuredClone(document.originalStoryboard),host=await setup(context,{path:"/studio/8?tab=storyboard",document});
  const duration=labeled(host,"当前镜头时长");assert.equal(Number(duration.props.max),300);assert.equal(Number(duration.props.step),1);
  duration.props.onChange({target:{value:"3"}});await flush();await waitFor(()=>host.calls.put.length>=1);
  const saved=host.records.get(8).document;assert.equal(saved.shots[0].durationSeconds,3);assert.equal(saved.shots[0].timeline[0].endSeconds,5);
  assert.equal(saved.originalStoryboard.currentShots[0].durationSeconds,3);assert.equal(saved.originalStoryboard.currentShots[0].timeline[0].endSeconds,5);
  assert.deepEqual(saved.originalStoryboard.currentShots[0].timeline[0].nativeProof,{sourceId:7,keep:"原时间轴细节"});
  assert.equal(saved.shots[0].videoCandidateId,902);assert.equal(saved.shots[0].videoUrl,"/before-edit.mp4");assert.equal(saved.shots[0].imageCandidateId,901);
  assert.deepEqual(saved.originalStoryboard.rawShots,snapshot.rawShots);assert.deepEqual(saved.originalStoryboard.packed,snapshot.packed);assert.equal(originalProjectionCurrent(saved),true);
  assert.doesNotThrow(()=>readStudio(saved));
  await click(button(host,"生成视频"));await waitFor(()=>/需要至少 5 秒/.test(textOf(host.host)));
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);
});

test("本页native可保存300秒原时长，实际6秒模型阻止提交而不截短内容",async context=>{
  const document=nativeDocumentFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:[{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  labeled(host,"当前镜头时长").props.onChange({target:{value:"300"}});await flush();await waitFor(()=>host.calls.put.length>=1);
  const saved=host.records.get(8).document;assert.equal(saved.shots[0].durationSeconds,300);assert.equal(saved.originalStoryboard.currentShots[0].durationSeconds,300);
  assert.equal(saved.shots[0].timeline[0].endSeconds,5);assert.equal(saved.shots[0].videoCandidateId,902);assert.doesNotThrow(()=>readStudio(saved));
  assert.match(textOf(host.host),/超过当前模型 6 秒上限/);assert.equal(button(host,"生成视频").props.disabled,true);assert.equal(await click(button(host,"生成视频")),false);
  await click(labeled(host,"显示分镜视频"));await flush();assert.equal(button(host,"生成本镜视频").props.disabled,true);
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);
});

test("本页native场景/全文真实更新current，原timeline全文改写拒绝且迟到旧控件不覆盖后稿",async context=>{
  const document=nativeDocumentFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document});
  const oldVisual=labeled(host,"分镜画面描述"),before=oldVisual.value,staleVisual=oldVisual.props.onInput;
  oldVisual.props.onInput({target:{value:"试图整段替换原timeline"}});await flush();assert.match(textOf(host.host),/逐段修改/);assert.equal(labeled(host,"分镜画面描述").value,before);
  labeled(host,"分镜场景").props.onInput({target:{value:"走廊"}});await flush();await waitFor(()=>host.calls.put.length>=1);
  let saved=host.records.get(8).document;assert.equal(saved.shots[0].sceneName,"走廊");assert.equal(saved.originalStoryboard.currentShots[0].sceneName,"走廊");assert.equal(originalProjectionCurrent(saved),true);assert.equal(saved.shots[0].videoCandidateId,902);
  staleVisual({target:{value:"旧回调的整段替换"}});await flush();assert.match(textOf(host.host),/分镜已变化/);
  await click(button(host,"提示词"));await flush();const prompt="  全文手工新稿\n不反推结构  ";labeled(host,"分镜完整提示词").props.onInput({target:{value:prompt}});await flush();
  await waitFor(()=>host.records.get(8).document.shots[0].prompt===prompt);saved=host.records.get(8).document;
  assert.equal(saved.originalStoryboard.currentShots[0].prompt,prompt);assert.equal(saved.shots[0].promptOverride,true);assert.equal(saved.originalStoryboard.rawShots[0].prompt,document.originalStoryboard.rawShots[0].prompt);assert.equal(originalProjectionCurrent(saved),true);
  assert.equal(saved.shots[0].videoCandidateId,902);assert.equal(host.calls.confirm,0);
});

test("等待模型能力时native编辑改变冻结镜头，迟到生成意图不准备或确认旧输入",async context=>{
  const capability=deferred(),document=nativeDocumentFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:capability.promise});
  await click(labeled(host,"显示分镜视频"));await click(button(host,"生成本镜视频"));await flush();
  labeled(host,"当前镜头时长").props.onChange({target:{value:"6"}});await flush();
  capability.resolve([{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:30}}]);await flush();await waitFor(()=>/草稿已更新/.test(textOf(host.host)));
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);assert.equal(Number(labeled(host,"当前镜头时长").value),6);
});

test("native镜头标题旧控件回调不能写入新选中镜头",async context=>{
  const document=nativeDocumentFixture(true),host=await setup(context,{path:"/studio/8?tab=storyboard",document});
  const input=labeled(host,"镜头标题"),stale=input.props.onInput;
  await click(labeled(host,"选择分镜 2"));await flush();const current=labeled(host,"镜头标题").value;
  stale({target:{value:"旧控件迟到的标题"}});await flush();assert.equal(labeled(host,"镜头标题").value,current);assert.match(textOf(host.host),/分镜已变化/);
  assert.equal(host.calls.confirm,0);assert.equal(host.calls.post.length,0);
});

test("native镜头标题输入保留原120字符边界",async context=>{
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:nativeDocumentFixture()});assert.equal(Number(labeled(host,"镜头标题").props.maxlength),120);
});

test("分镜点击生成只提交一个DIRECT_VIDEO批次及视频模型，普通浏览和编排不会自动提交", async context => {
  const document=documentFixture();
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document,mediaResults:true});
  assert.equal(host.calls.confirm,0);
  await click(button(host,"生成视频"));await flush();
  await waitFor(()=>host.calls.confirm===1&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.post.length,1);
  assert.ok(host.calls.post[0][0].endsWith("/studio/media-plans"));
  assert.equal(host.calls.post[0][1].items.length,document.shots.length);
  assert.ok(host.calls.post[0][1].items.every(item=>item.kind==="VIDEO"));
  const planId=shotJournal(host).runs[0].planId;
  assert.deepEqual(host.calls.quotes,[[planId,"DIRECT_VIDEO"]]);
  assert.equal(host.calls.confirm,1);
  assert.equal(host.calls.confirmArgs[0][0],planId);
  assert.equal(host.calls.confirmArgs[0][2],"100");
  assert.equal(host.calls.confirmArgs[0][3],"DIRECT_VIDEO");
  assert.deepEqual(host.calls.confirmArgs[0][5],{videoModelId:12});
  assert.ok(shotJournal(host).runs.every(run=>run.planId===planId&&run.phase==="DONE"&&!run.submission));
  assert.equal(labeled(host,"确认并生成完整视频"),undefined);
  assert.equal(host.calls.saveCandidate.length,0);
  assert.equal(host.storage.has(`vimix.studio.board-submission.v1:${host.session.profile.id}:8`),false);
});

test("整条分镜提交后真实候选按本地镜头回填，修改镜头语义只隐去对应结果且不再收费", async context => {
  const document = documentFixture();
  document.script += "\n【场景：车站】\n林夏看向进站的列车。";
  const parsed = parseScreenplay(document.script); document.beats = parsed.beats; document.assets = parsed.assets;
  document.analysedScript = document.script; document.storyboardSourceScript = document.script;
  document.shots = buildStoryboards(parsed.beats, { targetDurationSeconds: 5 });
  assert.equal(document.shots.length, 2);
  let plan;
  const host = await setup(context, { path: "/studio/8?tab=storyboard", document,
    post: async (path, body) => plan = batchPlanFixture(Number(path.split("/")[4]), body.items),
    quote: async (id, stage) => {
      const mapping = shotJournal(host);
      assert.equal(mapping.queue.batchPlanId, id);
      assert.ok(mapping.runs.every(run=>run.planId===id));
      assert.deepEqual(mapping.runs.map(run=>run.shotId),document.shots.map(shot=>shot.id));
      assert.deepEqual(mapping.runs.map(run=>run.backendShotId),plan.shots.map(shot=>shot.id));
      return quoteFixture(id,stage,plan.shots);
    },
    history: async (_id, kind, page) => ({ total: plan?.shots.length??0, page, pageSize: 12, candidates: plan ? plan.shots.map((shot, index) => ({
      candidateId: 600 + index, kind:"VIDEO", title: `镜头${index + 1}真实结果`, status: "AVAILABLE", taskStatus: "SUCCEEDED",
      planVersionId: plan.plan.id, shotId: shot.id, shotNo: shot.shotNo, previewUrl: `/board-${index + 1}.mp4`,
      thumbnailUrl: null, generatedAt: "2026-10-27T00:00:00.000Z", expiresAt: "2099-01-01T00:00:00.000Z", selectedForCompose: false,
      selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, textContent: null, isDev: false,
    })) : [] }),
  });
  assert.match(textOf(host.host), /图片 0 · 视频 0/);
  await click(button(host, "生成视频")); await flush();
  await waitFor(() => host.calls.confirm === 1 && /图片 0 · 视频 2/.test(textOf(host.host))&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.confirm, 1); assert.equal(host.calls.post.length, 1);
  assert.ok(host.calls.history.some(([_id, kind]) => kind === "CANDIDATE"));
  assert.match(textOf(host.host), /图片 0 · 视频 2/);
  await click(labeled(host,"显示分镜视频"));await flush();
  await click(labeled(host, "选择分镜 2")); await flush();
  assert.ok(host.nodes().some(node => node.tag === "video" && node.props.src === "/board-2.mp4"));
  labeled(host, "分镜画面描述").props.onInput({ target: { value: "列车停稳后，林夏转身走向出口。" } }); await flush();
  assert.match(textOf(host.host), /图片 0 · 视频 1/);
  assert.equal(host.nodes().some(node => node.tag === "video" && node.props.src === "/board-2.mp4"), false);
  await click(labeled(host,"选择分镜 1"));await flush();
  assert.ok(host.nodes().some(node => node.tag === "video" && node.props.src === "/board-1.mp4"));
  assert.equal(shotJournal(host).runs.length,2);assert.equal(shotJournal(host).runs[1].phase,"DONE");
  assert.equal(host.calls.confirm, 1); assert.equal(host.calls.post.length, 1);
});

test("视频上限6秒时旧15秒镜头不自动缩短，明确本地重编排入口仍可用", async context => {
  const document = documentFixture(); document.settings.durationSeconds = 15;
  document.shots = buildStoryboards(document.beats, { targetDurationSeconds: 15 });
  assert.equal(document.shots[0].durationSeconds, 15);
  const host = await setup(context, { path: "/studio/8?tab=storyboard", document,
    preferences: [{ kind: "VIDEO", status: "OK", effective: { id: 12, maxDurationSeconds: 6 } }],
  });
  assert.equal(Number(labeled(host, "当前镜头时长").value), 15);
  assert.equal(Number(labeled(host, "当前镜头时长").props.max), 6);
  assert.equal(button(host, "生成视频").props.disabled, true);
  assert.match(textOf(host.host), /超过当前模型 6 秒上限/);
  assert.equal(await click(button(host, "生成视频")), false);
  assert.equal(host.calls.post.length, 0); assert.equal(host.calls.quotes.length, 0); assert.equal(host.calls.confirm, 0);
  assert.equal(button(host,"重新编排"),undefined);assert.ok(button(host,"本地重新编排"));assert.ok(button(host,"AI 编排分镜"));
  const shots = host.nodes().filter(node => node.tag === "button" && /^选择分镜 \d+$/.test(node.props["aria-label"] ?? ""));
  assert.ok(shots.length > 0);
  for (const shot of shots) {
    await click(shot); await flush();
    const duration = labeled(host, "当前镜头时长");
    assert.equal(Number(duration.value),15,"保留原镜长，不能把更短模型上限自动改写成新时间轴");
    assert.equal(Number(duration.props.max), 6);
  }
  assert.equal(button(host, "生成视频").props.disabled, true);assert.equal(labeled(host,"重新编排分镜"),undefined);
  assert.equal(host.calls.post.length, 0); assert.equal(host.calls.quotes.length, 0); assert.equal(host.calls.confirm, 0);
});

test("视频模型上限6秒只阻止15秒镜头的视频，本页首帧图片仍生成并固定", async context => {
  const document = documentFixture(); document.settings.durationSeconds = 15;
  document.shots = buildStoryboards(document.beats, { targetDurationSeconds: 15 });
  const host = await setup(context, { path: "/studio/8?tab=storyboard", document, mediaResults: true,
    preferences: [{ kind: "VIDEO", status: "OK", effective: { id: 12, maxDurationSeconds: 6 } }],
  });
  assert.equal(Number(labeled(host, "当前镜头时长").value), 15);
  assert.equal(button(host, "生成本镜图片").props.disabled, false);
  await click(button(host, "生成本镜图片"));
  const key = `vimix.studio.shot-runs.v1:${host.session.profile.id}:8`;
  await waitFor(() => host.calls.saveCandidate.length === 1 && host.records.get(8).document.shots[0].firstFrameAssetId === 9001
    && JSON.parse(host.storage.get(key)).queue === null);
  assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  assert.equal(host.calls.post[0][1].prompt, compileFirstFramePrompt(document.shots[0], document.assets, document.settings.visualStyle));
  assert.equal(host.calls.post[0][1].kind, "IMAGE"); assert.equal(host.calls.post[0][1].firstFrameAssetId, null);
  await click(labeled(host, "显示分镜视频")); await flush();
  assert.equal(button(host, "生成本镜视频").props.disabled, true);
  assert.equal(await click(button(host, "生成本镜视频")), false);
  assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  assert.equal(Number(labeled(host, "当前镜头时长").value), 15);
  assert.equal(host.calls.post.length, 1); assert.equal(host.calls.quotes.length, 1); assert.equal(host.calls.confirm, 1);
  assert.equal(host.calls.confirmArgs[0][3], "IMAGES");
});

test("分镜提交响应未知后切项目和修改内容，只用持久化原参数核实一次请求", async context=>{
  let attempts=0;const document=documentFixture();
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document,confirm:async()=>{
    if(++attempts===1)throw Error("响应中断");
    const plan=[...host.mediaPlans.values()][0];
    for(const shot of plan.shots)host.mediaResults.push({candidateId:600+shot.shotNo,kind:"VIDEO",status:"AVAILABLE",taskStatus:"SUCCEEDED",planVersionId:plan.plan.id,shotId:shot.id,shotNo:shot.shotNo,previewUrl:`/recovered-${shot.shotNo}.mp4`,expiresAt:"2099-01-01T00:00:00Z",isDev:false});
    return {id:800,status:"QUEUED"};
  }});
  await click(button(host,"生成视频"));await flush();
  const key=shotJournalKey(host);
  await waitFor(()=>host.calls.confirm===1&&shotJournal(host)?.runs[0]?.submission&&!!button(host,"继续原队列"));
  const original=structuredClone(host.calls.confirmArgs[0]);
  const receipt=structuredClone(shotJournal(host).runs[0].submission);
  assert.equal(receipt.key,original[1]);assert.equal(receipt.stage,"DIRECT_VIDEO");
  await host.router.push("/studio/9?tab=storyboard");await flush();
  assert.equal(button(host,"继续原队列"),undefined);
  await host.router.push("/studio/8?tab=storyboard");await flush();
  assert.equal(host.calls.confirm,1);assert.deepEqual(shotJournal(host).runs[0].submission,receipt);
  const visual=host.nodes().find(node=>node.tag==="textarea"&&node.props.maxlength==="1000");
  visual.props.onInput({target:{value:"核实前的新画面描述"}});await flush();
  await click(button(host,"继续原队列"));await flush();
  await waitFor(()=>/原队列的镜头或首帧已变化/.test(textOf(host.host)));
  assert.equal(host.calls.confirm,1);assert.deepEqual(shotJournal(host).runs[0].submission,receipt);
  visual.props.onInput({target:{value:document.shots[0].visual}});await flush();
  await click(button(host,"继续原队列"));await flush();
  await waitFor(()=>host.calls.confirm===2&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.confirm,2);assert.deepEqual(host.calls.confirmArgs[1],original);
  assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);assert.equal(host.storage.has(key),true);
  assert.ok(shotJournal(host).runs.every(run=>run.phase==="DONE"&&!run.submission));
});

test("分镜生成在费用参数读取期间编辑，不提交迟到参数", async context=>{
  const estimate=deferred();
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:documentFixture(),quote:()=>estimate.promise});
  await click(button(host,"生成视频"));await flush();
  await waitFor(()=>host.calls.quotes.length===1);
  assert.equal(host.calls.quotes.length,1);
  const visual=host.nodes().find(node=>node.tag==="textarea"&&node.props.maxlength==="1000");
  visual.props.onInput({target:{value:"参数读取时修改的画面"}});await flush();
  const plan=[...host.mediaPlans.values()][0];
  estimate.resolve(quoteFixture(plan.plan.id,"DIRECT_VIDEO",plan.shots));await flush();
  await waitFor(()=>/分镜或首帧已变化/.test(textOf(host.host)));
  assert.equal(host.calls.confirm,0);assert.match(textOf(host.host),/分镜或首帧已变化/);
  assert.equal(labeled(host,"分镜画面描述").value,"参数读取时修改的画面");
  assert.ok(shotJournal(host).runs.every(run=>run.phase==="PREPARED"&&!run.submission));
});

test("分镜批次报价读取期间切项目，迟到报价不写入新项目或创建提交收据",async context=>{
  const estimate=deferred();
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:documentFixture(),quote:()=>estimate.promise});
  await click(button(host,"生成视频"));await waitFor(()=>host.calls.quotes.length===1);
  const original=structuredClone(shotJournal(host)),plan=[...host.mediaPlans.values()][0];
  await host.router.push("/studio/9?tab=storyboard");await flush();
  estimate.resolve(quoteFixture(plan.plan.id,"DIRECT_VIDEO",plan.shots));await flush();
  assert.equal(host.calls.confirm,0);assert.equal(host.calls.post.length,1);
  assert.equal(host.storage.has(shotJournalKey(host,9)),false);
  assert.deepEqual(shotJournal(host),original);
  assert.ok(original.runs.every(run=>run.phase==="PREPARED"&&!run.submission));
  assert.equal(host.router.currentRoute.value.params.projectId,"9");assert.deepEqual(host.notices,[]);
});

test("批次报价读取失败保持原方案，继续队列核实价格后只提交一次",async context=>{
  let estimates=0;
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:documentFixture(),mediaResults:true,
    quote:async(id,stage)=>{if(++estimates===1)throw Error("费用读取中断");return quoteFixture(id,stage,host.mediaPlans.get(id).shots);}});
  await click(button(host,"生成视频"));await waitFor(()=>!!button(host,"继续原队列")&&/费用读取中断/.test(textOf(host.host)));
  const original=structuredClone(shotJournal(host));
  assert.equal(host.calls.confirm,0);assert.equal(host.calls.post.length,1);
  assert.ok(original.runs.every(run=>run.phase==="PREPARED"&&!run.submission));
  await click(button(host,"继续原队列"));await waitFor(()=>host.calls.confirm===1&&shotJournal(host)?.queue===null);
  assert.deepEqual(host.calls.quotes,[[original.queue.batchPlanId,"DIRECT_VIDEO"],[original.queue.batchPlanId,"DIRECT_VIDEO"]]);
  assert.equal(host.calls.post.length,1);assert.equal(host.calls.confirmArgs[0][0],original.queue.batchPlanId);
  assert.equal(host.calls.confirmArgs[0][2],"100");assert.deepEqual(host.calls.confirmArgs[0][5],{videoModelId:12});
});

test("运行任务阻止新分镜生成，明确费用错误不留下未知提交记录",async context=>{
  let running=true;
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:documentFixture(),messages:()=>running?[{task:{id:9,planVersionId:199,status:"RUNNING",generationStage:"DIRECT_VIDEO",candidates:[]}}]:[],confirm:async()=>{throw new ApiError("CREDIT_SHORTFALL","积分不足",400,null,"");}});
  await click(button(host,"生成视频"));await flush();
  await waitFor(()=>/当前任务仍在执行/.test(textOf(host.host)));
  assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);
  running=false;await click(button(host,"继续原队列")??button(host,"生成视频"));await flush();
  await waitFor(()=>host.calls.confirm===1&&/积分不足/.test(textOf(host.host)));
  assert.equal(host.calls.confirm,1);
  assert.ok(shotJournal(host).runs.every(run=>!run.submission));
  assert.equal(shotJournal(host).runs[0].phase,"FAILED");
  assert.equal(host.storage.has(`vimix.studio.board-submission.v1:${host.session.profile.id}:8`),false);
});

test("分镜提交完成后切换页面不被旧提示覆盖，保留原项目收据并只读原任务恢复",async context=>{
  const submitted=deferred();let accepted=false;
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:documentFixture(),confirm:()=>submitted.promise,
    messages:projectId=>accepted&&projectId===8?[{task:{id:800,planVersionId:host.calls.confirmArgs[0][0],status:"RUNNING",generationStage:"DIRECT_VIDEO",candidates:[]}}]:[]});
  await click(button(host,"生成视频"));await flush();await waitFor(()=>host.calls.confirm===1);assert.equal(host.calls.confirm,1);
  const key=shotJournalKey(host),original=structuredClone(shotJournal(host));
  await host.router.push("/studio/9?tab=storyboard");await flush();
  accepted=true;submitted.resolve({id:800,status:"QUEUED"});await flush();
  assert.deepEqual(JSON.parse(host.storage.get(key)),original);assert.deepEqual(host.notices,[]);
  assert.equal(host.storage.has(shotJournalKey(host,9)),false);
  assert.equal(host.router.currentRoute.value.params.projectId,"9");
  await host.router.push("/studio/8?tab=storyboard");await flush();
  await waitFor(()=>shotJournal(host).runs.every(run=>run.phase==="SUBMITTED"&&!run.submission));
  assert.equal(host.calls.confirm,1);assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);
  assert.equal(shotJournal(host).queue.batchPlanId,original.queue.batchPlanId);
});

test("本机单张设定点击生成后创建项目，保存草稿并恢复原生成意图",async context=>{
  const host=await setup(context,{path:"/studio?section=creative&tab=script"});
  await click(button(host,"载入示例"));await click(button(host,"本地标记识别"));await flush();
  await click(button(host,"创作设定图"));await flush();
  assert.ok(labeled(host,"新建创作项目"));assert.equal(host.calls.confirm,0);
  await click(button(host,"创建项目"));await flush();
  await waitFor(()=>host.calls.confirm===1);
  assert.equal(host.router.currentRoute.value.params.projectId,"55");
  assert.equal(host.router.currentRoute.value.query.tab,"cast");
  assert.equal(host.calls.assetPlans.length,1);assert.equal(host.calls.assetPlans[0][0],55);
  assert.equal(host.calls.confirm,1);
});

const nativeCalibrationFixture=()=>makeStudioCalibrationFixture({emptyStudio,parseScreenplay,projectOriginalShots,originalEditorFingerprint});
const calibrationPreferences=[{kind:"TEXT",selectedModelId:3,reasoningEffort:"medium",options:[{id:3,code:"isolated-calibration-fixture",kind:"TEXT",displayName:"隔离文字模型",isDev:false,priceReady:true,priceVersionId:7,reasoningEfforts:["medium"]}]}];
async function mockCalibrationTransport(context,{raw=calibrationReply(),run:customRun}={}){
  const {studioAiTransport}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts"),calls={quote:[],run:[],get:[],recent:[]};let latest;
  context.mock.method(studioAiTransport,"quote",async(id,input)=>{calls.quote.push([id,structuredClone(input)]);return{...input,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};});
  context.mock.method(studioAiTransport,"run",async(id,input)=>{calls.run.push([id,structuredClone(input)]);latest=customRun?await customRun(id,input):{taskId:751,projectId:id,operation:input.operation,clientRequestId:input.clientRequestId,sourceRevision:input.expectedRevision,sourceScript:input.originalRequest.sourceScript,status:"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,result:{originalResponse:raw},originalRequest:structuredClone(input.originalRequest),errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z"};return latest;});
  context.mock.method(studioAiTransport,"get",async(id,taskId)=>{calls.get.push([id,taskId]);return latest;});
  context.mock.method(studioAiTransport,"recent",async(id)=>{calls.recent.push(id);return[];});return calls;
}
function captureDownload(context){
  const blobs=[],downloads=[];context.mock.method(URL,"createObjectURL",blob=>{blobs.push(blob);return`blob:test-${blobs.length}`;});context.mock.method(URL,"revokeObjectURL",()=>{});
  window.document={createElement:tag=>{assert.equal(tag,"a");return{href:"",download:"",click(){downloads.push({href:this.href,name:this.download});}};}};
  return{blobs,downloads};
}

test("真实分镜页全片校准独立走TR文字任务，主动apply保留raw/pack/媒体且不要求本地备份",async context=>{
  const ai=await mockCalibrationTransport(context),document=nativeCalibrationFixture(),before=structuredClone(document);
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:calibrationPreferences});
  await click(button(host,"校准全片素材与场景"));await waitFor(()=>!!button(host,"开始校准")&&!button(host,"开始校准").props.disabled);
  assert.equal(ai.run.length,0);await click(button(host,"开始校准"));await waitFor(()=>!!button(host,"应用到当前草稿")&&!button(host,"应用到当前草稿").props.disabled);
  assert.equal(ai.run.length,1);assert.equal(ai.run[0][1].operation,"ORIGINAL_STORYBOARD_CALIBRATION");assert.match(ai.run[0][1].originalRequest.system,/全片连续性与参考素材校准员/);assert.equal("outputContract"in ai.run[0][1].originalRequest,false);
  assert.equal(host.records.get(8).document.shots[0].startState,before.shots[0].startState);assert.equal(host.calls.confirm,0);
  await click(button(host,"应用到当前草稿"));await waitFor(()=>host.records.get(8).document.shots[0].startState===calibrationAfterState);
  const saved=host.records.get(8).document;assert.deepEqual(saved.originalStoryboard.rawShots,before.originalStoryboard.rawShots);assert.deepEqual(saved.originalStoryboard.packed,before.originalStoryboard.packed);assert.equal(saved.originalStoryboard.responseText,before.originalStoryboard.responseText);
  assert.equal(saved.storyboardBackup,undefined);assert.equal(originalProjectionCurrent(saved),true);assert.equal(saved.calibrationRecords[0].operation,"ORIGINAL_STORYBOARD_CALIBRATION");
  for(const field of ["imageUrl","videoUrl","imageCandidateId","videoCandidateId","firstFrameAssetId","firstFrameUrl","firstFrameSignature","firstFrameSignatureVersion","firstFrameSource"])assert.equal(saved.shots[0][field],before.shots[0][field]);
  assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.post.length,0);assert.equal(ai.run.length,1);
});

test("真实分镜JSON入口输出原Wv四字段和原native，不触发AI或项目ZIP接口",async context=>{
  const ai=await mockCalibrationTransport(context),document=nativeCalibrationFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:calibrationPreferences});
  const downloads=captureDownload(context);await click(button(host,"导出分镜 JSON"));await waitFor(()=>downloads.blobs.length===1);
  const payload=JSON.parse(await downloads.blobs[0].text());assert.deepEqual(Object.keys(payload),["project","script","visualStyle","storyboards"]);assert.equal(payload.project,"项目8");assert.equal(payload.script,document.script);assert.equal(typeof payload.visualStyle,"object");
  assert.deepEqual(payload.storyboards[0].nativeEvidence,{sourceOrder:[3,1,2],text:"未知原生字段逐字保留"});assert.equal(payload.storyboards[0].videoTaskId,"real-upstream-video");assert.equal(payload.storyboards[0].imageUrl,"/controlled.png");assert.equal(downloads.downloads[0].name,"分镜-项目8-全文.json");
  assert.equal(ai.quote.length,0);assert.equal(ai.run.length,0);assert.equal(host.calls.post.length,0);assert.equal(host.calls.confirm,0);
});

test("真实PR导出读取原任务回包，在用户随后修改native标题后仍保留校准证据且无新费用",async context=>{
  const ai=await mockCalibrationTransport(context),host=await setup(context,{path:"/studio/8?tab=storyboard",document:nativeCalibrationFixture(),preferences:calibrationPreferences});
  await click(button(host,"校准全片素材与场景"));await waitFor(()=>!!button(host,"开始校准")&&!button(host,"开始校准").props.disabled);await click(button(host,"开始校准"));await waitFor(()=>!!button(host,"应用到当前草稿")&&!button(host,"应用到当前草稿").props.disabled);
  await click(button(host,"应用到当前草稿"));await waitFor(()=>host.records.get(8).document.calibrationRecords?.length===1);await click(button(host,"稍后查看"));await flush();
  const title=labeled(host,"镜头标题");assert.ok(title);title.props.onInput({target:{value:"用户校准后改的标题"}});await flush();
  const downloads=captureDownload(context),quoteCount=ai.quote.length;await click(button(host,"导出校准记录"));await waitFor(()=>downloads.blobs.length===1);
  const payload=JSON.parse(await downloads.blobs[0].text());assert.deepEqual(Object.keys(payload),["projectId","attempts"]);assert.equal(payload.projectId,"8");assert.equal(payload.attempts.length,1);assert.equal(payload.attempts[0].content,calibrationReply());assert.equal(downloads.downloads[0].name,"全片校准记录.json");
  assert.deepEqual(ai.get.at(-1),[8,751]);assert.equal(ai.quote.length,quoteCount);assert.equal(ai.run.length,1);assert.equal(host.calls.confirm,0);assert.equal(host.calls.post.length,0);
});

function descriptionDocumentFixture(locked=true){
  const document=emptyStudio();document.script="林夏走进客厅。";document.analysedScript=document.script;document.beats=parseScreenplay(document.script).beats;document.settings.visualStyle="国风3D动漫";
  document.assets=[{id:"description-char",kind:"character",name:"林夏",description:"年轻女性，蓝色外套。",identityLocked:locked,assetId:11,imageUrl:"/original-portrait.png",referenceImages:["/ref.png"],referenceAssetIds:[12],voiceDescription:"用户原固定声线",imageSource:"UPLOAD"},
    {id:"description-room",kind:"scene",name:"客厅",description:"原客厅布景。"}];return document;
}
async function mockDescriptionTransport(context,{running=false}={}){
  const {studioAiTransport}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts"),calls={quote:[],run:[],get:[]};let latest;
  const raw=JSON.stringify({characters:[{name:"林夏",description:"模型优化的完整静态角色外观。"}],scenes:[],props:[]});
  context.mock.method(studioAiTransport,"quote",async(id,input)=>{calls.quote.push([id,structuredClone(input)]);return{...input,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};});
  context.mock.method(studioAiTransport,"run",async(id,input)=>{calls.run.push([id,structuredClone(input)]);const target=input.originalRequest.input.target;
    latest={taskId:752,projectId:id,operation:input.operation,clientRequestId:input.clientRequestId,sourceRevision:input.expectedRevision,sourceScript:input.originalRequest.sourceScript,status:running?"RUNNING":"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,
      targetAsset:{id:target.id,kind:"character",name:target.name,description:target.description},originalRequest:structuredClone(input.originalRequest),result:running?null:{originalResponse:raw},errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z"};return latest;});
  context.mock.method(studioAiTransport,"get",async(id,taskId)=>{calls.get.push([id,taskId]);return latest;});
  context.mock.method(studioAiTransport,"recent",async()=>latest?[latest]:[]);
  return{calls,finish(){latest={...latest,status:"SUCCEEDED",result:{originalResponse:raw}};}};
}

test("真实设定页锁定有图声线角色按原优化，关闭期间改剧本风格和成品图后仍只应用用户编辑描述",async context=>{
  const api=await mockDescriptionTransport(context,{running:true}),document=descriptionDocumentFixture(),host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:calibrationPreferences});
  const optimize=button(host,"AI优化描述");assert.ok(optimize);assert.equal(optimize.props.disabled,false);await click(optimize);await waitFor(()=>!!button(host,"优化描述")&&!button(host,"优化描述").props.disabled);
  await click(button(host,"优化描述"));await waitFor(()=>!!button(host,"稍后查看"));assert.equal(api.calls.run.length,1);assert.equal(api.calls.run[0][1].operation,"ORIGINAL_ASSET_DESCRIPTION");assert.equal(api.calls.run[0][1].targetAssetId,"description-char");assert.equal(api.calls.run[0][1].originalRequest.outputContract.assetKind,"characters");
  await click(host.nodes().find(node=>node.props["aria-label"]==="关闭"));await host.router.replace("/studio/8?tab=script");await flush();labeled(host,"剧本文本").props.onInput({target:{value:"用户在等待期间重写的剧本。"}});labeled(host,"自定义剧本视觉风格").props.onInput({target:{value:"用户在等待期间改成纸雕风格。"}});await click(button(host,"保存草稿"));await flush();
  await host.router.replace("/studio/8?tab=cast");await flush();await click(button(host,"解锁设定"));await click(host.nodes().filter(node=>node.tag==="button"&&textOf(node).trim()==="解锁设定").at(-1));await flush();
  context.mock.method(assetApi,"upload",async()=>({asset:{id:99,assetType:"IMAGE",url:"/late-uploaded-portrait.png"}}));
  await labeled(host,"上传设定成品图").props.onChange({target:{files:[{name:"portrait.png",type:"image/png"}],value:"portrait.png"}});await flush();
  const voice=host.nodes().find(node=>node.tag==="textarea"&&String(node.props.placeholder).startsWith("声线、语气、语速"));assert.ok(voice);voice.props.onInput({target:{value:"等待期间用户调整的固定声线"}});await flush();await click(button(host,"固定设定"));
  api.finish();await click(button(host,"AI优化描述"));await waitFor(()=>!!button(host,"应用描述")&&!button(host,"应用描述").props.disabled);
  const preview=labeled(host,"优化后的素材描述");assert.ok(preview);preview.props.onInput({target:{value:"  用户在预览中亲自改好的角色描述。  "}});await flush();
  assert.equal(labeled(host,"AI任务原文快照"),undefined);await click(button(host,"应用描述"));await waitFor(()=>host.records.get(8).document.assets[0].description==="用户在预览中亲自改好的角色描述。");
  const saved=host.records.get(8).document,target=saved.assets[0];assert.equal(saved.script,"用户在等待期间重写的剧本。");assert.equal(saved.settings.visualStyle,"用户在等待期间改成纸雕风格。");assert.equal(target.identityLocked,true);assert.equal(target.assetId,99);assert.equal(target.imageUrl,"/late-uploaded-portrait.png");assert.equal(target.voiceDescription,"等待期间用户调整的固定声线");assert.deepEqual(target.referenceAssetIds,[12]);assert.deepEqual(target.referenceImages,["/ref.png"]);assert.deepEqual(saved.assets[1],document.assets[1]);
  assert.equal(api.calls.run.length,1);assert.equal(api.calls.quote.length,1);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.post.length,0);assert.ok(host.notices.includes("AI描述已应用"));
});

test("真实设定页优化后用户改目标原描述，读取旧任务只展示拒绝覆盖且无第二次收费",async context=>{
  const api=await mockDescriptionTransport(context),host=await setup(context,{path:"/studio/8?tab=cast",document:descriptionDocumentFixture(false),preferences:calibrationPreferences});
  await click(button(host,"AI优化描述"));await waitFor(()=>!!button(host,"优化描述")&&!button(host,"优化描述").props.disabled);await click(button(host,"优化描述"));await waitFor(()=>!!button(host,"应用描述")&&!button(host,"应用描述").props.disabled);await click(host.nodes().find(node=>node.props["aria-label"]==="关闭"));
  labeled(host,"设定描述").props.onInput({target:{value:"用户后来改好的目标原描述"}});await flush();await click(button(host,"AI优化描述"));await flush();
  const history=host.nodes().find(node=>node.tag==="button"&&String(node.props.class)==="history-row"&&textOf(node).includes("#752"));assert.ok(history);await click(history);await waitFor(()=>/目标设定.*已变化/.test(textOf(host.body)));
  assert.equal(button(host,"应用描述").props.disabled,true);assert.equal(labeled(host,"优化后的素材描述"),undefined);assert.equal(api.calls.run.length,1);assert.equal(host.calls.confirm,0);
  await click(host.nodes().find(node=>node.props["aria-label"]==="关闭"));assert.equal(labeled(host,"设定描述").props.value,"用户后来改好的目标原描述");
});

async function saveStoryboardPage(host){
  await host.router.replace("/studio/8?tab=script");await flush();await click(button(host,"保存草稿"));await flush();
  const saved=structuredClone(host.records.get(8).document);await host.router.replace("/studio/8?tab=storyboard");await flush();return saved;
}
async function rebuildLocalPage(host){
  await click(button(host,"本地重新编排"));assert.ok(labeled(host,"重新编排分镜"));await click(button(host,"重新编排"));await waitFor(()=>host.nodes().some(node=>node.props["aria-label"]==="当前镜头时长"));await flush();return saveStoryboardPage(host);
}

test("真实兼容页本地重编排后原生编辑移动拆分删除保存重读，恢复完整旧原快照与媒体",async context=>{
  const original=nativeDocumentFixture(true),host=await setup(context,{path:"/studio/8?tab=storyboard",document:original,preferences:[{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  const built=await rebuildLocalPage(host);assert.equal(built.originalStoryboard.provenance,"VIMIX_COMPAT");assert.equal(originalProjectionCurrent(built),true);assert.ok(built.shots.every(shot=>shot.durationSeconds<=6));assert.deepEqual(built.storyboardBackup.originalStoryboard,original.originalStoryboard);assert.deepEqual(built.storyboardBackup.shots,original.shots);
  const raw=structuredClone(built.originalStoryboard.rawShots),packed=structuredClone(built.originalStoryboard.packed),reply=built.originalStoryboard.responseText;
  labeled(host,"当前镜头运镜").props.onInput({target:{value:"用户兼容编辑缓慢推近"}});await flush();const edited=await saveStoryboardPage(host);assert.equal(edited.shots[0].camera,"用户兼容编辑缓慢推近");assert.equal(edited.originalStoryboard.currentShots[0].timeline[0].camera,"用户兼容编辑缓慢推近");assert.equal(originalProjectionCurrent(edited),true);
  const first=edited.shots[0].id;await click(labeled(host,"下移分镜 1"));const moved=await saveStoryboardPage(host);assert.equal(moved.shots[1].id,first);assert.deepEqual(moved.originalStoryboard.shotIds,moved.shots.map(shot=>shot.id));assert.equal(originalProjectionCurrent(moved),true);
  const duration=moved.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0);await click(button(host,"新增分镜"));const split=await saveStoryboardPage(host);assert.equal(split.shots.length,moved.shots.length+1);assert.equal(split.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0),duration);assert.equal(originalProjectionCurrent(split),true);
  await click(labeled(host,"删除分镜 2"));assert.match(textOf(host.body),/已生成文件、服务器任务及计费记录保留/);await click(button(host,"删除分镜"));const deleted=await saveStoryboardPage(host);assert.equal(deleted.shots.length,moved.shots.length);assert.equal(originalProjectionCurrent(deleted),true);assert.deepEqual(deleted.originalStoryboard.rawShots,raw);assert.deepEqual(deleted.originalStoryboard.packed,packed);assert.equal(deleted.originalStoryboard.responseText,reply);
  await host.router.push("/studio/9?tab=storyboard");await flush();await host.router.push("/studio/8?tab=storyboard");await flush();assert.equal(Number(labeled(host,"当前镜头时长").value),deleted.shots[0].durationSeconds);
  await click(button(host,"恢复分镜备份"));await click(button(host,"恢复备份"));const restored=await saveStoryboardPage(host);assert.deepEqual(restored.originalStoryboard,original.originalStoryboard);assert.deepEqual(restored.shots,original.shots);assert.equal(originalProjectionCurrent(restored),true);assert.equal(host.calls.confirm,0);assert.equal(host.calls.post.length,0);
});

test("真实兼容本地编排采用6秒能力后只提交DIRECT_VIDEO视频，原文和native保持一致",async context=>{
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document:documentFixture(),mediaResults:true,preferences:[{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  const built=await rebuildLocalPage(host);assert.equal(built.originalStoryboard.provenance,"VIMIX_COMPAT");assert.ok(built.shots.every(shot=>shot.durationSeconds<=6));assert.equal(button(host,"生成视频").props.disabled,false);await click(button(host,"生成视频"));await waitFor(()=>host.calls.confirm===1&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.post.length,1);assert.ok(host.calls.post[0][0].endsWith("/studio/media-plans"));assert.equal(host.calls.post[0][1].items.length,built.shots.length);assert.ok(host.calls.post[0][1].items.every(item=>item.kind==="VIDEO"&&item.durationSeconds<=6));assert.ok(host.calls.quotes.every(([,stage])=>stage==="DIRECT_VIDEO"));assert.equal(host.calls.confirmArgs[0][3],"DIRECT_VIDEO");assert.equal(host.calls.assetPlans.length,0);
});

async function mockCompatibleStoryboardTransport(context,getDocument){
  const {studioAiTransport}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts"),calls={run:[],quote:[],get:[]};let latest;
  context.mock.method(studioAiTransport,"quote",async(id,input)=>{calls.quote.push([id,structuredClone(input)]);return{...input,modelName:"兼容文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};});
  context.mock.method(studioAiTransport,"run",async(id,input)=>{calls.run.push([id,structuredClone(input)]);const source=structuredClone(getDocument()),characters=source.assets.filter(asset=>asset.kind==="character"&&!asset.identityId).map(asset=>asset.name);
    const shots=source.beats.map((beat,index)=>({title:`兼容镜头${index+1}`,scene:beat.sceneName||source.assets.find(asset=>asset.kind==="scene")?.name||"客厅",visual:beat.text,durationSeconds:6,characters,props:[],startState:`${characters[0]}在${beat.sceneName||"客厅"}，姿态未知`,endState:`${characters[0]}在${beat.sceneName||"客厅"}，姿态与持物未知`,transition:"rebuild",shotSize:"中景",camera:"固定",sources:[{beatId:beat.id,start:0,end:beat.text.length,startSeconds:0,endSeconds:6}]}));
    latest={taskId:753,projectId:id,operation:input.operation,clientRequestId:input.clientRequestId,sourceRevision:input.expectedRevision,sourceScript:source.script,status:"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,result:{shots,warnings:[],modelResponse:JSON.stringify({shots}),compatibility:{version:1,origin:"VIMIX_COMPAT",operation:input.operation,stage:"DIRECT",planningDurationSeconds:15,maxShotDurationSeconds:6,videoCapabilityKnown:true,sourceScope:{assets:source.assets,settings:source.settings,shots:source.shots}}},errorCode:null,errorMessage:null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z"};return latest;});
  context.mock.method(studioAiTransport,"get",async(id,taskId)=>{calls.get.push([id,taskId]);return latest;});context.mock.method(studioAiTransport,"recent",async()=>latest?[latest]:[]);return calls;
}

test("真实15秒兼容AI结果主动应用后生成native快照，可直接编辑且旧稿与原modelResponse保留",async context=>{
  let host;const ai=await mockCompatibleStoryboardTransport(context,()=>host.records.get(8).document),document=documentFixture();document.settings.inference={template:"短剧专用15秒分镜",preferredDuration:15,stateReviewMode:"fast"};
  host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:[...calibrationPreferences,{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  await click(button(host,"AI 编排分镜"));await waitFor(()=>!!button(host,"生成分镜")&&!button(host,"生成分镜").props.disabled);await click(button(host,"生成分镜"));await waitFor(()=>!!button(host,"应用到当前草稿")&&!button(host,"应用到当前草稿").props.disabled);
  assert.equal(ai.run.length,1);assert.equal(ai.run[0][1].operation,"STORYBOARD");assert.ok(labeled(host,"原始模型回复"));assert.equal(host.records.get(8).document.originalStoryboard,undefined);
  await click(button(host,"应用到当前草稿"));await waitFor(()=>host.records.get(8).document.originalStoryboard?.provenance==="VIMIX_COMPAT");await click(button(host,"稍后查看"));
  const saved=host.records.get(8).document;assert.equal(originalProjectionCurrent(saved),true);assert.ok(saved.shots.every(shot=>shot.durationSeconds===6));assert.deepEqual(saved.storyboardBackup.shots,JSON.parse(JSON.stringify(document.shots)));assert.match(saved.originalStoryboard.responseText,/modelResponse/);
  labeled(host,"当前镜头景别").props.onInput({target:{value:"用户改成近景"}});await flush();const edited=await saveStoryboardPage(host);assert.equal(edited.originalStoryboard.currentShots[0].timeline[0].shotSize,"用户改成近景");assert.equal(originalProjectionCurrent(edited),true);assert.equal(ai.run.length,1);assert.equal(host.calls.confirm,0);
});

test("真实兼容镜头改3秒同步缩放native时间轴，保存后仍受6秒模型上限约束",async context=>{
  const source=documentFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document:source,preferences:[{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  const before=await rebuildLocalPage(host);assert.equal(Number(labeled(host,"当前镜头时长").props.max),6);labeled(host,"当前镜头时长").props.onChange({target:{value:"3"}});await flush();const after=await saveStoryboardPage(host);
  assert.equal(after.shots[0].durationSeconds,3);assert.equal(after.shots[0].timeline.at(-1).endSeconds,3);assert.equal(after.originalStoryboard.currentShots[0].durationSeconds,3);assert.equal(after.originalStoryboard.currentShots[0].timeline.at(-1).endSeconds,3);assert.equal(originalProjectionCurrent(after),true);
  const sourceRanges=shot=>shot.timeline.map(({startSeconds,endSeconds,...piece})=>piece);assert.deepEqual(sourceRanges(after.shots[0]),sourceRanges(before.shots[0]));assert.equal(host.calls.confirm,0);
});
