import assert from "node:assert/strict";
import { test } from "node:test";
import { spawnSync } from "node:child_process";
import { readdirSync } from "node:fs";
import { resolve } from "node:path";
import { positiveId, existingSessionToken, assertExpectedOwner, requireExecution, flowStage, validateFlowPhase } from "../scripts/real-acceptance.mjs";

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
