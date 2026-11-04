import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, ref } from "vue";
import { componentServer, mountComponent, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { useStudioSetupFlow } = await server.ssrLoadModule("/src/composables/use-studio-setup-flow.ts");
const { emptyStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { attachCompatibleStoryboardState } = await server.ssrLoadModule("/src/creation/compatible-storyboard.ts");
const { assetWorkflowSignature } = await server.ssrLoadModule("/src/creation/asset-workflow.ts");
const { bindStudioVideoPrompts,studioVideoPromptIsCurrent } = await server.ssrLoadModule("/src/creation/studio-video-prompt-source.ts");
const flush = async () => { for (let index = 0; index < 8; index++) await settle(); };
const waitFor = async predicate => { for (let index = 0; index < 100 && !predicate(); index++) await flush(); assert.equal(!!predicate(), true); };
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const journalKey = "vimix.studio.setup-flow.v1:1:8";
const scriptBrief={idea:"两位邻居因一把旧钥匙和解",characterCount:2,sceneCount:2,durationSeconds:60,genre:"日常",characters:"",scenes:"",props:"钥匙",dialogueStyle:"自然口语"};

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "setup-flow-test"], ...(overrides.initialStorage ?? [])]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => storage.get(key) ?? null, setItem(key, value) { if (overrides.failStorage) throw Error("disk full");overrides.storageWrite?.(key,value); storage.set(key, value); }, removeItem: key => storage.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), ready = ref(true), document = ref({ ...emptyStudio(), script: "林夏打开信封，走出咖啡店。", ...(overrides.document ?? {}) });
  const calls = { show: [], showTargets:[], showPresentations:[], start: [], apply: [], resume: [], recover: 0, close: 0, newRequest: 0, imageStart: 0, imageResume: 0, imageStop: 0, ready: 0, errors: [],clearedErrors:[] };
  const jobs = new Map(overrides.jobs ?? []); let selectedOperation = "ASSETS", selectedTargets=[],taskSequence = 100;
  const ai = {
    activeJob: ref(null), applying: ref(false), starting:ref(false),launching:ref(false),locked:ref(false),receiptBlocked:ref(false),currentAppliedStoryboard:ref(null),recentJobs:ref([]),preparingResult: ref(false), canApply: ref(true), uncertain: ref(false), error: ref(""), resultError: ref(""), canStart: ref(overrides.canStart ?? true), appliedTaskIds: ref(new Set(overrides.appliedIds??[])),
    async show(operation,_target,presentation) { calls.show.push(operation);calls.showTargets.push(_target);calls.showPresentations.push(presentation); selectedOperation = operation;selectedTargets=Array.isArray(_target)?[..._target]:[]; ai.activeJob.value = null;
      if (overrides.show) await overrides.show(operation, ai); },
    async start() { calls.start.push(selectedOperation);
      assert.ok(storage.has(journalKey), "the flow must be durable before starting AI");
      if (overrides.start) return overrides.start(selectedOperation, ai, jobs);
      const job = { taskId: ++taskSequence, projectId: projectId.value, operation: selectedOperation, sourceScript: document.value.script, status: "RUNNING",
        ...(selectedOperation==="VIDEO_PROMPT"?{targetShots:JSON.parse(JSON.stringify(document.value.shots.filter(shot=>selectedTargets.includes(shot.id))))}:{}) };
      jobs.set(job.taskId, job); ai.activeJob.value = job; },
    async resume(taskId) { calls.resume.push(taskId); if (overrides.resume) return overrides.resume(taskId, ai, jobs); ai.activeJob.value = jobs.get(taskId) ?? null; },
    async recover() { calls.recover++; if (overrides.recover) return overrides.recover(ai, jobs); },
    async applyResult() { const job = ai.activeJob.value; assert.equal(job.status, "SUCCEEDED");
      calls.apply.push([job.operation, job.taskId]); ai.applying.value = true;
      if (overrides.apply && !await overrides.apply(job, document)) { ai.applying.value = false; return false; }
      ai.appliedTaskIds.value = new Set([...ai.appliedTaskIds.value, job.taskId]); ai.applying.value = false; return true; },
    newRequest() { calls.newRequest++; ai.activeJob.value = null; ai.uncertain.value = false; ai.error.value = ""; },
    close() { calls.close++; },
  };
  const images = { running: ref(false), hasPending: ref(false), error: ref(""),
    async start() { calls.imageStart++;
      assert.equal(JSON.parse(storage.get(journalKey)).stage, "IMAGES");
      if (overrides.imageStart) return overrides.imageStart(images);
      images.running.value = true; images.hasPending.value = true; return true; },
    async resume() { calls.imageResume++; if (overrides.imageResume) return overrides.imageResume(images);
      images.running.value = true; return true; },
    stop() { calls.imageStop++; images.running.value = false; },
  };
  let flow;
  await mountComponent(context, defineComponent({ setup() {
    flow = useStudioSetupFlow({ ownerId, projectId, document, ready,restorationReady:overrides.restorationReady, ai, images,
      onReady: () => calls.ready++, onError: message => {calls.errors.push(message);overrides.onError?.(message);},onErrorCleared:previous=>{calls.clearedErrors.push(previous);overrides.onErrorCleared?.(previous);} }); return () => null;
  } }), {});
  function completeAi(status = "SUCCEEDED") {
    const job = { ...ai.activeJob.value, status }; jobs.set(job.taskId, job); ai.activeJob.value = job;
  }
  async function reachImages() {
    await flow.start(); completeAi(); await waitFor(() => ai.activeJob.value?.operation === "ASSET_AUDIT");
    completeAi(); await waitFor(() => calls.imageStart === 1);
  }
  return { ownerId, projectId, ready, document, ai, images, flow, calls, storage, jobs, completeAi, reachImages };
}

test("一键设定严格等待ASSETS成功应用，再AUDIT成功应用，再等待真实图片队列完成后READY", async context => {
  const state = await setup(context); await state.flow.start();
  assert.deepEqual(state.calls.start, ["ASSETS"]); assert.deepEqual(state.calls.apply, []); assert.equal(state.calls.imageStart, 0);
  assert.equal(JSON.parse(state.storage.get(journalKey)).taskId, 101); assert.equal(state.flow.running.value, true);
  state.completeAi(); await waitFor(() => state.calls.start.length === 2);
  assert.deepEqual(state.calls.start, ["ASSETS", "ASSET_AUDIT"]); assert.deepEqual(state.calls.apply, [["ASSETS", 101]]);
  assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.ready, 0);
  state.completeAi(); await waitFor(() => state.calls.imageStart === 1);
  assert.deepEqual(state.calls.apply, [["ASSETS", 101], ["ASSET_AUDIT", 102]]); assert.equal(state.calls.ready, 0);
  state.images.running.value = false; state.images.hasPending.value = false;
  await waitFor(() => state.calls.ready === 1);
  assert.equal(state.flow.running.value, false); assert.equal(state.flow.pending.value, false);
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "READY");
  await flush(); assert.equal(state.calls.ready, 1);
});

test("剧本变化后旧AI成功结果不能应用或推进图片生成", async context => {
  const state = await setup(context); await state.flow.start();
  state.document.value.script += "用户新增的剧情。"; state.completeAi(); await waitFor(() => !state.flow.running.value);
  assert.match(state.flow.error.value, /剧本已变化/); assert.deepEqual(state.calls.apply, []);
  assert.deepEqual(state.calls.start, ["ASSETS"]); assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.ready, 0);
});

test("停止后迟到结果只保留，继续核实同一任务并仅应用一次，不重新识别扣费", async context => {
  const state = await setup(context); await state.flow.start(); state.flow.stop(); state.completeAi(); await flush();
  assert.equal(state.flow.running.value, false); assert.deepEqual(state.calls.apply, []); assert.equal(state.calls.imageStart, 0);
  await state.flow.resume(); await waitFor(() => state.ai.activeJob.value?.operation === "ASSET_AUDIT");
  assert.ok(state.calls.resume.length >= 1); assert.ok(state.calls.resume.every(id => id === 101));
  assert.deepEqual(state.calls.apply, [["ASSETS", 101]]);
  assert.deepEqual(state.calls.start, ["ASSETS", "ASSET_AUDIT"]); assert.equal(state.calls.imageStop, 1);
});

test("初次加载AI模型时停止或切换项目，迟到show完成不能继续启动付费AI", async context => {
  for (const action of ["stop", "project"]) {
    const gate = deferred(), state = await setup(context, { show: () => gate.promise });
    const request = state.flow.start(); await waitFor(() => state.calls.show.length === 1);
    if (action === "stop") state.flow.stop(); else { state.projectId.value = 9; state.storage.set("vimix.token", "new-project-token"); await flush(); }
    gate.resolve(); await request; await flush();
    assert.deepEqual(state.calls.start, [], "停止或换项目后不得由旧show启动AI");
    assert.deepEqual(state.calls.apply, []); assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.ready, 0);
    assert.equal(state.flow.running.value, false);
    if (action === "stop") assert.equal(JSON.parse(state.storage.get(journalKey)).state, "PAUSED");
    else assert.equal(state.storage.has("vimix.studio.setup-flow.v1:1:9"), false);
  }
});

test("恢复待启动阶段时show期间停止或切项目，不得替新项目启动任务或写入旧流程", async context => {
  const journal = { version: 1, flow: "SETUP", stage: "IDENTIFY", sourceScript: "林夏打开信封，走出咖啡店。", taskId: null, state: "PAUSED", waitingForStart: true };
  for (const action of ["stop", "project"]) {
    const gate = deferred(), state = await setup(context, { initialStorage: [[journalKey, JSON.stringify(journal)]], show: () => gate.promise });
    const request = state.flow.resume(); await waitFor(() => state.calls.show.length === 1);
    if (action === "stop") state.flow.stop(); else { state.projectId.value = 9; state.storage.set("vimix.token", "new-project-token"); await flush(); }
    gate.resolve(); await request; await flush();
    assert.deepEqual(state.calls.start, []); assert.deepEqual(state.calls.resume, []); assert.deepEqual(state.calls.apply, []);
    assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.ready, 0); assert.equal(state.flow.running.value, false);
    if (action === "project") assert.equal(state.storage.has("vimix.studio.setup-flow.v1:1:9"), false);
  }
});

test("恢复旧taskId的读取期间停止或切项目，迟到成功不能应用或推进下一收费阶段", async context => {
  const journal = { version: 1, flow: "SETUP", stage: "IDENTIFY", sourceScript: "林夏打开信封，走出咖啡店。", taskId: 77, state: "PAUSED", waitingForStart: false };
  const job = { taskId: 77, projectId: 8, operation: "ASSETS", sourceScript: journal.sourceScript, status: "SUCCEEDED" };
  for (const action of ["stop", "project"]) {
    const gate = deferred(), state = await setup(context, { initialStorage: [[journalKey, JSON.stringify(journal)]], jobs: [[77, job]],
      resume: async (taskId, ai) => { await gate.promise; ai.activeJob.value = job; } });
    const request = state.flow.resume(); await waitFor(() => state.calls.resume.length === 1);
    if (action === "stop") state.flow.stop(); else { state.projectId.value = 9; state.storage.set("vimix.token", "new-project-token"); await flush(); }
    gate.resolve(); await request; await flush();
    assert.deepEqual(state.calls.resume, [77]); assert.deepEqual(state.calls.start, []); assert.deepEqual(state.calls.apply, []);
    assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.ready, 0); assert.equal(state.flow.running.value, false);
    if (action === "project") assert.equal(state.storage.has("vimix.studio.setup-flow.v1:1:9"), false);
  }
});

test("图片未知请求暂停总流程，继续只恢复原图片队列，不重跑识别或新建图片队列", async context => {
  const state = await setup(context, { imageStart: async images => { images.hasPending.value = true; images.error.value = "原请求响应未知"; return false; },
    imageResume: async images => { images.error.value = ""; images.running.value = true; return true; } });
  await state.reachImages(); await waitFor(() => !state.flow.running.value);
  assert.match(state.flow.error.value, /响应未知/); assert.equal(state.calls.ready, 0);
  await state.flow.resume(); assert.equal(state.calls.imageStart, 1); assert.equal(state.calls.imageResume, 1);
  assert.deepEqual(state.calls.start, ["ASSETS", "ASSET_AUDIT"]);
  state.images.running.value = false; state.images.hasPending.value = false; await waitFor(() => state.calls.ready === 1);
});

test("恢复UNKNOWN文字任务时打开页面零启动，继续只读取原taskId", async context => {
  const journal = { version: 1, stage: "IDENTIFY", sourceScript: "林夏打开信封，走出咖啡店。", taskId: 77, state: "RUNNING", waitingForStart: false };
  const job = { taskId: 77, projectId: 8, operation: "ASSETS", sourceScript: journal.sourceScript, status: "UNKNOWN" };
  const state = await setup(context, { initialStorage: [[journalKey, JSON.stringify(journal)]], jobs: [[77, job]] });
  await flush(); assert.equal(state.flow.running.value, false); assert.equal(state.flow.pending.value, true); assert.deepEqual(state.calls.start, []);
  await state.flow.resume(); assert.deepEqual(state.calls.resume, [77]); assert.deepEqual(state.calls.start, []); assert.equal(state.calls.imageStart, 0);
  state.completeAi(); await waitFor(() => state.ai.activeJob.value?.operation === "ASSET_AUDIT");
  assert.deepEqual(state.calls.apply, [["ASSETS", 77]]); assert.deepEqual(state.calls.start, ["ASSET_AUDIT"]);
  state.completeAi(); await waitFor(() => state.calls.imageStart === 1);
  assert.deepEqual(state.calls.start, ["ASSET_AUDIT"], "旧记录没有flow字段仍应走SETUP，不启动DETAIL");
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "IMAGES"); assert.equal(state.calls.ready, 0);
});

test("项目切换与不可应用的AI结果不继续推进，损坏存储和进度落盘失败零启动", async context => {
  const state = await setup(context); await state.flow.start(); const oldJob = state.ai.activeJob.value;
  state.projectId.value = 9; await flush(); state.ai.activeJob.value = { ...oldJob, status: "SUCCEEDED" }; await flush();
  assert.equal(state.calls.imageStart, 0); assert.deepEqual(state.calls.apply, []); assert.equal(state.storage.has("vimix.studio.setup-flow.v1:1:9"), false);
  const failed = await setup(context, { apply: async () => false }); await failed.flow.start(); failed.completeAi(); await waitFor(() => !failed.flow.running.value);
  assert.match(failed.flow.error.value, /结果尚不可应用/); assert.equal(failed.calls.imageStart, 0); assert.deepEqual(failed.calls.start, ["ASSETS"]);
  const corrupt = await setup(context, { initialStorage: [[journalKey, "corrupt"]] }); await corrupt.flow.start();
  assert.deepEqual(corrupt.calls.start, []); assert.equal(corrupt.storage.get(journalKey), "corrupt");
  const full = await setup(context, { failStorage: true }); await full.flow.start(); assert.deepEqual(full.calls.start, []);
});

test("图片启动返回false且没有进行中、待核实或错误状态时不能误标READY", async context => {
  const state = await setup(context, { imageStart: async () => false });
  await state.reachImages(); await waitFor(() => !state.flow.running.value);
  assert.equal(state.images.running.value, false); assert.equal(state.images.hasPending.value, false); assert.equal(state.images.error.value, "");
  assert.equal(state.calls.ready, 0); assert.equal(state.flow.pending.value, true);
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "IMAGES"); assert.equal(JSON.parse(state.storage.get(journalKey)).state, "PAUSED");
  assert.match(state.flow.error.value, /未完成|暂停/);
  await state.flow.resume(); await waitFor(() => !state.flow.running.value);
  assert.equal(state.calls.imageStart, 2); assert.equal(state.calls.ready, 0); assert.deepEqual(state.calls.start, ["ASSETS", "ASSET_AUDIT"]);
});

test("原图片队列恢复返回false并清空进行中状态时仍暂停，不当成生成完成", async context => {
  const journal = { version: 1, flow: "SETUP", stage: "IMAGES", sourceScript: "林夏打开信封，走出咖啡店。", taskId: null, state: "RUNNING", waitingForStart: true };
  const state = await setup(context, { initialStorage: [[journalKey, JSON.stringify(journal)]], imageResume: async images => {
    images.running.value = false; images.hasPending.value = false; images.error.value = ""; return false;
  } });
  state.images.hasPending.value = true; await state.flow.resume(); await waitFor(() => !state.flow.running.value);
  assert.equal(state.calls.imageResume, 1); assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.ready, 0);
  assert.equal(state.images.running.value, false); assert.equal(state.images.hasPending.value, false); assert.equal(state.images.error.value, "");
  assert.equal(state.flow.pending.value, true); assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "IMAGES");
  assert.equal(JSON.parse(state.storage.get(journalKey)).state, "PAUSED"); assert.deepEqual(state.calls.start, []);
});

function makeCalibratable(state) {
  const parsed = parseScreenplay(state.document.value.script);
  state.document.value.analysedScript = state.document.value.script; state.document.value.storyboardSourceScript = state.document.value.script;
  state.document.value.beats = parsed.beats; state.document.value.assets = parsed.assets;
  state.document.value.shots = buildStoryboards(parsed.beats, { targetDurationSeconds: 5 });
}

test("全片校准按AUDIT、DETAIL、独立视频提示词顺序应用后READY，始终不识别ASSETS或启动图片生成", async context => {
  const state = await setup(context); makeCalibratable(state);
  await state.flow.startCalibration(); await state.flow.startCalibration();
  assert.deepEqual(state.calls.start, ["ASSET_AUDIT"]); assert.equal(state.calls.ready, 0); assert.equal(state.calls.imageStart, 0);
  assert.equal(JSON.parse(state.storage.get(journalKey)).flow, "CALIBRATE"); assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "AUDIT");
  state.completeAi(); await waitFor(() => state.ai.activeJob.value?.operation === "STORYBOARD_DETAIL");
  assert.deepEqual(state.calls.apply, [["ASSET_AUDIT", 101]]); assert.deepEqual(state.calls.start, ["ASSET_AUDIT", "STORYBOARD_DETAIL"]);
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "DETAIL"); assert.equal(state.calls.ready, 0);
  state.completeAi();await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
  assert.equal(state.calls.ready,0);assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"PROMPTS");
  assert.deepEqual(state.calls.showTargets.at(-1),state.document.value.shots.map(shot=>shot.id));
  state.completeAi(); await waitFor(() => state.calls.ready === 1);
  assert.deepEqual(state.calls.apply, [["ASSET_AUDIT", 101], ["STORYBOARD_DETAIL", 102],["VIDEO_PROMPT",103]]);
  assert.equal(state.flow.running.value, false); assert.equal(state.flow.pending.value, false);
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "READY"); assert.match(state.flow.status.value, /全片校准已完成/);
  assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.imageResume, 0); assert.equal(state.calls.start.includes("ASSETS"), false);
  await flush(); assert.equal(state.calls.ready, 1); assert.equal(state.calls.start.length, 3);
});

test("恢复校准中的UNKNOWN校对任务只读取原taskId，成功后才启动一次DETAIL", async context => {
  const journal = { version: 1, flow: "CALIBRATE", stage: "AUDIT", sourceScript: "林夏打开信封，走出咖啡店。", taskId: 77, state: "RUNNING", waitingForStart: false };
  const job = { taskId: 77, projectId: 8, operation: "ASSET_AUDIT", sourceScript: journal.sourceScript, status: "UNKNOWN" };
  const state = await setup(context, { initialStorage: [[journalKey, JSON.stringify(journal)]], jobs: [[77, job]] }); makeCalibratable(state);
  await flush(); assert.deepEqual(state.calls.start, []); assert.equal(state.flow.running.value, false);
  await state.flow.resume(); assert.deepEqual(state.calls.resume, [77]); assert.deepEqual(state.calls.start, []); assert.equal(state.calls.ready, 0);
  await state.flow.resume(); assert.deepEqual(state.calls.resume, [77], "运行中不能再次发起恢复或创建新任务");
  state.completeAi(); await waitFor(() => state.ai.activeJob.value?.operation === "STORYBOARD_DETAIL");
  assert.deepEqual(state.calls.apply, [["ASSET_AUDIT", 77]]); assert.deepEqual(state.calls.start, ["STORYBOARD_DETAIL"]);
  state.completeAi(); await waitFor(() => state.calls.ready === 1);
  assert.deepEqual(state.calls.apply, [["ASSET_AUDIT", 77], ["STORYBOARD_DETAIL", 101]]);
  assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.imageResume, 0); assert.equal(state.calls.start.includes("ASSETS"), false);
});

test("校准逐镜细化未成功或不可应用时保持暂停，不提前READY或转到图片队列", async context => {
  const state = await setup(context, { apply: async job => job.operation !== "STORYBOARD_DETAIL" }); makeCalibratable(state);
  await state.flow.startCalibration(); state.completeAi(); await waitFor(() => state.ai.activeJob.value?.operation === "STORYBOARD_DETAIL");
  assert.equal(state.calls.ready, 0); assert.equal(state.calls.imageStart, 0);
  state.completeAi(); await waitFor(() => !state.flow.running.value);
  assert.equal(state.calls.ready, 0); assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.imageResume, 0);
  assert.equal(state.flow.pending.value, true); assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "DETAIL");
  assert.equal(JSON.parse(state.storage.get(journalKey)).state, "PAUSED"); assert.match(state.flow.error.value, /结果尚不可应用/);
});


test("原识别一次完成后直接生成设定图，不自动追加自创校对文字任务",async context=>{
  const state=await setup(context);
  await state.flow.start();
  state.ai.activeJob.value={...state.ai.activeJob.value,operation:"ORIGINAL_ASSETS"};
  state.completeAi();
  await waitFor(()=>state.calls.imageStart===1);
  assert.deepEqual(state.calls.show,["ASSETS"]);
  assert.equal(state.calls.start.length,1);
  assert.equal(state.calls.apply[0][0],"ORIGINAL_ASSETS");
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"IMAGES");
});

test("第三步主动生成分镜并自动应用，图片未齐时不提交分镜任务",async context=>{
 const state=await setup(context);
 state.document.value={...state.document.value,analysedScript:state.document.value.script,beats:[{id:"b",kind:"dialogue",text:"你好",sceneName:"咖啡店",sourceOrder:0}],assets:[{id:"lin",kind:"character",name:"林夏",description:"短发"}]};
 await state.flow.startStoryboard();assert.equal(state.calls.start.length,0);assert.match(state.flow.error.value,/设定图/);
 state.document.value.assets[0]={...state.document.value.assets[0],assetId:9,imageUrl:"/uploaded.png",imageSource:"UPLOAD"};
 await state.flow.startStoryboard();assert.equal(state.calls.show.at(-1),"STORYBOARD");
 state.completeAi();await waitFor(()=>state.calls.ready===1);assert.equal(state.flow.destination.value,"storyboard");assert.equal(state.flow.pending.value,false);
 assert.equal(state.calls.imageStart,0);assert.equal(state.calls.apply.length,1);
});

function storyboardSource(state, withShots = false) {
 state.document.value={...state.document.value,analysedScript:state.document.value.script,beats:[{id:"b",kind:"dialogue",text:"你好",sceneName:"咖啡店",sourceOrder:0}],
  assets:[{id:"lin",kind:"character",name:"林夏",description:"用户人物",assetId:9,imageUrl:"/owned.png",imageSource:"LIBRARY"},
   {id:"cafe",kind:"scene",name:"咖啡店",description:"用户场景"},{id:"letter",kind:"prop",name:"信",description:"用户信件"}],
  shots:withShots?[{id:"old",title:"原分镜必须保留"}]:[],
  storyboardSourceScript:withShots?state.document.value.script:""};
}
function finishSettingImages(state) {
 state.document.value={...state.document.value,assets:state.document.value.assets.map((asset,index)=>asset.assetId?asset:{...asset,assetId:20+index,imageUrl:`/actual-${index}.png`,imageSource:"GENERATED"})};
 state.images.running.value=false;state.images.hasPending.value=false;
}

const clone=value=>JSON.parse(JSON.stringify(value));
const shotStructure=shots=>shots.map(({videoPrompt:_body,videoPromptSourceKey:_source,...shot})=>shot);
function acceptedShot(document,id,order=1){
 return clone({...buildStoryboards(document.beats,{targetDurationSeconds:6})[0],id,order,title:`AI镜头${order}`,
  sceneName:"咖啡店",characters:["林夏"],characterLooks:{},camera:"固定机位"});
}
function applyVideoPrompt(job,document){
 const ids=new Set(job.targetShots.map(shot=>shot.id));
 const next=document.value.shots.map(shot=>ids.has(shot.id)?{...shot,videoPrompt:`[0–${shot.durationSeconds}秒] 林夏在咖啡店完成本镜动作。`}:shot);
 const bound=new Map(bindStudioVideoPrompts({...document.value,shots:next},next.filter(shot=>ids.has(shot.id))).map(shot=>[shot.id,shot]));
 document.value={...document.value,shots:next.map(shot=>bound.get(shot.id)??shot)};
}

test("分镜应用完成后才冻结缺失或过时正文的镜头，独立提示词成功再READY",async context=>{
 const boardGate=deferred();
 const state=await setup(context,{apply:async(job,document)=>{
  if(job.operation==="STORYBOARD"){
   await boardGate.promise;
   const shots=[acceptedShot(document.value,"new",1),{...acceptedShot(document.value,"manual",2),promptOverride:true,prompt:"用户手写全文"},
    {...acceptedShot(document.value,"current",3),videoPrompt:"已经有效的AI正文"},{...acceptedShot(document.value,"stale",4),videoPrompt:"已过时的AI正文"}];
   const source={...document.value,shots};source.shots=bindStudioVideoPrompts(source,shots);
   source.shots[3]={...source.shots[3],camera:"从新的机位固定观察"};document.value=source;
  }else applyVideoPrompt(job,document);
  return true;
 }});
 storyboardSource(state,true);finishSettingImages(state);
 await state.flow.startStoryboard({regenerate:true,planOnly:true});
 assert.deepEqual(state.calls.start,["STORYBOARD"]);assert.equal(JSON.parse(state.storage.get(journalKey)).videoPromptStage,true);
 state.completeAi();await flush();assert.equal(state.ai.applying.value,true);
 assert.deepEqual(state.calls.start,["STORYBOARD"],"模型成功但分镜尚未应用时不得启动提示词阶段");assert.equal(state.calls.ready,0);
 boardGate.resolve();await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
 assert.deepEqual(state.calls.start,["STORYBOARD","VIDEO_PROMPT"]);assert.deepEqual(state.calls.showTargets.at(-1),["new","stale"]);
 assert.deepEqual(state.ai.activeJob.value.targetShots.map(shot=>shot.id),["new","stale"]);
 assert.equal(state.ai.activeJob.value.targetShots[1].camera,"从新的机位固定观察");
 assert.equal(state.calls.ready,0);assert.match(state.flow.status.value,/根据分镜生成视频提示词/);
 const before=clone(shotStructure(state.document.value.shots));state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.deepEqual(shotStructure(state.document.value.shots),before,"独立提示词阶段不能重写镜头结构");
 assert.ok(state.document.value.shots.filter(shot=>!shot.promptOverride).every(shot=>studioVideoPromptIsCurrent(state.document.value,shot)));
 assert.equal(state.document.value.shots[1].prompt,"用户手写全文");assert.equal(state.document.value.shots[2].videoPrompt,"已经有效的AI正文");
 assert.deepEqual(state.calls.apply,[["STORYBOARD",101],["VIDEO_PROMPT",102]]);assert.equal(state.calls.imageStart,0);
 assert.equal(state.flow.pending.value,false);assert.match(state.flow.status.value,/分镜与视频提示词已完成/);
});

test("独立提示词进行中暂停，迟到成功只保留，继续核实原task后只应用一次",async context=>{
 const state=await setup(context,{apply:async(job,document)=>{
  if(job.operation==="STORYBOARD")document.value={...document.value,shots:[acceptedShot(document.value,"new")]};else applyVideoPrompt(job,document);
  return true;
 }});
 storyboardSource(state);await state.flow.startStoryboard({planOnly:true,regenerate:true});state.completeAi();
 await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");const original=clone(state.ai.activeJob.value),before=clone(state.document.value.shots);
 state.flow.stop();state.completeAi();await flush();
 assert.equal(state.calls.ready,0);assert.deepEqual(state.calls.apply,[["STORYBOARD",101]]);assert.deepEqual(state.document.value.shots,before);
 assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,original.taskId);
 await state.flow.resume();await waitFor(()=>state.calls.ready===1);
 assert.deepEqual(state.calls.start,["STORYBOARD","VIDEO_PROMPT"]);assert.ok(state.calls.resume.every(id=>id===original.taskId));
 assert.deepEqual(state.calls.apply,[["STORYBOARD",101],["VIDEO_PROMPT",original.taskId]]);
 assert.ok(studioVideoPromptIsCurrent(state.document.value,state.document.value.shots[0]));
 await flush();assert.equal(state.calls.ready,1);assert.equal(state.calls.apply.length,2);
});

test("视频提示词失败保留已应用分镜，恢复只读取同一任务而不重新分镜或重复收费",async context=>{
 const state=await setup(context,{apply:async(job,document)=>{
  if(job.operation==="STORYBOARD")document.value={...document.value,shots:[acceptedShot(document.value,"new")]};return true;
 }});
 storyboardSource(state);await state.flow.startStoryboard({planOnly:true,regenerate:true});state.completeAi();
 await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");const promptId=state.ai.activeJob.value.taskId,before=clone(state.document.value.shots);
 state.ai.activeJob.value={...state.ai.activeJob.value,errorMessage:"视频提示词未通过原句覆盖校验"};state.completeAi("FAILED");
 await waitFor(()=>!state.flow.running.value);assert.match(state.flow.error.value,/原句覆盖校验/);
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"PROMPTS");assert.equal(state.calls.ready,0);
 await state.flow.resume();await waitFor(()=>!state.flow.running.value);
 assert.deepEqual(state.calls.resume,[promptId]);assert.deepEqual(state.calls.start,["STORYBOARD","VIDEO_PROMPT"]);
 assert.deepEqual(state.calls.apply,[["STORYBOARD",101]]);assert.deepEqual(state.document.value.shots,before);assert.equal(state.calls.ready,0);
});

test("旧无提示词阶段标志的分镜恢复仍按旧授权收尾，不新增VIDEO_PROMPT任务",async context=>{
 const sourceScript="林夏打开信封，走出咖啡店。",prior={taskId:77,projectId:8,operation:"STORYBOARD",sourceScript,status:"SUCCEEDED"};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:77,state:"RUNNING",waitingForStart:false})]],jobs:[[77,prior]],
  apply:async(job,document)=>{document.value={...document.value,shots:[acceptedShot(document.value,"legacy")]};return true;}});
 storyboardSource(state);await state.flow.restorePending();await flush();
 assert.deepEqual(state.calls.resume,[77]);assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[["STORYBOARD",77]]);
 assert.equal(state.flow.pending.value,false);assert.match(state.flow.status.value,/分镜已完成/);assert.doesNotMatch(state.flow.status.value,/视频提示词已完成/);
 assert.equal(state.document.value.shots[0].videoPrompt,undefined);assert.equal(state.calls.ready,1);
});

test("AI一键重做先应用新分镜，再为新镜头单独生成视频提示词",async context=>{
 const state=await setup(context,{apply:async(job,document)=>{
  if(job.operation==="STORYBOARD")document.value={...document.value,shots:[{id:"new",title:"AI新分镜"}]};return true;
 }});
 storyboardSource(state,true);finishSettingImages(state);
 await state.flow.startStoryboard({regenerate:true});
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"BOARD");
 assert.deepEqual(state.calls.show,["STORYBOARD"]);assert.deepEqual(state.calls.start,["STORYBOARD"]);
 assert.equal(state.calls.ready,0);assert.equal(state.document.value.shots[0].id,"old","未完成前保留原分镜");
 state.completeAi();await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
 assert.equal(state.calls.ready,0);assert.deepEqual(state.calls.showTargets.at(-1),["new"]);
 state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.deepEqual(state.calls.apply,[["STORYBOARD",101],["VIDEO_PROMPT",102]]);assert.equal(state.document.value.shots[0].id,"new");
 assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);assert.equal(state.flow.pending.value,false);
 await flush();assert.equal(state.calls.apply.length,2);assert.equal(state.calls.ready,1);
});

test("纯文字一键分镜不要求设定图齐全，也不启动图片队列",async context=>{
 const state=await setup(context);storyboardSource(state,true);
 assert.equal(state.document.value.assets.some(asset=>!asset.assetId),true);
 await state.flow.startStoryboard({regenerate:true,planOnly:true});
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"BOARD");
 assert.deepEqual(state.calls.start,["STORYBOARD"]);assert.equal(state.calls.imageStart,0);
 state.completeAi();await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
 assert.deepEqual(state.calls.start,["STORYBOARD","VIDEO_PROMPT"]);state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.deepEqual(state.calls.apply,[["STORYBOARD",101],["VIDEO_PROMPT",102]]);assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);
 assert.equal(state.flow.destination.value,"storyboard");assert.equal(state.flow.pending.value,false);
});

test("第三步明确补图只启动图片队列，真实回填后自动编排且不重复识别",async context=>{
 const state=await setup(context);storyboardSource(state);
 await state.flow.startStoryboard({generateMissingImages:true});
 assert.equal(state.calls.imageStart,1);assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.show,[]);
 assert.equal(JSON.parse(state.storage.get(journalKey)).imagesThen,"BOARD");
 finishSettingImages(state);await waitFor(()=>state.calls.start.length===1);
 assert.deepEqual(state.calls.start,["STORYBOARD"]);assert.equal(state.document.value.assets[0].assetId,9);
 state.completeAi();await waitFor(()=>state.calls.ready===1);assert.equal(state.flow.pending.value,false);
});

test("已有分镜先补缺图再仅生成视频提示词，原镜头不重排",async context=>{
 const state=await setup(context);storyboardSource(state,true);const shots=JSON.stringify(state.document.value.shots);
 await state.flow.startStoryboard({generateMissingImages:true});assert.equal(JSON.parse(state.storage.get(journalKey)).imagesThen,"READY");
 finishSettingImages(state);await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
 assert.equal(state.calls.ready,0);assert.deepEqual(state.calls.showTargets.at(-1),["old"]);
 state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.deepEqual(state.calls.start,["VIDEO_PROMPT"]);assert.deepEqual(state.calls.show,["VIDEO_PROMPT"]);assert.equal(JSON.stringify(state.document.value.shots),shots);
 assert.equal(state.flow.destination.value,"storyboard");assert.equal(state.calls.imageStart,1);
});

test("过期分镜不能作为当前剧本的分镜沿用",async context=>{
 const state=await setup(context);storyboardSource(state,true);
 state.document.value.storyboardSourceScript="上一部剧本";
 finishSettingImages(state);
 await state.flow.startStoryboard();
 assert.deepEqual(state.calls.start,["STORYBOARD"]);
 assert.equal(state.calls.ready,0);
});

test("补图接分镜跨刷新只恢复PAUSED，用户继续原队列后按原意图进入",async context=>{
 const journal={version:1,flow:"STORYBOARD",stage:"IMAGES",sourceScript:"林夏打开信封，走出咖啡店。",taskId:null,state:"RUNNING",waitingForStart:true,imagesThen:"READY"};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify(journal)]]});storyboardSource(state,true);state.images.hasPending.value=true;
 await flush();assert.equal(state.flow.running.value,false);assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);
 assert.equal(state.flow.resumeLabel.value,"继续原制作");
 await state.flow.startStoryboard({generateMissingImages:true});assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,1);
 finishSettingImages(state);await waitFor(()=>state.calls.ready===1);assert.deepEqual(state.calls.start,[]);
});

function restoredFinishedSettings(flow){
 const sourceScript="林夏打开信封，走出咖啡店。",imageKey="vimix.studio.asset-pipeline.v1:1:8";
 const assets=["character","character","scene","scene","prop","prop"].map((kind,index)=>({id:`setting-${index}`,kind,name:`设定${index+1}`,description:`已保存的${kind}设定`,
  assetId:200+index,imageUrl:`/owned-setting-${index}.png`,imageCandidateId:500+index,imageSource:"GENERATED",identityLocked:true}));
 const images=JSON.stringify({version:1,ownerId:1,projectId:8,id:"original-six-image-queue",sourceScript,visualStyle:"电影写实",state:"COMPLETED",autoLock:true,
  items:assets.map(asset=>({id:asset.id,state:"DONE",signature:assetWorkflowSignature(asset)})),waves:[assets.map(asset=>asset.id)],message:""});
 const journal={version:1,flow,stage:"IMAGES",sourceScript,taskId:null,state:"PAUSED",waitingForStart:true,...(flow==="STORYBOARD"?{imagesThen:"BOARD"}:{})};
 return{document:{script:sourceScript,analysedScript:sourceScript,beats:[{id:"b",kind:"dialogue",text:"你好",sceneName:"咖啡店",sourceOrder:0}],assets},imageKey,images,
  initialStorage:[[journalKey,JSON.stringify(journal)],[imageKey,images]]};
}

test("已保存六张设定图但旧分镜流程停在IMAGES时，继续直接生成分镜且不重建原6/6图片队列",async context=>{
 const fixture=restoredFinishedSettings("STORYBOARD"),state=await setup(context,fixture);
 await flush();assert.equal(state.flow.running.value,false);assert.equal(state.flow.pending.value,true);
 assert.equal(state.images.hasPending.value,false);assert.equal(state.images.running.value,false);
 assert.match(state.flow.status.value,/设定.*已完成/);assert.match(state.flow.status.value,/分镜/);
 assert.equal(state.flow.resumeLabel.value,"继续生成分镜");
 await state.flow.resume();await waitFor(()=>state.calls.start.length===1);
 assert.deepEqual(state.calls.show,["STORYBOARD"]);assert.deepEqual(state.calls.start,["STORYBOARD"]);
 assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);assert.equal(state.storage.get(fixture.imageKey),fixture.images);
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"BOARD");assert.equal(state.calls.ready,0);assert.equal(state.flow.running.value,true);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.assets)),fixture.document.assets);
 state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.deepEqual(state.calls.apply,[["STORYBOARD",101]]);assert.equal(state.flow.pending.value,false);assert.equal(state.flow.destination.value,"storyboard");
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"READY");assert.equal(state.storage.get(fixture.imageKey),fixture.images);
 assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);
});

test("已保存六张设定图但旧SETUP流程停在IMAGES时，继续直接READY且不重新启动空图片队列",async context=>{
 const fixture=restoredFinishedSettings("SETUP"),state=await setup(context,fixture);
 await flush();assert.equal(state.flow.pending.value,true);assert.equal(state.calls.ready,0);
 assert.equal(state.flow.resumeLabel.value,"继续原制作");
 await state.flow.resume();await waitFor(()=>state.calls.ready===1);
 assert.equal(state.flow.pending.value,false);assert.equal(state.flow.running.value,false);assert.equal(state.flow.destination.value,"cast");
 assert.match(state.flow.status.value,/设定.*已完成/);assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"READY");
 assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);assert.deepEqual(state.calls.show,[]);assert.deepEqual(state.calls.start,[]);
 assert.equal(state.storage.get(fixture.imageKey),fixture.images);assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.assets)),fixture.document.assets);
 await flush();assert.equal(state.calls.ready,1);
});

test("未知原图片请求暂停链，只继续原队列，不开第二次图片或分镜任务",async context=>{
 const state=await setup(context,{imageStart:async images=>{images.hasPending.value=true;images.error.value="原图片请求待核实";return false;}});storyboardSource(state);
 await state.flow.startStoryboard({generateMissingImages:true});await waitFor(()=>!state.flow.running.value);
 assert.match(state.flow.error.value,/待核实/);assert.equal(state.calls.imageStart,1);assert.deepEqual(state.calls.start,[]);
 await state.flow.startStoryboard({generateMissingImages:true});assert.equal(state.calls.imageStart,1);assert.equal(state.calls.imageResume,1);
 assert.deepEqual(state.calls.start,[]);
});

test("图片队列宣告结束但仍无真实图不能假完成或启动分镜",async context=>{
 const state=await setup(context);storyboardSource(state);
 await state.flow.startStoryboard({generateMissingImages:true});state.images.running.value=false;state.images.hasPending.value=false;
 await waitFor(()=>!state.flow.running.value);assert.match(state.flow.error.value,/缺少可用成品图/);
 assert.equal(state.calls.ready,0);assert.deepEqual(state.calls.start,[]);
});

test("成功回包仍在异步校验时等待，校验完成后只应用一次并继续原流程", async context => {
  const state = await setup(context);
  await state.flow.start(); state.ai.preparingResult.value = true; state.ai.canApply.value = false;
  state.completeAi(); await flush();
  assert.equal(state.flow.running.value, true); assert.equal(state.flow.error.value, "");
  assert.deepEqual(state.calls.apply, []); assert.deepEqual(state.calls.start, ["ASSETS"]);
  state.ai.canApply.value = true; state.ai.preparingResult.value = false;
  await waitFor(() => state.calls.start.length === 2);
  assert.deepEqual(state.calls.apply, [["ASSETS", 101]]);
  assert.deepEqual(state.calls.start, ["ASSETS", "ASSET_AUDIT"]);
  assert.equal(state.flow.error.value, "");
});

test("校验失败保留具体错误和原任务，不重复提交AI", async context => {
  const state = await setup(context, { apply: async () => false });
  await state.flow.start(); state.ai.preparingResult.value = true; state.completeAi(); await flush();
  state.ai.resultError.value = "当前剧本已经变化，原结果保留";
  state.ai.preparingResult.value = false;
  await waitFor(() => !state.flow.running.value);
  assert.match(state.flow.error.value, /当前剧本已经变化/);
  assert.deepEqual(state.calls.start, ["ASSETS"]); assert.equal(state.calls.imageStart, 0);
});

test("未配置文字模型时显示等待选择，用户启动前不自动提交也不丢失设置入口",async context=>{
 const state=await setup(context,{canStart:false});await state.flow.start();await flush();
 assert.equal(state.flow.status.value,"等待选择文字模型");assert.deepEqual(state.calls.start,[]);
 state.ai.canStart.value=true;await state.ai.start();await flush();
 assert.equal(state.calls.start.length,1);assert.equal(state.flow.running.value,true);
});
test("分镜报价明确拒绝时暂停并显示原因，修订剧本后只有再次操作才可提交",async context=>{
 const reason="原句对白最低需要 13 秒，超过目标 12 秒";
 let state;
 state=await setup(context,{start:(operation,ai,jobs)=>{
  if(state.calls.start.length===1){ai.error.value=reason;return;}
  const job={taskId:201,projectId:8,operation,sourceScript:state.document.value.script,status:"RUNNING"};
  jobs.set(job.taskId,job);ai.activeJob.value=job;
 }});
 storyboardSource(state);
 await state.flow.startStoryboard({regenerate:true,planOnly:true});await flush();
 const failed=JSON.parse(state.storage.get(journalKey));
 assert.equal(failed.stage,"BOARD");assert.equal(failed.state,"PAUSED");
 assert.equal(failed.taskId,null);assert.equal(failed.waitingForStart,false);
 assert.equal(state.flow.running.value,false);assert.equal(state.flow.pending.value,true);
 assert.equal(state.flow.error.value,reason);assert.deepEqual(state.calls.start,["STORYBOARD"]);
 state.document.value.script="林夏走出咖啡店。";storyboardSource(state);await flush();
 assert.deepEqual(state.calls.start,["STORYBOARD"]);
 await state.flow.startStoryboard({regenerate:true,planOnly:true});
 assert.equal(state.ai.activeJob.value.taskId,201);assert.equal(state.ai.activeJob.value.sourceScript,state.document.value.script);
 assert.deepEqual(state.calls.start,["STORYBOARD","STORYBOARD"]);
});
for(const result of ["rejected","uncertain"])test(`从页内设置启动分镜后区分明确拒绝和未明回执（${result}）`,async context=>{
 const gate=deferred(), reason="无法确认分镜请求";
 const state=await setup(context,{canStart:false,start:async(_operation,ai)=>{
  ai.launching.value=true;await gate.promise;
  ai.error.value=reason;ai.uncertain.value=result==="uncertain";ai.launching.value=false;
 }});
 storyboardSource(state);await state.flow.startStoryboard({regenerate:true,planOnly:true});
 assert.equal(state.flow.status.value,"等待选择文字模型");assert.deepEqual(state.calls.start,[]);
 state.ai.canStart.value=true;const launch=state.ai.start();await flush();
 gate.resolve();await launch;await flush();
 const saved=JSON.parse(state.storage.get(journalKey)), uncertain=result==="uncertain";
 assert.equal(saved.state,uncertain?"RUNNING":"PAUSED");assert.equal(saved.waitingForStart,uncertain);
 assert.equal(saved.taskId,null);assert.equal(state.flow.running.value,uncertain);
 assert.equal(state.flow.error.value,uncertain?"":reason);assert.deepEqual(state.calls.start,["STORYBOARD"]);
});
test("空主剧本可按要求创作并自动保存草稿，不进入识别和图片阶段",async context=>{
 const state=await setup(context,{apply:async(job,document)=>{document.value.scriptDraft="【场景：楼道】\n邻居：这是你的钥匙。";return true;}});
 state.document.value.script="";state.document.value.scriptBrief=scriptBrief;
 await state.flow.startScript();assert.deepEqual(state.calls.start,["SCRIPT_CREATE"]);assert.equal(state.flow.status.value,"正在创作剧本");
 state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.equal(state.document.value.script,"");assert.match(state.document.value.scriptDraft,/钥匙/);
 assert.equal(state.flow.destination.value,"write");assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);
 assert.equal(state.calls.apply.length,1);
});
test("剧本创作刷新后继续原任务，期间主剧本变化不覆盖",async context=>{
 const state=await setup(context);state.document.value.scriptBrief=scriptBrief;
 await state.flow.startScript();const saved=JSON.parse(state.storage.get(journalKey));
 assert.equal(saved.flow,"SCRIPT");assert.equal(saved.stage,"SCRIPT");assert.ok(saved.taskId);
 state.document.value.script="用户改写了主剧本";state.completeAi();await waitFor(()=>!state.flow.running.value);
 assert.equal(state.calls.apply.length,0);assert.equal(state.calls.start.length,1);assert.match(state.flow.error.value,/剧本已变化/);
});
test("仅填写想法可先推荐设定，推荐完成后等待用户调整，不自动生成剧本或图片",async context=>{
 const state=await setup(context,{apply:async(job,document)=>{document.value.scriptBrief={...scriptBrief,characters:"新住户：谨慎；老邻居：热心",scenes:"楼道、门口"};return true;}});
 state.document.value.script="";state.document.value.scriptBrief={...scriptBrief,characters:"",scenes:"",props:""};
 await state.flow.recommendScript();assert.deepEqual(state.calls.start,["SCRIPT_RECOMMEND"]);
 assert.equal(JSON.parse(state.storage.get(journalKey)).flow,"RECOMMEND");state.completeAi();await waitFor(()=>state.calls.ready===1);
 assert.equal(state.flow.running.value,false);assert.equal(state.flow.destination.value,"write");assert.equal(state.document.value.script,"");
 assert.deepEqual(state.calls.start,["SCRIPT_RECOMMEND"]);assert.equal(state.calls.imageStart,0);
 state.document.value.scriptBrief.characters="改为两个同事";await state.flow.startScript();
 assert.deepEqual(state.calls.start,["SCRIPT_RECOMMEND","SCRIPT_CREATE"]);
});
test("超时失败不会自动重跑，用户再次明确生成时才创建新的分镜任务",async context=>{
 const state=await setup(context),script="【场景：房间】\n女孩：你好。";
 const parsed=parseScreenplay(script);state.document.value={...emptyStudio(),script,analysedScript:script,beats:parsed.beats,assets:parsed.assets};
 await state.flow.startStoryboard({regenerate:true,planOnly:true});state.completeAi("FAILED");await waitFor(()=>!state.flow.running.value);
 assert.deepEqual(state.calls.start,["STORYBOARD"]);await flush();assert.equal(state.calls.start.length,1);
 await state.flow.startStoryboard({regenerate:true,planOnly:true});assert.deepEqual(state.calls.start,["STORYBOARD","STORYBOARD"]);
 assert.equal(state.ai.activeJob.value.taskId,102);assert.equal(state.calls.imageStart,0);
});
test("刷新后明确重新生成会先读取旧任务终态，再启动一次新任务",async context=>{
 const script="【场景：房间】\n女孩：你好。",failed={taskId:71,projectId:8,operation:"STORYBOARD",sourceScript:script,status:"FAILED"};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript:script,taskId:71,state:"PAUSED",waitingForStart:false})]],jobs:[[71,failed]]});
 const parsed=parseScreenplay(script);state.document.value={...emptyStudio(),script,analysedScript:script,beats:parsed.beats,assets:parsed.assets};
 assert.equal(state.calls.start.length,0);await state.flow.startStoryboard({regenerate:true,planOnly:true});
 assert.deepEqual(state.calls.resume,[71]);assert.deepEqual(state.calls.start,["STORYBOARD"]);assert.equal(state.ai.activeJob.value.taskId,101);
});

for(const status of ["FAILED","CANCELLED"])test(`角色与场景下一步在${status}后主动重试，而恢复原任务不重新提交`,async context=>{
 const state=await setup(context);storyboardSource(state);finishSettingImages(state);
 const authored=JSON.parse(JSON.stringify(state.document.value));
 await state.flow.startStoryboard({generateMissingImages:true});state.completeAi(status);
 await waitFor(()=>!state.flow.running.value);await flush();assert.equal(state.calls.start.length,1);
 await state.flow.resume();await waitFor(()=>!state.flow.running.value);
 assert.equal(state.calls.start.length,1,"恢复只查询原任务，不授权另一次生成");
 await Promise.all([state.flow.startStoryboard({generateMissingImages:true}),state.flow.startStoryboard({generateMissingImages:true})]);
 assert.deepEqual(state.calls.start,["STORYBOARD","STORYBOARD"]);
 assert.equal(state.ai.activeJob.value.taskId,102);assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,102);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value)),authored);
 assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);
});

for(const status of ["RUNNING","UNKNOWN"])test(`重开后下一步读取原分镜为${status}时继续同一请求，不创建新任务`,async context=>{
 const script="林夏打开信封，走出咖啡店。",prior={taskId:71,projectId:8,operation:"STORYBOARD",sourceScript:script,status};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript:script,taskId:71,state:"PAUSED",waitingForStart:false})]],jobs:[[71,prior]]});
 storyboardSource(state);finishSettingImages(state);
 await state.flow.startStoryboard({generateMissingImages:true});await flush();
 assert.equal(state.calls.start.length,0);assert.equal(state.ai.activeJob.value.taskId,71);
 assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,71);assert.equal(state.flow.pending.value,true);
 assert.equal(state.calls.imageStart,0);
});

test("旧分镜任务读取失败时保留原标识，下一步不把查询错误当作生成失败重提",async context=>{
 const script="林夏打开信封，走出咖啡店。";
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript:script,taskId:71,state:"PAUSED",waitingForStart:false})]],resume:async(_,ai)=>{ai.error.value="网络暂不可用";}});
 storyboardSource(state);finishSettingImages(state);
 await state.flow.startStoryboard({generateMissingImages:true});await flush();
 assert.equal(state.calls.start.length,0);assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,71);
 assert.equal(state.flow.pending.value,true);assert.equal(state.flow.running.value,false);
});


test("后台任务一受理立即保存taskId，切项目发生在start返回前也能按原任务只读接回",async context=>{
 const gate=deferred();let state;
 state=await setup(context,{start:async(operation,ai,jobs)=>{
  const job={taskId:177,projectId:8,operation,sourceScript:state.document.value.script,status:"RUNNING"};
  jobs.set(177,job);ai.activeJob.value=job;await gate.promise;
 }});
 storyboardSource(state);
 const submission=state.flow.startStoryboard({planOnly:true,regenerate:true});
 await waitFor(()=>state.ai.activeJob.value?.taskId===177);
 assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,177,"taskId不能等start承诺结束才保存");
 state.projectId.value=9;await flush();gate.resolve();await submission;await flush();
 assert.equal(state.calls.apply.length,0);assert.equal(state.storage.has("vimix.studio.setup-flow.v1:1:9"),false);
 state.jobs.set(177,{...state.jobs.get(177),status:"SUCCEEDED"});
 state.projectId.value=8;await flush();await state.flow.restorePending();await flush();
 assert.deepEqual(state.calls.resume,[177]);assert.deepEqual(state.calls.start,["STORYBOARD"]);
 assert.deepEqual(state.calls.apply,[["STORYBOARD",177]]);assert.equal(state.flow.pending.value,false);
 assert.equal(state.calls.ready,1);assert.equal(state.calls.imageStart,0);
 assert.equal(state.calls.showPresentations.at(-1).readOnly,true);
});

for(const status of ["SUCCEEDED","FAILED"])test(`返回原项目只读核实原分镜${status}，不重新报价提交`,async context=>{
 const sourceScript="林夏打开信封，走出咖啡店。";
 const prior={taskId:178,projectId:8,operation:"STORYBOARD",sourceScript,status,errorMessage:status==="FAILED"?"模型结果未通过结构或原文校验":null};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:178,state:"RUNNING",waitingForStart:false})]],jobs:[[178,prior]]});
 storyboardSource(state);await state.flow.restorePending();await flush();
 assert.deepEqual(state.calls.resume,[178]);assert.deepEqual(state.calls.start,[]);assert.equal(state.calls.imageStart,0);assert.equal(state.calls.imageResume,0);
 assert.equal(state.calls.showPresentations[0].readOnly,true);
 if(status==="SUCCEEDED"){
  assert.deepEqual(state.calls.apply,[["STORYBOARD",178]]);assert.equal(state.flow.pending.value,false);assert.equal(state.calls.ready,1);
  assert.equal(state.calls.newRequest,0,"只读恢复成功后不能通过newRequest准备新的报价");
  await state.flow.restorePending();assert.equal(state.calls.apply.length,1);
 }else{
  assert.equal(state.calls.apply.length,0);assert.equal(state.flow.running.value,false);assert.match(state.flow.error.value,/模型结果未通过结构/);
  assert.doesNotMatch(state.flow.error.value,/已有AI任务/);
  await state.flow.startStoryboard({planOnly:true,regenerate:true});assert.deepEqual(state.calls.start,["STORYBOARD"]);
  assert.notEqual(state.ai.activeJob.value.taskId,178,"只有用户再次明确生成才新建请求");
 }
});

test("返回原项目可读取用户已暂停的原任务，但不自动应用成功结果或推进",async context=>{
 const sourceScript="林夏打开信封，走出咖啡店。",prior={taskId:179,projectId:8,operation:"STORYBOARD",sourceScript,status:"SUCCEEDED"};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:179,state:"PAUSED",waitingForStart:false})]],jobs:[[179,prior]]});
 await state.flow.restorePending();await flush();assert.deepEqual(state.calls.resume,[179]);assert.equal(state.flow.running.value,false);
 assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.start,[]);assert.equal(state.calls.ready,0);
});

test("自动接回已有识别任务只应用已交付阶段，不因打开项目新启动下一收费阶段",async context=>{
 const sourceScript="林夏打开信封，走出咖啡店。",prior={taskId:180,projectId:8,operation:"ASSETS",sourceScript,status:"SUCCEEDED"};
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"SETUP",stage:"IDENTIFY",sourceScript,taskId:180,state:"RUNNING",waitingForStart:false})]],jobs:[[180,prior]]});
 await state.flow.restorePending();await flush();assert.deepEqual(state.calls.apply,[["ASSETS",180]]);assert.deepEqual(state.calls.start,[]);
 assert.equal(state.flow.running.value,false);assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"AUDIT");
 await state.flow.resume();await flush();assert.deepEqual(state.calls.start,["ASSET_AUDIT"]);
});

test("已提交分镜返回时原文确实变化，保留原任务而不读取或应用到新输入",async context=>{
 const sourceScript="已提交的原剧本",state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:181,state:"RUNNING",waitingForStart:false})]]});
 await state.flow.restorePending();assert.deepEqual(state.calls.show,[]);assert.deepEqual(state.calls.resume,[]);assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);
 assert.match(state.flow.error.value,/剧本已变化/);assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,181);
});

for(const status of ["RUNNING","FAILED"])test(`show找到本项目同阶段原任务${status}时接续其标识，不误报已有AI任务`,async context=>{
 const sourceScript="林夏打开信封，走出咖啡店。",prior={taskId:182,projectId:8,operation:"STORYBOARD",sourceScript,status,errorMessage:"原模型结果校验失败"};
 const state=await setup(context,{show:async(_operation,ai)=>{ai.activeJob.value=prior;}});storyboardSource(state);
 await state.flow.startStoryboard({planOnly:true,regenerate:true});await flush();
 assert.equal(JSON.parse(state.storage.get(journalKey)).taskId,182);assert.equal(state.calls.start.length,0);
 if(status==="FAILED")assert.match(state.flow.error.value,/原模型结果校验失败/);
 else assert.equal(state.flow.running.value,true);
 assert.doesNotMatch(state.flow.error.value,/已有AI任务/);
});

test("只读接回期间切项目后不留下restoring锁，回原项目仍能再次核实",async context=>{
 const gate=deferred(),sourceScript="林夏打开信封，走出咖啡店。";
 const prior={taskId:183,projectId:8,operation:"STORYBOARD",sourceScript,status:"SUCCEEDED"};let reads=0;
 const state=await setup(context,{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:183,state:"RUNNING",waitingForStart:false})]],jobs:[[183,prior]],resume:async(_id,ai)=>{
  if(++reads===1)await gate.promise;else ai.activeJob.value=prior;
 }});
 const first=state.flow.restorePending();await waitFor(()=>state.calls.resume.length===1);state.projectId.value=9;await flush();gate.resolve();await first;
 state.projectId.value=8;await flush();await state.flow.restorePending();await flush();assert.equal(reads,2);
 assert.deepEqual(state.calls.apply,[["STORYBOARD",183]]);assert.equal(state.calls.start.length,0);
});


function appliedReplacementCase(overrides={}){
 const sourceScript="林夏打开信封，走出咖啡店。",record={taskId:284,operation:"STORYBOARD",sourceScript,createdAt:"2026-10-31T10:00:00Z",warnings:[]};
 const previous={taskId:283,projectId:8,operation:"STORYBOARD",sourceScript,status:"FAILED",errorMessage:"旧分镜模型结果校验失败"};
 const next={taskId:284,projectId:8,operation:"STORYBOARD",sourceScript,status:"SUCCEEDED"};
 return{sourceScript,record,previous,next,config:{initialStorage:[[journalKey,JSON.stringify({version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:283,state:"PAUSED",waitingForStart:false})]],
  document:{script:sourceScript,storyboardSourceScript:sourceScript,shots:[{id:"saved-new-shot"}],calibrationRecords:[record]},jobs:[[283,previous],[284,next]],appliedIds:[284],...overrides}};
}

test("已校验的本地时长修复解除旧失败分镜，等待明确继续后仅生成视频提示词",async context=>{
 const sourceScript="【场景：咖啡店】\n林夏：你还好吗？\n林夏放下信封。";
 const parsed=parseScreenplay(sourceScript),shots=buildStoryboards(parsed.beats,{targetDurationSeconds:5});
 const source={...emptyStudio(),script:sourceScript,analysedScript:sourceScript,storyboardSourceScript:sourceScript,beats:parsed.beats,assets:parsed.assets};
 source.settings={...source.settings,targetDurationSeconds:shots.reduce((n,shot)=>n+shot.durationSeconds,0),targetDurationSourceScript:sourceScript};
 const previous={taskId:207,projectId:8,operation:"STORYBOARD",sourceScript,sourceRevision:4,isDev:false,status:"FAILED",errorCode:"STUDIO_RESULT_INVALID"};
 const native=attachCompatibleStoryboardState(source,shots,{sourceRevision:4,taskId:207,operation:"LOCAL_REPAIR",responseText:"{}"});
 const document={...source,shots:native.shots,beats:native.beats,originalStoryboard:native.originalStoryboard,storyboardGroups:native.storyboardGroups,
  calibrationRecords:[{taskId:207,operation:"LOCAL_REPAIR",sourceScript,createdAt:"2026-11-04T05:00:00Z",warnings:[]}]};
 const previousJournal={version:1,flow:"STORYBOARD",stage:"BOARD",sourceScript,taskId:207,state:"PAUSED",waitingForStart:false,videoPromptStage:true};
 const state=await setup(context,{document,initialStorage:[[journalKey,JSON.stringify(previousJournal)]],jobs:[[207,previous]]});
 state.ai.inspectJob=async id=>state.jobs.get(id);
 await state.flow.restorePending();await flush();
 assert.equal(state.flow.awaitingPrompts.value,true);
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"PROMPTS");
 assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);
 await state.flow.resume();await flush();
 assert.deepEqual(state.calls.start,["VIDEO_PROMPT"]);
 assert.equal(state.jobs.get(207).status,"FAILED");
});

test("原本机失败流程被当前文档更晚已应用同阶段结果完成，只读切换当前任务并保留历史",async context=>{
 const fixture=appliedReplacementCase(),state=await setup(context,fixture.config),before=JSON.stringify(state.document.value);
 await state.flow.restorePending();await flush();assert.deepEqual(state.calls.resume,[283,284]);
 assert.equal(state.ai.activeJob.value.taskId,284);assert.equal(state.flow.pending.value,false);assert.equal(state.flow.error.value,"");
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"READY");assert.equal(state.calls.ready,1);
 assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.start,[]);assert.equal(state.calls.newRequest,0);assert.equal(state.calls.imageStart,0);
 assert.equal(JSON.stringify(state.document.value),before,"新结果已保存，只协调本机流程而不重复改文档");assert.equal(state.jobs.get(283).status,"FAILED");
});

for(const boundary of ["RUNNING","UNKNOWN","no-receipt","other-operation","older-record","different-source","unapplied","other-project","new-failed"])
 test(`已应用结果协调保留${boundary}的原任务约束`,async context=>{
  const fixture=appliedReplacementCase();
  if(["RUNNING","UNKNOWN"].includes(boundary))fixture.previous.status=boundary;
  if(boundary==="no-receipt")fixture.config.document.calibrationRecords=[];
  if(boundary==="other-operation")fixture.record.operation="ASSET_AUDIT";
  if(boundary==="older-record")fixture.record.taskId=282;
  if(boundary==="different-source")fixture.record.sourceScript="另一个剧本";
  if(boundary==="unapplied")fixture.config.appliedIds=[];
  if(boundary==="other-project")fixture.next.projectId=9;
  if(boundary==="new-failed")fixture.next.status="FAILED";
  const state=await setup(context,fixture.config),before=JSON.stringify(state.document.value);await state.flow.restorePending();await flush();
  assert.equal(state.ai.activeJob.value.taskId,283);assert.equal(state.flow.pending.value,true);assert.equal(state.calls.ready,0);
  assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.start,[]);assert.equal(JSON.stringify(state.document.value),before);
  if(["RUNNING","UNKNOWN"].includes(boundary))assert.deepEqual(state.calls.resume,[283],"尚未终止的原任务不得被新的应用记录跳过");
 });

test("本机应用记录尚未同步时不协调旧流程，同步稳定后再读取真实任务确认",async context=>{
 const restorationReady=ref(false),fixture=appliedReplacementCase({restorationReady});
 const state=await setup(context,fixture.config);await state.flow.restorePending();assert.deepEqual(state.calls.resume,[]);assert.equal(state.flow.pending.value,true);
 restorationReady.value=true;await state.flow.restorePending();await flush();assert.deepEqual(state.calls.resume,[283,284]);assert.equal(state.flow.pending.value,false);
});

function unsubmittedBoardCase(){
 const fixture=appliedReplacementCase(),saved=JSON.parse(fixture.config.initialStorage[0][1]);saved.taskId=null;
 fixture.config.initialStorage=[[journalKey,JSON.stringify(saved)]];
 fixture.config.document.assets=[{id:"setting",kind:"scene",name:"咖啡店",description:"已完成的场景",assetId:101,imageUrl:"/owned-image",imageSource:"GENERATED"}];
 return fixture;
}
test("实际null-task旧BOARD仅凭严格已应用当前证明收尾，保留历史选择且重复重进不再暂停",async context=>{
 const fixture=unsubmittedBoardCase(),state=await setup(context,fixture.config),before=JSON.stringify(state.document.value);
 state.ai.activeJob.value=fixture.previous;state.ai.currentAppliedStoryboard.value=fixture.next;await flush();
 assert.equal(state.flow.pending.value,false);assert.match(state.flow.status.value,/分镜已完成/);assert.doesNotMatch(state.flow.status.value,/暂停/);
 const saved=JSON.parse(state.storage.get(journalKey));assert.equal(saved.stage,"READY");assert.equal(saved.taskId,284);assert.equal(saved.supersededTaskId,283);
 assert.equal(state.ai.activeJob.value.taskId,283);assert.equal(JSON.stringify(state.document.value),before);
 assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.resume,[]);assert.equal(state.calls.ready,0);
 assert.equal([...state.storage.keys()].filter(key=>key.includes(":superseded-board:")).length,1);
 for(let index=0;index<2;index++){state.flow.stop();state.projectId.value=9;await flush();state.projectId.value=8;await flush();assert.equal(state.flow.pending.value,false);assert.doesNotMatch(state.flow.status.value,/暂停/);}
 assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"READY");assert.equal(state.calls.ready,0);
});
for(const boundary of["no-proof","different-project","different-script","no-receipt","waiting-for-start","applying","starting","launching","uncertain","receipt-blocked","active-request","unfinished-image","wrong-flow"])
 test(`null-task旧BOARD收尾保护${boundary}，不凭较大ID清理新意图`,async context=>{
  const fixture=unsubmittedBoardCase();if(boundary==="no-receipt")fixture.config.document.calibrationRecords=[];
  if(["waiting-for-start","wrong-flow"].includes(boundary)){const saved=JSON.parse(fixture.config.initialStorage[0][1]);if(boundary==="waiting-for-start")saved.waitingForStart=true;else saved.flow="SETUP";fixture.config.initialStorage=[[journalKey,JSON.stringify(saved)]];}
  const state=await setup(context,fixture.config),before=JSON.stringify(state.document.value);state.ai.activeJob.value=fixture.previous;
  if(boundary==="applying")state.ai.applying.value=true;if(boundary==="starting")state.ai.starting.value=true;if(boundary==="launching")state.ai.launching.value=true;
  if(boundary==="uncertain")state.ai.uncertain.value=true;if(boundary==="receipt-blocked")state.ai.receiptBlocked.value=true;
  if(boundary==="active-request")state.ai.recentJobs.value=[{...fixture.next,taskId:285,status:"UNKNOWN"}];
  if(boundary==="unfinished-image")state.document.value.assets[0].assetId=undefined;
  const proof={...fixture.next};if(boundary==="different-project")proof.projectId=9;if(boundary==="different-script")proof.sourceScript="其他剧本";
  if(boundary!=="no-proof")state.ai.currentAppliedStoryboard.value=proof;await flush();
  assert.equal(state.flow.pending.value,true);assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"BOARD");assert.equal(state.calls.ready,0);
  assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);assert.equal(state.ai.activeJob.value.taskId,283);
  if(boundary!=="unfinished-image")assert.equal(JSON.stringify(state.document.value),before);
 });

test("新的纯GET证明收尾有taskId的旧BOARD也不切换正在阅读的历史，不自动应用",async context=>{
 const fixture=appliedReplacementCase(),state=await setup(context,fixture.config),before=JSON.stringify(state.document.value),inspected=[];
 state.ai.activeJob.value=fixture.previous;state.ai.inspectJob=async id=>state.jobs.get(id);state.ai.inspectAppliedStoryboard=async id=>{inspected.push(id);return{job:fixture.next,matches:true};};
 await state.flow.restorePending();await flush();assert.deepEqual(inspected,[284]);assert.deepEqual(state.calls.resume,[]);assert.equal(state.ai.activeJob.value.taskId,283);
 assert.equal(state.flow.pending.value,false);assert.equal(state.calls.ready,0);assert.deepEqual(state.calls.apply,[]);assert.equal(JSON.stringify(state.document.value),before);
});

test("已完成READY旧存储即使标PAUSED，重新加载和停止后仍保留真实完成状态",async context=>{
 const fixture=unsubmittedBoardCase(),saved=JSON.parse(fixture.config.initialStorage[0][1]);saved.stage="READY";saved.state="PAUSED";saved.taskId=284;
 fixture.config.initialStorage=[[journalKey,JSON.stringify(saved)]];const state=await setup(context,fixture.config);
 assert.equal(state.flow.pending.value,false);assert.match(state.flow.status.value,/分镜已完成/);state.flow.stop();
 state.projectId.value=9;await flush();state.projectId.value=8;await flush();assert.match(state.flow.status.value,/分镜已完成/);assert.doesNotMatch(state.flow.status.value,/暂停/);
 assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);assert.equal(state.calls.ready,0);
});

test("null BOARD主记录写失败时旧记录保留、备份幂等，恢复后只清自身错误",async context=>{
 let blocked=true,pageError="";const fixture=unsubmittedBoardCase();fixture.config.storageWrite=(key,value)=>{if(blocked&&key===journalKey&&JSON.parse(value).stage==="READY")throw Error("disk full");};
 fixture.config.onError=message=>pageError=message;fixture.config.onErrorCleared=previous=>{if(pageError===previous)pageError="";};
 const state=await setup(context,fixture.config);state.ai.activeJob.value=fixture.previous;
 for(let index=0;index<2;index++){state.ai.currentAppliedStoryboard.value={...fixture.next};await flush();assert.equal(state.flow.pending.value,true);assert.equal(JSON.parse(state.storage.get(journalKey)).stage,"BOARD");}
 assert.equal([...state.storage.keys()].filter(key=>key.includes(":superseded-board:")).length,1);assert.match(pageError,/未能更新/);
 pageError="另一个新操作的错误";blocked=false;state.ai.currentAppliedStoryboard.value={...fixture.next};await flush();
 assert.equal(state.flow.pending.value,false);assert.equal(state.flow.error.value,"");assert.equal(pageError,"另一个新操作的错误");assert.equal(state.calls.clearedErrors.length,1);
});

for(const change of["preview-url","authored-shot"])test(`有task旧BOARD核实期间${change}变化只按作者字段决定`,async context=>{
 const fixture=appliedReplacementCase(),state=await setup(context,fixture.config),gate=deferred(),inspected=[];state.ai.activeJob.value=fixture.previous;
 state.ai.inspectJob=async id=>state.jobs.get(id);state.ai.inspectAppliedStoryboard=async id=>{inspected.push(id);return gate.promise;};
 const restoring=state.flow.restorePending();await waitFor(()=>inspected.length===1);
 if(change==="preview-url")state.document.value.shots[0].videoUrl="/new-signed-url";else state.document.value.shots[0].title="用户改写的镜头";
 gate.resolve({job:fixture.next,matches:true});await restoring;await flush();assert.equal(state.flow.pending.value,change!=="preview-url");
 assert.equal(state.ai.activeJob.value.taskId,283);assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.start,[]);assert.equal(state.calls.ready,0);
});

test("新三阶段流程只读证明分镜已应用时停在PROMPTS，用户继续后才启动提示词任务",async context=>{
 const fixture=appliedReplacementCase(),saved=JSON.parse(fixture.config.initialStorage[0][1]);saved.videoPromptStage=true;
 fixture.config.initialStorage=[[journalKey,JSON.stringify(saved)]];
 const state=await setup(context,fixture.config),before=JSON.stringify(state.document.value),inspected=[];
 state.ai.activeJob.value=fixture.previous;state.ai.inspectJob=async id=>state.jobs.get(id);
 state.ai.inspectAppliedStoryboard=async id=>{inspected.push(id);return{job:fixture.next,matches:true};};
 await state.flow.restorePending();await flush();
 const next=JSON.parse(state.storage.get(journalKey));assert.equal(next.stage,"PROMPTS");assert.equal(next.taskId,null);assert.equal(next.state,"PAUSED");
 assert.equal(state.flow.pending.value,true);assert.equal(state.flow.running.value,false);assert.equal(state.calls.ready,0);
 assert.deepEqual(inspected,[284]);assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.resume,[]);
 assert.equal(state.ai.activeJob.value.taskId,283);assert.equal(JSON.stringify(state.document.value),before);
 await state.flow.resume();await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
 assert.deepEqual(state.calls.start,["VIDEO_PROMPT"]);assert.deepEqual(state.calls.showTargets.at(-1),["saved-new-shot"]);
 assert.equal(state.calls.ready,0);assert.equal(state.calls.apply.length,0);
});

test("新三阶段null-task分镜证明只推进到暂停的提示词阶段，不因GET证明自动收费",async context=>{
 const fixture=unsubmittedBoardCase(),saved=JSON.parse(fixture.config.initialStorage[0][1]);saved.videoPromptStage=true;
 fixture.config.initialStorage=[[journalKey,JSON.stringify(saved)]];
 const state=await setup(context,fixture.config),before=JSON.stringify(state.document.value);
 state.ai.activeJob.value=fixture.previous;state.ai.currentAppliedStoryboard.value=fixture.next;await flush();
 const next=JSON.parse(state.storage.get(journalKey));assert.equal(next.stage,"PROMPTS");assert.equal(next.taskId,null);assert.equal(next.state,"PAUSED");
 assert.equal(state.flow.pending.value,true);assert.equal(state.flow.running.value,false);
 assert.deepEqual(state.calls.start,[]);assert.deepEqual(state.calls.apply,[]);assert.deepEqual(state.calls.resume,[]);assert.equal(state.calls.ready,0);
 assert.equal(state.ai.activeJob.value.taskId,283);assert.equal(JSON.stringify(state.document.value),before);
 await state.flow.resume();await waitFor(()=>state.ai.activeJob.value?.operation==="VIDEO_PROMPT");
 assert.deepEqual(state.calls.start,["VIDEO_PROMPT"]);assert.deepEqual(state.calls.showTargets.at(-1),["saved-new-shot"]);assert.equal(state.calls.ready,0);
});
