import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, ref } from "vue";
import { componentServer, mountComponent, settle } from "./helpers/component-host.mjs";
const server = await componentServer(resolve(import.meta.dirname, "..")); after(() => server.close());
const { useStudioGeneration } = await server.ssrLoadModule("/src/composables/use-studio-generation.ts");
const { emptyStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { assetWorkflowSignature } = await server.ssrLoadModule("/src/creation/asset-workflow.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
const flush = async () => { for (let i = 0; i < 5; i++) await settle(); };
const makeAssets = () => [{ id: "main", kind: "character", name: "林夏", description: "黑发青年", assetId: 10, imageUrl: "/user-main.png" },
  { id: "look", kind: "character", name: "林夏雨夜", description: "蓝色雨衣", identityId: "main", lookStage: "雨夜", assetId: 11, imageUrl: "/user-look.png" },
  { id: "scene", kind: "scene", name: "咖啡店", description: "临街空间" }, { id: "prop", kind: "prop", name: "杯子", description: "白色瓷杯" }];
function planFixture(id, input, projectId) {
  const shots = input.items.map((item, position) => ({ id: id * 1000 + position + 1, planVersionId: id, shotNo: position + 1, prompt: item.prompt }));
  return { plan: { id, projectId, outputKind: "IMAGE", status: "DRAFT", aspectRatio: input.aspectRatio }, shots,
    shotAssets: Object.fromEntries(shots.map((shot, position) => [shot.id, input.items[position].referenceAssetIds])),
    studioAssetItems:Object.fromEntries(shots.map((shot,index)=>[shot.id,{shotId:shot.id,assetKey:input.items[index].assetKey,aspectRatio:input.items[index].aspectRatio,
      identitySourceShotId:input.items[index].identitySourceKey ? shots[input.items.findIndex(item=>item.assetKey===input.items[index].identitySourceKey)].id : null}])) };
}
const candidate = (id, planId, shotId, extra = {}) => ({ candidateId: id, kind: "IMAGE", title: "真实候选", status: "AVAILABLE", taskStatus: "SUCCEEDED", planVersionId: planId, shotId, shotNo: 1,
  previewUrl: "/real-" + id + ".webp", thumbnailUrl: null, generatedAt: "2026-10-27T12:00:00Z", expiresAt: "2099-01-01T00:00:00Z", isDev: false, ...extra });
const taskMessage = (planId, status, candidates = []) => ({ id: 80, createdAt: "2026-10-27T12:00:00Z", task: { id: 90, planVersionId: planId, generationStage: "IMAGES", status, taskType: "GENERATE", candidates, steps: [], isDev: false }, chatTask: null });

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "generation-test"], ...(overrides.initialStorage || [])]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), revision = ref(3), document = ref({ ...emptyStudio(), assets: overrides.assets || makeAssets() });
  const calls = { prepare: [], plan: [], messages: [], history: [], quote: [], confirm: [], saveCandidate: [], moveWork: [], asset: [], save: 0, changed: 0, errors: [] }, savedPlans = new Map();
  const projections = { messages: [], history: [], total: 0 };
  const transport = {
    ...(overrides.assetPlans ? {assetPlans:overrides.assetPlans} : {}),
    ...(overrides.recoverResults ? {recoverResults:overrides.recoverResults} : {}),
    async prepare(id, input, signal) { calls.prepare.push({ id, input: structuredClone(input), signal });
      const plan = overrides.prepare ? await overrides.prepare(id, input, signal, calls) : planFixture(200 + calls.prepare.length, input, id);
      savedPlans.set(plan.plan.id, plan); return plan; },
    async plan(id, signal) { calls.plan.push({ id, signal }); return savedPlans.get(id); },
    async messages(id, signal) { calls.messages.push({ id, signal }); return overrides.messages ? overrides.messages(id, signal, calls) : projections.messages; },
    async history(id, page, signal) { calls.history.push({ id, page, signal }); return overrides.history ? overrides.history(id, page, signal, calls) : { candidates: projections.history, total: projections.total }; },
    async quote(id, stage, signal) { calls.quote.push({ id, stage, signal });
      return overrides.quote ? overrides.quote(id, stage, signal, calls) : { planVersionId: id, stage, blockers: [], shortfallMicro: "0", totalMicro: "1000",
        lines: [{ kind: "IMAGE", modelId: 10 }], units: savedPlans.get(id).shots.map(shot => ({ stepType: "IMAGE", shotId: shot.id })) }; },
    async confirm(...args) { calls.confirm.push({ args: JSON.parse(JSON.stringify(args)), stored: JSON.parse(storage.get("vimix.studio.asset-plans.v1:1:8")) });
      return overrides.confirm ? overrides.confirm(args, calls) : { id: 901, status: "QUEUED", planVersionId: args[0] }; },
    async saveCandidate(id) { calls.saveCandidate.push(id); return overrides.saveCandidate ? overrides.saveCandidate(id) : { id: 1201, workType: "IMAGE", projectId: 8, isDev: false }; },
    async moveWork(id) { calls.moveWork.push(id); return overrides.moveWork ? overrides.moveWork(id) : { id: 2201 }; },
    async asset(id) { calls.asset.push(id); return overrides.asset ? overrides.asset(id) : { asset: { id, assetType: "IMAGE", url: "/saved-user-asset.webp" } }; },
  };
  let generation;
  const Harness = defineComponent({ setup() {
    generation = useStudioGeneration({ ownerId, projectId, revision, document, transport, pollIntervalMs: 0,
      save: async () => { calls.save++; const ok = overrides.save ? await overrides.save() : true; if (ok) revision.value++; return ok; },
      onError: message => calls.errors.push(message), onChanged: () => { calls.changed++; } }); return () => null;
  } });
  await mountComponent(context, Harness, {});
  return { generation, ownerId, projectId, revision, document, calls, savedPlans, projections, storage };
}

test("固定设定不能生成或替换图片，锁定检查在保存和报价前执行", async context => {
  const state = await setup(context, { assets: [{ ...makeAssets()[0], identityLocked: true }] });
  await state.generation.prepare(state.document.value.assets);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.match(state.generation.error.value, /先解锁/);
});

function finishedAssetJournal(assets, planId = 201) {
  return [["vimix.studio.asset-plans.v1:1:8", JSON.stringify({ batches: [{ planId, kind: assets[0].kind,
    signature: "a".repeat(64), phase: "FINISHED", createdAt: "2026-10-30T05:00:00Z",
    shotToAsset: Object.fromEntries(assets.map((asset, index) => [planId * 1000 + index + 1, asset.id])),
    shotNos: Object.fromEntries(assets.map((asset, index) => [planId * 1000 + index + 1, index + 1])),
    assetSignatures: Object.fromEntries(assets.map(asset => [asset.id, assetWorkflowSignature(asset)])),
  }] })]];
}

test("六项当前成品已绑定时，旧失败任务及缺失历史不再误报未交付，重新进入仅核实不提交", async context => {
  const original = [
    { id: "actor-a", kind: "character", name: "演员甲", description: "短发青年" },
    { id: "actor-b", kind: "character", name: "演员乙", description: "长发青年" },
    { id: "door", kind: "scene", name: "场馆后门", description: "夜晚的场馆后门" },
    { id: "station", kind: "scene", name: "公交站", description: "场馆附近的公交站" },
    { id: "phone", kind: "prop", name: "手机", description: "黑色手机" },
    { id: "paper", kind: "prop", name: "纸条", description: "折叠白纸" },
  ];
  const completed = original.map((asset, index) => ({ ...asset, assetId: 100 + index, imageUrl: `/completed-${index}.webp`,
    imageCandidateId: 700 + index, imageSource: "GENERATED", identityLocked: true }));
  const state = await setup(context, { assets: completed, initialStorage: finishedAssetJournal(original),
    messages: async () => [taskMessage(201, "FAILED")], history: async () => ({ candidates: [], total: 0 }) });
  await state.generation.refreshResults(); await flush();
  assert.deepEqual(state.generation.finishedWithoutResultIds.value, []);
  assert.deepEqual(state.generation.generatingIds.value, []);
  assert.deepEqual(state.generation.verifyingIds.value, []);
  assert.equal(state.generation.resultStatus.value, "");
  assert.equal(state.generation.recoverable.value, false);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.moveWork.length, 0); assert.equal(state.calls.save, 0);
  assert.deepEqual(state.document.value.assets, completed);
  const journal = JSON.parse(state.storage.get("vimix.studio.asset-plans.v1:1:8"));
  assert.equal(journal.batches.length, 1);
  assert.deepEqual(journal.batches[0].assetSignatures, Object.fromEntries(original.map(asset => [asset.id, assetWorkflowSignature(asset)])));
});

test("保留的既有生成图片不能充当本次失败重新生成的交付", async context => {
  const original = { id: "station", kind: "scene", name: "公交站", description: "夜晚公交站", assetId: 100,
    imageUrl: "/previous-station.webp", imageCandidateId: 700, imageSource: "GENERATED", identityLocked: false };
  const state = await setup(context, { assets: [{ ...original }], initialStorage: finishedAssetJournal([original]),
    messages: async () => [taskMessage(201, "FAILED")], history: async () => ({ candidates: [], total: 0 }) });
  await state.generation.refreshResults(); await flush();
  assert.deepEqual(state.generation.finishedWithoutResultIds.value, ["station"]);
  assert.equal(state.generation.availableResults.value.station, undefined);
  assert.equal(state.generation.verifiedResults.value.station, undefined);
  assert.match(state.generation.resultStatus.value, /1 项设定图未交付/);
  assert.deepEqual(state.document.value.assets, [original]);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
});

test("当前已绑定新生成成品且历史尚未投影时，旧UNKNOWN任务不再提示核实或找回", async context => {
  const original = { id: "station", kind: "scene", name: "公交站", description: "夜晚公交站" };
  const current = { ...original, assetId: 102, imageUrl: "/finished-station.webp", imageCandidateId: 702,
    imageSource: "GENERATED", identityLocked: true };
  const unknown = taskMessage(201, "UNKNOWN"); unknown.task.canRecoverResult = true;
  unknown.task.steps = [{ stepNo: 1, shotNo: 1, stepType: "IMAGE", status: "UNKNOWN", errorCode: "RESULT_UNKNOWN", errorMessage: null }];
  const state = await setup(context, { assets: [current], initialStorage: finishedAssetJournal([original]),
    messages: async () => [unknown], history: async () => ({ candidates: [], total: 0 }) });
  await state.generation.refreshResults(); await flush();
  assert.equal(state.generation.availableResults.value.station, undefined);
  assert.deepEqual(state.generation.verifyingIds.value, []);
  assert.deepEqual(state.generation.finishedWithoutResultIds.value, []);
  assert.equal(state.generation.resultStatus.value, "");
  assert.equal(state.generation.recoverable.value, false);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.equal(state.calls.saveCandidate.length, 0); assert.equal(state.calls.moveWork.length, 0); assert.equal(state.calls.save, 0);
  assert.deepEqual(state.document.value.assets, [current]);
});

test("已绑定成品不能掩盖用户修改的设定描述，旧任务结果仍不得用于当前输入", async context => {
  const original = { id: "station", kind: "scene", name: "公交站", description: "夜晚公交站" };
  const current = { ...original, description: "用户改成白天的山间车站", assetId: 100, imageUrl: "/finished-station.webp",
    imageCandidateId: 701, imageSource: "GENERATED", identityLocked: true };
  const state = await setup(context, { assets: [current], initialStorage: finishedAssetJournal([original]),
    messages: async () => [taskMessage(201, "FAILED")],
    history: async () => ({ candidates: [candidate(701, 201, 201001, { status: "SAVED" })], total: 1 }) });
  await state.generation.refreshResults(); await flush();
  assert.deepEqual(state.generation.finishedWithoutResultIds.value, ["station"]);
  assert.equal(state.generation.availableResults.value.station, undefined);
  assert.equal(state.generation.verifiedResults.value.station, undefined);
  assert.equal(state.generation.generatedImages.value.station, undefined);
  assert.match(state.generation.resultStatus.value, /1 项设定图未交付/);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.deepEqual(state.document.value.assets, [current]);
});

test("当前已有更新成品时，旧历史候选不再出现或覆盖，只有相同候选编号可显示为当前结果", async context => {
  const original = { id: "station", kind: "scene", name: "公交站", description: "夜晚公交站" };
  const current = { ...original, assetId: 102, imageUrl: "/newer-station.webp", imageCandidateId: 702,
    imageSource: "GENERATED", identityLocked: true };
  let history = [candidate(701, 201, 201001, { status: "SAVED" })];
  const state = await setup(context, { assets: [current], initialStorage: finishedAssetJournal([original]),
    messages: async () => [taskMessage(201, "FAILED")], history: async () => ({ candidates: history, total: history.length }) });
  await state.generation.refreshResults(); await flush();
  assert.deepEqual(state.generation.finishedWithoutResultIds.value, []);
  assert.equal(state.generation.availableResults.value.station, undefined);
  assert.equal(state.generation.verifiedResults.value.station, undefined);
  assert.equal(await state.generation.adoptResult(state.document.value.assets[0]), null);
  assert.deepEqual(state.calls.saveCandidate, []); assert.deepEqual(state.calls.moveWork, []); assert.deepEqual(state.calls.asset, []);
  assert.deepEqual(state.document.value.assets, [current]);
  history = [...history, candidate(702, 201, 201001, { status: "SAVED", previewUrl: "/newer-station.webp" })];
  await state.generation.refreshResults();
  assert.equal(state.generation.availableResults.value.station.candidateId, 702);
  assert.equal(state.generation.verifiedResults.value.station.candidateId, 702);
  assert.equal(state.generation.generatedImages.value.station, "/newer-station.webp");
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.quote.length, 0); assert.equal(state.calls.confirm.length, 0);
  assert.deepEqual(state.document.value.assets, [current]);
});

test("六项设定四项交付两项受理未知时准确显示待核实，五项交付后只保留真正缺少的一项",async context=>{
 const assets=[
  {id:"actor-a",kind:"character",name:"演员甲",description:"青年短发"},
  {id:"actor-b",kind:"character",name:"演员乙",description:"青年长发"},
  {id:"backdoor",kind:"scene",name:"场馆后门",description:"散场后的场馆后门"},
  {id:"station",kind:"scene",name:"公交站",description:"场馆附近的公交站"},
  {id:"phone",kind:"prop",name:"手机",description:"黑色智能手机"},
  {id:"paper",kind:"prop",name:"纸条",description:"一张折叠白纸"},
 ];
 const recoveryCalls=[],state=await setup(context,{assets,recoverResults:async id=>{recoveryCalls.push(id);throw Error("无供应商任务号，不应提交找回请求");}});
 await state.generation.prepare(state.document.value.assets);const plan=state.savedPlans.get(201);
 const waiting=new Set(["station","paper"]);
 function project(status){
  const delivered=plan.shots.filter(shot=>!waiting.has(plan.studioAssetItems[String(shot.id)].assetKey));
  state.projections.history=delivered.map(shot=>candidate(5000+shot.shotNo,201,shot.id,{shotNo:shot.shotNo}));state.projections.total=delivered.length;
  const message=taskMessage(201,status);message.task.canRecoverResult=false;message.task.recoveryInProgress=false;
  message.task.steps=plan.shots.map(shot=>({stepNo:shot.shotNo,shotNo:shot.shotNo,stepType:"IMAGE",
   status:waiting.has(plan.studioAssetItems[String(shot.id)].assetKey)?status==="PARTIAL"?"FAILED":"UNKNOWN":"SUCCEEDED",
   errorCode:waiting.has(plan.studioAssetItems[String(shot.id)].assetKey)?status==="PARTIAL"?"MEDIA_RECONCILIATION_EXPIRED":"RESULT_UNKNOWN":null,
   errorMessage:null}));state.projections.messages=[message];
 }
 project("UNKNOWN");await state.generation.refreshResults();
 assert.deepEqual(state.generation.verifyingIds.value,["station","paper"]);
 assert.equal(Object.keys(state.generation.verifiedResults.value).length,4);
 assert.match(state.generation.resultStatus.value,/2 项设定图结果待核实，尚不能确认是否已受理或交付/);
 assert.match(state.generation.resultStatus.value,/不重复提交/);
 assert.deepEqual(state.generation.generatingIds.value,["station","paper"],"已交付四项不再被整个pending batch标成处理中");
 assert.deepEqual({...state.generation.latestFailures.value},{});
 assert.deepEqual(state.generation.retryableFailedIds.value,[]);
 assert.deepEqual(state.generation.finishedWithoutResultIds.value,[]);
 assert.equal(state.generation.recoverable.value,false);
 waiting.delete("paper");project("UNKNOWN");await state.generation.refreshResults();
 assert.deepEqual(state.generation.verifyingIds.value,["station"]);
 assert.equal(Object.keys(state.generation.verifiedResults.value).length,5);
 assert.ok(state.generation.verifiedResults.value.paper);
 assert.match(state.generation.resultStatus.value,/1 项设定图结果待核实/);
 assert.deepEqual(state.generation.generatingIds.value,["station"]);
 project("PARTIAL");await state.generation.refreshResults();
 assert.deepEqual(state.generation.verifyingIds.value,[]);
 assert.deepEqual(state.generation.finishedWithoutResultIds.value,["station"]);
 assert.deepEqual(state.generation.generatingIds.value,[]);
 assert.match(state.generation.resultStatus.value,/1 项设定图未交付/);
 assert.match(state.generation.resultStatus.value,/已完成的设定保留/);
 assert.equal(state.generation.recoverable.value,false);
 assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,1);
 assert.equal(state.generation.latestFailures.value.station.errorCode,"MEDIA_RECONCILIATION_EXPIRED");
 assert.deepEqual(state.generation.retryableFailedIds.value,[],"核实到期不授权自动新批次");
 assert.deepEqual(recoveryCalls,[]);assert.equal(state.calls.saveCandidate.length,0);assert.equal(state.calls.moveWork.length,0);
});

const failedStep=(shotNo,code="PROVIDER_UNAVAILABLE",message="上游模型当前过载")=>({stepNo:shotNo,shotNo,stepType:"IMAGE",status:"FAILED",errorCode:code,errorMessage:message});
function projectedImageTask(planId,id,status,steps){const message=taskMessage(planId,status);message.task={...message.task,id,steps};return message;}
function combinedAssetJournal(assets,plans){return[["vimix.studio.asset-plans.v1:1:8",JSON.stringify({batches:plans.flatMap(planId=>JSON.parse(finishedAssetJournal(assets,planId)[0][1]).batches)})]];}

test("最新批次失败不被旧UNKNOWN或旧候选盖住，最新成功候选又优先于滞后的失败投影",async context=>{
 const assets=[{id:"room",kind:"scene",name:"房间",description:"安静房间"}],old=projectedImageTask(201,901,"UNKNOWN",[{stepNo:1,shotNo:1,stepType:"IMAGE",status:"UNKNOWN",errorCode:"RESULT_UNKNOWN",errorMessage:null}]);
 const recent=projectedImageTask(202,902,"FAILED",[failedStep(1,"MEDIA_UPSTREAM_UNAVAILABLE","上游容量暂不可用，本次授权内的有限重试已结束")]);
 let history=[candidate(9000,201,201001,{status:"SAVED"})];
 const state=await setup(context,{assets,initialStorage:combinedAssetJournal(assets,[202,201]),messages:async()=>[recent,old],history:async()=>({candidates:history,total:history.length})});
 await state.generation.refreshResults();
 assert.deepEqual(state.generation.generatingIds.value,[]);assert.deepEqual(state.generation.verifyingIds.value,[]);
 assert.deepEqual(state.generation.finishedWithoutResultIds.value,["room"]);assert.equal(state.generation.availableResults.value.room,undefined);
 assert.equal(state.generation.latestFailures.value.room.taskId,902);assert.equal(state.generation.latestFailures.value.room.planId,202);
 assert.equal(state.generation.latestFailures.value.room.reason,recent.task.steps[0].errorMessage);assert.deepEqual(state.generation.retryableFailedIds.value,[]);
 history=[...history,candidate(8000,202,202001)];await state.generation.refreshResults();
 assert.equal(state.generation.availableResults.value.room.candidateId,8000);assert.deepEqual(state.generation.finishedWithoutResultIds.value,[]);
 assert.deepEqual({...state.generation.latestFailures.value},{});assert.deepEqual(state.generation.generatingIds.value,[]);
 assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.confirm.length,0);
});

test("同方案只采用最新任务和本镜最新IMAGE步骤，成功采用结果不再提示失败或核实",async context=>{
 const assets=[{id:"room",kind:"scene",name:"房间",description:"安静房间"}];
 const old=projectedImageTask(201,901,"UNKNOWN",[{stepNo:1,shotNo:1,stepType:"IMAGE",status:"UNKNOWN",errorCode:"RESULT_UNKNOWN",errorMessage:null}]);
 const recent=projectedImageTask(201,902,"FAILED",[{...old.task.steps[0]}, {...failedStep(1),stepNo:2}]);
 const state=await setup(context,{assets,initialStorage:finishedAssetJournal(assets),messages:async()=>[recent,old]});
 await state.generation.refreshResults();assert.deepEqual(state.generation.generatingIds.value,[]);assert.deepEqual(state.generation.verifyingIds.value,[]);
 assert.equal(state.generation.latestFailures.value.room.taskId,902);assert.equal(state.generation.latestFailures.value.room.stepNo,2);
 assert.deepEqual(state.generation.retryableFailedIds.value,["room"]);
 state.document.value.assets[0]={...state.document.value.assets[0],assetId:502,imageUrl:"/adopted.png",imageCandidateId:703,imageSource:"GENERATED",identityLocked:true};
 await flush();assert.deepEqual(state.generation.generatingIds.value,[]);assert.deepEqual(state.generation.verifyingIds.value,[]);
 assert.deepEqual(state.generation.finishedWithoutResultIds.value,[]);assert.deepEqual({...state.generation.latestFailures.value},{});
 assert.deepEqual(state.generation.retryableFailedIds.value,[]);assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.confirm.length,0);
});

test("重试信息仅来自明确终态未受理白名单，UNKNOWN、到期、后端耗尽和永久错误均不能提供新授权依据",async context=>{
 const assets=[{id:"room",kind:"scene",name:"房间",description:"安静房间"}];
 for(const code of ["PROVIDER_UNAVAILABLE","MEDIA_NOT_SUBMITTED","MEDIA_UPSTREAM_UNAVAILABLE","MEDIA_RECONCILIATION_EXPIRED","RESULT_UNKNOWN","CONTENT_REJECTED","INPUT_INVALID","BALANCE_INSUFFICIENT",null]){
  const message=projectedImageTask(201,901,"FAILED",[failedStep(1,code)]);
  const state=await setup(context,{assets,initialStorage:finishedAssetJournal(assets),messages:async()=>[message]});await state.generation.refreshResults();
  assert.equal(state.generation.latestFailures.value.room.errorCode,code);
  assert.deepEqual(state.generation.retryableFailedIds.value,["PROVIDER_UNAVAILABLE","MEDIA_NOT_SUBMITTED"].includes(code)?["room"]:[],String(code));
  assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.quote.length,0);assert.equal(state.calls.confirm.length,0,"证据本身不发付费任务");
 }
 for(const reason of ["上游账户余额不足","输入参数无效","内容审核未通过","权限认证失败","用户已取消"]){
  const message=projectedImageTask(201,901,"FAILED",[failedStep(1,"PROVIDER_UNAVAILABLE",reason)]);
  const state=await setup(context,{assets,initialStorage:finishedAssetJournal(assets),messages:async()=>[message]});await state.generation.refreshResults();
  assert.equal(state.generation.latestFailures.value.room.reason,reason);assert.deepEqual(state.generation.retryableFailedIds.value,[]);
 }
});

test("失败步骤仍有同任务UNKNOWN或免费找回资格时保留原请求约束，改稿后不把旧失败套给新输入",async context=>{
 const assets=[{id:"room",kind:"scene",name:"房间",description:"安静房间"}];
 const message=projectedImageTask(201,901,"PARTIAL",[failedStep(1)]);message.task.canRecoverResult=true;
 const state=await setup(context,{assets,initialStorage:finishedAssetJournal(assets),messages:async()=>[message]});
 await state.generation.refreshResults();assert.deepEqual(state.generation.retryableFailedIds.value,[]);assert.equal(state.generation.recoveryBlocked.value,true);
 message.task.canRecoverResult=false;message.task.steps.push({stepNo:2,shotNo:2,stepType:"IMAGE",status:"UNKNOWN",errorCode:"RESULT_UNKNOWN",errorMessage:null});
 await state.generation.refreshResults();assert.deepEqual(state.generation.retryableFailedIds.value,[]);
 state.document.value.assets[0].description="用户后来改稿";await flush();assert.deepEqual({...state.generation.latestFailures.value},{});
 assert.deepEqual(state.generation.retryableFailedIds.value,[]);assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.confirm.length,0);
});

test("有原任务找回资格的设定图只免费取回缺失结果，不重新准备报价或确认生成",async context=>{
 const recoveryCalls=[];let state,plan;
 state=await setup(context,{assets:[{id:"room",kind:"scene",name:"房间",description:"白色房间"},{id:"hall",kind:"scene",name:"走廊",description:"安静走廊"}],
  recoverResults:async id=>{
   recoveryCalls.push(id);state.projections.history.push(candidate(6002,201,plan.shots[1].id,{shotNo:2}));state.projections.total=2;
   state.projections.messages[0].task.canRecoverResult=false;
   return {taskId:id,items:[{stepNo:2,status:"RECOVERED",candidateId:6002,message:"已找回原设定图",retrievedAt:"2026-10-30T08:00:00Z",expiresAt:"2099-01-01T00:00:00Z"}]};
  }});
 await state.generation.prepare(state.document.value.assets);plan=state.savedPlans.get(201);
 const message=taskMessage(201,"PARTIAL");message.task.canRecoverResult=true;message.task.recoveryInProgress=false;
 message.task.steps=plan.shots.map((shot,index)=>({stepNo:index+1,shotNo:index+1,stepType:"IMAGE",status:index?"FAILED":"SUCCEEDED",errorCode:index?"MEDIA_RECONCILIATION_EXPIRED":null,errorMessage:null}));
 state.projections.messages=[message];state.projections.history=[candidate(6001,201,plan.shots[0].id)];state.projections.total=1;
 await state.generation.refreshResults();assert.equal(state.generation.recoverable.value,true);
 assert.deepEqual(state.generation.finishedWithoutResultIds.value,["hall"]);
 assert.equal(await state.generation.recoverMissingResults(true),true);
 assert.deepEqual(recoveryCalls,[90]);assert.equal(state.generation.verifiedResults.value.room.candidateId,6001);assert.equal(state.generation.verifiedResults.value.hall.candidateId,6002);
 assert.deepEqual(state.generation.finishedWithoutResultIds.value,[]);assert.deepEqual(state.generation.verifyingIds.value,[]);assert.equal(state.generation.recoverable.value,false);
 assert.equal(state.calls.prepare.length,1);assert.equal(state.calls.quote.length,1);assert.equal(state.calls.confirm.length,1);
 assert.equal(state.calls.saveCandidate.length,0);assert.equal(state.calls.moveWork.length,0);
});

test("人物四视图固定3:4进入真实plan每项快照，切换布局隐藏旧候选",async context=>{
  const state=await setup(context,{assets:[{...makeAssets()[0],layoutStyle:"人物四视图"}]});
  await state.generation.prepare(state.document.value.assets);
  assert.equal(state.calls.prepare[0].input.aspectRatio,"3:4");assert.equal(state.calls.prepare[0].input.items[0].aspectRatio,"3:4");
  assert.match(state.calls.prepare[0].input.items[0].prompt,/3:4\s*竖版/);
  const plan=state.savedPlans.get(201);state.projections.messages=[taskMessage(201,"SUCCEEDED")];state.projections.history=[candidate(1,201,plan.shots[0].id)];
  await state.generation.refreshResults();assert.ok(state.generation.verifiedResults.value.main);
  state.document.value.assets[0].layoutStyle="单图";await flush();assert.equal(state.generation.verifiedResults.value.main,undefined);assert.equal(state.calls.confirm.length,1);
});

test("新批次冻结每项输入，描述或参考变更立即隐藏旧候选，自动队列不采用无签名旧候选", async context => {
  const state = await setup(context); await state.generation.prepare([state.document.value.assets[0]]);
  const plan = state.savedPlans.get(201), image = candidate(1, 201, plan.shots[0].id);
  state.projections.messages = [taskMessage(201, "SUCCEEDED")]; state.projections.history = [image]; state.projections.total = 1;
  await state.generation.refreshResults();
  assert.equal(state.generation.verifiedResults.value.main.candidateId, 1);
  state.document.value.assets[0].description = "用户改了外观"; await flush();
  assert.equal(state.generation.generatedImages.value.main, undefined); assert.equal(state.generation.verifiedResults.value.main, undefined);
  state.document.value.assets[0].description = "黑发青年"; await flush();
  assert.equal(state.generation.verifiedResults.value.main.candidateId, 1);
  const stored = JSON.parse(state.storage.get("vimix.studio.asset-plans.v1:1:8")); delete stored.batches[0].assetSignatures;
  state.storage.set("vimix.studio.asset-plans.v1:1:8", JSON.stringify(stored));
  state.projectId.value = 9; await flush(); state.projectId.value = 8; await flush(); await state.generation.refreshResults();
  assert.equal(state.generation.availableResults.value.main.candidateId, 1);
  assert.equal(state.generation.verifiedResults.value.main, undefined);
});

test("同类批次按依赖排序并保存真实输入，后台报价后立即提交，不弹报价", async context => {
  const state = await setup(context), before = JSON.stringify(state.document.value);
  await state.generation.prepare([state.document.value.assets[1], state.document.value.assets[0]]);
  const input = state.calls.prepare[0].input;
  assert.deepEqual(input.items.map(item => item.assetKey), ["main", "look"]);
  assert.deepEqual(input.items.map(item => item.referenceAssetIds), [[10], [11]]);
  assert.equal(input.items[1].identitySourceKey,"main");
  assert.equal(input.expectedRevision, 4); assert.equal(input.aspectRatio, "2:1");
  assert.match(input.items[1].prompt, /第一张参考图为主角色/); assert.match(input.items[0].prompt, /清晰面部特写/);
  assert.equal(input.kind, undefined); assert.equal(state.generation.planId.value, 201); assert.equal(state.generation.confirmOpen.value, false);
  assert.deepEqual(state.generation.generatingIds.value, ["main", "look"]); assert.equal(state.calls.changed, 1);
  assert.equal(JSON.stringify(state.document.value), before);
  const stored = JSON.parse(state.storage.get("vimix.studio.asset-plans.v1:1:8"));
  assert.deepEqual(Object.values(stored.batches[0].shotToAsset), ["main", "look"]);
  state.generation.confirmOpen.value = false; await state.generation.prepare([state.document.value.assets[1], state.document.value.assets[0]]);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.save, 1); assert.equal(state.calls.plan.length, 0);
  assert.equal(state.calls.quote.length, 1); assert.equal(state.calls.confirm.length, 1);
  const sent = state.calls.confirm[0], pending = sent.stored.batches[0].submission;
  assert.equal(sent.stored.batches[0].phase, "AWAITING");
  assert.deepEqual(sent.args, [201, pending.key, "1000", "IMAGES", [], { imageModelId: 10 }]);
});

test("同batch混合类别各用本项画幅，缺失主身份只冻结一次依赖，重复和无效关联在报价前阻止", async context => {
  const state = await setup(context), assets = state.document.value.assets;
  await state.generation.prepare([assets[0], assets[0]]); assert.match(state.calls.errors.at(-1), /不重复/);
  assets[0].identityId = "look"; await state.generation.prepare([assets[1]]); assert.match(state.calls.errors.at(-1), /主角色关联无效/);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.save, 0);
  delete assets[0].identityId;delete assets[0].assetId;delete assets[0].imageUrl;
  await state.generation.prepare([assets[1],assets[2],assets[3]]);
  assert.deepEqual(state.calls.prepare[0].input.items.map(item=>[item.assetKey,item.identitySourceKey,item.aspectRatio]),
    [["main",undefined,"2:1"],["look","main","2:1"],["scene",undefined,"16:9"],["prop",undefined,"16:9"]]);
  assert.equal(state.calls.confirm.length,1);
});

test("确认后只记录原方案并刷新，任务投影未完成或未知时禁止重复准备", async context => {
  const state = await setup(context); await state.generation.prepare([state.document.value.assets[0]]);
  state.generation.confirmed(); state.generation.confirmed(); await state.generation.refreshResults();
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.changed, 1); assert.equal(state.generation.confirmOpen.value, false);
  assert.deepEqual(state.generation.generatingIds.value, ["main"]);
  await state.generation.prepare([state.document.value.assets[0]]); assert.equal(state.calls.prepare.length, 1); assert.match(state.calls.errors.at(-1), /批次已确认/);
  state.projections.messages = [taskMessage(201, "UNKNOWN")]; await state.generation.refreshResults();
  await state.generation.prepare([state.document.value.assets[0]]); assert.match(state.calls.errors.at(-1), /原任务结果正在核实/);
  state.projections.messages = [taskMessage(201, "FAILED")]; await state.generation.refreshResults();
  assert.deepEqual(state.generation.generatingIds.value, []);
});

test("真实候选严格对应plan和shot，AVAILABLE/SAVED才显示，不写回用户素材或展示开发图", async context => {
  const assets = Array.from({ length: 6 }, (_, index) => ({ id: "person" + index, kind: "character", name: "角色" + index, description: "原设定" }));
  const state = await setup(context, { assets }); await state.generation.prepare(state.document.value.assets);
  const plan = state.savedPlans.get(201);
  state.projections.messages = [taskMessage(201, "SUCCEEDED")];
  const real = [candidate(1, 201, plan.shots[0].id), candidate(2, 201, plan.shots[1].id, { status: "SAVED" }),
    candidate(3, 201, plan.shots[2].id, { status: "PENDING" }), candidate(4, 201, plan.shots[3].id, { status: "DISCARDED" }),
    candidate(5, 201, plan.shots[4].id, { status: "EXPIRED" }), candidate(6, 201, plan.shots[5].id, { isDev: true })];
  state.projections.total = 6;
  state.projections.history = real;
  await state.generation.refreshResults();
  assert.deepEqual({ ...state.generation.generatedImages.value }, { person0: "/real-1.webp", person1: "/real-2.webp" });
  assert.equal(state.document.value.assets.some(asset => asset.assetId || asset.imageUrl), false);
  assert.deepEqual(state.generation.generatingIds.value, []);
});

test("历史结果跨12条分页读取并在找到本批所有镜头后停止", async context => {
  let actual = null;
  const state = await setup(context, { history: async (id, page) => ({ candidates: page === 1 ? Array.from({ length: 12 }, (_, index) => candidate(100 + index, 999, 999001)) : [actual], total: actual ? 120 : 0 }) });
  await state.generation.prepare([state.document.value.assets[0]]); await state.generation.refreshResults(); actual = candidate(1, 201, state.savedPlans.get(201).shots[0].id);
  state.generation.confirmed(); await state.generation.refreshResults();
  assert.deepEqual(state.calls.history.slice(-2).map(call => call.page), [1, 2]); assert.equal(state.generation.generatedImages.value.main, "/real-1.webp");
});

test("本机映射按账号项目恢复，重新进入只读取原任务和真实候选", async context => {
  const state = await setup(context); await state.generation.prepare([state.document.value.assets[0]]);
  state.generation.confirmed(); await state.generation.refreshResults();
  state.projections.messages = [taskMessage(201, "SUCCEEDED")]; state.projections.history = [candidate(1, 201, state.savedPlans.get(201).shots[0].id)]; state.projections.total = 1;
  state.projectId.value = 9; await flush(); assert.deepEqual({ ...state.generation.generatedImages.value }, {});
  state.projectId.value = 8; await flush(); await state.generation.refreshResults();
  assert.equal(state.generation.generatedImages.value.main, "/real-1.webp"); assert.equal(state.calls.prepare.length, 1);
  state.ownerId.value = 2; await flush(); assert.deepEqual({ ...state.generation.generatedImages.value }, {}); assert.equal(state.generation.planId.value, null);
});

test("并发准备只创建一份方案，保存或准备期间编辑保留草稿并不打开旧报价", async context => {
  const gate = deferred(), started = deferred(); const state = await setup(context, { save: async () => { started.resolve(); return gate.promise; } });
  const first = state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.generation.prepare([state.document.value.assets[0]]),first); await started.promise;
  assert.equal(state.generation.busy.value, true); assert.equal(state.calls.save, 1);
  state.document.value.assets[0].description = "用户最新改写"; gate.resolve(true); await first;
  assert.equal(state.calls.save, 1); assert.equal(state.calls.prepare.length, 0); assert.equal(state.generation.confirmOpen.value, false);
  assert.equal(state.document.value.assets[0].description, "用户最新改写"); assert.match(state.calls.errors.at(-1), /保存期间设定已变化/);
});

test("项目切换取消准备，迟到方案不跨项目打开报价或污染映射", async context => {
  const gate = deferred(), started = deferred(); let captured;
  const state = await setup(context, { prepare: async (id, input) => { captured = { id, input }; started.resolve(); return gate.promise; } });
  const preparing = state.generation.prepare([state.document.value.assets[0]]); await started.promise;
  assert.ok(captured); state.projectId.value = 9; await flush(); assert.equal(state.calls.prepare[0].signal.aborted, true);
  gate.resolve(planFixture(201, captured.input, captured.id)); await preparing;
  assert.equal(state.generation.planId.value, null); assert.equal(state.generation.confirmOpen.value, false);
  assert.equal(state.storage.has("vimix.studio.asset-plans.v1:1:9"), false);
});

test("损坏映射保留原记录并阻止新批次进入报价", async context => {
  const state = await setup(context, { initialStorage: [["vimix.studio.asset-plans.v1:1:8", "corrupt mapping"]] });
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.storage.get("vimix.studio.asset-plans.v1:1:8"), "corrupt mapping");
  assert.match(state.calls.errors.at(-1), /本机生成记录/);
});

test("原任务状态读取失败时关闭准备入口，不以未读取当作没有任务", async context => {
  const state = await setup(context, { messages: async () => { throw Error("任务服务暂不可用"); } });
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.calls.prepare.length, 0); assert.equal(state.calls.save, 0); assert.equal(state.generation.confirmOpen.value, false);
  assert.match(state.calls.errors.at(-1), /任务服务暂不可用/);
});

test("方案返回项目、镜头或引用不匹配时不保存错误对应关系或打开报价", async context => {
  const state = await setup(context, { prepare: async (id, input) => ({ ...planFixture(201, input, id), shotAssets: {} }) });
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.generation.confirmOpen.value, false); assert.equal(state.storage.has("vimix.studio.asset-plans.v1:1:8"), false);
  assert.match(state.calls.errors.at(-1), /对应不一致/);
});

test("主身份、当前主图与五张辅助图按顺序去重，编号或配图异常在报价前阻止", async context => {
  const state = await setup(context), look = state.document.value.assets[1];
  look.referenceAssetIds = [11, 12, 13, 14, 15]; look.referenceImages = look.referenceAssetIds.map(id => `/image-${id}.png`);
  await state.generation.prepare([look]);
  assert.deepEqual(state.calls.prepare[0].input.items[0].referenceAssetIds, [10, 11, 12, 13, 14, 15]);
  state.generation.confirmOpen.value = false;
  look.referenceAssetIds = [12, 12]; look.referenceImages = ["/a.png", "/b.png"];
  await state.generation.prepare([look]); assert.match(state.calls.errors.at(-1), /不重复/);
  look.referenceAssetIds = [12]; look.referenceImages = [];
  await state.generation.prepare([look]); assert.match(state.calls.errors.at(-1), /不匹配/);
  assert.equal(state.calls.prepare.length, 1);
});

async function showResult(state, extra = {}) {
  await state.generation.prepare([state.document.value.assets[0]]);
  const plan = state.savedPlans.get(201);
  state.projections.messages = [taskMessage(201, "SUCCEEDED")];
  state.projections.history = [candidate(81, 201, plan.shots[0].id, extra)];
  await state.generation.refreshResults();
  return plan;
}

test("固定成品必须先核实真实候选，再保存作品并移入素材库，返回真实素材但不改草稿", async context => {
  const state = await setup(context); await showResult(state);
  const before = JSON.stringify(state.document.value), taskReads = state.calls.messages.length;
  const asset = await state.generation.adoptResult(state.document.value.assets[0]);
  assert.deepEqual(state.calls.saveCandidate, [81]); assert.deepEqual(state.calls.moveWork, [1201]); assert.deepEqual(state.calls.asset, [2201]);
  assert.equal(state.calls.messages.length, taskReads + 1);
  assert.equal(asset.id, 2201); assert.equal(asset.url, "/saved-user-asset.webp");
  assert.equal(JSON.stringify(state.document.value), before); assert.deepEqual(state.generation.adoptingIds.value, []);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.changed, 2);
});

test("固定中的重复点击不重复保存，项目切换后迟到保存不会移动或绑定素材", async context => {
  const gate = deferred(), started = deferred();
  const state = await setup(context, { saveCandidate: async () => { started.resolve(); return gate.promise; } }); await showResult(state);
  const target = state.document.value.assets[0], adoption = state.generation.adoptResult(target); await started.promise;
  assert.deepEqual(state.generation.adoptingIds.value, [target.id]); assert.equal(await state.generation.adoptResult(target), null);
  assert.deepEqual(state.calls.saveCandidate, [81]);
  state.projectId.value = 9; await settle(); gate.resolve({ id: 1201, workType: "IMAGE", projectId: 8, isDev: false });
  assert.equal(await adoption, null); assert.deepEqual(state.calls.moveWork, []); assert.deepEqual(state.calls.asset, []);
  assert.equal(state.document.value.assets[0].assetId, 10); assert.deepEqual(state.generation.adoptingIds.value, []);
});

test("核实后候选过期、变开发图或映射改变时阻止固定，不把旧预览当成授权", async context => {
  const state = await setup(context), plan = await showResult(state), target = state.document.value.assets[0];
  for (const changes of [{ expiresAt: "2000-01-01T00:00:00Z" }, { isDev: true }, { shotId: plan.shots[0].id + 1 }, { planVersionId: 999 }]) {
    state.projections.history = [candidate(81, 201, plan.shots[0].id)]; await state.generation.refreshResults();
    state.projections.history = [candidate(81, 201, plan.shots[0].id, changes)];
    assert.equal(await state.generation.adoptResult(target), null);
  }
  assert.deepEqual(state.calls.saveCandidate, []); assert.deepEqual(state.calls.moveWork, []); assert.deepEqual(state.calls.asset, []);
  assert.equal(target.assetId, 10);
});

test("固定期间用户换了主参考时只保留已保存作品，拒绝返回覆盖用户的新参考", async context => {
  const gate = deferred(), started = deferred();
  const state = await setup(context, { saveCandidate: async () => { started.resolve(); return gate.promise; } }); await showResult(state);
  const target = state.document.value.assets[0], adoption = state.generation.adoptResult(target); await started.promise;
  target.assetId = 999; target.imageUrl = "/latest-user.png";
  gate.resolve({ id: 1201, workType: "IMAGE", projectId: 8, isDev: false });
  assert.equal(await adoption, null); assert.deepEqual(state.calls.moveWork, []);
  assert.equal(target.assetId, 999); assert.equal(target.imageUrl, "/latest-user.png"); assert.match(state.calls.errors.at(-1), /操作期间更新/);
});

test("固定重试复用已移入素材库的真实编号，移入响应丢失后不重复移动作品", async context => {
  const state = await setup(context, { saveCandidate: async () => ({ id: 1201, projectId: 8, workType: "IMAGE", status: "MOVED", movedAssetId: 2201, isDev: false }) });
  await showResult(state);
  const asset = await state.generation.adoptResult(state.document.value.assets[0]);
  assert.equal(asset.id, 2201); assert.deepEqual(state.calls.saveCandidate, [81]); assert.deepEqual(state.calls.moveWork, []); assert.deepEqual(state.calls.asset, [2201]);
});

const acceptedQuote = (id, stage = "IMAGES") => ({ planVersionId: id, stage, blockers: [], shortfallMicro: "0", totalMicro: "1000",
  lines: [{ kind: "IMAGE", modelId: 10 }], units: [{ stepType: "IMAGE", shotId: id * 1000 + 1 }] });

test("确认响应不明时保留已持久化参数，重新进入不自动提交，手动核实只重放旧key和模型", async context => {
  const state = await setup(context, { confirm: async (args, calls) => { if (calls.confirm.length === 1) throw new ApiError("NETWORK", "确认响应断开", 0, null, ""); return { id: 901 }; } });
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.generation.hasPendingSubmission.value, true); assert.equal(state.calls.changed, 0);
  const first = state.calls.confirm[0].args, snapshot = state.storage.get("vimix.studio.asset-plans.v1:1:8");
  assert.equal(JSON.parse(snapshot).batches[0].submission.key, first[1]);
  state.projectId.value = 9; await flush(); state.projectId.value = 8; await flush();
  assert.equal(state.calls.confirm.length, 1); assert.equal(state.generation.hasPendingSubmission.value, true);
  state.document.value.assets[0].description = "用户在等待期间的新描述";
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.match(state.calls.errors.at(-1), /原设定图请求仍待核实/); assert.equal(state.calls.confirm.length, 1);
  await state.generation.retryPendingSubmission();
  assert.deepEqual(state.calls.confirm[1].args, first); assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 1);
  assert.equal(state.generation.hasPendingSubmission.value, false); assert.equal(state.calls.changed, 1);
  assert.equal(state.document.value.assets[0].description, "用户在等待期间的新描述");
});

test("408、425、429与服务端错误均保留同一请求，成功前不重新报价或创建方案", async context => {
  const failures = [408, 425, 429, 500];
  const state = await setup(context, { confirm: async (args, calls) => { const status = failures[calls.confirm.length - 1]; if (status) throw new ApiError("TEMPORARY", "暂未确认", status, null, ""); return { id: 901 }; } });
  await state.generation.prepare([state.document.value.assets[0]]);
  for (let index = 1; index <= failures.length; index++) { assert.equal(state.generation.hasPendingSubmission.value, true); await state.generation.retryPendingSubmission(); }
  assert.equal(state.calls.confirm.length, 5); assert.equal(state.calls.quote.length, 1); assert.equal(state.calls.prepare.length, 1);
  assert.ok(state.calls.confirm.every(call => JSON.stringify(call.args) === JSON.stringify(state.calls.confirm[0].args)));
  assert.equal(state.generation.hasPendingSubmission.value, false);
});

test("明确拒绝后保留原方案并释放pending，下次点击重新核价且生成新key", async context => {
  const state = await setup(context, { confirm: async (args, calls) => { if (calls.confirm.length === 1) throw new ApiError("VERSION_CONFLICT", "价格已更新", 409, null, ""); return { id: 901 }; } });
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.generation.hasPendingSubmission.value, false); assert.deepEqual(state.generation.generatingIds.value, []);
  assert.equal(JSON.parse(state.storage.get("vimix.studio.asset-plans.v1:1:8")).batches[0].phase, "DRAFT");
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 2); assert.equal(state.calls.plan.length, 1);
  assert.notEqual(state.calls.confirm[0].args[1], state.calls.confirm[1].args[1]);
});

test("后台能力或积分阻止生成时保留输入和可复用方案，不提交确认", async context => {
  let blocked = true;
  const state = await setup(context, { quote: async id => ({ ...acceptedQuote(id), blockers: blocked ? ["图片协议最多4张输入图"] : [] }) });
  const before = JSON.stringify(state.document.value); await state.generation.prepare([state.document.value.assets[0]]);
  assert.match(state.calls.errors.at(-1), /最多4张/); assert.equal(state.calls.confirm.length, 0); assert.equal(JSON.stringify(state.document.value), before);
  blocked = false; await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.confirm.length, 1);
});

test("核价期间输入变化时不确认旧方案，真实用户编辑保留", async context => {
  const begun = deferred(), gate = deferred();
  const state = await setup(context, { quote: async id => { begun.resolve(); await gate.promise; return acceptedQuote(id); } });
  const preparing = state.generation.prepare([state.document.value.assets[0]]); await begun.promise;
  state.document.value.assets[0].description = "核价期间新写的描述"; gate.resolve(); await preparing;
  assert.equal(state.calls.confirm.length, 0); assert.match(state.calls.errors.at(-1), /设定已变化/);
  assert.equal(state.generation.hasPendingSubmission.value, false); assert.equal(state.document.value.assets[0].description, "核价期间新写的描述");
});

test("核价期间切换项目会取消旧预提交，迟到报价不写入新项目或发起确认", async context => {
  const begun = deferred(), gate = deferred();
  const state = await setup(context, { quote: async id => { begun.resolve(); await gate.promise; return acceptedQuote(id); } });
  const preparing = state.generation.prepare([state.document.value.assets[0]]); await begun.promise;
  state.projectId.value = 9; await flush(); gate.resolve(); await preparing;
  assert.equal(state.calls.quote[0].signal.aborted, true); assert.equal(state.calls.confirm.length, 0);
  assert.equal(state.storage.has("vimix.studio.asset-plans.v1:1:9"), false); assert.equal(state.generation.planId.value, null);
});

test("pending落盘失败阻止确认，原方案映射仍保留供核实", async context => {
  const state = await setup(context), write = localStorage.setItem;
  localStorage.setItem = (key, value) => { if (key.includes("asset-plans") && JSON.parse(value).batches.some(batch => batch.submission)) throw Error("storage full"); write(key, value); };
  await state.generation.prepare([state.document.value.assets[0]]);
  assert.equal(state.calls.confirm.length, 0); assert.match(state.calls.errors.at(-1), /无法保存设定图生成记录/);
  assert.equal(JSON.parse(state.storage.get("vimix.studio.asset-plans.v1:1:8")).batches[0].phase, "DRAFT");
});

test("已查询到原UNKNOWN任务时转为原任务恢复，不再重放确认或提交新批次", async context => {
  const state = await setup(context, { confirm: async () => { throw new ApiError("NETWORK", "响应不明", 0, null, ""); } });
  await state.generation.prepare([state.document.value.assets[0]]);
  state.projections.messages = [taskMessage(201, "UNKNOWN")]; await state.generation.retryPendingSubmission();
  assert.equal(state.calls.confirm.length, 1); assert.equal(state.generation.hasPendingSubmission.value, false);
  assert.match(state.calls.errors.at(-1), /原任务结果正在核实/); assert.deepEqual(state.generation.generatingIds.value, ["main"]);
});

for (const status of ["RUNNING", "SUCCEEDED"]) test(`手动刷新先读到原${status}任务，随后确认408仍按已受理处理，不提示再次生成`, async context => {
  const begun = deferred(), gate = deferred();
  const state = await setup(context, { confirm: async () => { begun.resolve(); await gate.promise; throw new ApiError("TIMEOUT", "响应超时", 408, null, ""); } });
  const preparing = state.generation.prepare([state.document.value.assets[0]]); await begun.promise;
  assert.equal(state.generation.busy.value, true); assert.equal(state.generation.hasPendingSubmission.value, true);
  const plan = state.savedPlans.get(201);
  state.projections.messages = [taskMessage(201, status)];
  if (status === "SUCCEEDED") { state.projections.history = [candidate(81, 201, plan.shots[0].id)]; state.projections.total = 1; }
  await state.generation.refreshResults();
  assert.equal(state.generation.hasPendingSubmission.value, false);
  gate.resolve(); await preparing; await flush();
  assert.equal(state.generation.error.value, ""); assert.deepEqual(state.calls.errors, []); assert.equal(state.calls.changed, 1);
  assert.equal(state.calls.confirm.length, 1); assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.quote.length, 1);
  const batch = JSON.parse(state.storage.get("vimix.studio.asset-plans.v1:1:8")).batches[0];
  assert.equal(batch.phase, status === "RUNNING" ? "RUNNING" : "FINISHED"); assert.equal(batch.submission, undefined);
  assert.deepEqual(state.generation.generatingIds.value, status === "RUNNING" ? ["main"] : []);
  if (status === "SUCCEEDED") assert.equal(state.generation.generatedImages.value.main, "/real-81.webp");
});

test("本机没有批次记录时，从服务端恢复各设定对应的图片，旧本地ID只按唯一完整输入匹配",async context=>{
 const {compileAssetDesignPrompt,assetDesignAspectRatio,resolveAssetReferenceIds}=await server.ssrLoadModule("/src/creation/asset-design.ts");
 const definitions=[{id:"lin",kind:"character",name:"林夏",description:"短发青年"},{id:"chen",kind:"character",name:"陈默",description:"黑衣青年"},{id:"cafe",kind:"scene",name:"咖啡店",description:"木桌"}];
 let records=[];const state=await setup(context,{assets:definitions,assetPlans:async()=>records});
 const input={aspectRatio:assetDesignAspectRatio(definitions[0]),items:definitions.map(asset=>({assetKey:asset.id,prompt:compileAssetDesignPrompt(asset,definitions,state.document.value.settings.visualStyle),referenceAssetIds:resolveAssetReferenceIds(asset,definitions),aspectRatio:assetDesignAspectRatio(asset)}))};
 const plan=planFixture(701,input,8);plan.plan.status="CONFIRMED";plan.studioAssetItems[String(plan.shots[0].id)].assetKey="old-local-id";
 records=[plan,{...plan,plan:{...plan.plan,id:702,projectId:9}}];
 state.projections.messages=[taskMessage(701,"SUCCEEDED")];state.projections.history=plan.shots.map((shot,index)=>candidate(800+index,701,shot.id));state.projections.total=3;
 await state.generation.refreshResults();await flush();
 assert.deepEqual(Object.keys(state.generation.verifiedResults.value).sort(),["cafe","chen","lin"]);
 assert.equal(state.calls.prepare.length,0);assert.equal(state.calls.confirm.length,0);
 state.document.value.assets[1]={...state.document.value.assets[1],assetId:91,imageUrl:"/uploaded.png",imageSource:"UPLOAD"};
 await flush();assert.equal(state.generation.verifiedResults.value.chen,undefined);
 state.document.value.assets[2].description="用户已经改过场景";await flush();assert.equal(state.generation.verifiedResults.value.cafe,undefined);
});
