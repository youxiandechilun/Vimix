import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const Action = (await server.ssrLoadModule("/src/components/common/TaskRecoveryAction.vue")).default;
const { taskRecoveryApi } = await server.ssrLoadModule("/src/api/task-recovery.ts");
const { ApiError, setToken } = await server.ssrLoadModule("/src/api/http.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const state = extra => ({ taskId: 12, state: "DELIVERY_PENDING", message: "已有结果待投递", canRecover: true, canRetry: false, billingPending: false, ...extra });
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };

test("只由用户点击核实，先查原任务，服务端证明可重投才POST恢复，绝不启动新模型", async context => {
  const calls = []; let refreshed = 0;
  context.mock.method(taskRecoveryApi, "check", async id => { calls.push(["GET", id]); return state(); });
  context.mock.method(taskRecoveryApi, "recover", async id => { calls.push(["POST", id]); return state({ state: "COMPLETED", message: "原结果已找回", canRecover: false }); });
  const view = await mountComponent(context, Action, { taskId: 12, status: "UNKNOWN", onRefreshed: () => refreshed++ });
  assert.deepEqual(calls, []);
  await click(button(view, "核实原任务")); await settle();
  assert.deepEqual(calls, [["GET", 12], ["POST", 12]]);
  assert.equal(refreshed, 1); assert.match(textOf(view.host), /原结果已找回/);
  assert.equal(view.nodes().some(node => node.props.role === "dialog" || node.props.role === "alert"), false);
});

test("UNKNOWN无证明时只核实不重新提交；已终态的重试仅转到业务现有入口", async context => {
  let posted = 0, retries = 0, complete = false;
  context.mock.method(taskRecoveryApi, "check", async () => state({ state: complete ? "RETRY_ALLOWED" : "VERIFY_REQUIRED", canRecover: false,
    canRetry: complete, message: complete ? "原任务已结束，可保留内容继续" : "原结果待核实，暂不能重提" }));
  context.mock.method(taskRecoveryApi, "recover", async () => { posted++; return state(); });
  const view = await mountComponent(context, Action, { taskId: 12, status: "UNKNOWN", retryLabel: "继续编辑这次请求", onRetry: () => retries++ });
  await click(button(view, "核实原任务")); await settle();
  assert.equal(posted, 0); assert.equal(button(view, "继续编辑这次请求"), undefined);
  complete = true; view.props.value = { ...view.props.value, status: "FAILED" }; await settle();
  await click(button(view, "核实原任务")); await settle();
  await click(button(view, "继续编辑这次请求"));
  assert.equal(retries, 1); assert.equal(posted, 0);
});

test("核实时暂时断线为中性反馈，权限拒绝仍真实显示且保留手动核实入口", async context => {
  let denied = false;
  context.mock.method(taskRecoveryApi, "check", async () => { throw denied
    ? new ApiError("FORBIDDEN", "当前账号无权访问", 403, null, "") : new ApiError("NETWORK", "上游离线", 0, null, ""); });
  const view = await mountComponent(context, Action, { taskId: 12, status: "FAILED" });
  await click(button(view, "核实原任务")); await settle();
  assert.match(textOf(view.host), /未提交新的模型请求/); assert.equal(view.nodes().some(node => node.props.role === "alert"), false);
  denied = true; await click(button(view, "核实原任务")); await settle();
  assert.match(textOf(view.host), /当前账号无权访问/); assert.equal(view.nodes().some(node => node.props.role === "alert"), true);
  assert.ok(button(view, "核实原任务"));
});

test("切换账号或任务后迟到核实结果不自动POST、不显示旧任务结果", async context => {
  const gate = deferred(); let posts = 0;
  setToken("old-token"); context.after(() => setToken(null));
  context.mock.method(taskRecoveryApi, "check", () => gate.promise);
  context.mock.method(taskRecoveryApi, "recover", async () => { posts++; return state(); });
  const view = await mountComponent(context, Action, { taskId: 12, status: "UNKNOWN" });
  await click(button(view, "核实原任务")); setToken("new-token");
  view.props.value = { taskId: 13, status: "UNKNOWN" }; await settle();
  gate.resolve(state()); await settle(); await settle();
  assert.equal(posts, 0); assert.doesNotMatch(textOf(view.host), /已有结果待投递/);
  assert.equal(button(view, "核实原任务").props.disabled, false);
});

test("恢复契约严格匹配任务与布尔字段，无效结果不能触发恢复POST", async context => {
  context.mock.method(globalThis, "fetch", async () => Response.json({ code: "OK", data: state({ taskId: 99 }) }));
  await assert.rejects(taskRecoveryApi.check(12, new AbortController().signal), { code: "BAD_RESPONSE" });
});

test("权限或参数类已终态任务的FINISHED契约正常读取，不误判为响应损坏", async context => {
  const finished = state({ state: "FINISHED", canRecover: false, canRetry: false, canStopWaiting: false, message: "原任务已结束，需修正模型配置" });
  context.mock.method(globalThis, "fetch", async () => Response.json({ code: "OK", data: finished }));
  assert.deepEqual(await taskRecoveryApi.check(12, new AbortController().signal), finished);
});

test("只有服务端证明可结束失联等待才显示直接操作，保留原费用且不发新模型", async context => {
  let stops=0;
  context.mock.method(taskRecoveryApi,"check",async()=>state({state:"VERIFY_REQUIRED",message:"原任务已失联，可结束等待",canRecover:false,canStopWaiting:true,billingPending:true}));
  context.mock.method(taskRecoveryApi,"stopWaiting",async()=>{stops++;return state({state:"RETRY_ALLOWED",message:"等待已结束，原费用仍待核实",canRecover:false,canRetry:true,canStopWaiting:false,billingPending:true});});
  const view=await mountComponent(context,Action,{taskId:12,status:"UNKNOWN",retryLabel:"继续编辑这次请求"});
  assert.equal(button(view,"结束等待"),undefined);await click(button(view,"核实原任务"));await settle();
  assert.match(textOf(view.host),/原费用记录继续保留待核/);assert.ok(button(view,"结束等待"));
  await click(button(view,"结束等待"));await settle();assert.equal(stops,1);assert.ok(button(view,"继续编辑这次请求"));
  assert.equal(button(view,"结束等待"),undefined);assert.equal(view.nodes().some(node=>node.props.role==="dialog"),false);
});
