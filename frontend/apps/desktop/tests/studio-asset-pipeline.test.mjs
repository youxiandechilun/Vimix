import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, ref } from "vue";
import { componentServer, mountComponent, settle, click, textOf } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { useStudioAssetPipeline } = await server.ssrLoadModule("/src/composables/use-studio-asset-pipeline.ts");
const { assetGenerationWaves, missingAssetGenerationOrder, assetWorkflowSignature } = await server.ssrLoadModule("/src/creation/asset-workflow.ts");
const { emptyStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const CastStudio = (await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const { assetApi } = await server.ssrLoadModule("/src/api/modules.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const waitFor = async predicate => { for (let index = 0; index < 100 && !predicate(); index++) await settle(); assert.equal(!!predicate(), true); };
const assets = () => [
  { id: "look", kind: "character", name: "林夏雨衣", identityId: "main", lookStage: "雨夜", description: "蓝色雨衣" },
  { id: "main", kind: "character", name: "林夏", description: "短发青年" },
  { id: "scene", kind: "scene", name: "咖啡店", description: "临街咖啡店" },
  { id: "prop", kind: "prop", name: "信", description: "牛皮纸信封" },
];
const result = id => ({ candidateId: id.charCodeAt(0), kind: "IMAGE", previewUrl: `/result-${id}.png`, status: "AVAILABLE", isDev: false });
const deferred = () => { let resolve; return { promise: new Promise(done => { resolve = done; }), resolve: value => resolve(value) }; };

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "asset-pipeline-test"], ...(overrides.initialStorage ?? [])]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null,
    setItem(key, value) { if (overrides.failStorage) throw Error("disk full"); storage.set(key, value); }, removeItem: key => storage.delete(key) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), ready = ref(overrides.ready ?? true), document = ref({ ...emptyStudio(), script: "林夏拿起信。", assets: overrides.assets ?? assets() });
  overrides.configureDocument?.(document.value);
  const availableResults = ref({}), generatingIds = ref([]), verifyingIds = ref([]), finishedWithoutResultIds = ref([]), hasPendingSubmission = ref(false), busy = ref(false), error = ref("");
  const recoverable=ref(false),recoveryBlocked=ref(false),latestFailures=ref({});
  const calls = { prepare: [], adopt: [], refresh: 0, retry: 0, recover: [], save: 0, complete: 0, errors: [] };
  const generation = { availableResults, verifiedResults: availableResults, generatingIds, verifyingIds, finishedWithoutResultIds, hasPendingSubmission, busy, error,recoverable,recoveryBlocked,latestFailures,
    async prepare(selected) { calls.prepare.push(JSON.parse(JSON.stringify(selected)));
      assert.ok(JSON.parse(storage.get("vimix.studio.asset-pipeline.v1:1:8")).currentWave?.length);
      if (overrides.prepare) await overrides.prepare(selected, generation);
      else generatingIds.value = selected.map(asset => asset.id); },
    async refreshResults() { calls.refresh++; return overrides.refresh ? overrides.refresh() : true; },
    async retryPendingSubmission() { calls.retry++; if (overrides.retry) await overrides.retry(generation); else hasPendingSubmission.value = false; },
    async recoverMissingResults(automatic=false){calls.recover.push(automatic);return overrides.recover?overrides.recover(automatic,generation):false;},
    async adoptResult(asset) { calls.adopt.push(asset.id); if (overrides.adopt) return overrides.adopt(asset);
      return { id: 1000 + asset.id.charCodeAt(0), assetType: "IMAGE", url: `/controlled-${asset.id}.png` }; },
  };
  let pipeline;
  await mountComponent(context, defineComponent({ setup() {
    pipeline = useStudioAssetPipeline({ ownerId, projectId, document, generation, ready, autoFill: overrides.autoFill, autoLock: overrides.autoLock, pollIntervalMs: overrides.pollIntervalMs??0,
      save: async () => { calls.save++; return overrides.save ? overrides.save() : true; },
      onError: message => calls.errors.push(message), onComplete: () => calls.complete++ }); return () => null;
  } }), {});
  function deliver(ids) { availableResults.value = { ...availableResults.value, ...Object.fromEntries(ids.map(id => [id, result(id)])) };
    generatingIds.value = generatingIds.value.filter(id => !ids.includes(id)); }
  return { pipeline, generation, ownerId, projectId, ready, document, storage, calls, deliver };
}

test("跨三类别缺失设定按主身份依赖分波，用户已有成品跳过，锁定缺图与循环明确拒绝", () => {
  const list = assets();
  assert.deepEqual(assetGenerationWaves(list).map(wave => wave.map(asset => asset.id)), [["main"], ["scene"], ["prop"], ["look"]]);
  list[1].assetId = 7; list[1].imageUrl = "/user-upload.png"; list[1].identityLocked = true;
  assert.deepEqual(missingAssetGenerationOrder(list, ["look"]).map(asset => asset.id), ["look"]);
  assert.equal(assetWorkflowSignature(list[1]), assetWorkflowSignature({ ...list[1] }));
  assert.throws(() => assetGenerationWaves([{ ...list[1], assetId: undefined, imageUrl: undefined }]), /已固定但缺少/);
  assert.throws(() => assetGenerationWaves([{ ...list[0], identityId: "look" }]), /循环/);
});

test("全部缺失一次提交真实身份DAG，逐项取回不按类别整波阻塞，完成自动回调", async context => {
  const state = await setup(context);
  assert.equal(await state.pipeline.start(), true);
  assert.deepEqual(state.calls.prepare.map(wave => wave.map(asset => asset.id)), [["main","look","scene","prop"]]);
  assert.deepEqual(state.calls.adopt, []);
  for (const id of ["scene","main","prop"]) {
    state.deliver([id]); await waitFor(() => state.calls.adopt.includes(id));
    const adopted = state.document.value.assets.find(asset => asset.id === id);
    assert.notEqual(adopted.identityLocked, true); assert.ok(adopted.assetId > 0); assert.equal(adopted.imageUrl, `/controlled-${id}.png`);
  }
  const variant = state.calls.prepare[0].find(item=>item.id==="look"); assert.equal(variant.identityId, "main");
  state.deliver(["look"]); await waitFor(() => state.calls.complete === 1);
  assert.equal(state.pipeline.running.value, false); assert.equal(state.pipeline.hasPending.value, false);
  assert.equal(state.pipeline.completed.value, 4); assert.equal(state.pipeline.total.value, 4);
  assert.deepEqual(state.calls.adopt, ["scene", "main", "prop", "look"]); assert.equal(state.calls.prepare.length,1);
});

test("已有同输入可核实结果先固定，不再次提交生成", async context => {
  const state = await setup(context, { assets: [assets()[1]] }); state.deliver(["main"]);
  assert.equal(await state.pipeline.start(), true);
  assert.equal(state.calls.prepare.length, 0); assert.deepEqual(state.calls.adopt, ["main"]); assert.equal(state.calls.complete, 1);
});

test("暂停取回后继续只采用原batch交付，不为其他已提交项创建新批次", async context => {
  const state = await setup(context, { assets: [assets()[1], assets()[2]] });
  await state.pipeline.start(); state.pipeline.stop(); state.deliver(["main"]); await settle();
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.adopt.length, 0);
  assert.equal(await state.pipeline.resume(), true);
  assert.deepEqual(state.calls.adopt, ["main"]); assert.equal(state.calls.prepare.length,1);
});

test("未知提交暂停后续，继续只核实原冻结提交，不创建第二次生成", async context => {
  const state = await setup(context, { assets: [assets()[1]], prepare: async (_assets, generation) => {
    generation.hasPendingSubmission.value = true; generation.error.value = "上游响应未知";
  }, retry: async generation => { generation.error.value = ""; generation.hasPendingSubmission.value = false; generation.generatingIds.value = ["main"]; } });
  assert.equal(await state.pipeline.start(), false); assert.equal(state.pipeline.running.value, false);
  assert.equal(state.calls.prepare.length, 1); assert.equal(await state.pipeline.resume(), true);
  assert.equal(state.calls.retry, 1); assert.equal(state.calls.prepare.length, 1);
  state.deliver(["main"]); await waitFor(() => state.calls.complete === 1);
});

test("输入或项目变化会阻止迟到结果覆盖，失败可清除后续队列且原生成记录不删除", async context => {
  const state = await setup(context, { assets: [assets()[1], assets()[2]] }); await state.pipeline.start();
  state.document.value.assets[0].description = "用户改成白发"; await waitFor(() => !state.pipeline.running.value);
  state.deliver(["main"]); await settle(); assert.equal(state.calls.adopt.length, 0); assert.equal(state.calls.prepare.length, 1);
  assert.match(state.pipeline.error.value, /设定已变化/); assert.equal(state.pipeline.discard(), true);
  assert.equal(state.pipeline.hasPending.value, false); assert.equal(state.storage.has("vimix.studio.asset-pipeline.v1:1:8"), false);
  const other = await setup(context, { assets: [assets()[1]] }); await other.pipeline.start();
  other.projectId.value = 9; await settle(); other.deliver(["main"]); await settle();
  assert.equal(other.calls.adopt.length, 0); assert.equal(other.document.value.assets[0].assetId, undefined);
});

test("生成失败保留完成项，用户继续仅重试未完成项；损坏记录或落盘失败零生成", async context => {
  const state = await setup(context, { assets: [assets()[1], assets()[2]] }); await state.pipeline.start();
  state.deliver(["scene"]);await waitFor(()=>state.calls.adopt.includes("scene"));
  state.generation.generatingIds.value = []; state.generation.finishedWithoutResultIds.value = ["main"];
  await waitFor(() => !state.pipeline.running.value); assert.match(state.pipeline.error.value, /未生成成功/);
  await state.pipeline.resume(); assert.equal(state.calls.prepare.length, 2);
  assert.deepEqual(state.calls.prepare[1].map(asset => asset.id), ["main"]);
  const corrupt = await setup(context, { initialStorage: [["vimix.studio.asset-pipeline.v1:1:8", "corrupt"]] });
  assert.equal(await corrupt.pipeline.start(), false); assert.equal(corrupt.calls.prepare.length, 0);
  assert.equal(corrupt.storage.get("vimix.studio.asset-pipeline.v1:1:8"), "corrupt");
  const full = await setup(context, { failStorage: true });
  assert.equal(await full.pipeline.start(), false); assert.equal(full.calls.prepare.length, 0);
});

test("已完成设定保持DONE，未完成项展示当前任务失败原因，核实状态不冒称未受理",async context=>{
 const state=await setup(context,{assets:[assets()[1],assets()[2]]});await state.pipeline.start();
 state.deliver(['main']);await waitFor(()=>state.calls.adopt.includes('main'));
 state.generation.verifyingIds.value=['scene'];
 assert.match(state.pipeline.activity.value.find(item=>item.id==='scene').detail,/处理结果尚未确认/);
 assert.equal(state.pipeline.activity.value.find(item=>item.id==='main').state,'DONE');
 state.generation.latestFailures.value={scene:{taskId:181,errorCode:'MEDIA_UPSTREAM_UNAVAILABLE',reason:'上游没有可用生成账号，有限重试后仍未受理'}};
 state.generation.verifyingIds.value=[];state.generation.generatingIds.value=[];state.generation.finishedWithoutResultIds.value=['scene'];
 await waitFor(()=>!state.pipeline.running.value);
 assert.equal(state.pipeline.activity.value.find(item=>item.id==='main').detail,undefined);
 assert.equal(state.pipeline.activity.value.find(item=>item.id==='scene').detail,'上游没有可用生成账号，有限重试后仍未受理');
 state.generation.recoverable.value=true;state.generation.recoveryBlocked.value=true;
 assert.equal(state.pipeline.activity.value.find(item=>item.id==='scene').state,'FAILED','其他原请求可免费找回，不把已明确失败的项都改成核实状态');
 assert.equal(state.calls.prepare.length,1);
});

test("恢复运行中队列只提示核实，不在打开页面时自动提交", async context => {
  const state = await setup(context, { assets: [assets()[1]] }); await state.pipeline.start();
  const raw = state.storage.get("vimix.studio.asset-pipeline.v1:1:8");
  const restored = await setup(context, { assets: [assets()[1]], initialStorage: [["vimix.studio.asset-pipeline.v1:1:8", raw]] });
  await settle(); assert.equal(restored.calls.prepare.length, 0); assert.equal(restored.pipeline.hasPending.value, true);
  assert.equal(restored.pipeline.running.value, false);
});

async function cast(context, extra = {}) {
  let view;
  view = await mountComponent(context, CastStudio, { modelValue: assets(), visualStyle: "电影写实", identificationEnabled: true, ...extra,
    "onUpdate:modelValue": value => { view.props.value = { ...view.props.value, modelValue: value }; } });
  return view;
}

test("上传成品和辅助参考分开，上传成品只关联真实主图，不生成或改写描述", async context => {
  const original = assetApi.upload, calls = [];
  assetApi.upload = async (kind, file) => { calls.push([kind, file]); return { asset: { id: 99, assetType: "IMAGE", url: "/uploaded.png" } }; };
  context.after(() => { assetApi.upload = original; });
  const file = { type: "image/png", name: "角色.png" }, view = await cast(context, { modelValue: [{ ...assets()[1], referenceAssetIds: [8], referenceImages: ["/ref.png"] }] });
  await labelled(view, "上传设定成品图").props.onChange({ target: { files: [file], value: "file" } }); await settle();
  const main = view.props.value.modelValue[0]; assert.equal(main.assetId, 99); assert.equal(main.imageUrl, "/uploaded.png");
  assert.equal(main.imageSource, "UPLOAD"); assert.ok(button(view, "成品图 1")); assert.match(textOf(view.host), /已上传设定图/);
  assert.deepEqual(main.referenceAssetIds, [8]); assert.equal(main.description, "短发青年"); assert.deepEqual(calls, [["IMAGE", file]]);
});

test("固定保护编辑、删除、换图与重生成；解锁使用居中弹窗且取消不改内容", async context => {
  const generated = [], original = { ...assets()[1], assetId: 7, imageUrl: "/owned.png" };
  const view = await cast(context, { modelValue: [original], onGenerate: asset => generated.push(asset) });
  await click(button(view, "固定设定")); await settle();
  assert.equal(view.props.value.modelValue[0].identityLocked, true);
  assert.equal(labelled(view, "设定名称").props.disabled, true); assert.equal(labelled(view, "设定描述").props.disabled, true);
  assert.equal(button(view, "上传成品图").props.disabled, true); assert.equal(button(view, "删除").props.disabled, true);
  assert.equal(button(view, "创作设定图").props.disabled, true);
  labelled(view, "设定描述").props.onInput({ target: { value: "非法覆盖" } }); await settle();
  assert.equal(view.props.value.modelValue[0].description, original.description); assert.deepEqual(generated, []);
  await click(button(view, "解锁设定")); await settle(); assert.ok(view.nodes().some(node => node.props.role === "dialog"));
  await click(button(view, "保留固定")); await settle(); assert.equal(view.props.value.modelValue[0].identityLocked, true);
  await click(button(view, "解锁设定")); await settle();
  const confirm = view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "解锁设定").at(-1);
  await click(confirm); await settle(); assert.equal(view.props.value.modelValue[0].identityLocked, false);
  assert.equal(labelled(view, "设定描述").props.disabled, false);
});

test("角色与场景一键生成制作，运行中可停止，暂停后按当前阶段明确继续制作",async context=>{
 let make=0,stop=0,resume=0;
 const view=await cast(context,{onMake:()=>make++,"onPipeline-stop":()=>stop++,"onPipeline-resume":()=>resume++});
 assert.equal(button(view,"AI补全设定"),undefined);assert.equal(button(view,"识别角色与场景"),undefined);
 await click(button(view,"一键生成制作"));assert.equal(make,1);
 view.props.value={...view.props.value,pipelineRunning:true,pipelinePending:true,pipelineStatus:"2 / 5"};await settle();
 assert.equal(button(view,"一键生成制作"),undefined);await click(button(view,"停止制作"));assert.equal(stop,1);
 view.props.value={...view.props.value,pipelineRunning:false};await settle();assert.equal(button(view,"一键生成制作"),undefined);await click(button(view,"继续原制作"));assert.equal(resume,1);assert.equal(make,1);
 view.props.value={...view.props.value,pipelineResumeLabel:"继续生成分镜"};await settle();assert.equal(button(view,"继续原制作"),undefined);
 await click(button(view,"继续生成分镜"));assert.equal(resume,2);assert.equal(make,1);
});

test("完成图片在未运行制作队列时免费自动回填，两个角色和场景物品各回各项",async context=>{
 const definitions=[{id:"lin",kind:"character",name:"林夏",description:"短发"},{id:"chen",kind:"character",name:"陈默",description:"黑衣青年"},{id:"cafe",kind:"scene",name:"咖啡店",description:"临街"},{id:"letter",kind:"prop",name:"信",description:"白信封"}];
 const state=await setup(context,{assets:definitions,autoFill:true});
 state.deliver(["lin","chen","cafe","letter"]);
 await waitFor(()=>state.document.value.assets.every(a=>a.imageSource==="GENERATED"));
 assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.adopt.length,4);
 for(const asset of state.document.value.assets)assert.equal(asset.imageUrl,"/controlled-"+asset.id+".png");
});

test("上传成品保持原图，主参考图仍需生成并保留输入",async context=>{
 const uploaded={id:"lin",kind:"character",name:"林夏",description:"短发",assetId:91,imageUrl:"/upload.png",imageSource:"UPLOAD"};
 const referenced={id:"chen",kind:"character",name:"陈默",description:"黑衣",mainReferenceAssetId:92,mainReferenceImageUrl:"/reference.png"};
 const state=await setup(context,{assets:[uploaded,referenced],autoFill:true});
 assert.deepEqual(missingAssetGenerationOrder(state.document.value.assets).map(a=>a.id),["chen"]);
 state.deliver(["lin","chen"]);await waitFor(()=>state.document.value.assets[1].imageSource==="GENERATED");
 assert.deepEqual(state.document.value.assets[0],uploaded);assert.deepEqual(state.calls.adopt,["chen"]);
 assert.equal(state.document.value.assets[1].mainReferenceAssetId,92);assert.equal(state.document.value.assets[1].mainReferenceImageUrl,"/reference.png");
});

test("统一制作三类设定完成后自动固定，逐项活动使用真实名称与状态",async context=>{
  const state=await setup(context,{autoFill:true,autoLock:true});
  await state.pipeline.start();
  assert.deepEqual(state.calls.prepare[0].map(a=>a.kind),["character","character","scene","prop"]);
  assert.equal(state.pipeline.activity.value.find(a=>a.id==="scene").state,"RUNNING");
  state.deliver(["main","look","scene","prop"]);
  await waitFor(()=>state.calls.complete===1);
  assert.ok(state.document.value.assets.every(a=>a.identityLocked===true&&a.imageSource==="GENERATED"));
  assert.ok(state.pipeline.activity.value.every(a=>a.state==="DONE"));
  assert.equal(state.calls.prepare.length,1);
});

test("人物制作中可加入场景物品，等待同一已提交批次且重复点击不重复请求",async context=>{
  const state=await setup(context,{autoLock:true});
  const find=id=>state.document.value.assets.find(a=>a.id===id);
  await state.pipeline.start([find("main")]);
  await state.pipeline.enqueue([find("scene"),find("prop")]);
  await state.pipeline.enqueue([find("scene"),find("prop")]);
  assert.equal(state.calls.prepare.length,1);assert.equal(state.pipeline.total.value,3);
  assert.equal(state.pipeline.activity.value.find(a=>a.id==="scene").state,"QUEUED");
  state.deliver(["main"]);await waitFor(()=>state.calls.prepare.length===2);
  assert.deepEqual(state.calls.prepare[1].map(a=>a.id),["scene","prop"]);
  state.deliver(["scene","prop"]);await waitFor(()=>state.calls.complete===1);
  assert.equal(state.pipeline.completed.value,3);assert.equal(state.calls.prepare.length,2);
  assert.equal(state.pipeline.activity.value.find(a=>a.id==="main").state,"DONE");
});

test("队列之外完成的图片自动回填并固定，不覆盖用户上传图",async context=>{
  const list=assets().filter(a=>a.id!=="look");list[0]={...list[0],assetId:80,imageUrl:"/user.png",imageSource:"UPLOAD"};
  const state=await setup(context,{assets:list,autoFill:true,autoLock:true});
  state.deliver(["scene","prop"]);
  await waitFor(()=>state.document.value.assets.filter(a=>a.kind!=="character").every(a=>a.identityLocked));
  assert.equal(state.document.value.assets[0].imageUrl,"/user.png");assert.equal(state.calls.prepare.length,0);
});

test("没有缺失设定时完成空队列，重开不能把自身写出的完成记录判为损坏",async context=>{
  const finished={...assets()[1],assetId:91,imageUrl:"/owned.png",imageSource:"UPLOAD"};
  const state=await setup(context,{assets:[finished]});
  assert.equal(await state.pipeline.start(),true);assert.equal(state.calls.prepare.length,0);
  const key="vimix.studio.asset-pipeline.v1:1:8",raw=state.storage.get(key);
  assert.equal(JSON.parse(raw).state,"COMPLETED");
  const reopened=await setup(context,{assets:[finished],initialStorage:[[key,raw]]});await settle();
  assert.equal(reopened.pipeline.storageBlocked.value,false);assert.equal(reopened.pipeline.error.value,"");
  assert.equal(reopened.pipeline.hasPending.value,false);assert.equal(reopened.calls.prepare.length,0);
});

test("兼容旧版已完成空currentWave记录，保留原任务和队列内容而不自动生成",async context=>{
  const finished={...assets()[1],assetId:91,imageUrl:"/owned.png",imageSource:"GENERATED"};
  const journal={version:1,ownerId:1,projectId:8,id:"completed-existing",sourceScript:"林夏拿起信。",visualStyle:"电影写实",state:"COMPLETED",autoLock:false,
    items:[{id:finished.id,signature:assetWorkflowSignature(finished),state:"DONE"}],waves:[[finished.id]],currentWave:[],message:""};
  const key="vimix.studio.asset-pipeline.v1:1:8",raw=JSON.stringify(journal);
  const state=await setup(context,{assets:[finished],initialStorage:[[key,raw]]});await settle();
  assert.equal(state.pipeline.storageBlocked.value,false);assert.equal(state.pipeline.hasPending.value,false);
  assert.equal(state.pipeline.completed.value,1);assert.equal(state.calls.prepare.length,0);
  assert.equal(state.storage.get(key),raw,"只读恢复兼容不能改写原记录");
});

test("不确定及真正损坏的本机队列保留原文，不通过放宽空数组校验发起重复生成",async context=>{
  const key="vimix.studio.asset-pipeline.v1:1:8";
  for(const raw of ["{broken",JSON.stringify({version:99,ownerId:1,projectId:8,items:[],waves:[],currentWave:[]}),JSON.stringify({version:1,ownerId:9,projectId:8,items:[],waves:[],currentWave:[]})]){
    const state=await setup(context,{initialStorage:[[key,raw]]});await settle();
    assert.equal(state.pipeline.storageBlocked.value,true);assert.equal(state.storage.get(key),raw);
    assert.equal(await state.pipeline.start(),false);assert.equal(state.calls.prepare.length,0);
  }
});

const sixSettings=()=>[...assets(),{id:"station",kind:"scene",name:"公交站",description:"靠近场馆的公交站"},{id:"note",kind:"prop",name:"纸条",description:"对折的白纸"}];
const completedFour=["main","look","scene","prop"],missingTwo=["station","note"];
const pipelineStorageKey="vimix.studio.asset-pipeline.v1:1:8";
function savedSixSettingsWithStaleJournal(){
 const authored=sixSettings();
 const saved=authored.map((asset,index)=>({...asset,assetId:200+index,imageUrl:`/owned-${asset.id}.png`,imageCandidateId:500+index,imageSource:"GENERATED",identityLocked:true}));
 const journal={version:1,ownerId:1,projectId:8,id:"saved-six-stale-five",sourceScript:"林夏拿起信。",visualStyle:"电影写实",state:"PAUSED",autoLock:true,
  items:saved.map(asset=>({id:asset.id,state:asset.id==="station"?"REQUESTED":"DONE",signature:assetWorkflowSignature(asset.id==="station"?authored.find(item=>item.id===asset.id):asset)})),
  waves:[authored.map(asset=>asset.id)],currentWave:["station"],message:"部分设定图未生成成功，已完成的设定保留"};
 return{authored,saved,journal,initialStorage:[[pipelineStorageKey,JSON.stringify(journal)]]};
}

test("重开已保存六项设定时自动校正旧5/6队列，仅更新本机状态而不重复生成或保存项目",async context=>{
 const fixture=savedSixSettingsWithStaleJournal(),state=await setup(context,{assets:fixture.saved,initialStorage:fixture.initialStorage,autoFill:true,autoLock:true});
 await waitFor(()=>!state.pipeline.hasPending.value);
 assert.equal(state.pipeline.completed.value,6);assert.equal(state.pipeline.total.value,6);assert.equal(state.pipeline.running.value,false);
 assert.equal(state.pipeline.inputsCurrent.value,true);assert.equal(state.pipeline.error.value,"");assert.equal(state.pipeline.storageBlocked.value,false);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.assets)),fixture.saved);
 assert.deepEqual(state.calls.prepare,[]);assert.deepEqual(state.calls.adopt,[]);assert.deepEqual(state.calls.recover,[]);assert.equal(state.calls.save,0);
 const reconciled=JSON.parse(state.storage.get(pipelineStorageKey));assert.equal(reconciled.id,fixture.journal.id);assert.equal(reconciled.state,"COMPLETED");
 assert.ok(reconciled.items.every(item=>item.state==="DONE"));assert.equal(reconciled.currentWave,undefined);assert.equal(reconciled.message,"");
});

test("项目刷新收到最后一张已保存设定图会将5/6自动校正6/6，继续操作不重新提交",async context=>{
 const fixture=savedSixSettingsWithStaleJournal(),before=fixture.saved.map(asset=>asset.id==="station"?fixture.authored.find(item=>item.id===asset.id):asset);
 const state=await setup(context,{assets:before,initialStorage:fixture.initialStorage,autoFill:true,autoLock:true});
 assert.equal(state.pipeline.completed.value,5);assert.equal(state.pipeline.hasPending.value,true);
 state.document.value={...state.document.value,assets:fixture.saved};await waitFor(()=>!state.pipeline.hasPending.value);
 assert.equal(state.pipeline.completed.value,6);assert.equal(state.pipeline.inputsCurrent.value,true);assert.equal(state.pipeline.error.value,"");
 await state.pipeline.resume();state.generation.generatingIds.value=[];await settle();
 assert.deepEqual(state.calls.prepare,[]);assert.deepEqual(state.calls.adopt,[]);assert.deepEqual(state.calls.recover,[]);assert.equal(state.calls.save,0);
 assert.equal(state.calls.complete,1);assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.assets)),fixture.saved);
});

test("旧队列已完成但设定未锁定时，单独重新生成的新候选仍会免费回填保存",async context=>{
 const finished={...assets()[1],assetId:200,imageUrl:"/owned-main.png",imageCandidateId:500,imageSource:"GENERATED",identityLocked:false};
 const journal={version:1,ownerId:1,projectId:8,id:"completed-unlocked",sourceScript:"林夏拿起信。",visualStyle:"电影写实",state:"COMPLETED",autoLock:false,
  items:[{id:finished.id,state:"DONE",signature:assetWorkflowSignature(finished)}],waves:[[finished.id]],message:""};
 const state=await setup(context,{assets:[finished],initialStorage:[[pipelineStorageKey,JSON.stringify(journal)]],autoFill:true,autoLock:false});
 assert.equal(state.pipeline.hasPending.value,false);state.deliver(["main"]);
 await waitFor(()=>state.calls.save===1);await settle();
 const updated=state.document.value.assets[0];assert.equal(updated.imageCandidateId,result("main").candidateId);
 assert.equal(updated.assetId,1109);assert.equal(updated.imageUrl,"/controlled-main.png");assert.equal(updated.identityLocked,false);
 assert.deepEqual(state.calls.adopt,["main"]);assert.deepEqual(state.calls.prepare,[]);assert.equal(state.calls.save,1);
 assert.equal(state.pipeline.hasPending.value,false);assert.equal(state.pipeline.completed.value,1);assert.equal(state.pipeline.inputsCurrent.value,true);
 const saved=JSON.parse(state.storage.get(pipelineStorageKey));assert.equal(saved.id,journal.id);assert.equal(saved.state,"COMPLETED");
 assert.equal(saved.items[0].signature,assetWorkflowSignature(updated));
});

test("等待项目完成加载与同步后才用六张成品校正旧队列，不把未保存草稿当作交付",async context=>{
 const fixture=savedSixSettingsWithStaleJournal(),state=await setup(context,{assets:fixture.saved,initialStorage:fixture.initialStorage,ready:false,autoFill:true});
 state.document.value={...state.document.value};await settle();await settle();
 assert.equal(state.pipeline.completed.value,5);assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.calls.complete,0);
 assert.equal(state.storage.get(pipelineStorageKey),fixture.initialStorage[0][1]);
 state.ready.value=true;await waitFor(()=>!state.pipeline.hasPending.value);
 assert.equal(state.pipeline.completed.value,6);assert.equal(state.calls.complete,1);assert.equal(state.calls.save,0);
 assert.deepEqual(state.calls.prepare,[]);assert.deepEqual(state.calls.adopt,[]);
 state.ready.value=false;await settle();state.ready.value=true;await settle();assert.equal(state.calls.complete,1);
});

test("六张成品校正旧队列时本机存储失败会回滚完成状态，保留原队列且不发起生成",async context=>{
 const fixture=savedSixSettingsWithStaleJournal(),state=await setup(context,{assets:fixture.saved,initialStorage:fixture.initialStorage,failStorage:true});
 await settle();assert.equal(state.pipeline.storageBlocked.value,true);assert.equal(state.pipeline.completed.value,5);assert.equal(state.pipeline.hasPending.value,true);
 assert.match(state.pipeline.error.value,/无法保存/);assert.equal(state.calls.complete,0);assert.equal(state.storage.get(pipelineStorageKey),fixture.initialStorage[0][1]);
 assert.equal(await state.pipeline.resume(),false);assert.deepEqual(state.calls.prepare,[]);assert.deepEqual(state.calls.adopt,[]);assert.equal(state.calls.save,0);
});

for(const [label,edit]of[
 ["待完成项描述",document=>{document.assets.find(asset=>asset.id==="station").description="用户改成白天的车站";}],
 ["已完成项描述",document=>{document.assets.find(asset=>asset.id==="main").description="用户改成白发青年";}],
 ["主参考图",document=>{Object.assign(document.assets.find(asset=>asset.id==="station"),{mainReferenceAssetId:900,mainReferenceImageUrl:"/new-reference.png"});}],
 ["用户手动更换成品图",document=>{Object.assign(document.assets.find(asset=>asset.id==="station"),{assetId:901,imageUrl:"/library-station.png",imageSource:"LIBRARY"});}],
 ["剧本",document=>{document.script="林夏在新车站等车。";}],
 ["画风",document=>{document.settings.visualStyle="国风3D动漫";}],
])test(`自动校正完成状态仍严格保护${label}变化，不把不同输入的六张图当作原任务完成`,async context=>{
 const fixture=savedSixSettingsWithStaleJournal(),state=await setup(context,{assets:fixture.saved,initialStorage:fixture.initialStorage,configureDocument:edit});
 const changed=JSON.parse(JSON.stringify(state.document.value));state.document.value={...state.document.value};await settle();await settle();
 assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.pipeline.completed.value,5);assert.equal(state.pipeline.inputsCurrent.value,false);
 assert.equal(await state.pipeline.resume(),false);assert.match(state.pipeline.error.value,/变化/);
 assert.deepEqual(state.calls.prepare,[]);assert.deepEqual(state.calls.adopt,[]);assert.deepEqual(state.calls.recover,[]);assert.equal(state.calls.save,0);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value)),changed);
});

test("最后一项只有预览地址而没有已绑定素材时保持5/6，不能提前显示完成",async context=>{
 const fixture=savedSixSettingsWithStaleJournal(),unfinished=fixture.saved.map(asset=>asset.id==="station"?{...asset,assetId:undefined,imageUrl:"/temporary-preview.png"}:asset);
 const state=await setup(context,{assets:unfinished,initialStorage:fixture.initialStorage,autoFill:true});
 state.document.value={...state.document.value};await settle();await settle();
 assert.equal(state.pipeline.completed.value,5);assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.calls.complete,0);
 assert.deepEqual(state.calls.prepare,[]);assert.deepEqual(state.calls.adopt,[]);assert.equal(JSON.parse(state.storage.get(pipelineStorageKey)).state,"PAUSED");
});

test("最后一张设定图仍在保存时保持制作中，保存成功后才通知完成",async context=>{
 const saved=deferred();let saves=0;
 const state=await setup(context,{assets:[assets()[1]],autoFill:true,autoLock:true,save:async()=>++saves===1?true:saved.promise});
 await state.pipeline.start();state.deliver(["main"]);await waitFor(()=>state.calls.save===2);
 state.document.value={...state.document.value};await settle();await settle();
 assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.calls.complete,0);assert.equal(state.pipeline.running.value,true);
 saved.resolve(true);await waitFor(()=>!state.pipeline.hasPending.value);
 assert.equal(state.calls.complete,1);assert.equal(state.calls.prepare.length,1);assert.deepEqual(state.calls.adopt,["main"]);
});

test("最后一张设定图保存失败后不能被自动校正绕过，继续时先保存且沿用原结果零重复生成",async context=>{
 let saves=0,allowSave=false;
 const state=await setup(context,{assets:[assets()[1]],autoFill:true,autoLock:true,save:async()=>++saves===1||allowSave});
 await state.pipeline.start();state.deliver(["main"]);await waitFor(()=>!state.pipeline.running.value);
 assert.match(state.pipeline.error.value,/同步/);assert.equal(state.calls.complete,0);assert.equal(state.pipeline.hasPending.value,true);
 state.document.value={...state.document.value};state.generation.generatingIds.value=[];await settle();await settle();
 assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.calls.complete,0);
 assert.equal(await state.pipeline.resume(),false);assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.calls.complete,0);
 allowSave=true;assert.equal(await state.pipeline.resume(),true);await waitFor(()=>!state.pipeline.hasPending.value);
 assert.equal(state.calls.complete,1);assert.equal(state.calls.prepare.length,1);assert.deepEqual(state.calls.adopt,["main"]);
});

async function waitTimed(predicate){
 const until=Date.now()+1000;
 while(!predicate()&&Date.now()<until){await settle();await new Promise(resolve=>setTimeout(resolve,2));}
 assert.ok(predicate(),"等待真实队列定时核实边界超时");
}

test("六项设定交付四项后，另两项结果未知显示核实中且不重复生成",async context=>{
 const state=await setup(context,{assets:sixSettings(),autoLock:true});await state.pipeline.start();
 state.deliver(completedFour);await waitFor(()=>state.pipeline.completed.value===4);
 state.generation.verifyingIds.value=[...missingTwo];await settle();await settle();
 assert.equal(state.pipeline.running.value,true);assert.equal(state.pipeline.total.value,6);
 for(const id of completedFour)assert.equal(state.pipeline.activity.value.find(item=>item.id===id).state,"DONE");
 for(const id of missingTwo)assert.equal(state.pipeline.activity.value.find(item=>item.id===id).state,"VERIFYING");
 assert.equal(state.calls.prepare.length,1);assert.deepEqual(state.calls.recover,[]);
});

test("4/6终态超时先免费找回原图片，成功后自动固定剩余项而不新建生成批次",async context=>{
 const state=await setup(context,{assets:sixSettings(),autoLock:true,recover:async(automatic,generation)=>{
  assert.equal(automatic,true);generation.availableResults.value={...generation.availableResults.value,...Object.fromEntries(missingTwo.map(id=>[id,result(id)]))};
  generation.recoverable.value=false;generation.recoveryBlocked.value=false;generation.finishedWithoutResultIds.value=[];return true;
 }});await state.pipeline.start();state.deliver(completedFour);await waitFor(()=>state.pipeline.completed.value===4);
 const retained=JSON.parse(JSON.stringify(state.document.value.assets.filter(asset=>completedFour.includes(asset.id))));
 state.generation.generatingIds.value=[];state.generation.finishedWithoutResultIds.value=[...missingTwo];state.generation.recoverable.value=true;
 await waitFor(()=>state.pipeline.completed.value===6&&!state.pipeline.running.value);
 assert.deepEqual(state.calls.recover,[true]);assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.adopt.length,6);assert.equal(state.calls.complete,1);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.assets.filter(asset=>completedFour.includes(asset.id)))),retained);
 assert.ok(state.document.value.assets.every(asset=>asset.identityLocked&&asset.imageSource==="GENERATED"));
});

test("原设定图片找回仍待核实时保留四项完成结果，继续操作不重新生成未知请求",async context=>{
 const state=await setup(context,{assets:sixSettings(),recover:async(_automatic,generation)=>{generation.recoveryBlocked.value=true;generation.verifyingIds.value=[...missingTwo];return false;}});
 await state.pipeline.start();state.deliver(completedFour);await waitFor(()=>state.pipeline.completed.value===4);
 state.generation.generatingIds.value=[];state.generation.finishedWithoutResultIds.value=[...missingTwo];state.generation.recoverable.value=true;
 await waitFor(()=>state.calls.recover.length===1);await settle();await settle();
 assert.equal(state.pipeline.completed.value,4);assert.equal(state.calls.prepare.length,1);
 if(state.pipeline.running.value)state.pipeline.stop();
 await state.pipeline.resume();await settle();
 assert.equal(state.calls.prepare.length,1,"未知原请求的继续不能创建第二次收费生成");assert.equal(state.pipeline.completed.value,4);
});

test("4/6明确失败且无可找回原请求时等待用户继续，仅重新提交剩余两项",async context=>{
 const state=await setup(context,{assets:sixSettings(),autoLock:true,prepare:async(selected,generation)=>{
  generation.generatingIds.value=selected.map(asset=>asset.id);generation.finishedWithoutResultIds.value=[];
 }});await state.pipeline.start();state.deliver(completedFour);await waitFor(()=>state.pipeline.completed.value===4);
 const retained=JSON.parse(JSON.stringify(state.document.value.assets.filter(asset=>completedFour.includes(asset.id))));
 state.generation.generatingIds.value=[];state.generation.finishedWithoutResultIds.value=[...missingTwo];
 await waitFor(()=>!state.pipeline.running.value);await settle();await settle();
 assert.equal(state.pipeline.completed.value,4);assert.equal(state.calls.prepare.length,1,"终态失败不自动授权第二次生成");assert.deepEqual(state.calls.recover,[]);
 assert.match(state.pipeline.error.value,/未生成成功|未完成|失败/);
 assert.equal(await state.pipeline.resume(),true);
 assert.equal(state.calls.prepare.length,2);assert.deepEqual(state.calls.prepare[1].map(asset=>asset.id),missingTwo);
 assert.deepEqual(JSON.parse(JSON.stringify(state.document.value.assets.filter(asset=>completedFour.includes(asset.id)))),retained);
 assert.equal(state.calls.adopt.length,4);state.deliver(missingTwo);await waitFor(()=>state.pipeline.completed.value===6&&!state.pipeline.running.value);
 assert.equal(state.calls.prepare.length,2);assert.equal(state.calls.complete,1);
});

for(const failure of ["false","throw"])test(`设定队列连续三次${failure}读取失败后暂停自动刷新，保留原批次和完成项`,async context=>{
 let failEnabled=false,failedReads=0;const state=await setup(context,{assets:sixSettings(),pollIntervalMs:2,refresh:async()=>{
  if(!failEnabled)return true;failedReads++;if(failure==="throw")throw Error("连接暂不可用");return false;
 }});await state.pipeline.start();state.deliver(completedFour);await waitFor(()=>state.pipeline.completed.value===4);
 failEnabled=true;
 await waitTimed(()=>!state.pipeline.running.value);
 assert.equal(failedReads,3);assert.equal(state.pipeline.hasPending.value,true);assert.equal(state.pipeline.completed.value,4);assert.equal(state.calls.prepare.length,1);
 assert.match(state.pipeline.error.value,/读取|核实|连接/);
 const reads=state.calls.refresh;await new Promise(resolve=>setTimeout(resolve,15));assert.equal(state.calls.refresh,reads,"暂停后不应继续无限读取");
});

test("设定队列一次成功核实会重置连续读取失败次数，不累计间隔失败误暂停",async context=>{
 const pattern=[true,false,false,true,false,false,true];let reads=0;
 const state=await setup(context,{assets:sixSettings(),pollIntervalMs:2,refresh:async()=>pattern[reads++]??true});await state.pipeline.start();
 await waitTimed(()=>reads>=7);assert.equal(state.pipeline.running.value,true);assert.equal(state.pipeline.error.value,"");assert.equal(state.calls.prepare.length,1);
});
