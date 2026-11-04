import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";
import { effectScope, nextTick, ref } from "vue";
import { rawShot } from "./fixtures/laoma-original-cases.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useStudioShotGeneration } = await server.ssrLoadModule("/src/composables/use-studio-shot-generation.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards, resolveShotAssets, compileShotPrompt } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const {videoSettings}=await server.ssrLoadModule("/src/creation/laoma-video-settings.ts");
const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const {originalEditorFingerprint}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const {patchOriginalStudioShot,resizeOriginalStudioShot}=await server.ssrLoadModule("/src/creation/original-shot-edit.ts");
const {bindStudioVideoPrompts,studioVideoPromptIsCurrent}=await server.ssrLoadModule("/src/creation/studio-video-prompt-source.ts");
const {ApiError}=await server.ssrLoadModule("/src/api/http.ts");
const flush = async () => { for (let index = 0; index < 4; index++) { await nextTick(); await new Promise(resolve => setImmediate(resolve)); } };
const waitFor = async predicate => {
  const until = Date.now() + 3000;
  while (!predicate() && Date.now() < until) { await flush(); await new Promise(resolve => setTimeout(resolve, 5)); }
  assert.ok(predicate(), "expected mocked shot-generation boundary was not reached");
};
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const journalKey = (owner = 1, project = 8) => `vimix.studio.shot-runs.v1:${owner}:${project}`;
const digest=async value=>[...new Uint8Array(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(value)))].map(byte=>byte.toString(16).padStart(2,"0")).join("");
// Exact v1 object/order contract, retained as a fixture for existing local receipts.
async function legacySignature(document,id,version=1) {
  const index=document.shots.findIndex(shot=>shot.id===id);let first=index;while(first>0&&document.shots[first]?.transition==="continue")first--;
  const clean=({title,imageUrl,videoUrl,imageCandidateId,videoCandidateId,firstFrameAssetId,firstFrameUrl,firstFrameSignature,firstFrameSignatureVersion,firstFrameSource,firstFrameSourceCandidateId,...shot})=>shot;
  const input={script:document.script,source:document.storyboardSourceScript,ratio:document.settings.aspectRatio,style:document.settings.visualStyle,
    chain:document.shots.slice(first,index+1).map(shot=>({shot:clean(shot),prompt:compileShotPrompt(shot,document.assets,document.settings.visualStyle),refs:resolveShotAssets(shot,document.assets).map(item=>item.assetId)}))};
  return digest(version===1?JSON.stringify(input):JSON.stringify(input,(_key,value)=>value&&typeof value==="object"&&!Array.isArray(value)?Object.fromEntries(Object.keys(value).sort().map(key=>[key,value[key]])):value));
}
function documentFixture() {
  const document = emptyStudio();
  document.script = "【场景：咖啡店】\n林夏：你好。\n【场景：车站】\n林夏：再见。";
  const parsed = parseScreenplay(document.script);
  document.beats = parsed.beats; document.assets = parsed.assets.map((asset, index) => ({ ...asset, assetId: 100 + index, imageUrl: `/reference-${index}.png` }));
  document.analysedScript = document.script; document.storyboardSourceScript = document.script;
  document.shots = buildStoryboards(document.beats, { targetDurationSeconds: 5 });
  assert.equal(document.shots.length, 2);
  return document;
}
function planFixture(id, input, projectId) {
  const shotId = id * 1000 + 1;
  return { plan: { id, projectId, outputKind: input.kind, aspectRatio: input.aspectRatio, status: "DRAFT" },
    shots: [{ id: shotId, planVersionId: id, shotNo: 1, prompt: input.prompt, durationMs: input.durationSeconds * 1000 }],
    shotAssets: { [shotId]: [...input.referenceAssetIds] }, firstFrameAssets: { [shotId]: input.firstFrameAssetId ?? null } };
}
function candidate(plan, extra = {}) {
  const id = plan.plan.id * 100 + 1;
  return { candidateId: id, kind: plan.plan.outputKind, title: "真实本镜候选", status: "AVAILABLE", taskStatus: "SUCCEEDED",
    planVersionId: plan.plan.id, shotId: plan.shots[0].id, shotNo: 1, previewUrl: `/result-${id}.${plan.plan.outputKind === "VIDEO" ? "mp4" : "png"}`,
    thumbnailUrl: null, textContent: null, generatedAt: new Date().toISOString(), expiresAt: "2099-01-01T00:00:00.000Z",
    selectedForCompose: false, selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, isDev: false, ...extra };
}
function message(plan, status = "SUCCEEDED") { return { id: plan.plan.id, createdAt: new Date().toISOString(), task: {
  id: plan.plan.id + 800, taskType: "GENERATE", planVersionId: plan.plan.id, generationStage: plan.plan.outputKind === "IMAGE" ? "IMAGES" : "DIRECT_VIDEO",
  status, candidates: [], isDev: false }, chatTask: null }; }

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  const storage = new Map([["vimix.token", "shot-generation-test"], ...(overrides.initialStorage ?? [])]);
  const calls = { resolveLinks: [], prepareBatch: [], stopSubmissions: [], recoverResults: [], prepare: [], quote: [], confirm: [], messages: [], history: [], saveCandidate: [], move: [], asset: [], tailFrame: [], save: 0, changed: 0, errors: [], clearedErrors: [] };
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => storage.get(key) ?? null,
    setItem: (key, value) => { if (overrides.storageWrite) overrides.storageWrite(key, value); storage.set(key, value); },
    removeItem: key => storage.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), document = ref(overrides.document ?? documentFixture()), ready = ref(true), maxDurationSeconds = ref(6);
  if (overrides.seedFrames) {
    for (const [index, shot] of document.value.shots.entries()) {
      if (typeof overrides.seedFrames === "function" && !overrides.seedFrames(shot, index)) continue;
      shot.firstFrameAssetId = 9901 + index;
      shot.firstFrameSource = "MANUAL";
      shot.firstFrameUrl = `/test-first-${index + 1}.png`;
      shot.firstFrameSignature = await legacySignature(document.value, shot.id, 2);
      shot.firstFrameSignatureVersion = 2;
    }
  }
  const plans = new Map(), confirmed = new Set(), externalVideos = ref(overrides.externalVideos ?? {});
  const state = { ownerId, projectId, document, ready, maxDurationSeconds, storage, calls, plans, confirmed, externalVideos };
  const quoteFixture = (id, stage) => ({ planVersionId: id, stage, blockers: [], shortfallMicro: "0", totalMicro: "200",
    lines: [{ kind: plans.get(id).plan.outputKind, modelId: stage === "IMAGES" ? 10 : 12 }],
    units: [{ stepType: plans.get(id).plan.outputKind, shotId: plans.get(id).shots[0].id }] });
  state.quoteFixture = quoteFixture;
  const transport = {
    async prepare(id, input) { calls.prepare.push({ projectId: id, input: structuredClone(input) });
      const plan = overrides.prepare ? await overrides.prepare(id, input, state) : planFixture(200 + calls.prepare.length, input, id);
      plans.set(plan.plan.id, plan); return plan; },
    async quote(id, stage) { calls.quote.push({ id, stage }); return overrides.quote ? overrides.quote(id, stage, state) : quoteFixture(id, stage); },
    async confirm(...args) { calls.confirm.push({ args: JSON.parse(JSON.stringify(args)), journal: JSON.parse(storage.get(journalKey(ownerId.value, projectId.value)) ?? "null") });
      const result = overrides.confirm ? await overrides.confirm(args, state) : { id: 900 + args[0], status: "QUEUED", planVersionId: args[0] };
      confirmed.add(args[0]); return result; },
    async messages(id) { calls.messages.push(id); return overrides.messages ? overrides.messages(id, state) : [...confirmed].map(planId => message(plans.get(planId))); },
    async history(id, page) { calls.history.push({ id, page }); return overrides.history ? overrides.history(id, page, state)
      : { candidates: [...confirmed].map(planId => candidate(plans.get(planId))), total: confirmed.size, page, pageSize: 12 }; },
    async saveCandidate(id) { calls.saveCandidate.push(id); return overrides.saveCandidate ? overrides.saveCandidate(id, state)
      : { id: 10000 + id, workType: "IMAGE", projectId: projectId.value, status: "SAVED", movedAssetId: null, isDev: false }; },
    async move(id) { calls.move.push(id); return overrides.move ? overrides.move(id, state) : { id: 10000 + id }; },
    async asset(id) { calls.asset.push(id); return overrides.asset ? overrides.asset(id, state) : { asset: { id, assetType: "IMAGE", url: `/controlled-${id}.png` } }; },
    async tailFrame(id, input) { calls.tailFrame.push({ projectId: id, input: structuredClone(input) }); return overrides.tailFrame ? overrides.tailFrame(id, input, state)
      : { asset: { id: 9501, assetType: "IMAGE", url: "/actual-tail.png" } }; },
  };
  if(overrides.prepareBatch) transport.prepareBatch=async(id,input)=>{
    calls.prepareBatch.push({id,input:structuredClone(input)});
    const plan=await overrides.prepareBatch(id,input,state);plans.set(plan.plan.id,plan);return plan;
  };
  if(overrides.stopSubmissions) transport.stopSubmissions=async(id,taskId)=>{calls.stopSubmissions.push({id,taskId});return overrides.stopSubmissions(id,taskId,state);};
  if(overrides.resolveLinks)transport.resolveLinks=async(id,items)=>{calls.resolveLinks.push({id,items:structuredClone(items)});return overrides.resolveLinks(id,items,state);};
  if(overrides.recoverResults)transport.recoverResults=async id=>{calls.recoverResults.push(id);return overrides.recoverResults(id,state);};
  function mount() {
    const scope = effectScope();
    const generation = scope.run(() => useStudioShotGeneration({ ownerId, projectId, document, ready, maxDurationSeconds, transport,
      ...(overrides.maxImageInputImages === undefined ? {} : { maxImageInputImages: ref(overrides.maxImageInputImages) }),
      ...(overrides.videoCapabilities === undefined ? {} : { videoCapabilities: ref(overrides.videoCapabilities) }),
      pollIntervalMs: 0, maxPolls: 2, save: async () => { calls.save++; return overrides.save ? overrides.save(state) : true; },
      onError: message => calls.errors.push(message), onErrorCleared: previous => calls.clearedErrors.push(previous), onChanged: () => { calls.changed++; }, externalVideos: () => externalVideos.value }));
    context.after(() => scope.stop()); return { generation, scope };
  }
  const mounted = mount(); await flush(); return { ...state, ...mounted, mount };
}

test("显式生成首帧后，单独视频提交真实首帧和辅助参考图", async context => {
  const state = await setup(context), id = state.document.value.shots[0].id;
  const references = resolveShotAssets(state.document.value.shots[0], state.document.value.assets).map(item => item.assetId);
  assert.equal(await state.generation.start({ stage: "image", shotIds: [id], skipExisting: true }),true);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: true }), true, state.generation.error.value);
  assert.deepEqual(state.calls.prepare.map(item => item.input.kind), ["IMAGE", "VIDEO"]);
  const [image, video] = state.calls.prepare.map(item => item.input), frame = state.document.value.shots[0];
  assert.equal(image.firstFrameAssetId, null); assert.deepEqual(image.referenceAssetIds, references);
  assert.equal(frame.firstFrameAssetId, state.calls.move[0] + 10000);
  assert.equal(video.firstFrameAssetId, frame.firstFrameAssetId); assert.deepEqual(video.referenceAssetIds, references);
  assert.equal(video.referenceAssetIds.includes(frame.firstFrameAssetId), false);
  assert.deepEqual(state.calls.quote.map(item => item.stage), ["IMAGES", "DIRECT_VIDEO"]);
  assert.deepEqual(state.calls.confirm.map(item => item.args[3]), ["IMAGES", "DIRECT_VIDEO"]);
  assert.deepEqual(state.calls.confirm[1].args[5], { videoModelId: 12 });
  assert.equal(state.calls.saveCandidate.length, 1); assert.equal(state.calls.move.length, 1);
  assert.match(frame.firstFrameSignature, /^[0-9a-f]{64}$/);
  assert.equal(frame.firstFrameUrl, `/controlled-${frame.firstFrameAssetId}.png`);
  assert.equal(state.calls.confirm.every(item => item.journal.runs.some(run => run.submission?.key === item.args[1])), true);
  await waitFor(() => !!state.generation.generatedVideos.value[id]);
  assert.equal(state.generation.generatedVideos.value[id].kind, "VIDEO");
  assert.deepEqual(JSON.parse(state.storage.get(journalKey())).runs.map(run => run.phase), ["DONE", "DONE"]);
  assert.equal(JSON.parse(state.storage.get(journalKey())).queue, null);
});

test("独立静态首帧完整传入图片方案，first模式视频保留动作且引用该受控首帧",async context=>{
  const document=documentFixture(),exact="  第0秒静态：林夏在画面左侧，咖啡店木桌位于右侧，窗外侧逆光，低饱和暖色，平视中景。\n"+"背景材质与空间细节。".repeat(80);
  document.shots[0].firstFramePrompt=exact;document.shots[0].visual="林夏缓慢转身走向窗边，镜头沿轨道平稳推进。";
  document.settings.video={...videoSettings(document.settings.video),referenceMode:"first",carryTail:false};
  const state=await setup(context,{document}),id=document.shots[0].id;
  assert.equal(await state.generation.start({stage:"image",shotIds:[id],skipExisting:true}),true,state.generation.error.value);
  assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:true}),true,state.generation.error.value);
  const [image,video]=state.calls.prepare.map(row=>row.input);
  assert.equal(image.prompt,exact);assert.match(video.prompt,/缓慢转身走向窗边/);
  assert.equal(video.firstFrameAssetId,state.document.value.shots[0].firstFrameAssetId);
  assert.notEqual(video.prompt,image.prompt);assert.equal(state.calls.confirm.length,2);
});

test("AI逐镜计划为独立镜固定静态首帧，为连续镜提交实际尾帧", async context => {
  const document = documentFixture();
  const [first, second] = document.shots;
  const handoff = "林夏已站到桌边，双手落在身侧";
  const fixed = { cameraPosition: "门侧平视", shotSize: "中景" };
  document.shots = [
    { ...first, ...fixed, endState: handoff, firstFramePrompt: "林夏站在咖啡店门口的静态开场。",
      videoPrompt: "林夏走到桌边，镜头停在她站定的位置。", firstFrameDecision: { mode: "GENERATE", reason: "需固定门口的初始站位" } },
    { ...first, ...fixed, id: "next-at-table", order: 2, startState: handoff, transition: "continue",
      videoPrompt: "林夏从站定姿态接着抬起右手。", firstFrameDecision: { mode: "PREVIOUS_TAIL", reason: "同机位承接她站定的状态" } },
    { ...second, order: 3, videoPrompt: "车站固定镜，林夏留在原地。", firstFrameDecision: { mode: "DIRECT", reason: "独立构图" } },
  ];
  document.shots = bindStudioVideoPrompts(document, document.shots);
  const state = await setup(context, { document, maxImageInputImages: 4,
    videoCapabilities: { firstFrame: true, maxReferenceImages: 7, referenceImagesWithFirstFrame: true },
    prepareBatch: async () => { throw Error("有依赖时不预先批量提交"); } });
  const ids = document.shots.map(shot => shot.id);
  assert.equal(await state.generation.bindFirstFrame(ids[1],{id:9499,assetType:"IMAGE",url:"/old-independent-opening.png"}),true);
  assert.equal(await state.generation.start({ stage: "video", shotIds: ids.slice(1), skipExisting: true }), true, state.generation.error.value);
  const [image, anchored, continued, cutFrame, direct] = state.calls.prepare.map(row => row.input);
  assert.deepEqual(state.calls.prepare.map(row => row.input.kind), ["IMAGE", "VIDEO", "VIDEO", "IMAGE", "VIDEO"]);
  assert.match(image.prompt, /静态开场/);
  assert.equal(anchored.firstFrameAssetId, state.document.value.shots[0].firstFrameAssetId);
  assert.ok(anchored.firstFrameAssetId > 0);
  assert.equal(state.calls.tailFrame[0].input.candidateId, candidate(state.plans.get(202)).candidateId);
  assert.equal(continued.firstFrameAssetId, 9501);
  assert.equal(cutFrame.kind, "IMAGE");
  assert.equal(direct.firstFrameAssetId, state.document.value.shots[2].firstFrameAssetId);
  assert.ok(direct.firstFrameAssetId > 0);
  assert.equal(state.calls.prepareBatch.length, 0);
});

test("首帧参考限额保留人物和场景，并优先选本镜开场新出现的折叠伞",async context=>{
  const document=documentFixture(),[first,second]=document.shots;
  const main=document.assets.find(asset=>asset.name==="林夏"),scene=document.assets.find(asset=>asset.name===second.sceneName);
  const companion={id:"companion",name:"江舟",kind:"character",assetId:401,description:"深色外套"};
  const card={id:"shared-card",name:"手写卡",kind:"prop",assetId:402,description:"暖白色卡片"};
  const umbrella={id:"opening-umbrella",name:"林夏的折叠伞",kind:"prop",assetId:403,description:"雾蓝折叠伞"};
  document.assets.push(companion,card,umbrella);
  first.characters=["林夏","江舟"];
  first.linkedAssetIds=[card.id];
  first.endState="林夏和江舟并肩站着，林夏胸前拿着手写卡。";
  second.characters=["林夏","江舟"];
  second.linkedAssetIds=[card.id,umbrella.id];
  second.startState="林夏手中的折叠伞仍收拢，手写卡护在胸前。";
  second.firstFramePrompt="林夏握着收拢的折叠伞，手写卡贴在胸前，江舟站在她身侧。";
  second.videoPrompt="林夏打开折叠伞，江舟留在她身侧。";
  second.firstFrameDecision={mode:"GENERATE",reason:"需建立开伞前的持物状态"};
  document.shots=bindStudioVideoPrompts(document,document.shots);
  const state=await setup(context,{document,maxImageInputImages:4,externalVideos:{[first.id]:previousCandidate()}});
  assert.equal(await state.generation.start({stage:"video",shotIds:[second.id],skipExisting:true}),true,state.generation.error.value);
  const [image,video]=state.calls.prepare.map(row=>row.input);
  assert.deepEqual(image.referenceAssetIds,[main.assetId,companion.assetId,scene.assetId,umbrella.assetId]);
  assert.match(image.prompt,/图4=林夏的折叠伞/);
  assert.ok(video.referenceAssetIds.includes(card.assetId),"首帧限制不改变视频参考列表");
});

test("同场景原文确认造型在镜内变化时，首帧取上一镜造型，视频仍保留本镜的新造型",async context=>{
  const document=documentFixture(),[first,second]=document.shots;
  const masked=document.assets.find(asset=>asset.name==="林夏"),action="林夏摘下帽子，又慢慢摘下口罩。";
  const uncovered={id:"uncovered",name:"林夏-摘帽摘口罩",kind:"character",identityId:masked.id,assetId:405,
    description:"摘下帽子和口罩",lookStage:"摘帽后",lookEvidence:action};
  document.assets.push(uncovered);
  second.sceneName=first.sceneName;
  second.startState="林夏仍戴着帽子和口罩。";
  second.firstFramePrompt="林夏仍戴帽和口罩，站在入口。";
  second.videoPrompt="林夏摘下帽子和口罩，露出她的脸。";
  second.timeline[0]={...second.timeline[0],action,actionContinuation:false};
  second.characterLooks={"林夏":uncovered.name};
  second.linkedAssetIds=[uncovered.id];
  second.firstFrameDecision={mode:"GENERATE",reason:"需在新机位建立摘帽前的开场"};
  document.shots=bindStudioVideoPrompts(document,document.shots);
  const state=await setup(context,{document,maxImageInputImages:4,externalVideos:{[first.id]:previousCandidate()}});
  assert.equal(await state.generation.start({stage:"video",shotIds:[second.id],skipExisting:true}),true,state.generation.error.value);
  const [image,video]=state.calls.prepare.map(row=>row.input);
  assert.ok(image.referenceAssetIds.includes(masked.assetId));
  assert.ok(!image.referenceAssetIds.includes(uncovered.assetId));
  assert.ok(video.referenceAssetIds.includes(uncovered.assetId));
  assert.ok(!video.referenceAssetIds.includes(masked.assetId));
  assert.equal(await state.generation.verifyFirstFrames(),true);
  state.document.value.assets.find(asset=>asset.id===masked.id).assetId=506;
  await assert.rejects(()=>state.generation.verifyFirstFrames(),/首帧与当前内容不同/);
});

test("需要首帧但视频模型不接收首帧时，在图片报价前停止", async context => {
  const document = documentFixture();
  document.shots[0].videoPrompt = "林夏走到咖啡店门口。";
  document.shots[0].firstFrameDecision = { mode: "GENERATE", reason: "固定人物开场站位" };
  document.shots = bindStudioVideoPrompts(document, document.shots);
  const state = await setup(context, { document, videoCapabilities: { firstFrame: false } });
  assert.equal(await state.generation.start({ stage: "video", shotIds: [document.shots[0].id], skipExisting: true }), false);
  assert.match(state.generation.error.value, /需要首帧/);
  assert.deepEqual(state.calls.prepare, []);
  assert.deepEqual(state.calls.quote, []);
});

for (const source of ["generated", "manual"]) {
  test(`独立后镜的${source}首帧无需等待前镜`, async context => {
    const document = documentFixture();
    const [, second] = document.shots;
    second.videoPrompt = "林夏从车站入口继续向前。";
    second.firstFrameDecision = { mode: "GENERATE", reason: "固定车站开场构图" };
    document.shots = bindStudioVideoPrompts(document, document.shots);
    const state = await setup(context, { document });
    if (source === "manual") {
      assert.equal(await state.generation.bindFirstFrame(second.id, { id: 9501, assetType: "IMAGE", url: "/manual.png" }), true);
    }
    assert.equal(await state.generation.start({ stage: "video", shotIds: [second.id], skipExisting: true }),true,state.generation.error.value);
    assert.deepEqual(state.calls.prepare.map(call=>call.input.kind),source==="manual"?["VIDEO"]:["IMAGE","VIDEO"]);
    const video = state.calls.prepare.at(-1).input;
    assert.equal(video.firstFrameAssetId, state.document.value.shots[1].firstFrameAssetId);
    assert.ok(video.firstFrameAssetId > 0);
    assert.equal(state.generation.generatedVideos.value[document.shots[0].id],undefined);
  });
}

test("确认响应未知后重启恢复原请求，方案、模型、费用和幂等标识不变", async context => {
  const state = await setup(context, { confirm: async (args, state) => {
    if (state.calls.confirm.length === 1) throw new TypeError("Failed to fetch");
    return { id: 901, planVersionId: args[0], status: "QUEUED" };
  } });
  const id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "image", shotIds: [id], skipExisting: true }), false);
  const original = structuredClone(state.calls.confirm[0].args), journal = JSON.parse(state.storage.get(journalKey()));
  assert.equal(journal.runs[0].submission.key, original[1]); assert.equal(state.calls.prepare.length, 1);
  state.scope.stop(); const resumed = state.mount(); await flush();
  assert.equal(await resumed.generation.resume(), true);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 1);
  assert.equal(state.calls.confirm.length, 2); assert.deepEqual(state.calls.confirm[1].args, original);
  assert.equal(JSON.parse(state.storage.get(journalKey())).runs[0].submission, undefined);
});

test("修好未提交的首帧前置条件后直接点生成视频，会替换旧排队而不要求手动清除", async context => {
  const document = documentFixture(); document.settings.video = { referenceMode: "first" };
  document.shots[0].firstFrameAssetId = 9999;
  const state = await setup(context, { document }), id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
  assert.match(state.generation.error.value, /首帧/); assert.equal(state.calls.prepare.length, 0);
  assert.equal(await state.generation.bindFirstFrame(id,{id:9901,assetType:"IMAGE",url:"/valid-frame.png"}),true);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), true, state.generation.error.value);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1);
  assert.equal(state.calls.prepare[0].input.kind, "VIDEO"); assert.equal(JSON.parse(state.storage.get(journalKey())).queue, null);
});

test("报价暂时失败后再次点生成视频复用未提交方案，不另建请求", async context => {
  const state = await setup(context, {seedFrames:true, quote: (id, stage, state) => {
    if (state.calls.quote.length === 1) throw Error("读取费用失败");
    return state.quoteFixture(id, stage);
  } }), id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
  assert.equal(state.calls.confirm.length, 0);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), true, state.generation.error.value);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 2); assert.equal(state.calls.confirm.length, 1);
});

test("确认响应未知后直接再点生成视频只恢复原冻结收据，不换方案或收费标识", async context => {
  const state = await setup(context, {seedFrames:true, confirm: async (args, state) => {
    if (state.calls.confirm.length === 1) throw new TypeError("Failed to fetch");
    return { id: 901, planVersionId: args[0], status: "QUEUED" };
  } }), id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
  const original = structuredClone(state.calls.confirm[0].args);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), true, state.generation.error.value);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 1);
  assert.deepEqual(state.calls.confirm.map(call => call.args), [original, original]);
});

test("未提交的旧镜头已变化后直接生成当前内容，保留旧方案记录且不提交过期提示词", async context => {
  const gate = deferred(), state = await setup(context, {seedFrames:true, quote: (id, stage, state) => state.calls.quote.length === 1 ? gate.promise : state.quoteFixture(id, stage) });
  const id = state.document.value.shots[0].id, first = state.generation.start({ stage: "video", shotIds: [id], skipExisting: false });
  await waitFor(() => state.calls.quote.length === 1);
  state.document.value.shots[0].visual = "咖啡杯滑落，林夏接住杯子";
  assert.equal(await state.generation.bindFirstFrame(id,{id:9902,assetType:"IMAGE",url:"/edited-frame.png"}),true);
  gate.resolve(state.quoteFixture(201, "DIRECT_VIDEO")); assert.equal(await first, false);
  assert.equal(state.calls.confirm.length, 0);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), true, state.generation.error.value);
  assert.equal(state.calls.prepare.length, 2); assert.equal(state.calls.confirm.length, 1);
  assert.match(state.calls.prepare[1].input.prompt, /咖啡杯滑落/); assert.equal(state.calls.confirm[0].args[0], 202);
  assert.deepEqual(JSON.parse(state.storage.get(journalKey())).runs.map(run => run.planId), [201, 202]);
});

test("原任务仍在运行或状态未知时新输入不能通过自动恢复另建付费任务", async context => {
  for (const taskStatus of ["RUNNING", "UNKNOWN"]) {
    const state = await setup(context, {seedFrames:true, messages: (_, state) => [...state.confirmed].map(id => message(state.plans.get(id), taskStatus)),
      history: () => ({ candidates: [], total: 0, page: 1, pageSize: 12 }) });
    const id = state.document.value.shots[0].id;
    assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
    state.document.value.shots[0].visual = "另一个新画面";
    const old = structuredClone(JSON.parse(state.storage.get(journalKey())));
    assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
    assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1);
    assert.deepEqual(JSON.parse(state.storage.get(journalKey())).queue, old.queue);
    assert.match(state.generation.error.value, /执行|核实/);
  }
});

test("旧提交仍无任务回执且内容已改变时保留原冻结收据，不能当未提交队列丢弃", async context => {
  const state = await setup(context, {seedFrames:true, confirm: () => { throw new TypeError("Failed to fetch"); } });
  const id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
  const original = structuredClone(JSON.parse(state.storage.get(journalKey())));
  state.document.value.shots[0].visual = "用户更换了新的动作";
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1);
  assert.deepEqual(JSON.parse(state.storage.get(journalKey())), original); assert.match(state.generation.error.value, /原生成请求仍待核实/);
});

test("直接生成核实旧队列期间双击或手动继续只保留一个流程，停止可撤销本次继续", async context => {
  for (const stop of [false, true]) {
    const gate = deferred(); let reconciling = false;
    const state = await setup(context, {seedFrames:true, messages: (_, state) => reconciling ? gate.promise : [...state.confirmed].map(id => message(state.plans.get(id))),
      quote: (id, stage, state) => { if (state.calls.quote.length === 1) throw Error("费用暂时不可读"); return state.quoteFixture(id, stage); } });
    const id = state.document.value.shots[0].id;
    assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
    reconciling = true; const before = state.calls.messages.length;
    const request = state.generation.start({ stage: "video", shotIds: [id], skipExisting: false });
    await waitFor(() => state.calls.messages.length > before);
    assert.equal(await state.generation.resume(), false); assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
    if (stop) await state.generation.stop();
    reconciling = false; gate.resolve([]);
    assert.equal(await request, !stop, state.generation.error.value);
    assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, stop ? 0 : 1);
    assert.equal(JSON.parse(state.storage.get(journalKey())).queue, null);
  }
});

test("自动核实旧队列期间切换账号，迟到失败不污染新账号或清除原队列", async context => {
  const gate = deferred(); let reconciling = false;
  const state = await setup(context, {seedFrames:true, messages: () => reconciling ? gate.promise : [],
    quote: () => { throw Error("费用暂时不可读"); } });
  const id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), false);
  const original = structuredClone(JSON.parse(state.storage.get(journalKey()))), errors = state.calls.errors.length, before = state.calls.messages.length;
  reconciling = true; const request = state.generation.start({ stage: "video", shotIds: [id], skipExisting: false });
  await waitFor(() => state.calls.messages.length > before);
  state.ownerId.value = 2; state.projectId.value = 9; state.storage.set("vimix.token", "other-account"); state.document.value = documentFixture();
  gate.reject(Error("旧账户读取失败")); assert.equal(await request, false);
  assert.equal(state.generation.error.value, ""); assert.equal(state.calls.errors.length, errors);
  assert.equal(state.calls.confirm.length, 0); assert.equal(state.storage.has(journalKey(2, 9)), false);
  assert.deepEqual(JSON.parse(state.storage.get(journalKey())), original);
});

test("未知确认的原任务已完成时，改镜头或首帧后继续原队列也不能新建方案或换标识收费", async context => {
  for (const stage of ["image", "video"]) {
    const state = await setup(context, { confirm: async (args, state) => {
      // Upstream accepted the request, but its successful response did not reach the client.
      state.confirmed.add(args[0]); throw new TypeError("Failed to fetch");
    } });
    const id = state.document.value.shots[0].id;
    if (stage === "video") assert.equal(await state.generation.bindFirstFrame(id, { id: 9001, assetType: "IMAGE", url: "/old-frame.png" }), true);
    assert.equal(await state.generation.start({ stage, shotIds: [id], skipExisting: true }), false);
    const original = structuredClone(state.calls.confirm[0].args);
    const originalQueue = structuredClone(JSON.parse(state.storage.get(journalKey())).queue);
    assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1);
    if (stage === "image") state.document.value.shots[0].visual = "用户修改了镜头内容";
    else assert.equal(await state.generation.bindFirstFrame(id, { id: 9002, assetType: "IMAGE", url: "/new-frame.png" }), true);
    await flush();
    assert.equal(await state.generation.resume(), false);
    assert.equal(state.calls.prepare.length, 1, "继续原队列不得创建当前新输入的付费方案");
    assert.equal(state.calls.quote.length, 1); assert.equal(state.calls.confirm.length, 1);
    const saved = JSON.parse(state.storage.get(journalKey()));
    assert.equal(saved.runs.length, 1); assert.equal(saved.runs[0].planId, original[0]);
    if (saved.runs[0].submission) assert.equal(saved.runs[0].submission.key, original[1]);
    else assert.ok(["SUBMITTED", "DONE"].includes(saved.runs[0].phase), "只有已观察原任务受理/完成后才能清除未知提交记录");
    assert.deepEqual(saved.queue.signatures, originalQueue.signatures); assert.deepEqual(saved.queue.firstFrames, originalQueue.firstFrames);
    assert.equal(saved.queue.index, 0, "原请求需核实，不能跳过并推进为新请求");
  }
});

test("本机存储失败在排队或冻结提交时阻止收费", async context => {
  const state = await setup(context, { storageWrite: key => { if (key.startsWith("vimix.studio.shot-runs")) throw Error("quota"); } });
  assert.equal(await state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true }), false);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.match(state.generation.error.value, /本机存储/);
});

test("方案已准备但提交记录不能持久化时也不能确认收费", async context => {
  const state = await setup(context, { storageWrite: (key, value) => {
    if (key.startsWith("vimix.studio.shot-runs") && JSON.parse(value).runs.some(run => run.submission)) throw Error("quota");
  } });
  assert.equal(await state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true }), false);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 1); assert.equal(state.calls.confirm.length, 0);
  assert.match(state.generation.error.value, /本机存储/);
});

test("镜头在报价等待期间改变会阻止原快照确认", async context => {
  const gate = deferred(), state = await setup(context, { quote: () => gate.promise });
  const request = state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true });
  await waitFor(() => state.calls.quote.length === 1);
  state.document.value.shots[0].visual = "用户在等待期间改了动作";
  gate.resolve(state.quoteFixture(201, "IMAGES")); assert.equal(await request, false);
  assert.equal(state.calls.confirm.length, 0); assert.match(state.generation.error.value, /分镜.*已变化/);
  assert.equal(state.document.value.shots[0].firstFrameAssetId, undefined);
});

test("生成期间编辑镜头后旧首帧可保留为作品，但不能绑定新镜头或继续生成视频", async context => {
  const gate = deferred(), state = await setup(context, { saveCandidate: () => gate.promise });
  const request = state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true });
  await waitFor(() => state.calls.saveCandidate.length === 1);
  state.document.value.shots[0].visual = "重新编排后的新画面";
  gate.resolve({ id: 4001, workType: "IMAGE", projectId: 8, status: "SAVED", isDev: false });
  assert.equal(await request, false); assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1);
  assert.equal(state.document.value.shots[0].firstFrameAssetId, undefined);
  assert.equal(Object.keys(state.generation.generatedImages.value).length, 0);
  assert.match(state.generation.error.value, /镜头已变化/);
});

test("账号项目切换后的迟到方案不能报价、提交或写入新项目首帧", async context => {
  const gate = deferred(), state = await setup(context, { prepare: () => gate.promise });
  const request = state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true });
  await waitFor(() => state.calls.prepare.length === 1);
  const input = state.calls.prepare[0].input;
  state.ownerId.value = 2; state.projectId.value = 9; state.storage.set("vimix.token", "second-account"); state.document.value = documentFixture();
  gate.resolve(planFixture(201, input, 8)); assert.equal(await request, false); await flush();
  assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0); assert.equal(state.calls.saveCandidate.length, 0);
  assert.equal(state.document.value.shots.some(shot => shot.firstFrameAssetId), false);
  assert.equal(Object.keys(state.generation.generatedImages.value).length, 0); assert.equal(state.generation.pending.value, false);
  assert.equal(state.storage.has(journalKey(2, 9)), false);
  assert.ok(state.storage.has(journalKey(1, 8)), "原项目记录应保留供原请求恢复");
});

test("确认等待时切换账号不会把旧成功结果带到新账号", async context => {
  const gate = deferred(), state = await setup(context, { confirm: () => gate.promise });
  const request = state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true });
  await waitFor(() => state.calls.confirm.length === 1);
  state.ownerId.value = 2; state.projectId.value = 9; state.storage.set("vimix.token", "second-account");
  state.document.value = documentFixture(); gate.resolve({ id: 901, status: "QUEUED", planVersionId: 201 });
  assert.equal(await request, false); await flush();
  assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.move.length, 0);
  assert.equal(state.document.value.shots.some(shot => shot.firstFrameAssetId), false);
  assert.equal(Object.keys(state.generation.generatedImages.value).length, 0);
});

test("切换账号后旧确认失败也不能写新项目日志或污染新账号状态", async context => {
  const gate = deferred(), state = await setup(context, { confirm: () => gate.promise });
  const request = state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true });
  await waitFor(() => state.calls.confirm.length === 1);
  const original = structuredClone(JSON.parse(state.storage.get(journalKey())));
  state.ownerId.value = 2; state.projectId.value = 9; state.storage.set("vimix.token", "second-account");
  state.document.value = documentFixture(); gate.reject(new TypeError("Failed to fetch"));
  assert.equal(await request, false); await flush();
  assert.equal(state.storage.has(journalKey(2, 9)), false, "旧请求catch不得为新账号创建或覆盖生成日志");
  assert.deepEqual(JSON.parse(state.storage.get(journalKey())), original);
  assert.equal(state.generation.error.value, ""); assert.deepEqual(state.calls.errors, []);
  assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.move.length, 0);
});

test("停止后续队列保留当前已提交任务，完成后不再提交下一镜，允许继续原队列", async context => {
  const gate = deferred(), state = await setup(context, { confirm: async (args, state) => state.calls.confirm.length === 1 ? gate.promise : { id: 902, planVersionId: args[0], status: "QUEUED" } });
  const ids = state.document.value.shots.map(shot => shot.id), request = state.generation.start({ stage: "image", shotIds: ids, skipExisting: true });
  await waitFor(() => state.calls.confirm.length === 1); state.generation.stop();
  gate.resolve({ id: 901, status: "QUEUED", planVersionId: 201 }); assert.equal(await request, false);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1); assert.equal(state.calls.saveCandidate.length, 1);
  const journal = JSON.parse(state.storage.get(journalKey())); assert.equal(journal.queue.index, 1); assert.equal(journal.runs[0].phase, "DONE");
  assert.match(state.generation.status.value, /已停止后续队列/);
  assert.equal(await state.generation.resume(), true); assert.equal(state.calls.prepare.length, 2); assert.equal(state.calls.confirm.length, 2);
});

test("已有且匹配当前镜头的受控首帧会跳过图片生成，视频仍独立提交辅助图", async context => {
  const state = await setup(context), shot = state.document.value.shots[0], id = shot.id;
  assert.equal(await state.generation.bindFirstFrame(id, { id: 9001, assetType: "IMAGE", url: "/user-uploaded.png" }), true);
  assert.equal(await state.generation.start({ stage: "image", shotIds: [id], skipExisting: true }), true);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: true }), true, state.generation.error.value);
  assert.deepEqual(state.calls.prepare.map(item => item.input.kind), ["VIDEO"]);
  assert.equal(state.calls.prepare[0].input.firstFrameAssetId, 9001); assert.equal(state.calls.prepare[0].input.referenceAssetIds.includes(9001), false);
  assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.move.length, 0);
});

test("只改标题或展示元数据同步保留本镜视频预览，真实语义变化才立即隐藏", async context => {
  const state = await setup(context), id = state.document.value.shots[0].id;
  assert.equal(await state.generation.bindFirstFrame(id, { id: 9001, assetType: "IMAGE", url: "/fixed-frame.png" }), true);
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: true }), true);
  await waitFor(() => !!state.generation.generatedVideos.value[id]);
  const candidateId = state.generation.generatedVideos.value[id].candidateId;
  state.document.value.shots[0].title = "修改显示标题";
  assert.equal(state.generation.generatedVideos.value[id]?.candidateId, candidateId, "标题不能瞬间清空预览、重建播放器");
  state.document.value.calibrationRecords = [];
  assert.equal(state.generation.generatedVideos.value[id]?.candidateId, candidateId, "校准记录不是媒体输入");
  state.document.value.shots[0].videoUrl = "/derived-display.mp4";
  assert.equal(state.generation.generatedVideos.value[id]?.candidateId, candidateId, "派生预览URL不是媒体输入");
  state.document.value.shots[0].visual = "改变真实画面";
  assert.equal(state.generation.generatedVideos.value[id], undefined);
  await flush(); assert.equal(state.generation.generatedVideos.value[id], undefined);
});

function continuationDocument() {
  const document = emptyStudio();
  document.script = "【场景：咖啡店】\n林夏：你终于来了，我一直在这里等你。\n林夏：请坐下喝杯咖啡，然后再慢慢讲。";
  const parsed = parseScreenplay(document.script);
  document.beats = parsed.beats; document.assets = parsed.assets;
  document.analysedScript = document.script; document.storyboardSourceScript = document.script;
  document.shots = buildStoryboards(parsed.beats, { targetDurationSeconds: 5, maxSegments: 1 });
  assert.ok(document.shots.length >= 2);
  const [first,second]=document.shots, camera={cameraPosition:"门边平视",shotSize:"中景"};
  Object.assign(first,camera,{endState:"林夏站在桌边"});
  Object.assign(second,camera,{startState:first.endState,transition:"continue"});
  document.settings.video={carryTail:true};
  return document;
}
function previousCandidate() {
  return candidate(planFixture(150, { kind: "VIDEO", aspectRatio: "9:16", referenceAssetIds: [], prompt: "原前镜视频", durationSeconds: 5 }, 8));
}

test("承接模式从上一镜真实VIDEO免费提末帧并直接生视频，不额外生成AI图片", async context => {
  const document = continuationDocument(), previous = previousCandidate(), id = document.shots[1].id;
  const state = await setup(context, { document, externalVideos: { [document.shots[0].id]: previous } });
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: true }), true, state.generation.error.value);
  assert.deepEqual(state.calls.tailFrame, [{ projectId: 8, input: { candidateId: previous.candidateId, aspectRatio: "9:16" } }]);
  assert.deepEqual(state.calls.prepare.map(item => item.input.kind), ["VIDEO"]);
  assert.equal(state.calls.prepare[0].input.firstFrameAssetId, 9501);
  assert.deepEqual(state.calls.quote.map(item => item.stage), ["DIRECT_VIDEO"]);
  assert.deepEqual(state.calls.confirm.map(item => item.args[3]), ["DIRECT_VIDEO"]);
  assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.move.length, 0);
  const current = state.document.value.shots[1];
  assert.equal(current.transition, "continue"); assert.equal(current.firstFrameSource, "PREVIOUS_TAIL");
  assert.equal(current.firstFrameSourceCandidateId, previous.candidateId); assert.equal(current.firstFrameAssetId, 9501);
});

test("已有尾帧绑定会按实际可见末尾复核，替换旧首帧时清除旧视频绑定", async context => {
  const document = continuationDocument(), previous = previousCandidate(), id = document.shots[1].id;
  const state = await setup(context, { document, externalVideos: { [document.shots[0].id]: previous } });
  assert.equal(await state.generation.bindFirstFrame(id, { id: 9500, assetType: "IMAGE", url: "/older-tail.png" },
    undefined, { source: "PREVIOUS_TAIL", candidateId: previous.candidateId }), true);
  state.document.value.shots[1].videoAssetId = 9400;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), true, state.generation.error.value);
  assert.equal(state.calls.tailFrame.length, 1);
  assert.equal(state.calls.prepare[0].input.firstFrameAssetId, 9501);
  assert.equal(state.document.value.shots[1].videoAssetId, undefined);
});

test("免费尾帧提取响应断开时重试同一视频，来源失效时保留原队列且不购买图片",async context=>{
  for(const temporary of [true,false]){
    const document=continuationDocument(),previous=previousCandidate(),id=document.shots[1].id;
    const state=await setup(context,{
      document,externalVideos:{[document.shots[0].id]:previous},
      tailFrame:(_id,_input,state)=>{
        if(state.calls.tailFrame.length===1)throw temporary
          ? new ApiError("NETWORK","本机连接暂时中断",0,null,"")
          : new ApiError("CANDIDATE_EXPIRED","前镜视频已过期",404,null,"");
        return {asset:{id:9501,assetType:"IMAGE",url:"/actual-tail.png"}};
      },
    });
    assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:true}),temporary,state.generation.error.value);
    assert.equal(state.calls.tailFrame.length,temporary?2:1);
    if(temporary){
      assert.deepEqual(state.calls.tailFrame[1],state.calls.tailFrame[0]);
      assert.deepEqual(state.calls.prepare.map(item=>item.input.kind),["VIDEO"]);
      assert.equal(state.calls.prepare[0].input.firstFrameAssetId,9501);
      assert.deepEqual(state.calls.confirm.map(item=>item.args[3]),["DIRECT_VIDEO"]);
    }else{
      assert.match(state.generation.error.value,/实际末帧未能提取.*前镜视频已过期/);
      assert.deepEqual(state.generation.queuedShotIds.value,[id]);
      assert.deepEqual(state.calls.prepare,[]);
      assert.deepEqual(state.calls.confirm,[]);
    }
  }
});

test("原始分镜投影的rebuild展示字段不阻止原连续规则，批量下一镜使用刚交付的实际视频尾帧",async context=>{
  const document=continuationDocument(),raw=document.shots.slice(0,2).map(shot=>{
    const source=rawShot(shot.dialogue,{sceneName:"咖啡店",durationSeconds:5});source.timeline[0].endSeconds=5;
    source.structuredPrompt.scenes=["咖啡店"];return source;
  });
  document.shots=projectOriginalShots(document,raw,["original-1","original-2"]);
  document.originalStoryboard={version:1,sourceScript:document.script,sourceRevision:3,template:"标准分镜",responseText:"原模型响应",
    rawShots:structuredClone(raw),packed:{version:1,durationSeconds:15,rawShots:structuredClone(raw),shots:structuredClone(raw)},
    shotIds:document.shots.map(shot=>shot.id),editorFingerprint:originalEditorFingerprint(document.shots)};
  assert.ok(document.shots.every(shot=>shot.transition==="rebuild"));
  const state=await setup(context,{document});
  assert.equal(await state.generation.start({stage:"video",shotIds:document.shots.map(shot=>shot.id),skipExisting:false}),true,state.generation.error.value);
  assert.equal(state.calls.confirm.length,3);assert.equal(state.calls.tailFrame.length,1);
  assert.equal(state.calls.tailFrame[0].input.candidateId,candidate(state.plans.get(202)).candidateId);
  assert.equal(state.calls.prepare[2].input.firstFrameAssetId,9501);
  assert.equal(state.document.value.shots[1].firstFrameSourceCandidateId,state.calls.tailFrame[0].input.candidateId);
  assert.deepEqual(state.calls.prepare.map(call=>call.input.kind),["IMAGE","VIDEO","VIDEO"]);
});

test("前镜结果不可用或在提帧/报价期间改变时，不能提交后镜视频或偷偷重建AI首帧", async context => {
  const missingDocument = continuationDocument(), missing = await setup(context, { document: missingDocument,
    seedFrames: (_shot,index)=>index===0, messages:(_,state)=>[...state.confirmed].map(id=>message(state.plans.get(id),"FAILED")),
    history:()=>({candidates:[],total:0,page:1,pageSize:12}) });
  assert.equal(await missing.generation.start({ stage: "video", shotIds: [missingDocument.shots[1].id], skipExisting: true }), false);
  assert.equal(missing.calls.tailFrame.length, 0); assert.equal(missing.calls.prepare.length, 1); assert.equal(missing.calls.confirm.length, 1);
  for (const boundary of ["tail", "quote"]) {
    const document = continuationDocument(), previous = previousCandidate(), gate = deferred();
    const state = await setup(context, { document, externalVideos: { [document.shots[0].id]: previous },
      ...(boundary === "tail" ? { tailFrame: () => gate.promise } : { quote: () => gate.promise }) });
    const request = state.generation.start({ stage: "video", shotIds: [document.shots[1].id], skipExisting: true });
    await waitFor(() => boundary === "tail" ? state.calls.tailFrame.length === 1 : state.calls.quote.length === 1);
    state.externalVideos.value[document.shots[0].id] = { ...previous, candidateId: previous.candidateId + 1 };
    gate.resolve(boundary === "tail" ? { asset: { id: 9501, assetType: "IMAGE", url: "/old-tail.png" } } : state.quoteFixture(201, "DIRECT_VIDEO"));
    assert.equal(await request, false);
    assert.equal(state.calls.confirm.length, 0); assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.move.length, 0);
    assert.equal(state.calls.prepare.filter(item => item.input.kind === "IMAGE").length, 0);
    assert.match(state.generation.error.value, /前镜.*变化|上一镜/);
  }
});

test("首帧模式自动为缺图镜头生成并固定真实首帧", async context => {
  const document = documentFixture();
  document.settings.video = { referenceMode: "first" };
  const state = await setup(context, { document }), id = state.document.value.shots[0].id;
  assert.equal(await state.generation.start({ stage: "video", shotIds: [id], skipExisting: false }), true,state.generation.error.value);
  assert.deepEqual(state.calls.prepare.map(call=>call.input.kind),["IMAGE","VIDEO"]);
  assert.equal(state.calls.prepare[1].input.firstFrameAssetId,state.document.value.shots[0].firstFrameAssetId);
  assert.deepEqual(state.calls.prepare[1].input.referenceAssetIds,[]);
});

test("项目尚未就绪时迟到准备响应失效，不能在读取或冲突处理中继续收费", async context => {
  const gate = deferred(), state = await setup(context, { prepare: () => gate.promise });
  const request = state.generation.start({ stage: "image", shotIds: [state.document.value.shots[0].id], skipExisting: true });
  await waitFor(() => state.calls.prepare.length === 1); state.ready.value = false;
  gate.resolve(planFixture(201, state.calls.prepare[0].input, 8)); assert.equal(await request, false);
  assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0); assert.equal(state.calls.saveCandidate.length, 0);
  assert.equal(state.generation.running.value, false); assert.equal(Object.keys(state.generation.generatedImages.value).length, 0);
});

test("视频报价期间更换首帧即阻止旧首帧快照确认，保留新上传的首帧", async context => {
  const gate = deferred(), state = await setup(context, { quote: () => gate.promise }), id = state.document.value.shots[0].id;
  assert.equal(await state.generation.bindFirstFrame(id, { id: 9001, assetType: "IMAGE", url: "/first.png" }), true);
  const request = state.generation.start({ stage: "video", shotIds: [id], skipExisting: true });
  await waitFor(() => state.calls.quote.length === 1);
  assert.equal(await state.generation.bindFirstFrame(id, { id: 9002, assetType: "IMAGE", url: "/replacement.png" }), true);
  gate.resolve(state.quoteFixture(201, "DIRECT_VIDEO")); assert.equal(await request, false);
  assert.equal(state.calls.confirm.length, 0); assert.equal(state.document.value.shots[0].firstFrameAssetId, 9002);
  assert.match(state.generation.error.value, /首帧已变化/);
});

test("过期、开发和其他镜头候选不能当成首帧成功或驱动视频", async context => {
  const state = await setup(context, { history: (id, page, state) => ({ candidates: [...state.confirmed].flatMap(planId => {
    const plan = state.plans.get(planId); return [candidate(plan, { expiresAt: "2000-01-01T00:00:00.000Z" }), candidate(plan, { candidateId: 80001, isDev: true }),
      candidate(plan, { candidateId: 80002, shotId: 999999 })];
  }), total: state.confirmed.size * 3, page, pageSize: 12 }) });
  assert.equal(await state.generation.start({ stage: "video", shotIds: [state.document.value.shots[0].id], skipExisting: true }), false);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1); assert.equal(state.calls.saveCandidate.length, 0);
  assert.equal(state.calls.move.length, 0); assert.equal(state.document.value.shots[0].firstFrameAssetId, undefined);
  assert.equal(Object.keys(state.generation.generatedImages.value).length, 0); assert.match(state.generation.error.value, /未返回可用结果/);
});

function batchPlan(input,projectId=8,id=700) {
  const shots=input.items.map((item,index)=>({id:id*1000+index+1,planVersionId:id,shotNo:index+1,prompt:item.prompt,durationMs:item.durationSeconds*1000}));
  return {plan:{id,projectId,outputKind:"VIDEO",aspectRatio:input.items[0].aspectRatio,status:"DRAFT"},shots,
    shotAssets:Object.fromEntries(shots.map((shot,index)=>[shot.id,input.items[index].referenceAssetIds])),
    firstFrameAssets:Object.fromEntries(shots.filter((_,index)=>input.items[index].firstFrameAssetId).map(shot=>[shot.id,input.items[shot.shotNo-1].firstFrameAssetId]))};
}
const batchQuote=(plan,stage)=>({planVersionId:plan.plan.id,stage,blockers:[],shortfallMicro:"0",totalMicro:String(plan.shots.length*200),
  lines:[{kind:"VIDEO",modelId:12,units:plan.shots.length}],units:plan.shots.map(shot=>({stepType:"VIDEO",shotId:shot.id}))});
const batchHistory=state=>{const rows=[...state.confirmed].flatMap(id=>state.plans.get(id).shots.map((shot,index)=>candidate(state.plans.get(id),{shotId:shot.id,shotNo:index+1,candidateId:id*100+index+1})));
  return {candidates:rows,total:rows.length,page:1,pageSize:12};};

test("批量部分失败后直接生成视频或重试失败镜头只提交未交付镜头，保留成功视频不重复收费", async context => {
  for (const retry of [false, true]) {
  const state = await setup(context, {seedFrames:true,
    prepareBatch: (id, input, state) => batchPlan(input, id, 699 + state.calls.prepareBatch.length),
    quote: (id, stage, state) => batchQuote(state.plans.get(id), stage),
    messages: (_, state) => [...state.confirmed].map(id => message(state.plans.get(id), id === 700 ? "PARTIAL" : "SUCCEEDED")),
    history: (_, __, state) => { const history = batchHistory(state); history.candidates = history.candidates.filter(item => item.planVersionId !== 700 || item.shotNo === 1);
      return { ...history, total: history.candidates.length }; },
  });
  const ids = state.document.value.shots.map(shot => shot.id);
  assert.equal(await state.generation.start({ stage: "video", shotIds: ids, skipExisting: false }), false);
  assert.equal(state.generation.generatedVideos.value[ids[0]]?.candidateId, 70001);
  assert.equal(state.calls.confirm.length, 1);
  assert.equal(await (retry ? state.generation.retryFailed() : state.generation.start({ stage: "video", shotIds: ids, skipExisting: false })), true, state.generation.error.value);
  assert.equal(state.calls.prepareBatch.length, 2); assert.equal(state.calls.prepareBatch[1].input.items.length, 1);
  assert.equal(state.generation.generatedVideos.value[ids[0]]?.candidateId, 70001);
  assert.equal(state.generation.generatedVideos.value[ids[1]]?.candidateId, 70101);
  assert.deepEqual(state.generation.failedShotIds.value, [], "新结果成功后，旧失败记录不应继续计入当前失败镜头");
  assert.equal(state.calls.confirm.length, 2); assert.equal(state.calls.quote.length, 2);
  const saved = JSON.parse(state.storage.get(journalKey())); assert.equal(saved.runs.length, 3); assert.equal(saved.queue, null);
  assert.equal(saved.runs[0].planId, 700); assert.equal(saved.runs[0].phase, "DONE");
  }
});

function mixedQueueFixture() {
  const document = documentFixture(), first = document.shots[0], second = document.shots[1];
  document.shots.push({...second, id:"after-blocked", order:3, title:"依赖前镜", transition:"rebuild"},
    {...first, id:"independent", order:4, title:"独立镜", transition:"rebuild"});
  const proposed = document.shots.map((shot,index) => ({
    ...shot, cameraPosition:"平视入口", shotSize:"中景", transition:index===2?"continue":"rebuild",
    startState:"林夏站在入口前", endState:"林夏站在入口前", videoPrompt:"林夏转向入口，停步看向画面左侧。",
    firstFramePrompt:"林夏位于画面左侧，站在入口前。",
    firstFrameDecision:{mode:index===2?"PREVIOUS_TAIL":index===1?"GENERATE":"DIRECT",reason:"按分镜独立判断首帧"},
  }));
  document.shots=proposed;
  document.shots=bindStudioVideoPrompts(document,document.shots);
  return document;
}

test("首帧终态失败后继续独立镜，重载保留依赖，精确重试只执行指定失败镜头",async context=>{
  const state=await setup(context,{
    document:mixedQueueFixture(), seedFrames: (_shot,index) => index === 0 || index === 3,
    messages:(_,state)=>[...state.confirmed].map(id=>{
      const plan=state.plans.get(id),row=message(plan,id===202?"FAILED":"SUCCEEDED");
      if(id===202)Object.assign(row.task,{errorCode:"MEDIA_RECONCILIATION_EXPIRED",errorMessage:"原请求未交付"});
      return row;
    }),
    history:(_,page,state)=>{
      const candidates=[...state.confirmed].filter(id=>id!==202).map(id=>candidate(state.plans.get(id)));
      return {candidates,total:candidates.length,page,pageSize:12};
    },
  });
  const ids=state.document.value.shots.map(shot=>shot.id);
  assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),false);
  assert.deepEqual(state.calls.prepare.map(row=>row.input.kind),["VIDEO","IMAGE","VIDEO"]);
  assert.equal(state.calls.confirm.length,3);
  assert.ok(state.generation.generatedVideos.value[ids[0]]);
  assert.ok(state.generation.generatedVideos.value[ids[3]]);
  assert.deepEqual(state.generation.queuedShotIds.value,[ids[1],ids[2]]);
  assert.deepEqual(state.generation.queueFailure.value,{shotId:ids[1],stage:"image",state:"FAILED",message:"原请求未交付",errorCode:"MEDIA_RECONCILIATION_EXPIRED"});
  state.scope.stop();
  const restored=state.mount().generation;
  await restored.refreshResults();
  assert.deepEqual(restored.queuedShotIds.value,[ids[1],ids[2]]);
  assert.equal(await restored.retryFailed([ids[1]],"video"),true,restored.error.value);
  assert.deepEqual(state.calls.prepare.map(row=>row.input.kind),["VIDEO","IMAGE","VIDEO","IMAGE","VIDEO"]);
  assert.deepEqual(restored.queuedShotIds.value,[ids[2]]);
  assert.equal(restored.queueFailure.value,null);
  assert.equal(await restored.resume(),true,restored.error.value);
  assert.deepEqual(state.calls.prepare.map(row=>row.input.kind),["VIDEO","IMAGE","VIDEO","IMAGE","VIDEO","VIDEO"]);
  assert.equal(restored.pending.value,false);
  assert.equal(Object.keys(restored.generatedVideos.value).length,4);
});

test("首帧仍待核实则保留原请求，禁止另起独立镜或选择性重试",async context=>{
  const state=await setup(context,{
    document:mixedQueueFixture(), seedFrames: (_shot,index) => index === 0 || index === 3,
    messages:(_,state)=>[...state.confirmed].map(id=>{
      const row=message(state.plans.get(id),id===202?"UNKNOWN":"SUCCEEDED");
      if(id===202)Object.assign(row.task,{errorCode:"RESULT_UNKNOWN",errorMessage:"正在核实原请求"});
      return row;
    }),
    history:(_,page,state)=>{
      const candidates=[...state.confirmed].filter(id=>id!==202).map(id=>candidate(state.plans.get(id)));
      return {candidates,total:candidates.length,page,pageSize:12};
    },
  });
  const ids=state.document.value.shots.map(shot=>shot.id);
  assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),false);
  assert.deepEqual(state.calls.prepare.map(row=>row.input.kind),["VIDEO","IMAGE"]);
  assert.deepEqual(state.generation.queueFailure.value,{shotId:ids[1],stage:"image",state:"VERIFYING",message:"正在核实原请求",errorCode:"RESULT_UNKNOWN"});
  assert.equal(await state.generation.retryFailed([ids[1]],"video"),false);
  assert.equal(state.calls.confirm.length,2);
  assert.deepEqual(state.generation.queuedShotIds.value,ids.slice(1));
});

test("已受理首帧未交付时找回原图片并继续视频，不创建第二个图片计划",async context=>{
  const document=mixedQueueFixture(),[previous,shot]=document.shots;
  let recovered=false;
  const state=await setup(context,{
    document,externalVideos:{[previous.id]:previousCandidate()},
    messages:(_,state)=>[...state.confirmed].map(id=>{
      const plan=state.plans.get(id),image=plan.plan.outputKind==="IMAGE";
      const row=message(plan,image?"FAILED":"SUCCEEDED");
      if(image)Object.assign(row.task,{canRecoverResult:true,steps:[{stepNo:1,stepType:"IMAGE",status:"FAILED",errorCode:"MEDIA_RECONCILIATION_EXPIRED"}]});
      return row;
    }),
    history:(_,page,state)=>{
      const candidates=[...state.confirmed].filter(id=>recovered||state.plans.get(id).plan.outputKind!=="IMAGE").map(id=>candidate(state.plans.get(id)));
      return {candidates,total:candidates.length,page,pageSize:12};
    },
    recoverResults:id=>{
      recovered=true;
      return {taskId:id,items:[{stepNo:1,status:"RECOVERED",candidateId:20101,message:"找回原首帧",retrievedAt:null,expiresAt:null}]};
    },
  });
  assert.equal(await state.generation.start({stage:"video",shotIds:[shot.id],skipExisting:true}),true,state.generation.error.value);
  assert.deepEqual(state.calls.recoverResults,[1001]);
  assert.deepEqual(state.calls.prepare.map(row=>row.input.kind),["IMAGE","VIDEO"]);
  assert.deepEqual(state.calls.saveCandidate,[20101]);
  assert.equal(state.calls.confirm.length,2);
  assert.ok(state.generation.generatedVideos.value[shot.id]);
});

test("生成已受理后读取状态短暂断开，自动重读并继续原队列，不重发确认",async context=>{
  let failedReads=0;
  const state=await setup(context,{seedFrames:true,
    messages:(_,state)=>{
      if(state.confirmed.size && failedReads<2){
        failedReads++;
        throw new ApiError("NETWORK","临时断开",0,null,"");
      }
      return [...state.confirmed].map(id=>message(state.plans.get(id)));
    },
  });
  const ids=state.document.value.shots.map(shot=>shot.id);
  assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),true,state.generation.error.value);
  assert.equal(failedReads,2);
  assert.equal(state.calls.prepare.length,2);
  assert.equal(state.calls.confirm.length,2);
  assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);
  assert.deepEqual(state.calls.errors,[]);
});

test("全能多参与历史纯文本设置均先固定真实首帧，再提交视频",async context=>{
  for(const referenceMode of ["all","text"]){
    const document=documentFixture();document.settings.video={referenceMode};
    const state=await setup(context,{document});
    assert.equal(await state.generation.start({stage:"video",shotIds:[document.shots[0].id],skipExisting:false}),true,state.generation.error.value);
    assert.deepEqual(state.calls.prepare.map(call=>call.input.kind),["IMAGE","VIDEO"]);
    assert.equal(state.calls.prepare[1].input.firstFrameAssetId,state.document.value.shots[0].firstFrameAssetId);
    assert.equal(state.calls.saveCandidate.length,1);assert.equal(state.calls.move.length,1);
    if(referenceMode==="text")assert.deepEqual(state.calls.prepare[1].input.referenceAssetIds,[]);
    else assert.ok(state.calls.prepare[1].input.referenceAssetIds.length>0);
  }
});

test("并行视频一次冻结多镜方案、一次确认，所有镜头共享同一任务且没有图片费用",async context=>{
  const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),history:(_,__,state)=>batchHistory(state)});
  assert.equal(await state.generation.start({stage:"video",shotIds:state.document.value.shots.map(shot=>shot.id),skipExisting:false}),true,state.generation.error.value);
  assert.equal(state.calls.prepareBatch.length,1);assert.equal(state.calls.prepare.length,0,JSON.stringify({prepare:state.calls.prepare,journal:JSON.parse(state.storage.get(journalKey()))}));
  assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,1);
  assert.deepEqual(state.calls.prepareBatch[0].input.items.map(item=>item.kind),["VIDEO","VIDEO"]);
  assert.equal(state.calls.saveCandidate.length,0);assert.equal(state.calls.move.length,0);
  assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);
  const saved=JSON.parse(state.storage.get(journalKey()));assert.equal(saved.queue,null);
  assert.equal(new Set(saved.runs.map(run=>run.planId)).size,1);assert.deepEqual(saved.runs.map(run=>run.phase),["DONE","DONE"]);
});

test("并行批量免费准备响应迟到且镜头已改变，禁止提交旧快照",async context=>{
  const gate=deferred(),state=await setup(context,{seedFrames:true,prepareBatch:()=>gate.promise});
  const operation=state.generation.start({stage:"video",shotIds:state.document.value.shots.map(shot=>shot.id),skipExisting:false});
  await waitFor(()=>state.calls.prepareBatch.length===1);
  state.document.value.shots[1].visual="新动作";
  gate.resolve(batchPlan(state.calls.prepareBatch[0].input));
  assert.equal(await operation,false);assert.equal(state.calls.confirm.length,0);assert.equal(state.calls.quote.length,0);
  assert.match(state.generation.error.value,/变化/);
});

test("批次第二镜在本镜刷新时完成，只消费原结果而不再创建方案或确认收费",async context=>{
  let observed=0;
  const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),
    quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
    messages:(_,state)=>{if(!state.confirmed.size)return [];observed++;return [...state.confirmed].map(id=>message(state.plans.get(id),observed===1?"RUNNING":"SUCCEEDED"));},
    history:(_,__,state)=>{const result=batchHistory(state);if(observed===1)result.candidates=result.candidates.slice(0,1);return {...result,total:result.candidates.length};}});
  assert.equal(await state.generation.start({stage:"video",shotIds:state.document.value.shots.map(shot=>shot.id),skipExisting:false}),true,state.generation.error.value);
  assert.equal(state.calls.prepareBatch.length,1);
  assert.equal(state.calls.prepare.length,0,"原batch刷新出的DONE镜头不得另建单镜付费方案");
  assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,1);
  assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);
  const journal=JSON.parse(state.storage.get(journalKey()));assert.equal(journal.queue,null);
  assert.equal(journal.runs.length,2);assert.ok(journal.runs.every(run=>run.planId===700&&run.phase==="DONE"));
});

test("新建批次未知确认重启后仅JSON对象键顺序改变，仍按原收据恢复不另建授权",async context=>{
  const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
    confirm:async(args,state)=>{if(state.calls.confirm.length===1)throw Error("响应中断");return {id:1500,status:"QUEUED",planVersionId:args[0]};},
    history:(_,__,state)=>batchHistory(state)});
  const id=state.document.value.shots[0].id;
  assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),false);
  const original=structuredClone(state.calls.confirm[0].args),journal=structuredClone(JSON.parse(state.storage.get(journalKey())));
  state.scope.stop();
  state.document.value.shots=state.document.value.shots.map(shot=>Object.fromEntries(Object.entries(shot).reverse()));
  const restarted=state.mount();await flush();
  assert.equal(await restarted.generation.resume(),true,restarted.generation.error.value);
  assert.equal(state.calls.prepareBatch.length,1);assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.quote.length,1);
  assert.deepEqual(state.calls.confirm.map(call=>call.args),[original,original]);
  const saved=JSON.parse(state.storage.get(journalKey()));assert.equal(saved.runs[0].planId,journal.runs[0].planId);assert.equal(saved.queue,null);
});

test("未标版本的v1未知批次保持原字节语义与原提交收据，不重签或另建任务",async context=>{
  const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
    confirm:async(args,state)=>{if(state.calls.confirm.length===1)throw Error("旧确认响应中断");return {id:1500,status:"QUEUED",planVersionId:args[0]};},history:(_,__,state)=>batchHistory(state)});
  const id=state.document.value.shots[0].id;
  assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),false);
  const original=structuredClone(state.calls.confirm[0].args),old=JSON.parse(state.storage.get(journalKey())),base=await legacySignature(state.document.value,id);
  delete old.queue.semanticVersion;old.queue.signatures[id]=base;old.queue.videoInput=JSON.stringify(videoSettings(state.document.value.settings.video));
  for(const run of old.runs){delete run.semanticVersion;run.signature=`${base}:0`;run.videoInput=old.queue.videoInput;}
  delete state.document.value.shots[0].firstFrameAssetId;old.queue.firstFrames[id]=null;
  state.scope.stop();state.storage.set(journalKey(),JSON.stringify(old));const restarted=state.mount();await flush();
  assert.equal(await restarted.generation.resume(),true,restarted.generation.error.value);
  assert.deepEqual(state.calls.confirm.map(call=>call.args),[original,original]);assert.equal(state.calls.prepareBatch.length,1);assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.quote.length,1);
  const saved=JSON.parse(state.storage.get(journalKey()));assert.equal(saved.runs[0].semanticVersion,undefined);assert.equal(saved.runs[0].signature,old.runs[0].signature);
  assert.equal(saved.queue,null);
});

test("旧v1已受理请求重启只查询原任务，不再次POST或改为v2收据",async context=>{
  const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
    confirm:async(args,state)=>{state.confirmed.add(args[0]);throw Error("响应丢失但原任务已受理");},history:(_,__,state)=>batchHistory(state)});
  const id=state.document.value.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),false);
  const old=JSON.parse(state.storage.get(journalKey())),base=await legacySignature(state.document.value,id);
  delete old.queue.semanticVersion;old.queue.signatures[id]=base;old.queue.videoInput=JSON.stringify(videoSettings(state.document.value.settings.video));
  delete old.runs[0].semanticVersion;old.runs[0].signature=`${base}:0`;old.runs[0].videoInput=old.queue.videoInput;
  delete state.document.value.shots[0].firstFrameAssetId;old.queue.firstFrames[id]=null;
  state.scope.stop();state.storage.set(journalKey(),JSON.stringify(old));const restarted=state.mount();await flush();
  assert.equal(await restarted.generation.resume(),true,restarted.generation.error.value);
  assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.prepareBatch.length,1);
  const saved=JSON.parse(state.storage.get(journalKey()));assert.equal(saved.runs[0].semanticVersion,undefined);assert.equal(saved.runs[0].submission,undefined);assert.equal(saved.runs[0].signature,old.runs[0].signature);
});

test("旧v1/v2首帧与新v3首帧可供v2视频使用，canonical首帧在JSON键重排后仍有效",async context=>{
  for(const frameVersion of [1,2,3]){
    const state=await setup(context),id=state.document.value.shots[0].id;
    assert.equal(await state.generation.bindFirstFrame(id,{id:9001,assetType:"IMAGE",url:"/first.png"}),true);
    if(frameVersion===1){state.document.value.shots[0].firstFrameSignature=await legacySignature(state.document.value,id);delete state.document.value.shots[0].firstFrameSignatureVersion;}
    else {if(frameVersion===2){state.document.value.shots[0].firstFrameSignature=await legacySignature(state.document.value,id,2);state.document.value.shots[0].firstFrameSignatureVersion=2;}
      state.document.value.shots=state.document.value.shots.map(shot=>Object.fromEntries(Object.entries(shot).reverse()));}
    await flush();assert.equal(await state.generation.verifyFirstFrames(),true);
    state.document.value.settings.video={referenceMode:"first"};
    assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
    assert.equal(state.calls.prepare[0].input.firstFrameAssetId,9001);assert.equal(state.calls.confirm.length,1);
    const saved=JSON.parse(state.storage.get(journalKey()));assert.equal(saved.runs[0].semanticVersion,2);
    assert.equal(state.document.value.shots[0].firstFrameSignatureVersion,frameVersion===1?undefined:frameVersion);
    assert.doesNotThrow(()=>readStudio(JSON.parse(JSON.stringify(state.document.value))));
  }
});

test("独立AI正文新增和重写保留同一静态首帧，但正文变化仍生成新视频而不复用旧结果",async context=>{
  for(const referenceMode of ["first","all"]){
    const state=await setup(context),id=state.document.value.shots[0].id;
    state.document.value.settings.video={referenceMode};
    assert.equal(await state.generation.bindFirstFrame(id,{id:9001,assetType:"IMAGE",url:"/first.png"}),true);
    const originalFrame=state.document.value.shots[0].firstFrameSignature;
    const writeBody=body=>{state.document.value.shots=bindStudioVideoPrompts(state.document.value,state.document.value.shots.map(shot=>shot.id===id?{...shot,videoPrompt:body}:shot));};
    writeBody("[0–5秒] 林夏在咖啡店抬眼说：『你好。』");
    assert.equal(await state.generation.verifyFirstFrames(),true);
    assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:true}),true,state.generation.error.value);
    assert.equal(state.calls.prepare[0].input.firstFrameAssetId,9001);assert.match(state.calls.prepare[0].input.prompt,/抬眼说/);
    await waitFor(()=>!!state.generation.generatedVideos.value[id]);
    const previousCandidate=state.generation.generatedVideos.value[id].candidateId;
    writeBody("[0–5秒] 林夏在咖啡店先停顿，再轻声说：『你好。』");
    assert.equal(state.document.value.shots[0].firstFrameSignature,originalFrame);assert.equal(state.document.value.shots[0].firstFrameSignatureVersion,3);
    assert.equal(await state.generation.verifyFirstFrames(),true);
    await waitFor(()=>!state.generation.generatedVideos.value[id]);
    assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:true}),true,state.generation.error.value);
    assert.equal(state.calls.prepare.length,2);assert.equal(state.calls.confirm.length,2);assert.equal(state.calls.prepare[1].input.firstFrameAssetId,9001);
    assert.match(state.calls.prepare[1].input.prompt,/先停顿，再轻声说/);
    await waitFor(()=>!!state.generation.generatedVideos.value[id]);assert.notEqual(state.generation.generatedVideos.value[id].candidateId,previousCandidate);
    assert.doesNotThrow(()=>readStudio(JSON.parse(JSON.stringify(state.document.value))));
  }
});

test("旧v1/v2首帧可核实原来尚无AI正文的精确作者输入，新增正文后仍可接视频",async context=>{
  for(const frameVersion of [1,2]){
    const state=await setup(context),id=state.document.value.shots[0].id;
    assert.equal(await state.generation.bindFirstFrame(id,{id:9001,assetType:"IMAGE",url:"/first.png"}),true);
    state.document.value.shots[0].firstFrameSignature=await legacySignature(state.document.value,id,frameVersion);
    if(frameVersion===1)delete state.document.value.shots[0].firstFrameSignatureVersion;else state.document.value.shots[0].firstFrameSignatureVersion=2;
    state.document.value.shots=bindStudioVideoPrompts(state.document.value,state.document.value.shots.map(shot=>shot.id===id?{...shot,videoPrompt:"本镜新的AI视频正文"}:shot));
    assert.equal(await state.generation.verifyFirstFrames(),true);
    state.document.value.settings.video={referenceMode:"first"};
    assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
    assert.equal(state.calls.prepare[0].input.firstFrameAssetId,9001);assert.equal(state.calls.confirm.length,1);
    assert.equal(state.document.value.shots[0].firstFrameSignatureVersion,frameVersion===1?undefined:2,"旧签名核实时不伪造迁移证明");
  }
});

test("静态首帧仍受摄影、画面和真实参考绑定约束，无法核实旧正文时拒绝猜测",async context=>{
  for(const change of ["camera","visual","reference","unknown-old-body"]){
    const state=await setup(context),id=state.document.value.shots[0].id;
    if(change==="unknown-old-body")state.document.value.shots[0].videoPrompt="生成旧首帧时的正文，现已不可恢复";
    assert.equal(await state.generation.bindFirstFrame(id,{id:9001,assetType:"IMAGE",url:"/first.png"}),true);
    if(change==="unknown-old-body"){
      state.document.value.shots[0].firstFrameSignature=await legacySignature(state.document.value,id,2);
      state.document.value.shots[0].firstFrameSignatureVersion=2;state.document.value.shots[0].videoPrompt="新的正文";
    }else if(change==="reference")state.document.value.assets.find(asset=>asset.kind==="character").assetId=9876;
    else state.document.value.shots[0][change]+="当前作者改稿";
    await assert.rejects(()=>state.generation.verifyFirstFrames(),/首帧与当前内容不同/);
    assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.confirm.length,0);
  }
});

test("损坏的镜头记录暴露存储不可读状态且保留原记录，不把空projection当完整结果",async context=>{
  const raw="{损坏但需要保留的原收据";
  const state=await setup(context,{initialStorage:[[journalKey(),raw]]});
  assert.equal(state.generation.storageBlocked.value,true);
  assert.equal(await state.generation.start({stage:"video",shotIds:[state.document.value.shots[0].id],skipExisting:false}),false);
  assert.equal(state.storage.get(journalKey()),raw);assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.confirm.length,0);
});

test("停止批量发送只调用原任务停止未提交接口，已受理结果仍收取且不新建授权",async context=>{
  let deliver=false;
  const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
    messages:(_,state)=>[...state.confirmed].map(id=>message(state.plans.get(id),deliver?"SUCCEEDED":"RUNNING")),
    history:(_,__,state)=>deliver?batchHistory(state):{candidates:[],total:0,page:1,pageSize:12},stopSubmissions:async()=>{}});
  const operation=state.generation.start({stage:"video",shotIds:state.document.value.shots.map(shot=>shot.id),skipExisting:false});
  await waitFor(()=>JSON.parse(state.storage.get(journalKey())??"{}").queue?.batchTaskId===1500);
  await state.generation.stop();assert.deepEqual(state.calls.stopSubmissions,[{id:8,taskId:1500}]);
  deliver=true;assert.equal(await operation,false);
  await state.generation.refreshResults();assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);
  assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepareBatch.length,1);
});

test("历史journal达到500项后，新镜头生成不能裁掉当前另一镜唯一视频备份引用",async context=>{
  const state=await setup(context,{seedFrames:true}),[firstId,secondId]=state.document.value.shots.map(shot=>shot.id);
  assert.equal(await state.generation.start({stage:"video",shotIds:[firstId],skipExisting:false}),true,state.generation.error.value);
  const original=JSON.parse(state.storage.get(journalKey())).runs[0],actual=state.generation.generatedVideos.value[firstId];assert.ok(actual);assert.equal(state.document.value.shots[0].videoCandidateId,undefined);
  state.scope.stop();state.storage.set(journalKey(),JSON.stringify({version:1,queue:null,runs:[original,...Array.from({length:499},(_,index)=>({...original,shotId:`past-removed-shot-${index}`,signature:"0".repeat(64)+":0",planId:20000+index,backendShotId:30000+index,phase:"DONE"}))]}));
  const restarted=state.mount();await flush();await restarted.generation.refreshResults();await flush();assert.equal(restarted.generation.generatedVideos.value[firstId]?.candidateId,actual.candidateId);
  assert.equal(await restarted.generation.start({stage:"video",shotIds:[secondId],skipExisting:false}),true,restarted.generation.error.value);
  assert.equal(restarted.generation.generatedVideos.value[firstId]?.candidateId,actual.candidateId,"a live shot's only video reference must survive retention of unrelated old runs");
});

test("300镜各有图片和视频的600条当前映射可读取并继续生成，不裁掉其他镜头媒体",async context=>{
  const document=documentFixture(),first=structuredClone(document.shots[0]);
  document.shots=Array.from({length:300},(_,index)=>({...structuredClone(first),id:`live-${index+1}`,order:index+1,transition:"rebuild"}));
  const runs=[];
  for(const [index,shot] of document.shots.entries())for(const stage of ["image","video"]){
    const base=await legacySignature(document,shot.id,2),planId=10000+index*2+(stage==="video"?1:0);
    runs.push({shotId:shot.id,stage,semanticVersion:2,signature:base+(stage==="video"?":0":""),planId,backendShotId:planId*1000+1,phase:"DONE",createdAt:Date.now()});
  }
  const oldCandidates=runs.map(run=>({candidateId:run.planId*100+1,kind:run.stage.toUpperCase(),status:"AVAILABLE",taskStatus:"SUCCEEDED",planVersionId:run.planId,shotId:run.backendShotId,
    previewUrl:`/old-${run.planId}.${run.stage==="video"?"mp4":"png"}`,expiresAt:"2099-01-01T00:00:00Z",isDev:false}));
  const state=await setup(context,{document,initialStorage:[[journalKey(),JSON.stringify({version:1,queue:null,runs})]],history:(_,page,state)=>{
    const candidates=[...oldCandidates,...batchHistory(state).candidates];return {candidates,total:candidates.length,page,pageSize:1000};
  }});
  assert.equal(state.generation.storageBlocked.value,false);await state.generation.refreshResults();await flush();
  assert.equal(Object.keys(state.generation.generatedImages.value).length,300);assert.equal(Object.keys(state.generation.generatedVideos.value).length,300);
  assert.equal(await state.generation.start({stage:"image",shotIds:[document.shots[0].id],skipExisting:false}),true,state.generation.error.value);
  assert.equal(Object.keys(state.generation.generatedVideos.value).length,299,"只有更换了首帧的当前镜头视频失效，其他299镜仍可见");assert.equal(Object.keys(state.generation.generatedImages.value).length,300);
  const saved=JSON.parse(state.storage.get(journalKey()));assert.equal(saved.runs.length,601);assert.equal(saved.queue,null);
  for(const shot of document.shots)assert.ok(saved.runs.some(run=>run.shotId===shot.id&&run.stage==="video"&&run.phase==="DONE"));
});

test("当前镜头有效视频落到历史第101页且任务不在最近消息，重启仍保留精确媒体备份映射",async context=>{
  let buried=false,actual;
  const state=await setup(context,{seedFrames:true,resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual??null,unavailableReason:actual?null:"未找到"})),messages:(_,state)=>buried?[]:[...state.confirmed].map(id=>message(state.plans.get(id))),history:(_,page,state)=>{
    if(!buried)return batchHistory(state);
    const candidates=page===101?[actual]:Array.from({length:12},(_,index)=>({...actual,candidateId:800000+page*12+index,planVersionId:900000+page*12+index,shotId:900000+page*12+index}));
    return {candidates,total:1201,page,pageSize:12};
  }});
  const id=state.document.value.shots[0].id;
  assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
  actual=JSON.parse(JSON.stringify(state.generation.generatedVideos.value[id]));assert.ok(actual);assert.equal(state.document.value.shots[0].videoCandidateId,undefined);
  const original=structuredClone(JSON.parse(state.storage.get(journalKey())));state.scope.stop();buried=true;
  const restarted=state.mount();await flush();await restarted.generation.refreshResults();await flush();
  assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepare.length,1);
  assert.equal(JSON.parse(state.storage.get(journalKey())).runs[0].planId,original.runs[0].planId);
  assert.equal(restarted.generation.generatedVideos.value[id]?.candidateId,actual.candidateId,"完整备份不能因历史扫描上限把仍有效的在用视频当成不存在");
  assert.equal(JSON.parse(state.storage.get(journalKey())).runs[0].candidateId,actual.candidateId);
  assert.ok(state.calls.resolveLinks.at(-1).items.every(link=>link.candidateId===actual.candidateId));
  assert.ok(state.calls.history.every(call=>call.page===1));
  assert.equal((await restarted.generation.resolveBackupMedia()).find(item=>item.shotId===id).videoCandidateId,actual.candidateId);
});

test("历史第101页的在用视频若仍在最近任务消息内，可按真实candidate ID补回",async context=>{
  let buried=false,actual;
  const state=await setup(context,{seedFrames:true,messages:(_,state)=>[...state.confirmed].map(id=>{
    const row=message(state.plans.get(id));if(buried)row.task.candidates=[{id:actual.candidateId,kind:actual.kind,title:actual.title,status:actual.status,planVersionId:actual.planVersionId,shotId:actual.shotId,
      shotNo:actual.shotNo,url:actual.previewUrl,expiresAt:actual.expiresAt,isDev:false}];return row;
  }),history:(_,page,state)=>{
    if(!buried)return batchHistory(state);
    const candidates=page===101?[actual]:Array.from({length:12},(_,index)=>({...actual,candidateId:800000+page*12+index,planVersionId:900000+page*12+index,shotId:900000+page*12+index}));
    return {candidates,total:1201,page,pageSize:12};
  }});
  const id=state.document.value.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
  actual=JSON.parse(JSON.stringify(state.generation.generatedVideos.value[id]));state.scope.stop();buried=true;
  const restarted=state.mount();await flush();await restarted.generation.refreshResults();await flush();
  assert.equal(restarted.generation.generatedVideos.value[id]?.candidateId,actual.candidateId);assert.equal(state.calls.confirm.length,1);
});

test("旧DONE记录没有candidate ID时按精确绑定解析，无法使用或越界响应阻止完整备份",async context=>{
  let actual,available=true,wrong=false;
  const state=await setup(context,{seedFrames:true,messages:()=>[],history:(_,__,state)=>actual?{candidates:[],total:1201,page:1,pageSize:12}:batchHistory(state),resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual?{...actual,...(!available?{status:"EXPIRED",previewUrl:null}:{}),...(wrong?{shotId:999999}:{} )}:null,unavailableReason:available?null:"结果已过期"}))});
  const id=state.document.value.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
  actual=JSON.parse(JSON.stringify(state.generation.generatedVideos.value[id]));state.scope.stop();
  const legacy=JSON.parse(state.storage.get(journalKey()));delete legacy.runs[0].candidateId;state.storage.set(journalKey(),JSON.stringify(legacy));
  const restarted=state.mount();await flush();
  const selections=await restarted.generation.resolveBackupMedia();assert.equal(selections.find(item=>item.shotId===id).videoCandidateId,actual.candidateId);
  assert.ok(state.calls.resolveLinks.some(call=>call.items.some(item=>item.planVersionId===actual.planVersionId&&item.shotId===actual.shotId&&item.candidateId===undefined)));
  assert.equal(JSON.parse(state.storage.get(journalKey())).runs[0].candidateId,actual.candidateId);
  available=false;await assert.rejects(()=>restarted.generation.resolveBackupMedia(),/无法核实|不可用/);
  wrong=true;await assert.rejects(()=>restarted.generation.resolveBackupMedia(),/关联响应/);
  assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);
});

test("未知确认已产生实际候选时精确查询原绑定，只消费结果不再次POST确认",async context=>{
  let accepted;
  const state=await setup(context,{seedFrames:true,confirm:async(args,state)=>{accepted=candidate(state.plans.get(args[0]));throw Error("确认响应丢失");},messages:()=>[],history:()=>({candidates:[],total:0,page:1,pageSize:12}),
    resolveLinks:(_,items)=>items.map(item=>({...item,candidate:accepted??null,unavailableReason:null}))});
  const id=state.document.value.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),false);
  state.scope.stop();const restarted=state.mount();await flush();assert.equal(await restarted.generation.resume(),true,restarted.generation.error.value);
  assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);
  assert.equal(restarted.generation.generatedVideos.value[id].candidateId,accepted.candidateId);
});

test("原native只改标题或可见时长仍保留已交付视频供完整备份，普通生成预览继续按当前语义",async context=>{
  for(const field of ["title","duration"]){
    const document=documentFixture(),raw=document.shots.map(shot=>{
      const source=rawShot(shot.dialogue,{sceneName:shot.sceneName,durationSeconds:5});source.timeline[0].endSeconds=5;source.structuredPrompt.scenes=[shot.sceneName];return source;
    });
    document.shots=projectOriginalShots(document,raw,["native-backup-1","native-backup-2"]);
    document.originalStoryboard={version:1,sourceScript:document.script,sourceRevision:3,template:"标准分镜",responseText:"原模型响应",
      rawShots:structuredClone(raw),packed:{version:1,durationSeconds:15,rawShots:structuredClone(raw),shots:structuredClone(raw)},
      shotIds:document.shots.map(shot=>shot.id),editorFingerprint:originalEditorFingerprint(document.shots)};
    let actual;
    const state=await setup(context,{seedFrames:true,document,resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual??null,unavailableReason:null}))});
    const id=document.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
    actual=JSON.parse(JSON.stringify(state.generation.generatedVideos.value[id]));assert.ok(actual);assert.equal(state.document.value.shots[0].videoCandidateId,undefined);
    const edited=field==="title"?patchOriginalStudioShot(state.document.value,id,{title:"供核查的新标题"}):resizeOriginalStudioShot(state.document.value,id,6);
    state.document.value={...state.document.value,shots:edited.shots,originalStoryboard:edited.originalState};await flush();
    if(field==="duration")assert.equal(state.generation.generatedVideos.value[id],undefined,"旧视频不冒充新时长的当前生成结果");
    const selected=await state.generation.resolveBackupMedia();
    assert.equal(selected.find(item=>item.shotId===id)?.videoCandidateId,actual.candidateId,`${field}编辑保留旧真实结果供核查，不得备份为0媒体`);
    assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);
  }
});

test("备份保留的旧媒体也必须是实际可用文件，父批RUNNING可取已交付候选但PENDING不能冒充成片",async context=>{
  let actual,pending=false;
  const state=await setup(context,{seedFrames:true,resolveLinks:(_,items)=>items.map(item=>({...item,candidate:actual?{...actual,taskStatus:"RUNNING",...(pending?{status:"PENDING",previewUrl:null}:{})}:null,unavailableReason:null}))});
  const id=state.document.value.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),true,state.generation.error.value);
  actual=JSON.parse(JSON.stringify(state.generation.generatedVideos.value[id]));state.document.value.shots[0].durationSeconds=6;await flush();
  assert.equal((await state.generation.resolveBackupMedia()).find(item=>item.shotId===id).videoCandidateId,actual.candidateId);
  pending=true;await assert.rejects(()=>state.generation.resolveBackupMedia(),/无法核实|不可用/);assert.equal(state.calls.confirm.length,1);
});

test("本镜生成点击可追加当前冻结批次，重复点击不重复收费或改变已提交输入",async context=>{
 const hold=deferred();
 const state=await setup(context,{seedFrames:true,prepareBatch:async(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>state.plans.get(id).shots.length===1&&id!==700?state.quoteFixture(id,stage):batchQuote(state.plans.get(id),stage),confirm:async(args,state)=>{if(state.calls.confirm.length===1)await hold.promise;return {id:1500+args[0],status:'QUEUED',planVersionId:args[0]};},history:(_,__,state)=>batchHistory(state)});
 const [one,two]=state.document.value.shots.map(shot=>shot.id);
 assert.equal(await state.generation.enqueue({stage:'video',shotIds:[one]}),true);
 await waitFor(()=>state.calls.confirm.length===1);
 const frozen=structuredClone(state.calls.confirm[0].args),original=JSON.parse(state.storage.get(journalKey())).queue;
 assert.equal(await state.generation.enqueue({stage:'video',shotIds:[two]}),true);
 assert.equal(await state.generation.enqueue({stage:'video',shotIds:[two]}),true);
 const queued=JSON.parse(state.storage.get(journalKey())).queue;
 assert.deepEqual(queued.shotIds,[one,two]);assert.equal(queued.batchPlanId,original.batchPlanId);
 assert.deepEqual(state.calls.confirm[0].args,frozen);assert.equal(state.calls.prepareBatch.length,1);
 assert.deepEqual(state.generation.queuedShotIds.value,[one,two]);
 hold.resolve();await waitFor(()=>state.generation.running.value===false);
 assert.equal(state.generation.error.value,'');assert.equal(state.calls.confirm.length,2);
 assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);assert.equal(state.generation.pending.value,false);
});

test("只点击连续第二镜时自动排入缺少的前镜并使用实际末帧",async context=>{
 const document=continuationDocument(),state=await setup(context,{document});
 const ids=document.shots.slice(0,2).map(shot=>shot.id);
 assert.equal(await state.generation.enqueue({stage:'video',shotIds:[ids[1]]}),true);
 await waitFor(()=>state.generation.running.value===false&&state.calls.confirm.length>0);
 assert.equal(state.generation.error.value,'');assert.equal(state.calls.confirm.length,3);
 assert.equal(state.calls.tailFrame.length,1);assert.equal(state.calls.tailFrame[0].input.candidateId,20201);
 assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);
});

test("快速连续点击在首次输入准备完成前也排入同一持久队列",async context=>{
 const hold=deferred(),state=await setup(context,{seedFrames:true,confirm:async(args,state)=>{if(state.calls.confirm.length===1)await hold.promise;return {id:1500+args[0],status:'QUEUED',planVersionId:args[0]};}});
 const [one,two]=state.document.value.shots.map(shot=>shot.id);
 const admissions=await Promise.all([state.generation.enqueue({stage:'video',shotIds:[one]}),state.generation.enqueue({stage:'video',shotIds:[two]}),state.generation.enqueue({stage:'video',shotIds:[two]})]);
 assert.deepEqual(admissions,[true,true,true]);
 await waitFor(()=>state.calls.confirm.length===1);
 assert.deepEqual(JSON.parse(state.storage.get(journalKey())).queue.shotIds,[one,two]);
 assert.equal(state.calls.errors.length,0);hold.resolve();
 await waitFor(()=>state.generation.running.value===false);
 assert.equal(state.calls.confirm.length,2);assert.equal(state.generation.pending.value,false);
});

test("暂停队列内已确认失败的本镜再次点击生成会真正重试，不停留在已加入队列",async context=>{
 const state=await setup(context,{seedFrames:true,
  messages:(_,state)=>[...state.confirmed].map(id=>message(state.plans.get(id),id===201?"FAILED":"SUCCEEDED")),
  history:(_,page,state)=>{const rows=[...state.confirmed].filter(id=>id!==201).map(id=>candidate(state.plans.get(id)));return {candidates:rows,total:rows.length,page,pageSize:12};},
 });
 const id=state.document.value.shots[0].id;
 assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:true}),false);
 assert.equal(state.generation.pending.value,true);assert.equal(state.generation.running.value,false);
 assert.deepEqual(state.generation.failedShotIds.value,[id]);assert.equal(state.calls.confirm.length,1);
 const original=structuredClone(state.calls.confirm[0].args);
 assert.equal(await state.generation.enqueue({stage:"video",shotIds:[id],skipExisting:true}),true);
 await waitFor(()=>state.calls.confirm.length===2&&!state.generation.running.value);
 assert.notEqual(state.calls.confirm[1].args[1],original[1]);
 assert.equal(state.generation.generatedVideos.value[id]?.candidateId,20201);
 assert.equal(state.generation.pending.value,false);assert.deepEqual(state.generation.failedShotIds.value,[]);
});

test("暂停队列内结果未知的本镜点击生成只查询原任务，不创建新付费方案",async context=>{
 let delivered=false;
 const state=await setup(context,{seedFrames:true,
  messages:(_,state)=>[...state.confirmed].map(id=>message(state.plans.get(id),delivered?"SUCCEEDED":"UNKNOWN")),
  history:(_,page,state)=>({candidates:delivered?[...state.confirmed].map(id=>candidate(state.plans.get(id))):[],total:delivered?state.confirmed.size:0,page,pageSize:12}),
 });
 const id=state.document.value.shots[0].id;
 assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:true}),false);
 assert.equal(state.generation.pending.value,true);assert.equal(state.calls.confirm.length,1);
 const original=structuredClone(state.calls.confirm[0].args);
 delivered=true;assert.equal(await state.generation.enqueue({stage:"video",shotIds:[id],skipExisting:true}),true);
 await waitFor(()=>!state.generation.pending.value&&!!state.generation.generatedVideos.value[id]);
 assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.confirm.length,1);
 assert.deepEqual(state.calls.confirm[0].args,original);
});

function expiredPartialBatch(state) {
 return [...state.confirmed].map(id=>{
  const plan=state.plans.get(id),row=message(plan,"PARTIAL");row.task.canRecoverResult=true;
  row.task.steps=plan.shots.map((shot,index)=>({stepNo:index+1,stepType:"VIDEO",shotNo:index+1,status:index===0?"SUCCEEDED":"FAILED",errorCode:index===0?null:"MEDIA_RECONCILIATION_EXPIRED"}));
  return row;
 });
}
const recoveredBatchResponse=(id,status="RECOVERED")=>({taskId:id,items:[{stepNo:2,status,candidateId:status==="RECOVERED"?70002:null,message:"核实原视频结果",retrievedAt:null,expiresAt:null}]});

test("并行批次部分超时后活跃队列自动找回原视频，保留已交付镜头且不新增报价或确认",async context=>{
 let recovered=false;
 const state=await setup(context,{seedFrames:true,
  prepareBatch:(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
  messages:(_,state)=>expiredPartialBatch(state),
  history:(_,__,state)=>{const rows=batchHistory(state).candidates.filter(item=>recovered||item.shotNo===1);return {candidates:rows,total:rows.length,page:1,pageSize:12};},
  recoverResults:id=>{recovered=true;return recoveredBatchResponse(id);},
 });
 const ids=state.document.value.shots.map(shot=>shot.id);
 assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),true,state.generation.error.value);
 assert.deepEqual(state.calls.recoverResults,[1500]);assert.equal(state.calls.prepareBatch.length,1);assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.quote.length,1);
 assert.equal(state.generation.generatedVideos.value[ids[0]]?.candidateId,70001);assert.equal(state.generation.generatedVideos.value[ids[1]]?.candidateId,70002);
 assert.equal(state.generation.pending.value,false);assert.deepEqual(state.generation.failedShotIds.value,[]);
});

test("超时批次原请求仍在生成时阻止另起付费任务，主动找回成功后沿用原结果",async context=>{
 let providerReady=false,recovered=false;
 const state=await setup(context,{seedFrames:true,
  prepareBatch:(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
  messages:(_,state)=>expiredPartialBatch(state),
  history:(_,__,state)=>{const rows=batchHistory(state).candidates.filter(item=>recovered||item.shotNo===1);return {candidates:rows,total:rows.length,page:1,pageSize:12};},
  recoverResults:id=>{if(providerReady)recovered=true;return recoveredBatchResponse(id,recovered?"RECOVERED":"RUNNING");},
 });
 const ids=state.document.value.shots.map(shot=>shot.id);
 assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),false);
 assert.deepEqual(state.calls.recoverResults,[1500]);assert.equal(state.generation.recoverable.value,true);
 assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),false);
 assert.deepEqual(state.calls.recoverResults,[1500,1500]);assert.equal(state.calls.prepareBatch.length,1);assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.quote.length,1);
 const pausedError=state.generation.error.value;assert.ok(pausedError);assert.deepEqual(state.calls.clearedErrors,[]);
 await state.generation.refreshResults();assert.equal(state.generation.error.value,pausedError,"仅部分视频交付时继续保留本次错误");assert.deepEqual(state.calls.clearedErrors,[]);
 providerReady=true;assert.equal(await state.generation.recoverResults(),true,state.generation.error.value);
 assert.deepEqual(state.calls.recoverResults,[1500,1500,1500]);assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepareBatch.length,1);
 assert.equal(state.generation.pending.value,false);assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);
 assert.deepEqual(state.generation.failedShotIds.value,[]);
 assert.equal(state.generation.error.value,"");assert.deepEqual(state.calls.clearedErrors,[pausedError]);
 assert.equal(state.generation.status.value,"缺失视频已找回");
 await state.generation.refreshResults();assert.deepEqual(state.calls.clearedErrors,[pausedError],"刷新完成结果不反复发送旧错误清除通知");
});

test("暂停视频队列在普通刷新核实全部原结果后清除旧失败横幅和队列，不启动任何新生成",async context=>{
 let delivered=false;
 const state=await setup(context,{seedFrames:true,
  prepareBatch:(id,input)=>batchPlan(input,id),quote:(id,stage,state)=>batchQuote(state.plans.get(id),stage),
  messages:(_,state)=>[...state.confirmed].map(id=>message(state.plans.get(id),"PARTIAL")),
  history:(_,__,state)=>{const rows=batchHistory(state).candidates.filter(item=>delivered||item.shotNo===1);return {candidates:rows,total:rows.length,page:1,pageSize:12};},
 });
 const ids=state.document.value.shots.map(shot=>shot.id);
 assert.equal(await state.generation.start({stage:"video",shotIds:ids,skipExisting:true}),false);
 const originalError=state.generation.error.value;assert.ok(originalError);assert.equal(state.generation.pending.value,true);assert.deepEqual(state.calls.clearedErrors,[]);
 delivered=true;await state.generation.refreshResults();
 assert.equal(Object.keys(state.generation.generatedVideos.value).length,2);assert.equal(state.generation.error.value,"");
 assert.deepEqual(state.calls.clearedErrors,[originalError]);assert.equal(state.generation.pending.value,false);assert.equal(state.generation.status.value,"全部镜头视频已交付");
 assert.equal(state.calls.confirm.length,1);assert.equal(state.calls.prepareBatch.length,1);assert.equal(state.calls.quote.length,1);assert.deepEqual(state.calls.recoverResults,[]);
});


test("全片目标不符阻止单镜和批量视频提交，原稿不自动裁缩",async context=>{
  const document=documentFixture();document.settings.targetDurationSeconds=12;
  const state=await setup(context,{document,prepareBatch:async(id,input)=>batchPlan(input,id)}),before=JSON.stringify(state.document.value);
  assert.equal(await state.generation.start({stage:"video",shotIds:[document.shots[0].id],skipExisting:false}),false);
  assert.match(state.generation.error.value,/12 秒.*10 秒/);
  assert.equal(await state.generation.start({stage:"video",shotIds:document.shots.map(shot=>shot.id),skipExisting:false}),false);
  assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.prepareBatch.length,0);assert.equal(state.calls.confirm.length,0);
  assert.equal(JSON.stringify(state.document.value),before);
});

test("单镜免费方案不可把请求5秒静默改为6秒，报价和收费确认均不会进行",async context=>{
  const state=await setup(context,{prepare:(id,input)=>{const plan=planFixture(201,input,id);plan.shots[0].durationMs=6000;return plan;}});
  assert.equal(await state.generation.start({stage:"video",shotIds:[state.document.value.shots[0].id],skipExisting:false}),false);
  assert.match(state.generation.error.value,/返回方案与本镜输入不一致/);assert.equal(state.calls.quote.length,0);assert.equal(state.calls.confirm.length,0);
});

test("全片10秒目标允许单镜5秒提交，报价等待期间目标改变则阻止确认",async context=>{
  const document=documentFixture();document.settings.targetDurationSeconds=10;
  const gate=deferred(),state=await setup(context,{seedFrames:true,document,quote:()=>gate.promise});
  const operation=state.generation.start({stage:"video",shotIds:[document.shots[0].id],skipExisting:false});
  await waitFor(()=>state.calls.quote.length===1);state.document.value.settings.targetDurationSeconds=12;
  const {id,stage}=state.calls.quote[0];gate.resolve(state.quoteFixture(id,stage));
  assert.equal(await operation,false);assert.match(state.generation.error.value,/12 秒.*10 秒/);assert.equal(state.calls.confirm.length,0);
  assert.equal(state.calls.prepare[0].input.durationSeconds,5);
});


function aiPromptDocument(){
  const document=documentFixture();document.assets.find(asset=>asset.kind==="character").mainReferenceAssetId=4001;
  document.shots=document.shots.map(shot=>({...shot,videoPrompt:`[0–5秒] ${shot.dialogue}，本镜动作连续展开。`}));
  document.shots=bindStudioVideoPrompts(document,document.shots);return document;
}

test("准备方案后报价失败，来源失效但旧semantic未变的AI正文不能借resume新报价确认",async context=>{
  const document=aiPromptDocument(),state=await setup(context,{seedFrames:true,document,quote:(id,stage,state)=>{
    if(state.calls.quote.length===1)throw Error("读取费用失败");return state.quoteFixture(id,stage);
  }}),id=document.shots[0].id;
  assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),false);
  assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,0);
  const before=await legacySignature(state.document.value,id,2);
  state.document.value.assets.find(asset=>asset.kind==="character").mainReferenceAssetId=4002;
  assert.equal(await legacySignature(state.document.value,id,2),before,"不得通过改旧semantic掩盖来源校验缺口");
  assert.equal(studioVideoPromptIsCurrent(state.document.value,state.document.value.shots[0]),false);
  assert.equal(await state.generation.resume(),false);assert.match(state.generation.error.value,/分镜或素材已变化/);
  assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,0);
});

test("报价等待期间AI来源变化阻止新确认，也不留下可被下次当未知提交恢复的未发送收据",async context=>{
  const gate=deferred(),document=aiPromptDocument(),state=await setup(context,{seedFrames:true,document,quote:()=>gate.promise});
  const operation=state.generation.start({stage:"video",shotIds:[document.shots[0].id],skipExisting:false});
  await waitFor(()=>state.calls.quote.length===1);state.document.value.assets.find(asset=>asset.kind==="character").mainReferenceAssetId=4002;
  const {id,stage}=state.calls.quote[0];gate.resolve(state.quoteFixture(id,stage));
  assert.equal(await operation,false);assert.match(state.generation.error.value,/分镜或素材已变化/);assert.equal(state.calls.confirm.length,0);
  assert.equal(JSON.parse(state.storage.get(journalKey())).runs[0].submission,undefined);
  assert.equal(await state.generation.resume(),false);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,0);
});

test("已发出但响应未知的原AI请求仍能只读收取结果，当前来源失效不新报价或再确认",async context=>{
  let accepted=false;
  const document=aiPromptDocument(),state=await setup(context,{seedFrames:true,document,confirm:()=>{accepted=true;throw new TypeError("Failed to fetch");},
    messages:(_id,state)=>accepted?[message([...state.plans.values()][0])]:[],
    history:(_id,page,state)=>({candidates:accepted?[candidate([...state.plans.values()][0])]:[],total:accepted?1:0,page,pageSize:12})});
  const id=document.shots[0].id;assert.equal(await state.generation.start({stage:"video",shotIds:[id],skipExisting:false}),false);
  assert.equal(state.calls.confirm.length,1);assert.ok(JSON.parse(state.storage.get(journalKey())).runs[0].submission);
  state.document.value.assets.find(asset=>asset.kind==="character").mainReferenceAssetId=4002;
  assert.equal(studioVideoPromptIsCurrent(state.document.value,state.document.value.shots[0]),false);
  assert.equal(await state.generation.resume(),true,state.generation.error.value);
  assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,1);
  assert.ok(state.generation.generatedVideos.value[id]);
});


test("共享批量方案报价后只有第二镜AI来源失效，也不能借第一镜新确认整批",async context=>{
  const document=aiPromptDocument(),scene=document.assets.find(asset=>asset.kind==="scene"&&asset.name===document.shots[1].sceneName);
  scene.mainReferenceAssetId=5001;document.shots=bindStudioVideoPrompts(document,document.shots);
  const gate=deferred(),state=await setup(context,{seedFrames:true,document,prepareBatch:async(id,input)=>batchPlan(input,id),quote:()=>gate.promise});
  const operation=state.generation.start({stage:"video",shotIds:document.shots.map(shot=>shot.id),skipExisting:false});
  await waitFor(()=>state.calls.quote.length===1);state.document.value.assets.find(asset=>asset.id===scene.id).mainReferenceAssetId=5002;
  assert.equal(studioVideoPromptIsCurrent(state.document.value,state.document.value.shots[0]),true);
  assert.equal(studioVideoPromptIsCurrent(state.document.value,state.document.value.shots[1]),false);
  const {id,stage}=state.calls.quote[0];gate.resolve(batchQuote(state.plans.get(id),stage));
  assert.equal(await operation,false);assert.match(state.generation.error.value,/分镜或素材已变化/);assert.equal(state.calls.confirm.length,0);
  assert.ok(JSON.parse(state.storage.get(journalKey())).runs.every(run=>run.submission===undefined));
});
