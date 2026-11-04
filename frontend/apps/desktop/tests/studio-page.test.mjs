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
const { studioVideoPrompt } = await server.ssrLoadModule("/src/creation/studio-video-input.ts");
const { bindStudioVideoPrompts, studioVideoPromptIsCurrent } = await server.ssrLoadModule("/src/creation/studio-video-prompt-source.ts");
const { studioAiTransport } = await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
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
  assert.ok(predicate(), "expected studio page state was not rendered in time: "+(diagnosticPageHost?textOf(diagnosticPageHost.host).slice(-3500):""));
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
/** Media contract cases start after authored settings and prompt stages completed. */
function mediaReady(document,{body=true}={}) {
  document.assets.forEach((asset,index)=>Object.assign(asset,{assetId:asset.assetId??(1200+index),imageUrl:asset.imageUrl||`/finished-setting-${index}.png`,imageSource:asset.imageSource??"LIBRARY"}));
  if(body){
    document.shots=bindStudioVideoPrompts(document,document.shots.map(shot=>({...shot,
      videoPrompt:studioVideoPrompt(document,{...shot,videoPrompt:undefined,videoPromptSourceKey:undefined}),
      firstFrameDecision:{mode:"DIRECT",reason:"本镜由完整设定图和专属正文驱动"}})));
  }
  return document;
}
const studioMediaPreferences = (maxDurationSeconds = 30) => [
  {kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds,videoInputCapabilities:{
    firstFrame:true,maxReferenceImages:9,referenceImagesWithFirstFrame:true,referenceImagesWithoutFirstFrame:true,
  }}},
  {kind:"IMAGE",status:"OK",effective:{id:11,maxImageInputImages:9}},
];
async function studioShotSignature(document,shot,{frame=false}={}) {
  const position=document.shots.findIndex(item=>item.id===shot.id);
  let start=position;
  while(start>0&&document.shots[start].transition==="continue")start--;
  const chain=document.shots.slice(start,position+1).map(item=>{
    const {title,imageUrl,videoUrl,videoAssetId,imageCandidateId,videoCandidateId,firstFrameAssetId,firstFrameUrl,firstFrameSignature,
      firstFrameSignatureVersion,firstFrameSource,firstFrameSourceCandidateId,...input}=item;
    if(frame){delete input.videoPrompt;delete input.videoPromptSourceKey;delete input.firstFrameDecision;}
    return {shot:input,prompt:compileShotPrompt(frame?{...item,videoPrompt:undefined,videoPromptSourceKey:undefined,firstFrameDecision:undefined}:item,
      document.assets,document.settings.visualStyle),refs:resolveShotAssets(item,document.assets).map(binding=>binding.assetId)};
  });
  const frozen={script:document.script,source:document.storyboardSourceScript,ratio:document.settings.aspectRatio,style:document.settings.visualStyle,chain};
  const encoded=JSON.stringify(frozen,(_key,value)=>value&&typeof value==="object"&&!Array.isArray(value)?Object.fromEntries(Object.keys(value).sort().map(key=>[key,value[key]])):value);
  return [...new Uint8Array(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(encoded)))].map(byte=>byte.toString(16).padStart(2,"0")).join("");
}
async function bindFixtureFrames(document) {
  const normalized=readStudio(document);
  for (const [index,shot] of document.shots.entries()) {
    const id=3100+index;
    Object.assign(shot,{firstFrameAssetId:id,firstFrameUrl:`/fixture-frame-${id}.png`,firstFrameSignatureVersion:3,firstFrameSource:"MANUAL",
      firstFrameSignature:await studioShotSignature(normalized,normalized.shots[index],{frame:true})});
  }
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
  if(options.videoReady)mediaReady(options.document,{body:options.videoReady!=="images"});
  if(options.videoReady===true)await bindFixtureFrames(options.document);
  const observer = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class { observe() {} disconnect() {} } });
  context.after(() => { if (observer) Object.defineProperty(globalThis, "ResizeObserver", observer); else delete globalThis.ResizeObserver; });
  const storage = new Map([["vimix.token", "studio-page-user"]]);
  const originalStorage = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) } });
  context.after(() => { if (originalStorage) Object.defineProperty(globalThis, "localStorage", originalStorage); else delete globalThis.localStorage; });
  const records = new Map([8, 9].map(id => [id, { projectId: id, revision: 3, document: structuredClone(options.document ?? emptyStudio()) }]));
  const calls = { put: [], post: [], compose: [], links: [], assetPlans: [], quotes: [], confirm: 0, confirmArgs: [], history: [], messages: [], saveCandidate: [], move: [], asset: [], aiQuote:[], aiRun:[], aiGet:[], aiRecent:[], events:[] };
  if(options.videoPromptAi){
    const jobs=new Map();
    context.mock.method(studioAiTransport,"quote",async(id,input)=>{calls.aiQuote.push([id,structuredClone(input)]);calls.events.push("ai-quote");return{...input,modelName:"视频提示词模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};});
    context.mock.method(studioAiTransport,"run",async(id,input)=>{
      calls.aiRun.push([id,structuredClone(input)]);calls.events.push("ai-run");assert.equal(input.operation,"VIDEO_PROMPT");
      const source=structuredClone(records.get(id).document),targetShots=source.shots.filter(shot=>input.targetShotIds.includes(shot.id));
      const task={taskId:1800+calls.aiRun.length,projectId:id,operation:input.operation,clientRequestId:input.clientRequestId,sourceRevision:input.expectedRevision,sourceScript:source.script,status:"SUCCEEDED",textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,targetShots,
        result:{shots:targetShots.map(shot=>({id:shot.id,videoPrompt:`${shot.title}专属AI视频正文。${shot.sceneName}，${shot.characters.join("、")}。${shot.visual}。${shot.startState}。${shot.endState}。${shot.dialogue}`,
          firstFrameDecision:{mode:"GENERATE",reason:"按本镜首帧固定人物与场景"}})),warnings:[],compatibility:{version:1,origin:"VIMIX_COMPAT",operation:"VIDEO_PROMPT",stage:"VIDEO_PROMPT",videoPromptVersion:1,frameDecisionVersion:2,planningDurationSeconds:15,maxShotDurationSeconds:30,videoCapabilityKnown:false,sourceScope:{assets:source.assets,settings:source.settings,shots:source.shots}}},
        errorCode:null,errorMessage:null,createdAt:"2026-11-03T12:00:00Z",updatedAt:"2026-11-03T12:01:00Z"};
      jobs.set(task.taskId,task);return options.videoPromptRun?options.videoPromptRun(task,source):task;
    });
    context.mock.method(studioAiTransport,"get",async(id,taskId)=>{calls.aiGet.push([id,taskId]);return jobs.get(taskId);});
    context.mock.method(studioAiTransport,"recent",async id=>{calls.aiRecent.push(id);return[...jobs.values()].filter(job=>job.projectId===id);});
  }
  const mediaPlans = new Map(), mediaResults = [];
  context.mock.method(studioGenerationTransport,"assetPlans",async()=>[]);
  context.mock.method(creativeApi,"mediaHistory",(...args)=>creativeApi.studioHistory(...args));
  context.mock.method(workbenchApi,"mediaMessages",(...args)=>workbenchApi.studioMessages(...args));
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
    if(path.endsWith('/studio/compose')){calls.compose.push([path,structuredClone(body)]);return{id:9000,taskType:'COMPOSE',status:'SUCCEEDED',isDev:false};}
    if(path.endsWith("/studio/candidate-links/resolve")){
      calls.links.push([path,structuredClone(body)]);
      const rows=options.linkCandidates?await options.linkCandidates():options.history?(await options.history(Number(path.split("/")[4]),"CANDIDATE",1)).candidates:mediaResults;
      return body.items.map(item=>({...item,candidate:rows.filter(row=>row.planVersionId===item.planVersionId&&row.shotId===item.shotId&&row.kind===item.kind&&(!item.candidateId||item.candidateId===row.candidateId)).sort((a,b)=>b.candidateId-a.candidateId)[0]??null,unavailableReason:null}));
    }
    calls.post.push([path, structuredClone(body)]);
    calls.events.push(path.endsWith("/studio/media-plans")?"media-plan":"post");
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
  context.mock.method(workbenchApi, "studioMessages", async (...args) => { calls.messages.push(args); const messages=options.messages ? await options.messages(...args) : [];return [...messages,...(calls.compose.length?[{task:{id:9000,taskType:'COMPOSE',status:'SUCCEEDED',isDev:false,candidates:[{id:9900,kind:'VIDEO',status:'AVAILABLE',shotId:null,shotNo:null,url:'/composed-full-film.mp4',isDev:false}]}}]:[])]; });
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
  context.mock.method(workbenchApi, "saveCandidate", async id => {
    calls.saveCandidate.push(id);
    const candidate=mediaResults.find(item=>item.candidateId===id);
    return {id:8000+id,workType:"IMAGE",projectId:mediaPlans.get(candidate?.planVersionId)?.plan.projectId??8,isDev:false,status:"SAVED"};
  });
  context.mock.method(workApi, "move", async id => { calls.move.push(id); return { id: 9001 }; });
  context.mock.method(assetApi, "get", async id => { calls.asset.push(id); return options.asset ? options.asset(id) : { asset: { id, name: `实际图片${id}`, assetType: "IMAGE", url: `/controlled-asset-${id}.png` } }; });
  context.mock.method(studioGenerationTransport, "prepare", async (id,input) => { calls.assetPlans.push([id,structuredClone(input)]); return {plan:{id:201,projectId:id,outputKind:"IMAGE",aspectRatio:input.aspectRatio,status:"DRAFT"},shots:input.items.map((item,index)=>({id:300+index,shotNo:index+1,planVersionId:201,prompt:item.prompt})),shotAssets:Object.fromEntries(input.items.map((item,index)=>[300+index,item.referenceAssetIds]))}; });
  context.mock.method(modelApi, "preferences", async () => {
    const preferences=await(options.preferences??studioMediaPreferences());
    return options.videoPromptAi?[...preferences.filter(item=>item.kind!=="TEXT"),{kind:"TEXT",selectedModelId:3,reasoningEffort:"medium",options:[{id:3,kind:"TEXT",displayName:"视频提示词模型",isDev:false,priceReady:true,priceVersionId:7,reasoningEfforts:["medium"]}]}]:preferences;
  });
  context.mock.method(creativeApi, "history", async () => ({ candidates: [], total: 0 }));
  context.mock.method(creativeApi, "studioHistory", async (...args) => { calls.history.push(args); return options.history ? options.history(...args) : { candidates: mediaResults, total: mediaResults.length, page: args[2] ?? 1, pageSize: 12 }; });
  context.mock.method(assetApi, "list", async () => ({list:options.assetList??[],total:options.assetList?.length??0}));
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: "/studio/:projectId?", component: StudioPage }, { path: "/workbench/:projectId", component: { render: () => null } },
  ] });
  await router.push(options.path ?? "/studio/8?tab=script");
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: ++ownerSequence, nickname: "测试用户" };
  if(options.assetQueue)storage.set(`vimix.studio.asset-pipeline.v1:${session.profile.id}:8`,JSON.stringify({
    ...options.assetQueue,ownerId:session.profile.id,projectId:8,
  }));
  const library = useLibrary(pinia); library.loaded = true; library.projects = options.workbenchProjects ?? [{id:88,title:"工作台专属会话",workspace:"WORKBENCH"}]; library.studioProjects = options.projects ?? [8, 9].map(id => ({ id, title: `项目${id}`,workspace:"STUDIO" }));
  context.mock.method(library, "refresh", async () => {});
  const notices = []; context.mock.method(useToast(pinia), "success", text => notices.push(text));
  const host = await mountComponent(context, StudioPage, {}, { plugins: [pinia, router] });
  Object.assign(Object.getPrototypeOf(host.host), { pause() {}, load() {}, removeAttribute(name) { delete this.props[name]; } });
  await flush();
  diagnosticPageHost=host;
  if(router.currentRoute.value.query.tab==="storyboard" && button(host,"高级编辑"))await click(button(host,"高级编辑"));
  return { ...host, router, session, records, storage, calls, notices, mediaPlans, mediaResults };
}

test("从管理页打开侧栏未加载的旧项目仍显示真实名称和当前选项", async context => {
  const host = await setup(context, { projects: [], lookup: async id => ({ project: { id, title: "更早的项目" } }) });
  const selector = labeled(host, "当前创作项目");
  assert.ok(selector.children.some(node => node.tag === "option" && node.props.value === 8 && textOf(node) === "更早的项目"));
  assert.equal(selector.props.value, 8);
});

test("创作总览和项目下拉只读创作空间缓存，新建项目明确归属创作空间", async context => {
  const old = mediaReady(nativeDocumentFixture());
  const host = await setup(context, { path: "/studio?section=overview", document:old });
  assert.match(textOf(host.host), /项目8/);
  assert.doesNotMatch(textOf(host.host), /工作台专属会话/);
  await host.router.push("/studio/8?section=creative&tab=script"); await flush();
  const selector = labeled(host, "当前创作项目");
  assert.ok(selector.children.some(node => node.tag === "option" && node.props.value === 8));
  assert.equal(selector.children.some(node => node.tag === "option" && node.props.value === 88), false);
  assert.equal(button(host, "打开项目对话"), undefined);
  await click(button(host, "新建项目")); await click(button(host, "创建项目")); await flush();
  assert.equal(workbenchApi.create.mock.calls[0].arguments[0].workspace, "STUDIO");
  assert.equal(host.router.currentRoute.value.params.projectId,"55");
  assert.equal(host.router.currentRoute.value.query.tab,"write");
  assert.deepEqual(host.records.get(55).document,emptyStudio());
  assert.deepEqual(host.records.get(8).document,old);
  assert.equal(host.calls.put.some(([path])=>path==="/api/v1/projects/55/studio"),false);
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
  await click(button(host, "下一步")); await flush();
  assert.equal(host.router.currentRoute.value.query.tab, "cast");
  assert.ok(textOf(host.host).includes("林夏"));
  await click(host.nodes().find(node=>node.props.role==="tab"&&textOf(node).includes("分镜生成"))); await flush();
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
  const document=documentFixture();
  document.assets.find(asset=>asset.kind==="character").description="青年，短发，灰色外套";
  const host = await setup(context, { path: "/studio/8?tab=cast", document });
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
  const host = await setup(context, { path: "/studio?tab=image", mediaResults: true });
  const imageInput = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-image");
  imageInput.props["onUpdate:modelValue"]("跨模块保留的图片灵感"); await flush();
  await click(button(host,"视频创作")); await flush();
  const videoInput = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-video");
  videoInput.props["onUpdate:modelValue"]("跨模块保留的视频镜头"); await flush();
  await host.router.push("/studio?section=creative&tab=script"); await flush();
  const native=mediaReady(nativeDocumentFixture());for(const shot of native.shots)for(const key of ["imageUrl","imageCandidateId","videoUrl","videoCandidateId"])delete shot[key];
  const importer=host.nodes().find(node=>node.tag==="input"&&node.props.accept===".json,application/json");
  await importer.props.onChange({target:{files:[{size:1000,text:async()=>JSON.stringify(native)}],value:"native.json"}});await flush();
  assert.ok(labeled(host,"导入创作项目"));await click(button(host,"替换当前草稿"));await flush();
  await host.router.push("/studio?section=creative&tab=storyboard");await flush();
  await click(button(host,"生成视频")); await click(button(host,"创建项目")); await flush();
  await waitFor(() => host.calls.confirm === 2 && shotJournal(host,55)?.queue===null);
  assert.equal(host.router.currentRoute.value.params.projectId,"55");
  const owner = host.session.profile.id;
  assert.equal(JSON.parse(host.storage.get(`vimix.studio.media.v1:${owner}:new:image`)).description,"跨模块保留的图片灵感");
  assert.equal(JSON.parse(host.storage.get(`vimix.studio.media.v1:${owner}:55:image`)).preparedPlanId,null);
  await host.router.push("/studio/55?section=media&tab=image"); await flush();
  assert.equal(host.nodes().find(node=>node.tag==="textarea"&&node.props.id==="studio-prompt-image").value,"跨模块保留的图片灵感");
  await click(button(host,"视频创作")); await flush();
  assert.equal(host.nodes().find(node=>node.tag==="textarea"&&node.props.id==="studio-prompt-video").value,"跨模块保留的视频镜头");
  assert.ok(host.records.get(55).document.originalStoryboard);
  assert.deepEqual(host.calls.confirmArgs.map(args=>args[3]),["IMAGES","DIRECT_VIDEO"]);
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
  if(button(host,"高级编辑"))await click(button(host,"高级编辑"));
  assert.equal(button(host, "AI 编排分镜").props.disabled, true);
  await host.router.push("/studio/8?tab=script"); await flush();
  await click(button(host, "下一步")); await flush();
  const tab = host.nodes().find(node => node.props.role === "tab" && textOf(node).includes("分镜生成"));
  await click(tab); await flush();
  if(button(host,"高级编辑"))await click(button(host,"高级编辑"));
  assert.equal(button(host, "AI 编排分镜").props.disabled, false);
  assert.equal(button(host, "生成视频").props.disabled, true);
  assert.equal(button(host,"重新编排"),undefined);assert.ok(button(host,"本地重新编排"));assert.equal(labeled(host,"重新编排分镜"),undefined);
  assert.match(textOf(host.host),/分镜待重新编排/);assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);
});

test("生成保存期间继续编辑不混用旧draft与新revision，不提交旧内容", async context => {
  const gate = deferred(); let first = true;
  const host = await setup(context, {videoReady:true,videoPromptAi:true, path: "/studio/8?tab=storyboard", document: documentFixture(), put: async (path, body, records) => {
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
  const host = await setup(context, {videoReady:true, path: "/studio/8?tab=storyboard", document: documentFixture(), post: () => published.promise });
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
  const host = await setup(context, {videoReady:"images", path: "/studio/8?tab=storyboard", document, mediaResults:true });
  const checkbox = labeled(host, "出镜人物 林夏"); assert.equal(checkbox.props.checked, false);
  checkbox.props.onChange({target:{checked:true}}); await flush();
  assert.equal(labeled(host, "出镜人物 林夏").props.checked, true);
  await click(button(host, "提示词"));
  const shownPrompt = labeled(host, "实际视频提示词").value;
  labeled(host,"分镜完整提示词").props.onInput({target:{value:shownPrompt}});await flush();
  await click(button(host, "生成视频")); await flush();
  await waitFor(() => host.calls.confirm === 2 && shotJournal(host)?.queue===null);
  const submission = host.calls.post.find(([path,body]) => path.endsWith("/studio/media-plan")&&body.kind==="VIDEO");
  assert.ok(submission);
  assert.equal(submission[1].expectedRevision,host.records.get(8).revision);
  assert.ok(submission[1].referenceAssetIds.includes(99));
  assert.equal(submission[1].firstFrameAssetId,host.records.get(8).document.shots[0].firstFrameAssetId);
  assert.equal(submission[1].prompt, shownPrompt);
  assert.deepEqual(host.calls.confirmArgs.map(args=>args[3]),["IMAGES","DIRECT_VIDEO"]);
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
  await click(button(host,"去输入已有剧本"));await flush();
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
  const host = await setup(context, {path: "/studio/8?section=creative&tab=storyboard", document:mediaReady(document), mediaResults: true });
  const journalKey = `vimix.studio.shot-runs.v1:${host.session.profile.id}:8`;
  await click(button(host, "生成本镜头视频"));
  await waitFor(() => host.calls.confirm === 2 && host.records.get(8).document.shots[0].firstFrameAssetId === 9001
    && JSON.parse(host.storage.get(journalKey)).queue === null);
  assert.equal(host.router.currentRoute.value.query.section, "creative"); assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  const shot=document.shots[0],opening={...shot,visual:shot.firstFramePrompt??"",timeline:[],endState:""};
  const expectedFrame = compileFirstFramePrompt(opening, document.assets, document.settings.visualStyle);
  const imageInput = host.calls.post.find(([path, body]) => path.endsWith("/media-plan") && body.kind === "IMAGE")[1];
  assert.ok(imageInput.prompt.startsWith(expectedFrame)); assert.equal(imageInput.firstFrameAssetId, null); assert.equal(imageInput.aspectRatio, "16:9");
  assert.match(expectedFrame, /0 秒|0秒/); assert.match(expectedFrame, /动作尚未开始/); assert.doesNotMatch(expectedFrame, /已经走出咖啡店/);
  const refs = resolveShotAssets(document.shots[0], document.assets).map(binding => binding.assetId);
  assert.deepEqual(imageInput.referenceAssetIds, refs); assert.deepEqual(host.calls.saveCandidate, [7001]); assert.deepEqual(host.calls.move, [15001]);
  const savedShot = host.records.get(8).document.shots[0];
  assert.equal(savedShot.firstFrameUrl, "/controlled-asset-9001.png"); assert.match(savedShot.firstFrameSignature, /^[a-f0-9]{64}$/); assert.equal(savedShot.durationSeconds, 15);
  const videoInput = host.calls.post.find(([path, body]) => path.endsWith("/media-plan") && body.kind === "VIDEO")[1];
  const videoDocument=host.records.get(8).document;
  assert.equal(videoInput.prompt, studioVideoPrompt(videoDocument, videoDocument.shots[0]));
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
  const document=nativeDocumentFixture(),snapshot=structuredClone(document.originalStoryboard),host=await setup(context,{videoReady:"images",videoPromptAi:true,path:"/studio/8?tab=storyboard",document});
  const duration=labeled(host,"当前镜头时长");assert.equal(Number(duration.props.max),300);assert.equal(Number(duration.props.step),1);
  duration.props.onChange({target:{value:"3"}});await flush();await waitFor(()=>host.calls.put.length>=1);
  const saved=host.records.get(8).document;assert.equal(saved.shots[0].durationSeconds,3);assert.equal(saved.shots[0].timeline[0].endSeconds,5);
  assert.equal(saved.originalStoryboard.currentShots[0].durationSeconds,3);assert.equal(saved.originalStoryboard.currentShots[0].timeline[0].endSeconds,5);
  assert.deepEqual(saved.originalStoryboard.currentShots[0].timeline[0].nativeProof,{sourceId:7,keep:"原时间轴细节"});
  assert.equal(saved.shots[0].videoCandidateId,902);assert.equal(saved.shots[0].videoUrl,"/before-edit.mp4");assert.equal(saved.shots[0].imageCandidateId,901);
  assert.deepEqual(saved.originalStoryboard.rawShots,snapshot.rawShots);assert.deepEqual(saved.originalStoryboard.packed,snapshot.packed);assert.equal(originalProjectionCurrent(saved),true);
  assert.doesNotThrow(()=>readStudio(saved));
  await click(button(host,"生成视频"));await waitFor(()=>/需要至少 5 秒/.test(textOf(host.host)));
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);assert.equal(host.calls.aiQuote.length,0);assert.equal(host.calls.aiRun.length,0);
});

test("本页native可保存300秒原时长，实际6秒模型阻止提交而不截短内容",async context=>{
  const document=nativeDocumentFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:[{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  labeled(host,"当前镜头时长").props.onChange({target:{value:"300"}});await flush();await waitFor(()=>host.calls.put.length>=1);
  const saved=host.records.get(8).document;assert.equal(saved.shots[0].durationSeconds,300);assert.equal(saved.originalStoryboard.currentShots[0].durationSeconds,300);
  assert.equal(saved.shots[0].timeline[0].endSeconds,5);assert.equal(saved.shots[0].videoCandidateId,902);assert.doesNotThrow(()=>readStudio(saved));
  assert.match(textOf(host.host),/超过当前模型 6 秒上限/);assert.equal(button(host,"生成视频").props.disabled,true);assert.equal(await click(button(host,"生成视频")),false);
  await click(labeled(host,"显示分镜视频"));await flush();assert.equal(button(host,"生成本镜头视频").props.disabled,true);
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
  const capability=deferred(),document=nativeDocumentFixture(),host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document,preferences:capability.promise});
  await click(labeled(host,"显示分镜视频"));await click(button(host,"生成本镜头视频"));await flush();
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
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document,mediaResults:true});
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
  const host = await setup(context, {videoReady:true, path: "/studio/8?tab=storyboard", document,
    post: async (path, body) => plan = batchPlanFixture(Number(path.split("/")[4]), body.items),
    quote: async (id, stage) => {
      const mapping = shotJournal(host);
      assert.equal(mapping.queue.batchPlanId, id);
      assert.ok(mapping.runs.every(run=>run.planId===id));
      assert.deepEqual(mapping.runs.map(run=>run.shotId),document.shots.map(shot=>shot.id));
      assert.deepEqual(mapping.runs.map(run=>run.backendShotId),plan.shots.map(shot=>shot.id));
      return quoteFixture(id,stage,plan.shots);
    },
    history: async (_id, kind, page) => ({ total: plan && host.calls.confirm ? plan.shots.length : 0, page, pageSize: 12, candidates: plan && host.calls.confirm ? plan.shots.map((shot, index) => ({
      candidateId: 600 + index, kind:"VIDEO", title: `镜头${index + 1}真实结果`, status: "AVAILABLE", taskStatus: "SUCCEEDED",
      planVersionId: plan.plan.id, shotId: shot.id, shotNo: shot.shotNo, previewUrl: `/board-${index + 1}.mp4`,
      thumbnailUrl: null, generatedAt: "2026-10-27T00:00:00.000Z", expiresAt: "2099-01-01T00:00:00.000Z", selectedForCompose: false,
      selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, textContent: null, isDev: false,
    })) : [] }),
  });
  assert.match(textOf(host.host), /图片 2 · 视频 0/);
  await click(button(host, "生成视频")); await flush();
  await waitFor(() => host.calls.confirm === 1 && /图片 2 · 视频 2/.test(textOf(host.host))&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.confirm, 1); assert.equal(host.calls.post.length, 1);
  assert.ok(host.calls.history.some(([_id, kind]) => kind === "CANDIDATE"));
  assert.match(textOf(host.host), /图片 2 · 视频 2/);
  await click(labeled(host,"显示分镜视频"));await flush();
  await click(labeled(host, "选择分镜 2")); await flush();
  assert.ok(host.nodes().some(node => node.tag === "video" && node.props.src === "/board-2.mp4"));
  labeled(host, "分镜画面描述").props.onInput({ target: { value: "列车停稳后，林夏转身走向出口。" } }); await flush();
  assert.match(textOf(host.host), /图片 1 · 视频 1/);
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
  assert.equal(button(host, "生成本镜头图片").props.disabled, false);
  await click(button(host, "生成本镜头图片"));
  const key = `vimix.studio.shot-runs.v1:${host.session.profile.id}:8`;
  await waitFor(() => host.calls.saveCandidate.length === 1 && host.records.get(8).document.shots[0].firstFrameAssetId === 9001
    && JSON.parse(host.storage.get(key)).queue === null);
  assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  assert.equal(host.calls.post[0][1].prompt, compileFirstFramePrompt(document.shots[0], document.assets, document.settings.visualStyle));
  assert.equal(host.calls.post[0][1].kind, "IMAGE"); assert.equal(host.calls.post[0][1].firstFrameAssetId, null);
  await click(labeled(host, "显示分镜视频")); await flush();
  assert.equal(button(host, "生成本镜头视频").props.disabled, true);
  assert.equal(await click(button(host, "生成本镜头视频")), false);
  assert.equal(host.router.currentRoute.value.query.tab, "storyboard");
  assert.equal(Number(labeled(host, "当前镜头时长").value), 15);
  assert.equal(host.calls.post.length, 1); assert.equal(host.calls.quotes.length, 1); assert.equal(host.calls.confirm, 1);
  assert.equal(host.calls.confirmArgs[0][3], "IMAGES");
});

test("分镜提交响应未知后切项目和修改内容，只用持久化原参数核实一次请求", async context=>{
  let attempts=0;const document=documentFixture();
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document,
    assetList:[{id:3100,assetType:"IMAGE",name:"原首帧图片",url:"/fixture-frame-3100.png"}],confirm:async()=>{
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
  if(button(host,"高级编辑"))await click(button(host,"高级编辑"));
  await click(button(host,"素材库首帧"));
  await waitFor(()=>!!button(host,"原首帧图片"));
  await click(button(host,"原首帧图片"));
  await waitFor(()=>host.records.get(8).document.shots[0].firstFrameAssetId===3100&&!button(host,"原首帧图片"));
  const restored=readStudio(host.records.get(8).document);
  assert.equal(await studioShotSignature(restored,restored.shots[0]),shotJournal(host).queue.signatures[restored.shots[0].id]);
  await click(button(host,"继续原队列"));await flush();
  await waitFor(()=>host.calls.confirm===2&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.confirm,2);assert.deepEqual(host.calls.confirmArgs[1],original);
  assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);assert.equal(host.storage.has(key),true);
  assert.ok(shotJournal(host).runs.every(run=>run.phase==="DONE"&&!run.submission));
});

test("分镜生成在费用参数读取期间编辑，不提交迟到参数", async context=>{
  const estimate=deferred();
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),quote:()=>estimate.promise});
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
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),quote:()=>estimate.promise});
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
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),mediaResults:true,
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

test("生成视频按钮自动续查暂停批次，恢复后清除旧错误且只提交原方案一次",async context=>{
  let estimates=0;
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),mediaResults:true,
    quote:async(id,stage)=>{if(++estimates===1)throw Error("费用读取中断");return quoteFixture(id,stage,host.mediaPlans.get(id).shots);}});
  await click(button(host,"生成视频"));
  await waitFor(()=>!!button(host,"继续原队列")&&/费用读取中断/.test(textOf(host.host)));
  const original=structuredClone(shotJournal(host));
  assert.equal(host.calls.confirm,0);
  await click(button(host,"生成视频"));
  await waitFor(()=>host.calls.confirm===1&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.post.length,1);
  assert.deepEqual(host.calls.quotes,[[original.queue.batchPlanId,"DIRECT_VIDEO"],[original.queue.batchPlanId,"DIRECT_VIDEO"]]);
  assert.equal(host.calls.confirmArgs[0][0],original.queue.batchPlanId);
  assert.doesNotMatch(textOf(host.host),/费用读取中断|请先继续或清除原队列/);
});

test("全片生成按钮在所有实际镜头交付后自动按文档顺序合成并展示成片",async context=>{
  const host=await setup(context,{videoReady:true,path:'/studio/8?tab=storyboard',document:documentFixture(),mediaResults:true});
  await click(button(host,'生成视频'));
  await waitFor(()=>!!button(host,'查看正片') && !button(host,'查看正片').props.disabled);
  await click(button(host,'查看正片'));
  await waitFor(()=>!!labeled(host,'完整正片'));
  assert.equal(host.calls.confirm,1);assert.equal(host.calls.compose.length,1);
  const prepared=host.calls.post.find(([path])=>path.endsWith('/studio/media-plans'))[1],request=host.calls.compose[0][1];
  assert.ok(Number.isSafeInteger(prepared.expectedRevision));assert.ok(prepared.items.every(item=>typeof item.studioShotId==='string'));
  assert.deepEqual(request.items.map(item=>item.shotId),host.records.get(8).document.shots.map(shot=>shot.id));
  assert.deepEqual(request.items.map(item=>item.candidateId),host.mediaResults.map(item=>item.candidateId));
  assert.equal(labeled(host,'完整正片').props.src,'/composed-full-film.mp4');
  assert.match(textOf(host.host),/完整正片/);
  assert.ok(button(host,'返回分镜'));
});

function recoveryStoryboardDocument(){
  const document=emptyStudio();document.script=Array.from({length:28},(_,index)=>`【场景：房间${index+1}】\n林夏：这是第${index+1}个房间。`).join("\n\n");
  const parsed=parseScreenplay(document.script);document.beats=parsed.beats;document.assets=parsed.assets;document.analysedScript=document.script;document.storyboardSourceScript=document.script;
  document.shots=buildStoryboards(parsed.beats,{targetDurationSeconds:6});document.settings.durationSeconds=6;
  assert.equal(document.shots.length,28);return document;
}

async function setupPartialVideoRecovery(context,{manual=false}={}){
  let host,accepted=false,task,checks=0;
  const delivered=index=>{const plan=[...host.mediaPlans.values()][0],shot=plan.shots[index];return {candidateId:81000+index,kind:"VIDEO",title:`镜头${index+1}`,status:"AVAILABLE",taskStatus:"PARTIAL",
    planVersionId:plan.plan.id,shotId:shot.id,shotNo:index+1,previewUrl:`/original-provider-${index+1}.mp4`,thumbnailUrl:null,generatedAt:"2026-10-30T06:00:00Z",expiresAt:"2099-01-01T00:00:00Z",isDev:false};};
  const recoverCalls=[];
  context.mock.method(workbenchApi,"recoverTaskResults",async id=>{
    recoverCalls.push(id);checks++;
    if(manual&&checks===1)return {taskId:id,items:task.steps.slice(12).map(step=>({stepNo:step.stepNo,status:"RUNNING",candidateId:null,message:"原请求仍在处理",retrievedAt:null,expiresAt:null}))};
    for(let index=12;index<28;index++)if(!host.mediaResults.some(row=>row.candidateId===81000+index))host.mediaResults.push(delivered(index));
    task={...task,canRecoverResult:false,recoveryInProgress:false,recoveredResultCount:16};
    return {taskId:id,items:task.steps.slice(12).map(step=>({stepNo:step.stepNo,status:"RECOVERED",candidateId:81000+step.shotNo-1,message:"已按原任务找回",retrievedAt:"2026-10-30T06:05:00Z",expiresAt:"2099-01-01T00:00:00Z"}))};
  });
  host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:recoveryStoryboardDocument(),
    history:async(_,kind,page=1)=>({candidates:(host?.mediaResults??[]).slice((page-1)*12,page*12),total:host?.mediaResults.length??0,page,pageSize:12}),
    linkCandidates:()=>host?.mediaResults??[],
    messages:()=>accepted?[{id:151,createdAt:"2026-10-30T06:00:00Z",task}]:[],
    confirm:async planId=>{
      const plan=host.mediaPlans.get(planId);for(let index=0;index<12;index++)host.mediaResults.push(delivered(index));
      task={id:151,taskType:"GENERATION",planVersionId:planId,generationStage:"DIRECT_VIDEO",status:"PARTIAL",canRecoverResult:true,recoveryInProgress:false,
        candidates:[],isDev:false,steps:plan.shots.map((shot,index)=>({stepNo:index+1,stepType:"VIDEO",shotNo:index+1,status:index<12?"SUCCEEDED":"FAILED",errorCode:index<12?null:"MEDIA_RECONCILIATION_EXPIRED",errorMessage:index<12?null:"原视频下载超时"}))};
      accepted=true;return {id:151,projectId:8,planVersionId:planId,status:"PARTIAL"};
    }});
  await click(button(host,"收起高级编辑"));
  return {host,recoverCalls,delivered};
}

test("默认一键出片12/28部分交付时自动找回原任务并合成，期间只确认一次生成",async context=>{
  const {host,recoverCalls}=await setupPartialVideoRecovery(context);
  await click(button(host,"一键生成视频"));
  await waitFor(()=>host.calls.compose.length===1);
  assert.deepEqual(recoverCalls,[151]);assert.equal(host.calls.confirm,1);assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);
  assert.equal(host.calls.compose[0][1].items.length,28);
  assert.deepEqual(host.calls.compose[0][1].items.map(item=>item.candidateId),Array.from({length:28},(_,index)=>81000+index));
  assert.match(textOf(host.host),/28 \/ 28 镜已生成/);assert.equal(host.calls.assetPlans.length,0);
  await click(button(host,"查看正片"));await waitFor(()=>!!labeled(host,"完整正片"));assert.equal(labeled(host,"完整正片").props.src,"/composed-full-film.mp4");
  assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

test("原任务仍在处理时默认页面提供免费找回按钮，手动找回全部后直接合成不再生成",async context=>{
  const {host,recoverCalls}=await setupPartialVideoRecovery(context,{manual:true});
  await click(button(host,"一键生成视频"));
  await waitFor(()=>recoverCalls.length===1&&!!button(host,"核实并找回结果")&&!button(host,"核实并找回结果").props.disabled);
  assert.match(textOf(host.host),/12 \/ 28 镜已生成/);assert.ok(button(host,"继续生成剩余 16 镜"));assert.equal(host.calls.compose.length,0);assert.equal(host.calls.confirm,1);
  assert.equal(button(host,"重试失败镜头 16"),undefined);
  await click(button(host,"核实并找回结果"));
  await waitFor(()=>host.calls.compose.length===1);
  assert.deepEqual(recoverCalls,[151,151]);assert.equal(host.calls.confirm,1);assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);
  assert.equal(host.calls.compose[0][1].items.length,28);assert.deepEqual(host.calls.compose[0][1].items.map(item=>item.candidateId),Array.from({length:28},(_,index)=>81000+index));
  await click(button(host,"查看正片"));await waitFor(()=>!!labeled(host,"完整正片"));assert.equal(labeled(host,"完整正片").props.src,"/composed-full-film.mp4");
});

test("生成视频按钮核实未知提交时复用原标识，不另建方案或重复报价",async context=>{
  let attempts=0;
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),confirm:async()=>{
    if(++attempts===1)throw Error("提交响应中断");
    const plan=[...host.mediaPlans.values()][0];
    for(const shot of plan.shots)host.mediaResults.push({candidateId:1600+shot.shotNo,kind:"VIDEO",status:"AVAILABLE",taskStatus:"SUCCEEDED",planVersionId:plan.plan.id,shotId:shot.id,shotNo:shot.shotNo,previewUrl:`/direct-recovered-${shot.shotNo}.mp4`,expiresAt:"2099-01-01T00:00:00Z",isDev:false});
    return {id:800,status:"QUEUED"};
  }});
  await click(button(host,"生成视频"));
  await waitFor(()=>host.calls.confirm===1&&!!shotJournal(host)?.runs[0]?.submission&&!!button(host,"继续原队列"));
  const original=structuredClone(host.calls.confirmArgs[0]);
  await click(button(host,"生成视频"));
  await waitFor(()=>host.calls.confirm===2&&shotJournal(host)?.queue===null);
  assert.deepEqual(host.calls.confirmArgs[1],original);
  assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);
  assert.doesNotMatch(textOf(host.host),/提交响应中断|请先继续或清除原队列/);
});

test("报价期间改镜头后再次生成自动替换未提交旧队列，只按当前内容提交",async context=>{
  const estimate=deferred();let estimates=0;
  const host=await setup(context,{videoReady:true,videoPromptAi:true,path:"/studio/8?tab=storyboard",document:documentFixture(),mediaResults:true,
    quote:async(id,stage)=>++estimates===1?estimate.promise:quoteFixture(id,stage,host.mediaPlans.get(id).shots)});
  await click(button(host,"生成视频"));await waitFor(()=>host.calls.quotes.length===1);
  const originalPlan=[...host.mediaPlans.values()][0];
  labeled(host,"分镜画面描述").props.onInput({target:{value:"咖啡店窗边，两人对视后收起信件"}});await flush();
  estimate.resolve(quoteFixture(originalPlan.plan.id,"DIRECT_VIDEO",originalPlan.shots));
  await waitFor(()=>/分镜或首帧已变化/.test(textOf(host.host))&&!!button(host,"继续原队列"));
  assert.equal(host.calls.confirm,0);
  await click(button(host,"生成视频"));
  await waitFor(()=>host.calls.confirm===2&&shotJournal(host)?.queue===null);
  assert.equal(host.calls.post.length,3);assert.equal(host.calls.quotes.length,3);
  assert.notEqual(host.calls.confirmArgs[0][0],originalPlan.plan.id);
  assert.equal(host.calls.post[1][1].kind,"IMAGE");
  assert.match(host.calls.post[2][1].prompt,/咖啡店窗边，两人对视后收起信件/);
  assert.equal(host.calls.post[2][1].firstFrameAssetId,9001);
  assert.doesNotMatch(textOf(host.host),/分镜或首帧已变化|请先继续或清除原队列/);
});

test("运行任务阻止新分镜生成，明确费用错误不留下未知提交记录",async context=>{
  let running=true;
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),messages:()=>running?[{task:{id:9,planVersionId:199,status:"RUNNING",generationStage:"DIRECT_VIDEO",candidates:[]}}]:[],confirm:async()=>{throw new ApiError("CREDIT_SHORTFALL","积分不足",400,null,"");}});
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
  const host=await setup(context,{videoReady:true,path:"/studio/8?tab=storyboard",document:documentFixture(),confirm:()=>submitted.promise,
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
  await click(button(host,"载入示例"));await click(button(host,"下一步"));await flush();
  await labeled(host,"设定描述").props.onInput({target:{value:"青年，短发，灰色外套"}});await flush();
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
  await click(button(host,"校准全片素材与场景"));await waitFor(()=>ai.run.length===1);
  assert.equal(host.nodes().some(node=>node.props.role==="dialog"),false);
  await waitFor(()=>!!button(host,"查看并应用结果"));await click(button(host,"查看并应用结果"));await waitFor(()=>!!button(host,"应用到当前草稿")&&!button(host,"应用到当前草稿").props.disabled);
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
  await click(button(host,"校准全片素材与场景"));await waitFor(()=>!!button(host,"查看并应用结果"));await click(button(host,"查看并应用结果"));await waitFor(()=>!!button(host,"应用到当前草稿")&&!button(host,"应用到当前草稿").props.disabled);
  await click(button(host,"应用到当前草稿"));await waitFor(()=>host.records.get(8).document.calibrationRecords?.length===1);await click(button(host,"收起详情"));await flush();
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
  const optimize=button(host,"AI优化描述");assert.ok(optimize);assert.equal(optimize.props.disabled,false);await click(optimize);await waitFor(()=>api.calls.run.length===1);
  assert.equal(host.nodes().some(node=>node.props["aria-label"]==="收起任务详情"),false,"启动优化不弹出遮挡页面的窗口");
  await click(button(host,"任务设置与历史"));await waitFor(()=>!!button(host,"收起详情"));assert.equal(api.calls.run.length,1);assert.equal(api.calls.run[0][1].operation,"ORIGINAL_ASSET_DESCRIPTION");assert.equal(api.calls.run[0][1].targetAssetId,"description-char");assert.equal(api.calls.run[0][1].originalRequest.outputContract.assetKind,"characters");
  await click(host.nodes().find(node=>node.props["aria-label"]==="收起任务详情"));await host.router.replace("/studio/8?tab=script");await flush();labeled(host,"剧本文本").props.onInput({target:{value:"用户在等待期间重写的剧本。"}});labeled(host,"自定义剧本视觉风格").props.onInput({target:{value:"用户在等待期间改成纸雕风格。"}});await click(button(host,"保存草稿"));await flush();
  await host.router.replace("/studio/8?tab=cast");await flush();await click(button(host,"修改设定"));await click(host.nodes().filter(node=>node.tag==="button"&&textOf(node).trim()==="解锁设定").at(-1));await flush();
  context.mock.method(assetApi,"upload",async()=>({asset:{id:99,assetType:"IMAGE",url:"/late-uploaded-portrait.png"}}));
  await labeled(host,"上传设定成品图").props.onChange({target:{files:[{name:"portrait.png",type:"image/png"}],value:"portrait.png"}});await flush();
  const voice=host.nodes().find(node=>node.tag==="textarea"&&String(node.props.placeholder).startsWith("声线、语气、语速"));assert.ok(voice);voice.props.onInput({target:{value:"等待期间用户调整的固定声线"}});await flush();await click(button(host,"保护设定（可选）"));
  api.finish();await click(button(host,"AI优化描述"));await waitFor(()=>!!button(host,"应用描述")&&!button(host,"应用描述").props.disabled);
  const preview=labeled(host,"优化描述结果");assert.ok(preview);preview.props.onInput({target:{value:"  用户在预览中亲自改好的角色描述。  "}});await flush();
  assert.equal(labeled(host,"AI任务原文快照"),undefined);await click(button(host,"应用描述"));await waitFor(()=>host.records.get(8).document.assets[0].description==="用户在预览中亲自改好的角色描述。");
  const saved=host.records.get(8).document,target=saved.assets[0];assert.equal(saved.script,"用户在等待期间重写的剧本。");assert.equal(saved.settings.visualStyle,"用户在等待期间改成纸雕风格。");assert.equal(target.identityLocked,true);assert.equal(target.assetId,99);assert.equal(target.imageUrl,"/late-uploaded-portrait.png");assert.equal(target.voiceDescription,"等待期间用户调整的固定声线");assert.deepEqual(target.referenceAssetIds,[12]);assert.deepEqual(target.referenceImages,["/ref.png"]);assert.deepEqual(saved.assets[1],document.assets[1]);
  assert.equal(api.calls.run.length,1);assert.equal(api.calls.quote.length,1);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.post.length,0);assert.ok(host.notices.includes("AI描述已应用"));
});

test("真实设定页优化后用户改目标原描述，读取旧任务只展示拒绝覆盖且无第二次收费",async context=>{
  const api=await mockDescriptionTransport(context),host=await setup(context,{path:"/studio/8?tab=cast",document:descriptionDocumentFixture(false),preferences:calibrationPreferences});
  await click(button(host,"AI优化描述"));await waitFor(()=>!!button(host,"应用描述")&&!button(host,"应用描述").props.disabled);
  assert.equal(host.nodes().some(node=>node.props["aria-label"]==="收起任务详情"),false);
  labeled(host,"设定描述").props.onInput({target:{value:"用户后来改好的目标原描述"}});await flush();await click(button(host,"任务设置与历史"));await flush();
  const history=host.nodes().find(node=>node.tag==="button"&&String(node.props.class)==="history-row"&&textOf(node).includes("优化描述"));assert.ok(history);assert.doesNotMatch(textOf(history),/#752/);await click(history);await waitFor(()=>/目标设定.*已变化/.test(textOf(host.host)));
  assert.equal(button(host,"应用描述").props.disabled,true);assert.equal(labeled(host,"优化后的素材描述").props.readonly,true);assert.equal(api.calls.run.length,1);assert.equal(host.calls.confirm,0);
  await click(host.nodes().find(node=>node.props["aria-label"]==="收起任务详情"));assert.equal(labeled(host,"设定描述").props.value,"用户后来改好的目标原描述");
});

async function saveStoryboardPage(host){
  await host.router.replace("/studio/8?tab=script");await flush();await click(button(host,"保存草稿"));await flush();
  const saved=structuredClone(host.records.get(8).document);await host.router.replace("/studio/8?tab=storyboard");await flush();if(button(host,"高级编辑"))await click(button(host,"高级编辑"));return saved;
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
  if(button(host,"高级编辑"))await click(button(host,"高级编辑"));
  await click(button(host,"恢复分镜备份"));await click(button(host,"恢复备份"));const restored=await saveStoryboardPage(host);assert.deepEqual(restored.originalStoryboard,original.originalStoryboard);assert.deepEqual(restored.shots,original.shots);assert.equal(originalProjectionCurrent(restored),true);assert.equal(host.calls.confirm,0);assert.equal(host.calls.post.length,0);
});

test("真实兼容本地编排采用6秒能力后先生成首帧再提交视频，原文和native保持一致",async context=>{
  const host=await setup(context,{videoReady:"images",videoPromptAi:true,path:"/studio/8?tab=storyboard",document:documentFixture(),mediaResults:true,preferences:studioMediaPreferences(6)});
  const built=await rebuildLocalPage(host);assert.equal(built.originalStoryboard.provenance,"VIMIX_COMPAT");assert.ok(built.shots.every(shot=>shot.durationSeconds<=6));assert.equal(button(host,"生成视频").props.disabled,false);
  await click(button(host,"生成视频"));await waitFor(()=>host.calls.confirm===built.shots.length*2&&shotJournal(host)?.queue===null);
  const submitted=host.calls.post.map(([,input])=>input),videos=submitted.filter(item=>item.kind==="VIDEO");
  assert.equal(videos.length,built.shots.length);
  assert.deepEqual(submitted.map(item=>item.kind),built.shots.flatMap(()=>["IMAGE","VIDEO"]));
  assert.ok(videos.every(item=>item.durationSeconds<=6&&item.firstFrameAssetId===9001));
  const saved=host.records.get(8).document;
  assert.equal(saved.script,built.script);
  assert.deepEqual(saved.originalStoryboard,built.originalStoryboard);
  assert.deepEqual(host.calls.confirmArgs.map(args=>args[3]),built.shots.flatMap(()=>["IMAGES","DIRECT_VIDEO"]));
  assert.equal(host.calls.assetPlans.length,0);
});

async function mockCompatibleStoryboardTransport(context,getDocument,options={}){
  const {studioAiTransport}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts"),calls={run:[],quote:[],get:[]};let latest;
  context.mock.method(studioAiTransport,"quote",async(id,input)=>{calls.quote.push([id,structuredClone(input)]);return{...input,modelName:"兼容文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};});
  context.mock.method(studioAiTransport,"run",async(id,input)=>{calls.run.push([id,structuredClone(input)]);const source=structuredClone(getDocument()),characters=source.assets.filter(asset=>asset.kind==="character"&&!asset.identityId).map(asset=>asset.name);
    const shots=source.beats.map((beat,index)=>({title:`兼容镜头${index+1}`,scene:beat.sceneName||source.assets.find(asset=>asset.kind==="scene")?.name||"客厅",visual:beat.text,durationSeconds:6,characters,props:[],startState:`${characters[0]}在${beat.sceneName||"客厅"}，姿态未知`,endState:`${characters[0]}在${beat.sceneName||"客厅"}，姿态与持物未知`,transition:"rebuild",shotSize:"中景",camera:"固定",sources:[{beatId:beat.id,start:0,end:beat.text.length,startSeconds:0,endSeconds:6}]}));
    const targets=source.shots.filter(shot=>input.targetShotIds?.includes(shot.id));
    const promptOperation=input.operation==="VIDEO_PROMPT",resultShots=promptOperation?targets.map(shot=>({id:shot.id,videoPrompt:`${shot.title}专属AI正文：${shot.sceneName}，${shot.visual}；${shot.dialogue}`,
      firstFrameDecision:{mode:"DIRECT",reason:"素材图已明确本镜人物与场景"}})):shots;
    const status=promptOperation?"SUCCEEDED":options.status?.(calls.run.filter(([,request])=>request.operation!=="VIDEO_PROMPT").length)??"SUCCEEDED";
    latest={taskId:752+calls.run.length,projectId:id,operation:input.operation,clientRequestId:input.clientRequestId,sourceRevision:input.expectedRevision,sourceScript:source.script,status,textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,...(promptOperation?{targetShots:targets}:{}),result:status==="SUCCEEDED"?{shots:resultShots,warnings:[],...(promptOperation?{}:{modelResponse:JSON.stringify({shots})}),compatibility:{version:1,origin:"VIMIX_COMPAT",operation:input.operation,stage:promptOperation?"VIDEO_PROMPT":"DIRECT",...(promptOperation?{videoPromptVersion:1,frameDecisionVersion:1}:{}),planningDurationSeconds:15,maxShotDurationSeconds:6,videoCapabilityKnown:true,sourceScope:{assets:source.assets,settings:source.settings,shots:source.shots}}}:null,errorCode:status==="FAILED"?"STUDIO_MODEL_FAILED":null,errorMessage:status==="FAILED"?"本轮文字任务未完成，原草稿未修改":null,createdAt:"2026-10-27T12:00:00Z",updatedAt:"2026-10-27T12:01:00Z",...(status==="FAILED"?options.failure:{})};return latest;});
  context.mock.method(studioAiTransport,"get",async(id,taskId)=>{calls.get.push([id,taskId]);return latest;});context.mock.method(studioAiTransport,"recent",async()=>latest?[latest]:[]);return calls;
}

function finishedStoryboardInput(){
  const document=documentFixture();document.shots=[];document.storyboardSourceScript="";
  document.assets.forEach((asset,index)=>Object.assign(asset,{assetId:900+index,imageUrl:`/owned-setting-${index}.png`,imageSource:"LIBRARY",description:`用户确认的${asset.name}设定`}));
  return document;
}

test("角色与场景下一步在已确认失败后真正重试分镜，保留剧本和设定且不重新制作图片",async context=>{
  let host;const document=finishedStoryboardInput(),before=JSON.parse(JSON.stringify(document));
  const ai=await mockCompatibleStoryboardTransport(context,()=>host.records.get(8).document,{status:count=>count===1?"FAILED":"SUCCEEDED"});
  host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:[...calibrationPreferences,{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  await click(button(host,"下一步：生成分镜"));await waitFor(()=>ai.run.length===1&&!!button(host,"重试生成分镜"));
  const originalKey=ai.run[0][1].clientRequestId;
  assert.equal(host.records.get(8).document.shots.length,0);
  await host.router.replace("/studio/8?tab=cast");await flush();
  const retry=button(host,"下一步：生成分镜");assert.ok(retry);assert.equal(retry.props.disabled,false);
  retry.props.onClick();retry.props.onClick();
  await waitFor(()=>ai.run.length===3&&host.records.get(8).document.shots.every(shot=>studioVideoPromptIsCurrent(host.records.get(8).document,shot)));
  assert.notEqual(ai.run[1][1].clientRequestId,originalKey);assert.deepEqual(ai.run.map(([,input])=>input.operation),["STORYBOARD","STORYBOARD","VIDEO_PROMPT"]);
  assert.ok(ai.run[1][1].expectedRevision>=ai.run[0][1].expectedRevision);
  const saved=host.records.get(8).document;assert.equal(saved.script,before.script);assert.equal(saved.analysedScript,before.analysedScript);assert.deepEqual(saved.assets,before.assets);
  assert.equal(saved.originalStoryboard.provenance,"VIMIX_COMPAT");assert.equal(originalProjectionCurrent(saved),true);
  assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.confirm,0);assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

for(const status of ["RUNNING","UNKNOWN"])test(`角色与场景下一步遇到${status}原分镜任务时保留请求且不重复提交`,async context=>{
  let host;const document=finishedStoryboardInput();
  const ai=await mockCompatibleStoryboardTransport(context,()=>host.records.get(8).document,{status:()=>status});
  host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:calibrationPreferences});
  await click(button(host,"下一步：生成分镜"));await waitFor(()=>ai.run.length===1);
  const original=structuredClone(ai.run[0][1]);
  await host.router.replace("/studio/8?tab=cast");await flush();
  const next=button(host,"下一步：生成分镜");assert.ok(next);assert.equal(next.props.disabled,true);
  next.props.onClick();await flush();
  assert.equal(ai.run.length,1);assert.deepEqual(ai.run[0][1],original);
  assert.equal(button(host,"重试生成分镜"),undefined);assert.equal(host.records.get(8).document.shots.length,0);assert.equal(host.calls.confirm,0);
});

test("失败进度中的重试生成分镜按钮后台保存新结果，错误只展示一次且不重做设定图",async context=>{
  let host;const document=finishedStoryboardInput(),assets=JSON.parse(JSON.stringify(document.assets));
  const ai=await mockCompatibleStoryboardTransport(context,()=>host.records.get(8).document,{status:count=>count===1?"FAILED":"SUCCEEDED"});
  host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:[...calibrationPreferences,{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  await click(button(host,"下一步：生成分镜"));await waitFor(()=>!!button(host,"重试生成分镜"));
  assert.equal(textOf(host.host).split("本轮文字任务未完成，原草稿未修改").length-1,0);await click(button(host,"查看原因"));assert.equal(textOf(host.host).split("本轮文字任务未完成，原草稿未修改").length-1,1);
  const failedKey=ai.run[0][1].clientRequestId;
  await click(button(host,"重试生成分镜"));await waitFor(()=>ai.run.length===3&&host.records.get(8).document.shots.every(shot=>studioVideoPromptIsCurrent(host.records.get(8).document,shot)));
  assert.notEqual(ai.run[1][1].clientRequestId,failedKey);assert.equal(host.router.currentRoute.value.query.tab,"storyboard");
  assert.equal(originalProjectionCurrent(host.records.get(8).document),true);assert.deepEqual(host.records.get(8).document.assets,assets);
  assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.confirm,0);assert.doesNotMatch(textOf(host.host),/本轮文字任务未完成，原草稿未修改/);
  assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

test("分镜总时长错误明确展示模型结果，编辑目标只保存设置不提交任务",async context=>{
 let host;const document=finishedStoryboardInput(),script=document.script;
 document.settings.targetDurationSeconds=45;document.settings.targetDurationSourceScript=script;
 const ai=await mockCompatibleStoryboardTransport(context,()=>host.records.get(8).document,{status:()=>"FAILED",
  failure:{errorCode:"STUDIO_RESULT_INVALID",errorMessage:"分镜总时长为46秒，与目标成片总时长45秒不符；原文未删改"}});
 host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:calibrationPreferences});
 await click(button(host,"下一步：生成分镜"));await waitFor(()=>!!button(host,"编辑剧本与目标时长"));
 assert.match(textOf(host.host),/模型给出的分镜合计 46 秒，本次目标为 45 秒/);
 await click(button(host,"编辑剧本与目标时长"));await waitFor(()=>!!labeled(host,"全片目标时长"));
 assert.equal(host.router.currentRoute.value.query.tab,"script");
 const input=labeled(host,"全片目标时长");assert.equal(input.value,"45");
 input.props.onInput({target:{value:"48"}});await flush();
 const save=button(host,"保存目标时长");assert.ok(save&&!save.props.disabled);
 save.parent.props.onSubmit({preventDefault(){}});
 await waitFor(()=>host.records.get(8).document.settings.targetDurationSeconds===48);
 assert.equal(host.records.get(8).document.settings.targetDurationSourceScript,script);
 assert.equal(host.records.get(8).document.script,script);assert.deepEqual(host.records.get(8).document.assets,document.assets);
 assert.deepEqual(host.records.get(8).document.shots,[]);assert.equal(ai.run.length,1);assert.equal(host.calls.confirm,0);
});

test("真实15秒兼容AI结果主动应用后生成native快照，可直接编辑且旧稿与原modelResponse保留",async context=>{
  let host;const ai=await mockCompatibleStoryboardTransport(context,()=>host.records.get(8).document),document=documentFixture();document.settings.inference={template:"短剧专用15秒分镜",preferredDuration:15,stateReviewMode:"fast"};
  host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:[...calibrationPreferences,{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  await click(button(host,"AI 编排分镜"));await waitFor(()=>!!button(host,"查看并应用结果"));await click(button(host,"查看并应用结果"));await waitFor(()=>!!button(host,"应用到当前草稿")&&!button(host,"应用到当前草稿").props.disabled);
  assert.equal(ai.run.length,1);assert.equal(ai.run[0][1].operation,"STORYBOARD");assert.equal(labeled(host,"原始模型回复"),undefined);assert.equal(host.records.get(8).document.originalStoryboard,undefined);
  await click(button(host,"应用到当前草稿"));await waitFor(()=>host.records.get(8).document.originalStoryboard?.provenance==="VIMIX_COMPAT");await click(button(host,"收起详情"));
  const saved=host.records.get(8).document;assert.equal(originalProjectionCurrent(saved),true);assert.ok(saved.shots.every(shot=>shot.durationSeconds===6));assert.deepEqual(saved.storyboardBackup.shots,JSON.parse(JSON.stringify(document.shots)));assert.match(saved.originalStoryboard.responseText,/modelResponse/);
  labeled(host,"当前镜头景别").props.onInput({target:{value:"用户改成近景"}});await flush();const edited=await saveStoryboardPage(host);assert.equal(edited.originalStoryboard.currentShots[0].timeline[0].shotSize,"用户改成近景");assert.equal(originalProjectionCurrent(edited),true);assert.equal(ai.run.length,1);assert.equal(host.calls.confirm,0);
});

test("真实兼容镜头改3秒同步缩放native时间轴，保存后仍受6秒模型上限约束",async context=>{
  const source=documentFixture(),host=await setup(context,{path:"/studio/8?tab=storyboard",document:source,preferences:[{kind:"VIDEO",status:"OK",effective:{id:12,maxDurationSeconds:6}}]});
  const before=await rebuildLocalPage(host);assert.equal(Number(labeled(host,"当前镜头时长").props.max),6);labeled(host,"当前镜头时长").props.onChange({target:{value:"3"}});await flush();const after=await saveStoryboardPage(host);
  assert.equal(after.shots[0].durationSeconds,3);assert.equal(after.shots[0].timeline.at(-1).endSeconds,3);assert.equal(after.originalStoryboard.currentShots[0].durationSeconds,3);assert.equal(after.originalStoryboard.currentShots[0].timeline.at(-1).endSeconds,3);assert.equal(originalProjectionCurrent(after),true);
  const sourceRanges=shot=>shot.timeline.map(({startSeconds,endSeconds,...piece})=>piece);assert.deepEqual(sourceRanges(after.shots[0]),sourceRanges(before.shots[0]));assert.equal(host.calls.confirm,0);
});

test("上传替换剧本后下一步同步项目，移除旧角色场景物品并保留当前角色上传图", async context => {
  const document = documentFixture();
  const lin = document.assets.find(asset => asset.name === "林夏");
  Object.assign(lin, { assetId: 301, imageUrl: "/uploads/current.png", imageSource: "UPLOAD",
    mainReferenceAssetId: 302, mainReferenceImageUrl: "/uploads/reference.png" });
  document.assets.push(
    { id: "old-chen", kind: "character", name: "陈默", description: "旧人物" },
    { id: "old-station", kind: "scene", name: "车站", description: "旧场景" },
    { id: "old-letter", kind: "prop", name: "信封", description: "旧道具" });
  const host = await setup(context, { document });
  const source = "【场景：实验室】\n道具：样本盒\n林夏：样本找到了。\n顾川：开始实验。";
  const input = host.nodes().find(node => node.tag === "input" && node.props.accept?.includes(".txt"));
  await input.props.onChange({ target: { files: [{ name: "实验.txt", size: 100, text: async () => source }], value: "实验.txt" } }); await flush();
  await click(button(host, "替换剧本文本")); await flush();
  assert.equal(labeled(host, "剧本文本").value, source);
  await click(button(host, "下一步")); await waitFor(() => host.router.currentRoute.value.query.tab === "cast");
  const saved = readStudio(host.records.get(8).document);
  assert.deepEqual(saved.assets.map(a => a.name).sort(), ["实验室", "样本盒", "林夏", "顾川"].sort());
  assert.deepEqual(saved.assets.find(a => a.id === lin.id), lin);
  assert.equal(saved.analysedScript, source); assert.equal(saved.assetScope.script, source);
  assert.equal(host.calls.post.length, 0); assert.equal(host.calls.confirm, 0);
  assert.match(host.notices.at(-1), /移除4项/);
  await host.router.replace("/studio/8?tab=script"); await flush();
  await click(button(host, "下一步")); await flush();
  assert.equal(host.records.get(8).document.assets.length, 4);
});

test("自然语言剧本尚无本地设定时，一键制作恰好一次正常识别任务并自动回填设定图",async context=>{
  const document=emptyStudio();document.script="一名成年女子独自站在一间空房间中央。她缓慢抬头看向镜头，随后保持静止。总时长6秒，无对白，无额外道具。";
  const parsed=parseScreenplay(document.script);assert.equal(parsed.assets.length,0);document.beats=parsed.beats;document.analysedScript=document.script;
  const raw=JSON.stringify({characters:[{name:"成年女子",description:"成年女性，深色短发，素色便装。"}],scenes:[{name:"空房间",description:"空房间，素白墙面，柔和窗光，无额外道具。"}],props:[]});
  const ai=await mockCalibrationTransport(context,{raw}),host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:calibrationPreferences,mediaResults:true});
  context.mock.method(studioGenerationTransport,"prepare",async(id,input)=>{
    host.calls.assetPlans.push([id,structuredClone(input)]);
    const detail={plan:{id:201,projectId:id,outputKind:"IMAGE",aspectRatio:input.aspectRatio,status:"DRAFT"},shots:input.items.map((item,index)=>({id:300+index,shotNo:index+1,planVersionId:201,prompt:item.prompt})),shotAssets:Object.fromEntries(input.items.map((item,index)=>[300+index,item.referenceAssetIds]))};
    host.mediaPlans.set(201,detail);return detail;
  });
  const action=button(host,"一键生成制作");assert.ok(action);assert.equal(action.props.disabled,false);
  action.props.onClick();action.props.onClick();
  await waitFor(()=>host.records.get(8).document.assets.length===2&&host.records.get(8).document.assets.every(asset=>asset.assetId&&asset.imageSource==="GENERATED"));
  await waitFor(()=>JSON.parse(host.storage.get(`vimix.studio.setup-flow.v1:${host.session.profile.id}:8`))?.stage==="READY");
  assert.ok(ai.quote.length>=1);assert.ok(ai.quote.every(([,input])=>input.operation==="ORIGINAL_ASSETS"));
  assert.equal(ai.run.length,1);assert.equal(ai.run[0][1].operation,"ORIGINAL_ASSETS");
  assert.equal(ai.run[0][1].originalRequest.sourceScript,document.script);assert.ok(ai.run[0][1].clientRequestId);
  assert.equal(host.calls.assetPlans.length,1);assert.equal(host.calls.confirm,1);assert.equal(host.calls.assetPlans[0][1].items.length,2);
  assert.equal(host.records.get(8).document.script,document.script);assert.equal(host.notices.includes("所有设定图已回填，可直接生成分镜"),false);
  assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

test("已有全部设定成品时一键制作直接沿用，不再次识别报价或提交图片",async context=>{
  const document=documentFixture();document.assets=document.assets.map((asset,index)=>({...asset,description:`用户已确定的${asset.name}`,assetId:900+index,imageUrl:`/owned-${index}.png`,imageSource:index%2?"GENERATED":"UPLOAD"}));
  const ai=await mockCalibrationTransport(context),host=await setup(context,{path:"/studio/8?tab=cast",document,preferences:calibrationPreferences});
  await click(button(host,"一键生成制作"));await flush();
  assert.equal(ai.run.length,0);assert.equal(ai.quote.length,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.confirm,0);
  assert.deepEqual(host.records.get(8).document.assets,document.assets);assert.ok(host.notices.includes("所有设定图已回填，可直接生成分镜"));
});

test("已有完整设定时一键只制作三类缺图，统一请求且不重复识别文字",async context=>{
  const document=documentFixture();
  document.script="【场景：实验室】\n苏宁：样本盒准备好了。\n顾川：开始记录。";
  document.analysedScript=document.storyboardSourceScript=document.script;
  document.beats=parseScreenplay(document.script).beats;
  document.shots=buildStoryboards(document.beats,{targetDurationSeconds:5});
  document.assets=[
    {id:"a",kind:"character",name:"苏宁",description:"青年，灰色外套"},
    {id:"b",kind:"character",name:"顾川",description:"青年，黑色短发"},
    {id:"s",kind:"scene",name:"实验室",description:"冷光实验台"},
    {id:"p",kind:"prop",name:"样本盒",description:"透明密封盒"},
    {id:"u",kind:"prop",name:"用户封面",description:"用户上传",assetId:809,imageUrl:"/owned.png",imageSource:"UPLOAD"},
    {id:"placeholder",kind:"character",name:"未命名人物",description:""},
  ];
  const api=await mockDescriptionTransport(context);
  const host=await setup(context,{path:"/studio/8?tab=cast",document});
  await click(button(host,"一键生成制作"));await waitFor(()=>host.calls.confirm===1);
  assert.equal(api.calls.run.length,0);assert.equal(host.calls.assetPlans.length,1);
  const request=host.calls.assetPlans[0][1];
  assert.deepEqual(request.items.map(item=>item.assetKey),["a","b","s","p"]);
  assert.match(request.title,/角色2.*场景1.*物品1/);
  assert.match(request.title,/苏宁、顾川、实验室、样本盒/);
  assert.equal(host.records.get(8).document.assets.find(item=>item.id==="u").assetId,809);
  assert.equal(host.nodes().some(node=>node.props["aria-label"]==="关闭"),false);
  await click(button(host,"查看明细"));await flush();
  assert.match(textOf(host.host),/角色 · 苏宁/);assert.match(textOf(host.host),/场景 · 实验室/);assert.match(textOf(host.host),/物品 · 样本盒/);
});

test("删除剧本角色后，空白新建项不能冒充角色并继续制作",async context=>{
  const document=documentFixture();
  document.assets=document.assets.filter(asset=>asset.kind!=="character");
  Object.assign(document.assets[0],{assetId:71,imageUrl:"/scene.png",imageSource:"UPLOAD"});
  document.assets.push({id:"placeholder",kind:"character",name:"未命名人物",description:""});
  const host=await setup(context,{path:"/studio/8?tab=cast",document});
  await click(button(host,"下一步：进入分镜"));await flush();
  assert.match(textOf(host.host),/缺少“林夏”的角色设定/);
  assert.equal(host.router.currentRoute.value.query.tab,"cast");
  assert.equal(host.calls.assetPlans.length,0);
  assert.equal(host.calls.aiRun.length,0);
});

test("旧队列的设定被替换后，按当前缺图制作且不展示旧重试入口",async context=>{
  const document=documentFixture();
  document.assets=document.assets.map(asset=>({...asset,description:`${asset.name}的当前设定`}));
  const assetQueue={version:1,id:"old-setting-queue",sourceScript:document.script,visualStyle:document.settings.visualStyle,
    state:"PAUSED",autoLock:true,message:"原图片失败",items:[{id:"removed",signature:"old",state:"REQUESTED"}],
    waves:[["removed"]],currentWave:["removed"]};
  const host=await setup(context,{path:"/studio/8?tab=cast",document,assetQueue});
  assert.equal(button(host,"继续原制作"),undefined);
  assert.match(textOf(host.host),/2 张待制作/);
  await click(button(host,"一键生成制作"));await waitFor(()=>host.calls.confirm===1);
  assert.equal(host.calls.assetPlans.length,1);
  assert.deepEqual(new Set(host.calls.assetPlans[0][1].items.map(item=>item.assetKey)),new Set(document.assets.map(asset=>asset.id)));
});

test("下一步列出三项缺图并只制作场景和信，回填后进入原五镜且不重复识别人物",async context=>{
  const document=documentFixture();document.shots=Array.from({length:5},(_,index)=>({...document.shots[0],id:`keep-${index}`,title:`原镜头${index+1}`}));
  document.assets=[
    {id:"a",kind:"character",name:"林夏",description:"用户女主",assetId:21,imageUrl:"/owned-woman.png",imageSource:"LIBRARY"},
    {id:"b",kind:"character",name:"陈默",description:"用户男主",assetId:22,imageUrl:"/owned-man.png",imageSource:"LIBRARY"},
    {id:"s1",kind:"scene",name:"雨夜的咖啡店",description:"雨夜无人咖啡店"},
    {id:"s2",kind:"scene",name:"清晨的车站",description:"清晨无人车站"},
    {id:"letter",kind:"prop",name:"信",description:"米白折叠信封"},
  ];
  const originalShots=JSON.parse(JSON.stringify(document.shots)),originalCharacters=structuredClone(document.assets.slice(0,2));
  const api=await mockDescriptionTransport(context),host=await setup(context,{videoPromptAi:true,path:"/studio/8?tab=cast",document,mediaResults:true});
  context.mock.method(studioGenerationTransport,"prepare",async(id,input)=>{
    host.calls.assetPlans.push([id,structuredClone(input)]);
    const detail={plan:{id:201,projectId:id,outputKind:"IMAGE",aspectRatio:input.aspectRatio,status:"DRAFT"},shots:input.items.map((item,index)=>({id:300+index,shotNo:index+1,planVersionId:201,prompt:item.prompt})),shotAssets:Object.fromEntries(input.items.map((item,index)=>[300+index,item.referenceAssetIds]))};
    host.mediaPlans.set(201,detail);return detail;
  });
  const next=button(host,"生成 3 项设定图并进入分镜");assert.ok(next);assert.equal(next.props.disabled,false);
  assert.match(textOf(host.host),/待制作：雨夜的咖啡店、清晨的车站、信/);
  await click(next);await waitFor(()=>host.router.currentRoute.value.query.tab==="storyboard");
  assert.equal(api.calls.run.length,0);assert.equal(host.calls.assetPlans.length,1);assert.equal(host.calls.confirm,1);
  assert.deepEqual(host.calls.assetPlans[0][1].items.map(item=>item.assetKey),["s1","s2","letter"]);
  const saved=readStudio(host.records.get(8).document);assert.deepEqual(saved.shots.map(({videoPrompt,videoPromptSourceKey,firstFrameDecision,...shot})=>shot),originalShots);assert.ok(saved.shots.every(shot=>studioVideoPromptIsCurrent(saved,shot)));assert.deepEqual(host.calls.aiRun.map(([,input])=>input.operation),["VIDEO_PROMPT"]);assert.deepEqual(saved.assets.slice(0,2),originalCharacters);
  assert.ok(saved.assets.slice(2).every(asset=>asset.assetId&&asset.imageSource==="GENERATED"));
  assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

test("下一步核实期间双击只保留同一次准备，修改设定后不为未核对的新版本启动图片",async context=>{
  const document=documentFixture();document.assets.forEach(asset=>asset.description=asset.name);
  let held=false;const gate=deferred();
  const host=await setup(context,{path:"/studio/8?tab=cast",document,history:async()=>{if(held)await gate.promise;return{candidates:[],total:0,page:1,pageSize:12};}});
  held=true;const next=button(host,`生成 ${document.assets.length} 项设定图并进入分镜`);assert.ok(next);
  next.props.onClick();next.props.onClick();await flush();assert.equal(host.calls.assetPlans.length,0);
  const name=labeled(host,"角色名称")||host.nodes().find(node=>node.tag==="input"&&node.props.value==="林夏");
  assert.ok(name);name.props.onInput({target:{value:"用户改名"}});gate.resolve();await flush();
  assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.confirm,0);assert.match(textOf(host.host),/剧本或设定已变化/);
});

test("下一步图片响应未知后继续原制作沿用原确认key，不重复创建设定方案",async context=>{
  const document=documentFixture();document.assets.forEach(asset=>asset.description=asset.name);
  const host=await setup(context,{path:"/studio/8?tab=cast",document,confirm:async()=>{throw new ApiError('NETWORK_ERROR','原请求响应未知');}});
  await click(button(host,`生成 ${document.assets.length} 项设定图并进入分镜`));await waitFor(()=>host.calls.confirm===1&&!!button(host,"继续原制作"));
  const first=host.calls.confirmArgs[0];await click(button(host,"继续原制作"));await waitFor(()=>host.calls.confirm===2);
  assert.equal(host.calls.assetPlans.length,1);assert.deepEqual(host.calls.confirmArgs[1],first);
  assert.equal(host.router.currentRoute.value.query.tab,"cast");
});

test("下一步等待读取时更换主参考图，不按未核对的新参考下单",async context=>{
  const document=documentFixture();document.assets.forEach(asset=>asset.description=asset.name);
  let held=false;const gate=deferred();
  const host=await setup(context,{path:"/studio/8?tab=cast",document,history:async()=>{if(held)await gate.promise;return{candidates:[],total:0,page:1,pageSize:12};}});
  held=true;const next=button(host,`生成 ${document.assets.length} 项设定图并进入分镜`);next.props.onClick();await flush();
  const input=labeled(host,"上传设定主参考图");assert.ok(input);
  context.mock.method(assetApi,"upload",async()=>({asset:{id:887,name:"新参考",assetType:"IMAGE",url:"/new-main-reference.png"}}));
  await input.props.onChange({target:{files:[{name:"new.png",type:"image/png"}],value:"new.png"}});await flush();
  gate.resolve();await flush();assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.confirm,0);
  assert.match(textOf(host.host),/剧本或设定已变化/);
});

test("手动AI编排点击后后台运行，设置与历史只能页内展开，原运行任务不重复提交",async context=>{
 let latest,requests=0;
 const {studioAiTransport}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
 const document=documentFixture();document.settings.inference={template:"短剧专用15秒分镜",preferredDuration:15,stateReviewMode:"fast"};
 context.mock.method(studioAiTransport,"quote",async(_id,input)=>({...input,modelName:"隔离文字模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false}));
 context.mock.method(studioAiTransport,"run",async(id,input)=>{
  requests++;latest={taskId:79,projectId:id,operation:input.operation,status:"RUNNING",sourceScript:document.script,sourceRevision:input.expectedRevision,
   clientRequestId:input.clientRequestId,textModelId:3,priceVersionId:7,isDev:false,result:null,errorCode:null,errorMessage:null,createdAt:"2026-10-28T05:40:00Z",updatedAt:"2026-10-28T05:40:00Z"};
  return latest;
 });
 context.mock.method(studioAiTransport,"get",async()=>latest);
 context.mock.method(studioAiTransport,"recent",async()=>latest?[latest]:[]);
 const host=await setup(context,{path:"/studio/8?tab=storyboard",document,preferences:calibrationPreferences});
 await click(button(host,"AI 编排分镜"));await waitFor(()=>requests===1);
 assert.equal(host.nodes().some(n=>n.props.role==="dialog"||n.props["aria-modal"]),false);
 assert.equal(labeled(host,"创作任务设置与结果"),undefined);assert.match(textOf(host.host),/编排分镜/);
 await click(button(host,"任务设置与历史"));await flush();
 assert.ok(labeled(host,"创作任务设置与结果"));
 assert.equal(host.nodes().some(n=>n.props.role==="dialog"||n.props["aria-modal"]),false);
 assert.equal(textOf(host.body),"");
 await click(labeled(host,"收起任务详情"));await flush();
 assert.equal(labeled(host,"创作任务设置与结果"),undefined);assert.equal(requests,1);
});


const scriptCreationBriefFixture=()=>({idea:"两个陌生人在车站归还一把旧雨伞",characterCount:2,sceneCount:1,durationSeconds:45,genre:"温暖日常",characters:"林夏与陈默",scenes:"车站，保持同一场景",props:"旧雨伞",dialogueStyle:"自然简短"});
const createdScreenplay="【场景：车站】\n林夏：这是你的伞吗？\n陈默接过旧雨伞，轻轻点头。\n陈默：是的，谢谢你还记得。";
async function mockScriptCreationTransport(context,readDocument,warnings=[]){
  const {studioAiTransport}=await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
  const calls={quote:[],run:[],get:[],briefs:[]};let latest;
  context.mock.method(studioAiTransport,"quote",async(id,input)=>{calls.quote.push([id,structuredClone(input)]);return {...input,modelName:"隔离剧本模型",priceVersionId:7,rateUncachedInput:2,rateOutput:8,rateCacheRead:.5,rateCacheWrite:2.5,isDev:false};});
  context.mock.method(studioAiTransport,"run",async(id,input)=>{
    calls.run.push([id,structuredClone(input)]);const frozen=structuredClone(readDocument(id));
    assert.ok(["SCRIPT_CREATE","SCRIPT_RECOMMEND"].includes(input.operation));assert.equal(input.originalRequest,undefined);calls.briefs.push(frozen.scriptBrief);
    latest={taskId:7700+calls.run.length,projectId:id,operation:input.operation,status:"SUCCEEDED",sourceScript:frozen.script,sourceScriptDraft:frozen.scriptDraft??"",scriptBrief:frozen.scriptBrief,sourceRevision:input.expectedRevision,
      clientRequestId:input.clientRequestId,textModelId:input.textModelId,priceVersionId:input.priceVersionId,isDev:false,result:input.operation==="SCRIPT_RECOMMEND"?{scriptRecommendation:{...frozen.scriptBrief,characterCount:3,sceneCount:2,durationSeconds:80,characters:"林夏、陈默、站务员",scenes:"先站台，后车站出口",props:"一把旧雨伞",dialogueStyle:"口语简短，结尾留白"},warnings:[]}:{screenplay:createdScreenplay,warnings},errorCode:null,errorMessage:null,createdAt:"2026-10-30T05:00:00Z",updatedAt:"2026-10-30T05:00:00Z"};return latest;
  });
  context.mock.method(studioAiTransport,"get",async(_id,id)=>{calls.get.push(id);return latest;});
  context.mock.method(studioAiTransport,"recent",async()=>latest?[latest]:[]);return calls;
}

test("创作剧本按钮后台生成并自动保存草稿，使用前不改变已有剧本设定分镜",async context=>{
  let host;const api=await mockScriptCreationTransport(context,id=>host.records.get(id).document,["建议先核对连续动作是否能在余时内演完。"]);
  const document=documentFixture();document.scriptBrief=scriptCreationBriefFixture();const before=JSON.parse(JSON.stringify(document));
  host=await setup(context,{path:"/studio/8?section=creative&tab=write",document,preferences:calibrationPreferences});
  await click(button(host,"AI 一键创作剧本"));
  await waitFor(()=>host.records.get(8).document.scriptDraft===createdScreenplay&&!!button(host,"使用剧本并继续")&&!button(host,"使用剧本并继续").props.disabled);
  const saved=host.records.get(8).document;assert.equal(saved.script,before.script);assert.deepEqual(saved.assets,before.assets);assert.deepEqual(saved.shots,before.shots);assert.equal(saved.calibrationRecords.at(-1).operation,"SCRIPT_CREATE");
  assert.match(textOf(host.host),/剧本创作提示/);assert.match(textOf(host.host),/建议先核对连续动作是否能在余时内演完/);
  assert.equal(labeled(host,"创作剧本文本").props.value,createdScreenplay);assert.equal(api.run.length,1);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.calls.post.length,0);
  assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
  await click(button(host,"使用剧本并继续"));await flush();
  const modal=host.nodes().find(node=>node.props.role==="dialog");assert.ok(modal);assert.match(textOf(modal),/使用新剧本/);assert.equal(modal.parent.props.class?.includes?.("drawer")??false,false);
  assert.equal(host.records.get(8).document.script,before.script);
  await click(button(host,"使用新剧本"));await waitFor(()=>host.router.currentRoute.value.query.tab==="script");
  const used=host.records.get(8).document;assert.equal(used.script,createdScreenplay);assert.equal(used.scriptBackup.script,before.script);assert.deepEqual(used.assets,before.assets);assert.deepEqual(used.shots,before.shots);assert.equal(used.scriptBrief.durationSeconds,45);assert.ok(used.settings.durationSeconds<=30);
});

test("空项目生成剧本后直接使用进入剧本输入，不出现替换确认或图片调用",async context=>{
  let host;const api=await mockScriptCreationTransport(context,id=>host.records.get(id).document);
  const document={...emptyStudio(),scriptBrief:scriptCreationBriefFixture()};
  host=await setup(context,{path:"/studio/8?section=creative&tab=write",document,preferences:calibrationPreferences});
  await click(button(host,"AI 一键创作剧本"));await waitFor(()=>host.records.get(8).document.scriptDraft===createdScreenplay&&!button(host,"使用剧本并继续").props.disabled);
  assert.equal(host.records.get(8).document.script,"");await click(button(host,"使用剧本并继续"));await waitFor(()=>host.router.currentRoute.value.query.tab==="script");
  assert.equal(host.records.get(8).document.script,createdScreenplay);assert.equal(labeled(host,"剧本文本").props.value,createdScreenplay);assert.equal(host.nodes().some(node=>node.props.role==="dialog"),false);
  assert.equal(api.run.length,1);assert.equal(host.calls.post.length,0);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);
});

test("本机新草稿的一键创作自动创建项目并携带创作要求继续同一次剧本任务",async context=>{
  let host;const api=await mockScriptCreationTransport(context,id=>host.records.get(id).document);
  host=await setup(context,{path:"/studio?section=creative&tab=write",preferences:calibrationPreferences});
  labeled(host,"故事想法").props.onInput({target:{value:"车站里两个人归还雨伞"}});await flush();
  labeled(host,"角色数量").props.onInput({target:{value:"2"}});await flush();labeled(host,"场景数量").props.onInput({target:{value:"1"}});await flush();
  await click(button(host,"AI 一键创作剧本"));await waitFor(()=>host.records.get(55)?.document.scriptDraft===createdScreenplay);
  assert.equal(workbenchApi.create.mock.calls.length,1);assert.equal(workbenchApi.create.mock.calls[0].arguments[0].workspace,"STUDIO");
  assert.equal(host.router.currentRoute.value.path,"/studio/55");assert.equal(host.router.currentRoute.value.query.tab,"write");
  assert.equal(host.records.get(55).document.scriptBrief.idea,"车站里两个人归还雨伞");assert.equal(host.records.get(55).document.scriptBrief.sceneCount,1);assert.equal(host.records.get(55).document.script,"");assert.equal(api.run.length,1);assert.equal(api.run[0][0],55);
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.nodes().some(node=>node.props.role==="dialog"),false);
});


test("一句想法先推荐设定，用户修改人物场景物品后显式创作才生成最终剧本",async context=>{
  let host;const api=await mockScriptCreationTransport(context,id=>host.records.get(id).document);
  const document={...emptyStudio(),scriptBrief:{...scriptCreationBriefFixture(),characters:"",scenes:"",props:"",dialogueStyle:""}};
  host=await setup(context,{path:"/studio/8?section=creative&tab=write",document,preferences:calibrationPreferences});
  await click(button(host,"推荐人物与场景"));await waitFor(()=>host.records.get(8).document.scriptBrief.characters==="林夏、陈默、站务员"&&!button(host,"AI 一键创作剧本").props.disabled);
  const recommended=host.records.get(8).document;assert.equal(recommended.scriptBrief.characterCount,3);assert.equal(recommended.scriptBrief.sceneCount,2);assert.equal(recommended.scriptDraft,undefined);assert.equal(recommended.script,"");
  assert.equal(recommended.calibrationRecords.at(-1).operation,"SCRIPT_RECOMMEND");assert.deepEqual(api.run.map(([,input])=>input.operation),["SCRIPT_RECOMMEND"]);await flush();assert.equal(api.run.length,1);
  for(const [label,value] of [["人物与关系要求","只要林夏和陈默，不出现站务员"],["场景与切换要求","全部发生在站台，不切换场景"],["剧本重要物品","把旧雨伞换成纸盒"]]){labeled(host,label).props.onInput({target:{value}});await flush();}
  labeled(host,"角色数量").props.onInput({target:{value:"2"}});await flush();labeled(host,"场景数量").props.onInput({target:{value:"1"}});await flush();
  assert.equal(api.run.length,1);await click(button(host,"AI 一键创作剧本"));await waitFor(()=>host.records.get(8).document.scriptDraft===createdScreenplay);
  assert.deepEqual(api.run.map(([,input])=>input.operation),["SCRIPT_RECOMMEND","SCRIPT_CREATE"]);assert.equal(api.briefs[1].characterCount,2);assert.equal(api.briefs[1].sceneCount,1);assert.equal(api.briefs[1].characters,"只要林夏和陈默，不出现站务员");assert.equal(api.briefs[1].scenes,"全部发生在站台，不切换场景");assert.equal(api.briefs[1].props,"把旧雨伞换成纸盒");
  assert.equal(host.records.get(8).document.script,"");assert.equal(host.calls.post.length,0);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.nodes().some(node=>node.props.role==="dialog"),false);
});

test("新草稿只凭故事想法推荐时自动创建一次项目，不顺带生成剧本",async context=>{
  let host;const api=await mockScriptCreationTransport(context,id=>host.records.get(id).document);
  host=await setup(context,{path:"/studio?section=creative&tab=write",preferences:calibrationPreferences});
  labeled(host,"故事想法").props.onInput({target:{value:"失物招领处归还一件物品"}});await flush();await click(button(host,"推荐人物与场景"));
  await waitFor(()=>host.records.get(55)?.document.scriptBrief.characters==="林夏、陈默、站务员"&&!button(host,"AI 一键创作剧本").props.disabled);
  assert.equal(workbenchApi.create.mock.calls.length,1);assert.equal(host.router.currentRoute.value.path,"/studio/55");assert.deepEqual(api.run.map(([,input])=>input.operation),["SCRIPT_RECOMMEND"]);
  assert.equal(host.records.get(55).document.scriptBrief.idea,"失物招领处归还一件物品");assert.equal(host.records.get(55).document.scriptDraft,undefined);assert.equal(host.records.get(55).document.script,"");await flush();assert.equal(api.run.length,1);
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.confirm,0);assert.equal(host.calls.assetPlans.length,0);assert.equal(host.nodes().some(node=>node.props.role==="dialog"),false);
});


test("真实视频按钮先生成并应用独立AI正文，再以人物场景物品成品图ID提交视频且不改镜头",async context=>{
  const document=mediaReady(documentFixture(),{body:false});
  document.assets.push({id:"owned-cup",kind:"prop",name:"杯子",description:"人物手中的白瓷杯",assetId:1900,imageUrl:"/owned-cup.png",imageSource:"LIBRARY"});
  document.shots[0].linkedAssetIds=["owned-cup"];
  const before=structuredClone(document),aiGate=deferred();let aiTask;
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document,videoPromptAi:true,mediaResults:true,
    videoPromptRun:async task=>{aiTask=task;await aiGate.promise;return task;}});
  await click(button(host,"生成视频"));await waitFor(()=>host.calls.aiRun.length===1);
  assert.equal(host.calls.aiRun[0][1].operation,"VIDEO_PROMPT");assert.deepEqual(host.calls.aiRun[0][1].targetShotIds,document.shots.map(shot=>shot.id));
  assert.equal(host.calls.post.length,0);assert.equal(host.calls.quotes.length,0);assert.equal(host.calls.confirm,0);
  assert.equal(host.records.get(8).document.shots[0].videoPrompt,undefined);
  aiGate.resolve();await waitFor(()=>host.calls.confirm===2&&shotJournal(host)?.queue===null);
  const saved=host.records.get(8).document,request=host.calls.post.find(([,input])=>input.kind==="VIDEO")[1];
  assert.equal(host.calls.aiQuote.length,1);assert.equal(host.calls.aiRun.length,1);
  assert.deepEqual(host.calls.confirmArgs.map(args=>args[3]),["IMAGES","DIRECT_VIDEO"]);
  assert.equal(saved.shots[0].videoPrompt,aiTask.result.shots[0].videoPrompt);assert.equal(studioVideoPromptIsCurrent(saved,saved.shots[0]),true);
  assert.deepEqual(saved.shots[0].firstFrameDecision,aiTask.result.shots[0].firstFrameDecision);
  assert.match(textOf(host.host),/AI 首帧策略 · 独立首帧/);assert.match(textOf(host.host),/按本镜首帧固定人物与场景/);
  assert.equal(request.prompt,studioVideoPrompt(saved,saved.shots[0]));
  assert.ok(request.prompt.startsWith("输入首帧：本镜第0秒画面"));
  assert.ok(request.prompt.includes(aiTask.result.shots[0].videoPrompt));
  assert.equal(request.firstFrameAssetId,9001);
  const refs=resolveShotAssets(before.shots[0],before.assets);assert.deepEqual(new Set(refs.flatMap(item=>item.assets.map(asset=>asset.kind))),new Set(["character","scene","prop"]));
  assert.deepEqual(request.referenceAssetIds,refs.map(item=>item.assetId));assert.ok(request.referenceAssetIds.includes(1900));
  assert.deepEqual(host.calls.events.slice(0,4),["ai-quote","ai-run","post","post"]);
  assert.deepEqual(host.calls.post.map(([,input])=>input.kind),["IMAGE","VIDEO"]);
  const authored=shot=>{const{videoPrompt,videoPromptSourceKey,firstFrameDecision,imageUrl,videoUrl,imageAssetId,videoAssetId,imageCandidateId,videoCandidateId,firstFrameAssetId,firstFrameUrl,firstFrameSignature,firstFrameSignatureVersion,firstFrameSource,firstFrameSourceCandidateId,...rest}=shot;return rest;};
  assert.deepEqual(JSON.parse(JSON.stringify(saved.shots.map(authored))),JSON.parse(JSON.stringify(before.shots.map(authored))));assert.deepEqual(saved.assets,before.assets);
  assert.equal(saved.originalStoryboard,before.originalStoryboard);assert.ok(saved.calibrationRecords.some(record=>record.operation==="VIDEO_PROMPT"&&record.taskId===aiTask.taskId));
  assert.equal(host.calls.assetPlans.length,0);assert.equal(host.nodes().some(node=>node.props.role==="dialog"||node.props["aria-modal"]),false);
});

test("真实全能多参缺少成品图时在文字报价和视频请求前明确拒绝",async context=>{
  const document=mediaReady(documentFixture(),{body:false});delete document.assets.find(asset=>asset.kind==="scene").imageSource;
  const host=await setup(context,{path:"/studio/8?tab=storyboard",document,videoPromptAi:true});
  await click(button(host,"生成视频"));await waitFor(()=>/缺少成品图/.test(textOf(host.host)));
  assert.equal(host.calls.aiQuote.length,0);assert.equal(host.calls.aiRun.length,0);assert.equal(host.calls.post.length,0);assert.equal(host.calls.confirm,0);
});


test("旧未知媒体收据重开没有独立AI正文时继续视频仅核实原请求，不先购买文字",async context=>{
  let attempts=0;
  const host=await setup(context,{videoReady:true,videoPromptAi:true,path:"/studio/8?tab=storyboard",document:documentFixture(),confirm:async()=>{
    if(++attempts===1)throw Error("原视频提交响应中断");
    const plan=[...host.mediaPlans.values()][0];
    for(const shot of plan.shots)host.mediaResults.push({candidateId:2600+shot.shotNo,kind:"VIDEO",status:"AVAILABLE",taskStatus:"SUCCEEDED",planVersionId:plan.plan.id,shotId:shot.id,shotNo:shot.shotNo,previewUrl:`/old-receipt-${shot.shotNo}.mp4`,expiresAt:"2099-01-01T00:00:00Z",isDev:false});
    return{id:801,status:"QUEUED"};
  }});
  await click(button(host,"生成视频"));
  await waitFor(()=>host.calls.confirm===1&&!!shotJournal(host)?.runs[0]?.submission&&!!button(host,"继续原队列"));
  const original=structuredClone(host.calls.confirmArgs[0]),oldJournal=structuredClone(shotJournal(host)),receipt=structuredClone(oldJournal.runs[0].submission),record=host.records.get(8);
  // Model an older saved project: its funded video journal survives, while the
  // document has never stored the later independent prose fields.
  const legacy=structuredClone(record.document);
  for(const shot of legacy.shots){
    for(const field of ["videoPrompt","videoPromptSourceKey","firstFrameDecision","firstFrameAssetId","firstFrameUrl",
      "firstFrameSignature","firstFrameSignatureVersion","firstFrameSource"])delete shot[field];
  }
  await host.router.push("/studio/9?tab=storyboard");await flush();
  host.records.set(8,{...record,document:legacy});
  // Seed the exact pre-prose v2 frozen input, rather than deleting prose from
  // the input of a newer paid run and pretending its semantic hash still fits.
  for(const shot of legacy.shots){
    const hash=await studioShotSignature(legacy,shot);
    oldJournal.queue.signatures[shot.id]=hash;
    oldJournal.queue.firstFrames[shot.id]=null;
    for(const run of oldJournal.runs.filter(run=>run.shotId===shot.id))run.signature=`${hash}:0`;
    const plan=host.mediaPlans.get(oldJournal.queue.batchPlanId),run=oldJournal.runs.find(run=>run.shotId===shot.id);
    delete plan.firstFrameAssets[run.backendShotId];
    plan.shots.find(item=>item.id===run.backendShotId).prompt=studioVideoPrompt(legacy,shot);
  }
  host.storage.set(shotJournalKey(host),JSON.stringify(oldJournal));
  await host.router.push("/studio/8?tab=storyboard");await flush();if(button(host,"高级编辑"))await click(button(host,"高级编辑"));
  assert.ok(host.records.get(8).document.shots.every(shot=>shot.videoPrompt===undefined&&!shot.promptOverride));
  assert.deepEqual(shotJournal(host).runs[0].submission,receipt);assert.equal(host.calls.confirm,1);
  await click(button(host,"生成视频"));await waitFor(()=>host.calls.confirm===2&&shotJournal(host)?.queue===null);
  assert.deepEqual(host.calls.confirmArgs[1],original);assert.equal(host.calls.post.length,1);assert.equal(host.calls.quotes.length,1);
  assert.equal(host.calls.aiQuote.length,0);assert.equal(host.calls.aiRun.length,0);
  assert.ok(host.records.get(8).document.shots.every(shot=>shot.videoPrompt===undefined));
  assert.deepEqual(shotJournal(host).runs.map(run=>run.signature),oldJournal.runs.map(run=>run.signature));
});
