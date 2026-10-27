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
const flush = async () => { for (let index = 0; index < 8; index++) await settle(); };
const waitFor = async predicate => { for (let index = 0; index < 100 && !predicate(); index++) await flush(); assert.equal(!!predicate(), true); };
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const journalKey = "vimix.studio.setup-flow.v1:1:8";

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "setup-flow-test"], ...(overrides.initialStorage ?? [])]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => storage.get(key) ?? null, setItem(key, value) { if (overrides.failStorage) throw Error("disk full"); storage.set(key, value); }, removeItem: key => storage.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), ready = ref(true), document = ref({ ...emptyStudio(), script: "林夏打开信封，走出咖啡店。" });
  const calls = { show: [], start: [], apply: [], resume: [], recover: 0, close: 0, newRequest: 0, imageStart: 0, imageResume: 0, imageStop: 0, ready: 0, errors: [] };
  const jobs = new Map(overrides.jobs ?? []); let selectedOperation = "ASSETS", taskSequence = 100;
  const ai = {
    activeJob: ref(null), applying: ref(false), uncertain: ref(false), error: ref(""), resultError: ref(""), canStart: ref(overrides.canStart ?? true), appliedTaskIds: ref(new Set()),
    async show(operation) { calls.show.push(operation); selectedOperation = operation; ai.activeJob.value = null;
      if (overrides.show) await overrides.show(operation, ai); },
    async start() { calls.start.push(selectedOperation);
      assert.ok(storage.has(journalKey), "the flow must be durable before starting AI");
      if (overrides.start) return overrides.start(selectedOperation, ai, jobs);
      const job = { taskId: ++taskSequence, projectId: projectId.value, operation: selectedOperation, sourceScript: document.value.script, status: "RUNNING" };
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
    flow = useStudioSetupFlow({ ownerId, projectId, document, ready, ai, images,
      onReady: () => calls.ready++, onError: message => calls.errors.push(message) }); return () => null;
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

test("全片校准按AUDIT应用再DETAIL应用后READY，始终不识别ASSETS或启动图片生成", async context => {
  const state = await setup(context); makeCalibratable(state);
  await state.flow.startCalibration(); await state.flow.startCalibration();
  assert.deepEqual(state.calls.start, ["ASSET_AUDIT"]); assert.equal(state.calls.ready, 0); assert.equal(state.calls.imageStart, 0);
  assert.equal(JSON.parse(state.storage.get(journalKey)).flow, "CALIBRATE"); assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "AUDIT");
  state.completeAi(); await waitFor(() => state.ai.activeJob.value?.operation === "STORYBOARD_DETAIL");
  assert.deepEqual(state.calls.apply, [["ASSET_AUDIT", 101]]); assert.deepEqual(state.calls.start, ["ASSET_AUDIT", "STORYBOARD_DETAIL"]);
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "DETAIL"); assert.equal(state.calls.ready, 0);
  state.completeAi(); await waitFor(() => state.calls.ready === 1);
  assert.deepEqual(state.calls.apply, [["ASSET_AUDIT", 101], ["STORYBOARD_DETAIL", 102]]);
  assert.equal(state.flow.running.value, false); assert.equal(state.flow.pending.value, false);
  assert.equal(JSON.parse(state.storage.get(journalKey)).stage, "READY"); assert.match(state.flow.status.value, /全片校准已完成/);
  assert.equal(state.calls.imageStart, 0); assert.equal(state.calls.imageResume, 0); assert.equal(state.calls.start.includes("ASSETS"), false);
  await flush(); assert.equal(state.calls.ready, 1); assert.equal(state.calls.start.length, 2);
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
