import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";
import { effectScope, nextTick, ref } from "vue";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useStudioStoryboardResults } = await server.ssrLoadModule("/src/composables/use-studio-storyboard-results.ts");
const { emptyStudio, studioPlanDraft } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const flush = async () => { for (let i = 0; i < 5; i++) { await nextTick(); await new Promise(resolve => setImmediate(resolve)); } };
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
const waitFor = async predicate => {
  const until = Date.now() + 1500;
  while (!predicate() && Date.now() < until) { await flush(); await new Promise(resolve => setTimeout(resolve, 5)); }
  assert.ok(predicate(), "expected result was not projected in time");
};
function documentFixture() {
  const document = emptyStudio();
  document.script = "【场景：咖啡店】\n林夏：你好。\n林夏把白杯放回桌面。\n【场景：车站】\n林夏看向远方。";
  const parsed = parseScreenplay(document.script);
  document.beats = parsed.beats; document.assets = parsed.assets;
  document.analysedScript = document.script; document.storyboardSourceScript = document.script;
  document.shots = buildStoryboards(document.beats, { targetDurationSeconds: 5 });
  return document;
}
function planFixture(document, id = 201, projectId = 8) {
  const draft = studioPlanDraft(document, "分镜计划");
  return { plan: { ...draft, id, projectId, outputKind: "VIDEO", status: "DRAFT", aspectRatio: document.settings.aspectRatio },
    shots: draft.shots.map((shot, index) => ({ ...shot, id: id * 1000 + index + 1, shotNo: index + 1, planVersionId: id })),
    shotAssets: Object.fromEntries(draft.shots.map((shot, index) => [id * 1000 + index + 1, shot.assetIds])) };
}
const candidate = (id, plan, position = 0, kind = "IMAGE", extra = {}) => ({ candidateId: id, kind, title: "真实分镜结果", status: "AVAILABLE", taskStatus: "SUCCEEDED",
  planVersionId: plan.plan.id, shotId: plan.shots[position].id, shotNo: position + 1, previewUrl: `/result-${id}`, thumbnailUrl: null,
  generatedAt: new Date().toISOString(), expiresAt: "2099-01-01T00:00:00.000Z", selectedForCompose: false, selectedForVideo: false,
  canRestore: false, restoreUnavailableReason: null, textContent: null, isDev: false, ...extra });
const message = (plan, status = "RUNNING", candidates = [], extra = {}) => ({ id: 80, createdAt: new Date().toISOString(), task: {
  id: 90, planVersionId: plan.plan.id, status, candidates, generationStage: "SMART", isDev: false, ...extra }, chatTask: null });
const taskCandidate = value => ({ id: value.candidateId, kind: value.kind, title: value.title, status: value.status,
  planVersionId: value.planVersionId, shotId: value.shotId, shotNo: value.shotNo, url: value.previewUrl, expiresAt: value.expiresAt,
  selectedForCompose: false, selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, isDev: value.isDev });

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  const storage = new Map([["vimix.token", "storyboard-results-test"], ...(overrides.initialStorage ?? [])]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null,
    setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), document = ref(overrides.document ?? documentFixture()), ready = ref(true);
  const calls = { messages: [], history: [], resolveLinks: [], errors: [] }, projections = { messages: [], candidates: [], total: 0 };
  const transport = {
    async messages(id, signal) { calls.messages.push({ id, signal }); return overrides.messages ? overrides.messages(id, signal) : projections.messages; },
    async history(id, page, signal) { calls.history.push({ id, page, signal }); return overrides.history ? overrides.history(id, page, signal)
      : { candidates: projections.candidates, total: projections.total, page, pageSize: 12 }; },
  };
  if(overrides.resolveLinks)transport.resolveLinks=async(id,items,signal)=>{calls.resolveLinks.push({id,items:structuredClone(items)});return overrides.resolveLinks(id,items,signal);};
  function mount() {
    const scope = effectScope();
    const results = scope.run(() => useStudioStoryboardResults({ ownerId, projectId, document, ready, transport,
      pollIntervalMs: overrides.pollIntervalMs ?? 0, onError: message => calls.errors.push(message) }));
    context.after(() => scope.stop()); return { results, scope };
  }
  const mounted = mount(); await flush();
  return { ...mounted, mount, storage, ownerId, projectId, document, ready, calls, projections };
}

test("发布方案映射落盘后仅查询真实结果，图片和视频严格回填各自本地镜头且不改草稿", async context => {
  const state = await setup(context), plan = planFixture(state.document.value), original = JSON.stringify(state.document.value);
  assert.equal(await state.results.register(plan), true); await flush();
  const stored = JSON.parse(state.storage.get("vimix.studio.storyboard-results.v1:1:8"));
  assert.equal(stored.records[0].planId, 201);
  assert.deepEqual(stored.records[0].bindings.map(binding => binding.localShotId), state.document.value.shots.map(shot => shot.id));
  assert.ok(stored.records[0].bindings.every(binding => /^[0-9a-f]{64}$/.test(binding.signature)));
  state.projections.messages = [message(plan, "SUCCEEDED")];
  state.projections.candidates = [candidate(1, plan), candidate(2, plan, 0, "VIDEO"), candidate(3, plan, 1)]; state.projections.total = 3;
  await state.results.refreshResults(); await flush();
  const [one, two] = state.document.value.shots;
  assert.equal(state.results.generatedImages.value[one.id].candidateId, 1);
  assert.equal(state.results.generatedVideos.value[one.id].candidateId, 2);
  assert.equal(state.results.generatedImages.value[two.id].candidateId, 3);
  assert.equal(state.results.generatedVideos.value[two.id], undefined);
  assert.equal(JSON.stringify(state.document.value), original);
  assert.equal(JSON.stringify(stored).includes("previewUrl"), false);
});

test("旧SMART无候选ID映射超出100页且消息已滚出时，精确绑定取回图片视频并供完整备份",async context=>{
  let actual=[];
  const state=await setup(context,{resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual.find(row=>row.planVersionId===item.planVersionId&&row.shotId===item.shotId&&row.kind===item.kind&&(!item.candidateId||item.candidateId===row.candidateId))??null,unavailableReason:null}))});
  const plan=planFixture(state.document.value),id=state.document.value.shots[0].id;
  assert.equal(await state.results.register(plan),true);await flush();actual=[candidate(3001,plan),candidate(3002,plan,0,"VIDEO")];
  state.projections.messages=[message(plan,"SUCCEEDED")];state.projections.candidates=actual;state.projections.total=2;await state.results.refreshResults();
  state.scope.stop();const key="vimix.studio.storyboard-results.v1:1:8",old=JSON.parse(state.storage.get(key));
  for(const binding of old.records[0].bindings){delete binding.imageCandidateId;delete binding.videoCandidateId;}state.storage.set(key,JSON.stringify(old));
  state.projections.messages=[];state.projections.candidates=Array.from({length:12},(_,index)=>candidate(8000+index,{...plan,plan:{...plan.plan,id:99999}}));state.projections.total=1202;
  const restarted=state.mount();
  // Restoring signatures uses async WebCrypto; backup lookup is independent of the preview refresh.
  await waitFor(()=>restarted.results.generatedImages.value[id]?.candidateId===3001&&restarted.results.generatedVideos.value[id]?.candidateId===3002);
  const selections=await restarted.results.resolveBackupMedia();
  assert.equal(restarted.results.generatedImages.value[id].candidateId,3001);assert.equal(restarted.results.generatedVideos.value[id].candidateId,3002);
  assert.equal(selections.find(row=>row.shotId===id).videoCandidateId,3002);assert.equal(selections.find(row=>row.shotId===id).imageCandidateId,3001);
  assert.ok(state.calls.history.every(call=>call.page===1));
  const saved=JSON.parse(state.storage.get(key));assert.equal(saved.records[0].bindings[0].videoCandidateId,3002);assert.equal(saved.records[0].bindings[0].signature,old.records[0].bindings[0].signature);
  assert.equal(await restarted.results.register(plan),true,"候选metadata不改变原同方案登记的签名合同");
});

test("旧映射已知媒体过期或精确响应越界时明确拒绝备份，不把空投影当无媒体",async context=>{
  let actual,expired=false,wrong=false;
  const state=await setup(context,{resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual&&item.kind==="VIDEO"&&item.shotId===actual.shotId?{...actual,...(expired?{status:"EXPIRED",previewUrl:null}:{}),...(wrong?{planVersionId:999}:{} )}:null,unavailableReason:expired?"已过期":null}))});
  const plan=planFixture(state.document.value);await state.results.register(plan);actual=candidate(3010,plan,0,"VIDEO");await state.results.refreshResults();
  assert.equal((await state.results.resolveBackupMedia())[0].videoCandidateId,3010);
  expired=true;await assert.rejects(()=>state.results.resolveBackupMedia(),/无法核实|不可用/);
  wrong=true;await assert.rejects(()=>state.results.resolveBackupMedia(),/无法核实|关联响应/);
});

test("旧SMART原镜头编辑后当前预览失效，完整备份仍取最新已核实媒体而不改旧签名",async context=>{
  let actual=[];
  const state=await setup(context,{resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual.find(row=>row.planVersionId===item.planVersionId&&row.shotId===item.shotId&&row.kind===item.kind&&(!item.candidateId||row.candidateId===item.candidateId))??null,unavailableReason:null}))});
  const plan=planFixture(state.document.value),id=state.document.value.shots[0].id;await state.results.register(plan);actual=[candidate(3021,plan),candidate(3022,plan,0,"VIDEO")];await state.results.refreshResults();
  const key="vimix.studio.storyboard-results.v1:1:8",before=JSON.parse(state.storage.get(key));
  state.document.value.shots[0].durationSeconds=6;await flush();assert.equal(state.results.generatedVideos.value[id],undefined);
  const selected=(await state.results.resolveBackupMedia()).find(row=>row.shotId===id);assert.equal(selected.videoCandidateId,3022);assert.equal(selected.imageCandidateId,3021);
  assert.equal(JSON.parse(state.storage.get(key)).records[0].bindings[0].signature,before.records[0].bindings[0].signature);
});

test("用户改画面、重排或删除后旧结果不能套到当前镜头，撤销到原语义才重新显示", async context => {
  const state = await setup(context), original = JSON.parse(JSON.stringify(state.document.value)), plan = planFixture(original);
  await state.results.register(plan); await flush(); state.projections.candidates = [candidate(11, plan), candidate(12, plan, 1)]; state.projections.total = 2;
  await state.results.refreshResults(); await waitFor(() => Object.keys(state.results.generatedImages.value).length === 2);
  const id = original.shots[0].id;
  state.document.value.shots[0].visual = "用户修改后新的画面"; await flush();
  assert.equal(state.results.generatedImages.value[id], undefined);
  state.document.value = JSON.parse(JSON.stringify(original)); await waitFor(() => !!state.results.generatedImages.value[id]);
  state.document.value.shots.reverse(); await flush();
  assert.equal(Object.keys(state.results.generatedImages.value).length, 0);
  state.document.value = JSON.parse(JSON.stringify(original)); await waitFor(() => !!state.results.generatedImages.value[id]);
  state.document.value.shots = state.document.value.shots.filter(shot => shot.id !== id); await flush();
  assert.equal(state.results.generatedImages.value[id], undefined);
  assert.equal(state.results.generatedImages.value[original.shots[1].id], undefined);
});

test("原文、画风、画幅和实际引用素材改变会失效，显示用URL变化不会改变语义", async context => {
  const doc = documentFixture();
  const scene = doc.assets.find(asset => asset.kind === "scene" && asset.name === doc.shots[0].sceneName);
  scene.assetId = 31; scene.imageUrl = "/first-signed-url";
  const state = await setup(context, { document: doc }), original = JSON.parse(JSON.stringify(doc)), plan = planFixture(doc), id = doc.shots[0].id;
  await state.results.register(plan); await flush(); state.projections.candidates = [candidate(21, plan)]; state.projections.total = 1;
  await state.results.refreshResults(); await waitFor(() => !!state.results.generatedImages.value[id]);
  state.document.value.shots[0].imageUrl = "/display-only";
  scene.imageUrl = "/refreshed-signed-url"; await waitFor(() => !!state.results.generatedImages.value[id]);
  for (const change of [document => document.script += "新原文", document => document.settings.visualStyle = "水彩",
    document => document.settings.aspectRatio = "16:9", document => { document.assets.find(asset => asset.id === scene.id).assetId = 32; }]) {
    state.document.value = JSON.parse(JSON.stringify(original)); change(state.document.value); await flush();
    assert.equal(state.results.generatedImages.value[id], undefined);
  }
});

test("相同镜头再次发布只显示最新已注册方案，不把其他plan或shot候选当成本次结果", async context => {
  const state = await setup(context), plan = planFixture(state.document.value), next = planFixture(state.document.value, 202), id = state.document.value.shots[0].id;
  await state.results.register(plan); await flush(); state.projections.candidates = [candidate(31, plan)]; state.projections.total = 1;
  await state.results.refreshResults(); await waitFor(() => !!state.results.generatedImages.value[id]);
  await state.results.register(next); await flush();
  assert.equal(state.results.generatedImages.value[id], undefined);
  state.projections.candidates.push(candidate(32, next, 1), candidate(33, next)); state.projections.total = 3;
  await state.results.refreshResults();
  assert.equal(state.results.generatedImages.value[id].candidateId, 33);
  assert.equal(state.results.generatedImages.value[state.document.value.shots[1].id].candidateId, 32);
});

test("镜头标题与派生候选字段变化不清空已有预览，执行语义变化立即失效", async context => {
  const state = await setup(context), plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  state.projections.candidates = [candidate(35, plan), candidate(36, plan, 0, "VIDEO")]; state.projections.total = 2;
  assert.equal(await state.results.register(plan), true); await waitFor(() => !!state.results.generatedImages.value[id]);
  Object.assign(state.document.value.shots[0], { title: "用户自定标题", imageUrl: "/display-image", videoUrl: "/display-video",
    imageCandidateId: 35, videoCandidateId: 36 });
  assert.equal(state.results.generatedImages.value[id].candidateId, 35);
  assert.equal(state.results.generatedVideos.value[id].candidateId, 36);
  await flush(); assert.equal(state.results.generatedImages.value[id].candidateId, 35);
  state.document.value.shots[0].durationSeconds += 1;
  assert.equal(state.results.generatedImages.value[id], undefined);
});

test("连续承接签名包含前置链的画面、动作、摄影与素材，独立重建镜头形成失效边界", async context => {
  const doc = emptyStudio();
  doc.script = "【场景：咖啡店】\n林夏：你好。\n林夏拿起白杯缓缓走到窗边，认真看向远处的街道。\n林夏把白杯放回桌面，转身拉开身后的木椅。\n林夏坐下并整理桌上的本子，随后抬头看向门口。\n【场景：车站】\n林夏站在站台旁看着列车缓缓驶入车站。\n林夏向前走了一步，仔细看着车门的位置。";
  const parsed = parseScreenplay(doc.script); doc.beats = parsed.beats; doc.assets = parsed.assets;
  doc.analysedScript = doc.script; doc.storyboardSourceScript = doc.script;
  doc.shots = buildStoryboards(doc.beats, { targetDurationSeconds: 3 });
  const scene = doc.assets.find(asset => asset.kind === "scene" && asset.name === doc.shots[0].sceneName); scene.assetId = 310;
  const boundary = doc.shots.findIndex((shot, index) => index > 0 && shot.transition === "rebuild");
  assert.ok(boundary >= 3, "fixture must have a multi-shot continuation chain before a rebuilt scene");
  const state = await setup(context, { document: doc }), original = JSON.parse(JSON.stringify(doc)), plan = planFixture(doc);
  const ids = doc.shots.map(shot => shot.id);
  state.projections.candidates = doc.shots.flatMap((_shot, index) => [candidate(400 + index * 2, plan, index), candidate(401 + index * 2, plan, index, "VIDEO")]);
  state.projections.total = state.projections.candidates.length;
  await state.results.register(plan); await waitFor(() => Object.keys(state.results.generatedVideos.value).length === ids.length);
  Object.assign(state.document.value.shots[0], { title: "新标题", imageUrl: "/new-preview", videoUrl: "/new-video", imageCandidateId: 1, videoCandidateId: 2 });
  assert.equal(Object.keys(state.results.generatedVideos.value).length, ids.length);
  for (const change of [document => { document.shots[0].visual = "前镜改为抬手动作"; },
    document => { document.shots[0].timeline[0].action = "前镜新的起始动作"; },
    document => { document.shots[0].camera = "向右横移"; },
    document => { document.assets.find(asset => asset.id === scene.id).assetId = 311; }]) {
    state.document.value = JSON.parse(JSON.stringify(original)); await waitFor(() => Object.keys(state.results.generatedVideos.value).length === ids.length);
    change(state.document.value);
    for (const id of ids.slice(0, boundary)) { assert.equal(state.results.generatedVideos.value[id], undefined); assert.equal(state.results.generatedImages.value[id], undefined); }
    for (const id of ids.slice(boundary)) assert.ok(state.results.generatedVideos.value[id], "a separate rebuilt chain must retain its own result");
  }
  state.document.value = JSON.parse(JSON.stringify(original)); await waitFor(() => Object.keys(state.results.generatedVideos.value).length === ids.length);
  state.document.value.shots[1].cameraPosition = "低机位";
  assert.ok(state.results.generatedVideos.value[ids[0]], "editing the second shot must preserve the preceding first shot");
  for (const id of ids.slice(1, boundary)) assert.equal(state.results.generatedVideos.value[id], undefined);
  assert.ok(state.results.generatedVideos.value[ids[boundary]]);
});

test("刷新后从账号项目日志恢复映射，只读取结果，不再次提交生成或保存作品", async context => {
  const state = await setup(context), plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  await state.results.register(plan); state.scope.stop();
  state.projections.messages = [message(plan, "SUCCEEDED", [taskCandidate(candidate(41, plan, 0, "VIDEO"))])];
  const restored = state.mount(); await waitFor(() => !!restored.results.generatedVideos.value[id]);
  assert.equal(restored.results.generatedVideos.value[id].candidateId, 41);
  assert.deepEqual(restored.results.registeredPlanIds.value, [201]);
  assert.equal(Object.keys(state.calls).some(key => /confirm|save|submit|prepare/.test(key)), false);
});

test("项目、账号切换会取消旧查询，迟到结果不能覆盖新scope，切回可恢复", async context => {
  const gate = deferred(); let delayed = false;
  const state = await setup(context, { history: async (id, page) => delayed ? gate.promise : { candidates: [], total: 0, page, pageSize: 12 } });
  const plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  await state.results.register(plan); await flush(); delayed = true;
  const old = state.results.refreshResults(); await flush();
  const signal = state.calls.history.at(-1).signal;
  state.projectId.value = 9; await flush();
  assert.equal(signal.aborted, true); assert.deepEqual(state.results.registeredPlanIds.value, []);
  gate.resolve({ candidates: [candidate(51, plan)], total: 1, page: 1, pageSize: 12 }); await old; await flush();
  assert.equal(state.results.generatedImages.value[id], undefined);
  delayed = false; state.ownerId.value = 2; state.projectId.value = 8; await flush();
  assert.deepEqual(state.results.registeredPlanIds.value, []);
  state.ownerId.value = 1; await flush(); assert.deepEqual(state.results.registeredPlanIds.value, [201]);
});

test("请求中token变化会忽略返回，未就绪项目也不展示旧镜头结果", async context => {
  const gate = deferred(); let delayed = false;
  const state = await setup(context, { history: async (_id, page) => delayed ? gate.promise : { candidates: [], total: 0, page, pageSize: 12 } });
  const plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  await state.results.register(plan); await flush(); delayed = true;
  const pending = state.results.refreshResults(); await flush();
  state.storage.set("vimix.token", "different-login");
  gate.resolve({ candidates: [candidate(61, plan)], total: 1, page: 1, pageSize: 12 }); await pending; await flush();
  assert.equal(state.results.generatedImages.value[id], undefined);
  state.ready.value = false; await flush(); assert.deepEqual({ ...state.results.generatedImages.value }, {});
});

test("草稿在映射登记期间改变或后端方案不匹配时，不记录错误关联", async context => {
  const state = await setup(context), plan = planFixture(state.document.value);
  const pending = state.results.register(plan); state.document.value.shots[0].visual = "登记时新编辑";
  assert.equal(await pending, false); assert.match(state.results.error.value, /内容已变化/);
  assert.deepEqual(state.results.registeredPlanIds.value, []);
  const invalid = planFixture(state.document.value); invalid.shots[0].prompt = "另一份提示词";
  assert.equal(await state.results.register(invalid), false); assert.match(state.results.error.value, /镜头或参考素材不一致/);
  invalid.plan.projectId = 9;
  assert.equal(await state.results.register(invalid), false); assert.match(state.results.error.value, /项目或原文不一致/);
  assert.equal(state.storage.has("vimix.studio.storyboard-results.v1:1:8"), false);
});

test("日志损坏保留原字节并阻止新登记，存储失败也必须返回false供调用方阻止提交", async context => {
  const raw = '{"version":1,"ownerId":1,"projectId":8,"records":[{"planId":201}]}';
  const broken = await setup(context, { initialStorage: [["vimix.studio.storyboard-results.v1:1:8", raw]] });
  assert.equal(broken.results.storageBlocked.value, true);
  assert.equal(await broken.results.register(planFixture(broken.document.value)), false);
  assert.equal(broken.storage.get("vimix.studio.storyboard-results.v1:1:8"), raw);
  broken.scope.stop();
  const state = await setup(context), plan = planFixture(state.document.value);
  context.mock.method(globalThis.localStorage, "setItem", () => { throw Error("quota"); });
  assert.equal(await state.results.register(plan), false);
  assert.equal(state.results.storageBlocked.value, true);
  assert.match(state.results.error.value, /保存失败/);
  assert.equal(state.calls.history.length, 0);
});

test("分页读取较早的图片和视频结果，不能看到新视频就提前漏掉首帧", async context => {
  let plan;
  const state = await setup(context, { history: async (_id, page) => ({ page, pageSize: 1, total: 2,
    candidates: page === 1 ? [candidate(72, plan, 0, "VIDEO")] : [candidate(71, plan)] }) });
  plan = planFixture(state.document.value); await state.results.register(plan); await flush();
  const id = state.document.value.shots[0].id;
  assert.equal(state.results.generatedImages.value[id].candidateId, 71);
  assert.equal(state.results.generatedVideos.value[id].candidateId, 72);
  assert.deepEqual(state.calls.history.map(call => call.page), [1, 2]);
});

test("仅真实可用候选显示，过期、丢弃、待生成、开发结果和整片不能冒充本镜结果", async context => {
  const state = await setup(context), plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  await state.results.register(plan); await flush();
  state.projections.candidates = [candidate(81, plan), candidate(82, plan, 0, "IMAGE", { isDev: true }),
    candidate(83, plan, 0, "IMAGE", { status: "PENDING" }), candidate(84, plan, 0, "IMAGE", { status: "DISCARDED" }),
    candidate(85, plan, 0, "IMAGE", { expiresAt: "2000-01-01T00:00:00Z" }), candidate(86, plan, 0, "VIDEO", { shotId: null }),
    candidate(87, plan, 0, "VIDEO", { status: "SAVED", expiresAt: "2000-01-01T00:00:00Z" })];
  state.projections.total = 7; await state.results.refreshResults();
  assert.equal(state.results.generatedImages.value[id].candidateId, 81);
  assert.equal(state.results.generatedVideos.value[id].candidateId, 87);
  // A history row cannot erase development provenance from the task projection.
  state.projections.messages = [message(plan, "SUCCEEDED", [taskCandidate(candidate(81, plan))], { isDev: true })];
  await state.results.refreshResults(); assert.equal(state.results.generatedImages.value[id], undefined);
});

test("两路读取均失败时保留上次真实预览，恢复查询后按新状态移除丢弃结果", async context => {
  let fail = false, rows = [];
  const state = await setup(context, { history: async (_id, page) => { if (fail) throw Error("离线"); return { candidates: rows, total: rows.length, page, pageSize: 12 }; },
    messages: async () => { if (fail) throw Error("离线"); return []; } });
  const plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  rows = [candidate(91, plan)]; await state.results.register(plan); await waitFor(() => !!state.results.generatedImages.value[id]);
  fail = true; assert.equal(await state.results.refreshResults(), false);
  assert.equal(state.results.generatedImages.value[id].candidateId, 91);
  fail = false; rows = [candidate(91, plan, 0, "IMAGE", { status: "DISCARDED" })]; await state.results.refreshResults();
  assert.equal(state.results.generatedImages.value[id], undefined);
});

test("登记在confirm前即可轮询到稍后出现的任务，卸载后停止轮询和忽略迟到请求", async context => {
  const state = await setup(context, { pollIntervalMs: 10 }), plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  await state.results.register(plan);
  state.projections.messages = [message(plan, "SUCCEEDED", [taskCandidate(candidate(101, plan, 0, "VIDEO"))])];
  await waitFor(() => !!state.results.generatedVideos.value[id]);
  assert.equal(state.results.generatedVideos.value[id].candidateId, 101);
  state.scope.stop(); const count = state.calls.history.length;
  await new Promise(resolve => setTimeout(resolve, 35));
  assert.equal(state.calls.history.length, count);
});

test("AVAILABLE过期后自动退出预览，已保存作品不因原候选期限消失", async context => {
  const state = await setup(context), plan = planFixture(state.document.value), id = state.document.value.shots[0].id;
  state.projections.candidates = [candidate(111, plan, 0, "IMAGE", { expiresAt: new Date(Date.now() + 200).toISOString() }),
    candidate(112, plan, 0, "VIDEO", { status: "SAVED", expiresAt: "2000-01-01T00:00:00Z" })];
  state.projections.total = 2; await state.results.register(plan); await waitFor(() => !!state.results.generatedImages.value[id]);
  await waitFor(() => !state.results.generatedImages.value[id]);
  assert.equal(state.results.generatedVideos.value[id].candidateId, 112);
});
