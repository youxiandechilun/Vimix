import assert from "node:assert/strict";
import { test } from "node:test";
import { spawnSync } from "node:child_process";
import { readdirSync } from "node:fs";
import { resolve } from "node:path";
import { positiveId, existingSessionToken, assertExpectedOwner, requireExecution, flowStage, validateFlowPhase, flowOptions, matchingFilmCandidate, matchingFirstFrameCandidate, matchingFirstFrameAsset, hasStudioSetupReceipt } from "../scripts/real-acceptance.mjs";

test("真实验收参数不默认选择本机项目或账号，错误ID和目标阶段在执行前拒绝", () => {
  for (const value of [undefined, null, "", "0", "-1", "01", "1e3", "9007199254740992", {}, 1.2])
    assert.throws(() => positiveId(value, "fixture ID"), /positive safe integer/);
  assert.equal(positiveId("42", "fixture ID"), 42);
  assert.equal(flowStage([]), "setup");
  for (const stage of ["setup", "storyboard", "video"]) assert.equal(flowStage(["--through", stage]), stage);
  for (const args of [["--through"], ["--through", "vedio"], ["--through", "--resume"]]) assert.throws(() => flowStage(args), /--through/);
  assert.throws(() => requireExecution([]), /--execute/); requireExecution(["--execute"]);
  validateFlowPhase("SETUP", "setup"); validateFlowPhase("VIDEO", "video");
  assert.throws(() => validateFlowPhase("VIDEO", "setup"), /past --through/);
  assert.throws(() => validateFlowPhase("STORYBOARD", "setup"), /past --through/);
  assert.throws(() => validateFlowPhase("UNKNOWN", "video"), /invalid/);
});

test("真实完整流程显式脚本、隔离收据、单镜时长和保存选项不会混入默认15秒运行", () => {
  assert.deepEqual(flowOptions(["--through","video","--script-file","input.txt","--journal","run.json","--segment-seconds","6","--expected-shots","1","--max-assets","2","--save-final"]),
    {through:"video",scriptFile:"input.txt",journal:"run.json",segmentSeconds:6,expectedShots:1,maxAssets:2,saveFinal:true,firstFrame:false});
  assert.equal(flowOptions(["--first-frame"]).firstFrame,true);
  assert.equal(flowOptions([]).segmentSeconds, undefined);
  for(const args of [["--journal"],["--script-file","--resume"],["--segment-seconds","0"],["--segment-seconds","31"],["--journal","a","--journal","b"]])assert.throws(()=>flowOptions(args));
});

test("启动设定制作必须有本账号本项目当前剧本的有效流程或请求收据，空集合及历史完成不算启动",()=>{
  const storage=new Map(),key="vimix.studio.setup-flow.v1:1:52",script="成年女子站在空房间。";
  assert.equal(hasStudioSetupReceipt(storage,1,52,script),false);
  storage.set(key,JSON.stringify({state:"RUNNING",stage:"IDENTIFY",sourceScript:script}));assert.equal(hasStudioSetupReceipt(storage,1,52,script),true);
  for(const scope of [[2,52,script],[1,53,script],[1,52,script+"新内容"]])assert.equal(hasStudioSetupReceipt(storage,...scope),false);
  storage.set(key,JSON.stringify({state:"RUNNING",stage:"READY",sourceScript:script}));assert.equal(hasStudioSetupReceipt(storage,1,52,script),false);
  storage.set(key,"{bad");assert.equal(hasStudioSetupReceipt(storage,1,52,script),false);
  storage.set("vimix.studio.asset-pipeline.v1:1:52",JSON.stringify({sourceScript:script,items:[]}));assert.equal(hasStudioSetupReceipt(storage,1,52,script),false);
  storage.set("vimix.studio.asset-pipeline.v1:1:52",JSON.stringify({sourceScript:script,state:"COMPLETED",items:[{state:"DONE"}]}));assert.equal(hasStudioSetupReceipt(storage,1,52,script),false);
  storage.set("vimix.studio.asset-pipeline.v1:1:52",JSON.stringify({sourceScript:script,state:"RUNNING",items:[{state:"REQUESTED"}]}));assert.equal(hasStudioSetupReceipt(storage,1,52,script),true);
  storage.delete("vimix.studio.asset-pipeline.v1:1:52");
  storage.set("vimix.studio.ai.v1:1:52",JSON.stringify({sourceScript:script,request:{clientRequestId:"original_key"}}));assert.equal(hasStudioSetupReceipt(storage,1,52,script),true);
});

test("历史整片不能冒充当前运行成功，仅匹配同一film来源、任务和候选且真实成功",()=>{
  const candidate={id:7,kind:"VIDEO",url:"/signed/film",status:"AVAILABLE",isDev:false,shotId:null,shotNo:null};
  const messages=[{task:{id:4,taskType:"COMPOSE",status:"SUCCEEDED",isDev:false,candidates:[candidate]},chatTask:null}];
  const receipt={stage:"DONE",source:"current-source",taskId:4,request:{items:[{shotId:"shot-1",candidateId:5}]},candidate:{id:7}};
  assert.equal(matchingFilmCandidate(messages,receipt,"current-source"),candidate);
  for(const patch of [{taskId:99},{source:"old-source"},{stage:"COMPOSING"},{candidate:{id:8}},{request:null}])assert.equal(matchingFilmCandidate(messages,{...receipt,...patch},"current-source"),null);
  assert.equal(matchingFilmCandidate([{task:{...messages[0].task,status:"FAILED"}}],receipt,"current-source"),null);
});

test("真实首帧核验必须对应本镜原run的方案、后端镜头、候选及已固定素材",()=>{
  const candidate={id:7,shotId:21,kind:"IMAGE",url:"/frame",status:"SAVED",isDev:false};
  const messages=[{task:{id:4,taskType:"GENERATE",planVersionId:20,status:"SUCCEEDED",isDev:false,candidates:[candidate]}}];
  const run={shotId:"shot-1",stage:"image",phase:"DONE",planId:20,backendShotId:21,candidateId:7,signature:"same"};
  const shot={id:"shot-1",firstFrameSource:"GENERATED",firstFrameAssetId:31,firstFrameUrl:"/asset",firstFrameSignature:"same"};
  assert.equal(matchingFirstFrameCandidate(messages,run,shot),candidate);
  for(const patch of [{planId:99},{backendShotId:99},{candidateId:8},{phase:"SUBMITTED"},{signature:"old"}])assert.equal(matchingFirstFrameCandidate(messages,{...run,...patch},shot),null);
  for(const patch of [{firstFrameSource:"MANUAL"},{firstFrameAssetId:null}])assert.equal(matchingFirstFrameCandidate(messages,run,{...shot,...patch}),null);
});

test("首帧候选仅沿正常保存与移入素材响应核实受控asset，不凭预览URL猜测",()=>{
  const saved={method:"POST",path:"/api/v1/candidates/7/save",status:200,result:{id:41,movedAssetId:null}};
  const moved={method:"POST",path:"/api/v1/works/41/move-to-assets",status:200,result:{id:51}};
  assert.deepEqual(matchingFirstFrameAsset([saved,moved],7,51),{workId:41,assetId:51});
  assert.deepEqual(matchingFirstFrameAsset([{...saved,result:{id:41,movedAssetId:51}}],7,51),{workId:41,assetId:51});
  assert.equal(matchingFirstFrameAsset([saved,moved],8,51),null);assert.equal(matchingFirstFrameAsset([saved,moved],7,52),null);
  assert.equal(matchingFirstFrameAsset([saved,{...moved,status:500}],7,51),null);assert.equal(matchingFirstFrameAsset([moved],7,51),null);
});

test("真实验收只接受显式已有会话，账号期望可选而不会自动取SQL会话", () => {
  for (const token of [undefined, "", " token", "line\nbreak", "x".repeat(8193)]) assert.throws(() => existingSessionToken({ VIMIX_EXISTING_SESSION_TOKEN: token }));
  assert.equal(existingSessionToken({ VIMIX_EXISTING_SESSION_TOKEN: "fixture-existing-session" }), "fixture-existing-session");
  assert.equal(assertExpectedOwner({ id: 42 }, {}), 42);
  assert.equal(assertExpectedOwner({ id: 42 }, { VIMIX_EXPECTED_USER_ID: "42" }), 42);
  assert.throws(() => assertExpectedOwner({ id: 42 }, { VIMIX_EXPECTED_USER_ID: "43" }), /intended|expected account/);
});

test("每份真实验收脚本--help无会话也可运行，既不接服务也不触发付费执行", () => {
  const directory = resolve(import.meta.dirname, "../scripts");
  const environment = { ...process.env }; delete environment.VIMIX_EXISTING_SESSION_TOKEN;
  const scripts = readdirSync(directory).filter(name => name.startsWith("real-") && name.endsWith(".mjs") && name !== "real-acceptance.mjs");
  assert.ok(scripts.length > 0);
  for (const script of scripts) {
    const result = spawnSync(process.execPath, [resolve(directory, script), "--help"], { env: environment, encoding: "utf8", timeout: 15_000, windowsHide: true });
    assert.equal(result.status, 0, `${script}: ${result.stderr || result.error?.message}`);
    assert.match(result.stdout, /Usage: node scripts\//);
    assert.match(result.stdout, /No live requests are made by --help/);
  }
});
