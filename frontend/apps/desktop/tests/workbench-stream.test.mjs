import assert from "node:assert/strict";
import { after, test } from "node:test";
import { createServer as createHttpServer } from "node:http";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const vite = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => vite.close());
const { consumeWorkbenchStream, parseWorkbenchEvent } = await vite.ssrLoadModule("/src/composables/workbench-stream.ts");
const { useWorkbenchStream } = await vite.ssrLoadModule("/src/composables/use-workbench-stream.ts");
const { useWorkbench } = await vite.ssrLoadModule("/src/composables/useWorkbench.ts");
const { workbenchApi, modelApi } = await vite.ssrLoadModule("/src/api/modules.ts");
const { creativeApi } = await vite.ssrLoadModule("/src/api/creative.ts");
const { openEventStream, initApiBase, onUnauthorized, request } = await vite.ssrLoadModule("/src/api/http.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); await nextTick(); };
const draft = (overrides = {}) => ({ projectId: 1, taskId: 7, messageId: 20, revision: 1, content: "正在生成的回复", progressText: "正在生成回复…", ...overrides });
const frame = (type, value) => `event: ${type}\r\ndata: ${JSON.stringify(value)}\r\n\r\n`;
const message = (overrides = {}) => ({ id: 20, role: "AGENT", kind: "TEXT", content: "", status: "RUNNING",
  createdAt: "2026-10-25T00:00:00Z", plan: null, task: null, chatTask: { id: 7, status: "RUNNING", progressText: "正在读取创作资料…" }, ...overrides });
function liveResponse() {
  let controller; let cancelled = false;
  const body = new ReadableStream({ start(value) { controller = value; }, cancel() { cancelled = true; } });
  return { response: new Response(body, { headers: { "Content-Type": "text/event-stream" } }),
    emit(type, value) { controller.enqueue(new TextEncoder().encode(frame(type, value))); },
    close() { controller.close(); }, get cancelled() { return cancelled; } };
}
function scopeFor(context, callback) { const scope = effectScope(); context.after(() => scope.stop()); return { scope, state: scope.run(callback) }; }

for (const terminal of ["SUCCEEDED", "PARTIAL"]) test(`自动成片片段完成后持续轮询，读取新增合成卡，整条链${terminal}后停止`, async context => {
  const timers = new Map(); let timerId = 0;
  const realSet = globalThis.setTimeout, realClear = globalThis.clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, delay, ...args) => {
    if (delay === 2000) { const id = ++timerId; timers.set(id, callback); return id; }
    return realSet(callback, delay, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (!timers.delete(id)) realClear(id); });
  const source = status => message({ id: 31, kind: "TASK", status: "DONE", chatTask: null,
    task: { id: 81, taskType: "GENERATE", generationStage: "CONTINUOUS", status, progressDone: 3, progressTotal: 3,
      progressText: status === "RUNNING" ? "片段已生成，正在自动拼接" : null, candidates: [], steps: [] } });
  const composed = status => message({ id: 32, kind: "TASK", status: "DONE", chatTask: null,
    task: { id: 82, taskType: "COMPOSE", generationStage: null, status, progressDone: status === "SUCCEEDED" ? 1 : 0,
      progressTotal: 1, candidates: status === "SUCCEEDED" ? [{ id: 99, kind: "VIDEO", title: "完整成片" }] : [], steps: [] } });
  const snapshots = [
    [source("RUNNING")],
    [source("RUNNING"), composed("QUEUED")],
    [source("RUNNING"), composed("RUNNING")],
    [source(terminal), composed(terminal === "SUCCEEDED" ? "SUCCEEDED" : "FAILED")],
  ];
  let reads = 0;
  context.mock.method(workbenchApi, "messages", async () => snapshots[Math.min(reads++, snapshots.length - 1)]);
  context.mock.method(workbenchApi, "get", async () => ({ project: { id: 1 }, selections: [] }));
  context.mock.method(workbenchApi, "context", async () => null);
  context.mock.method(modelApi, "preferences", async () => []);
  context.mock.method(creativeApi, "designs", async () => []);
  context.mock.method(workbenchApi, "stream", async () => { throw new Error("媒体任务不应启动文本流"); });
  context.mock.method(workbenchApi, "confirm", async () => { throw new Error("轮询不得发起收费任务"); });
  const { state } = scopeFor(context, () => useWorkbench(ref(1), ref(10)));
  await settle();
  assert.equal(state.running.value, true); assert.equal(timers.size, 1);
  assert.equal(state.messages.value[0].task.progressText, "片段已生成，正在自动拼接");
  for (let step = 1; step <= 3; step++) {
    const [id, callback] = [...timers][0]; timers.delete(id); callback(); await settle();
    assert.equal(reads, step + 1);
    assert.deepEqual(state.messages.value.map(item => item.task.id), [81, 82]);
    assert.equal(state.running.value, step < 3);
    assert.equal(timers.size, step < 3 ? 1 : 0);
  }
  if (terminal === "SUCCEEDED") assert.equal(state.messages.value[1].task.candidates[0].title, "完整成片");
  assert.equal(workbenchApi.stream.mock.calls.length, 0);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});

test("原任务虽已暂停，免费取回仍在进行时保持GET轮询；找回完成后停止", async context => {
  const timers = new Map(); let timerId = 0;
  const realSet = globalThis.setTimeout, realClear = globalThis.clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, delay, ...args) => {
    if (delay === 2000) { const id = ++timerId; timers.set(id, callback); return id; }
    return realSet(callback, delay, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (!timers.delete(id)) realClear(id); });
  let reads = 0;
  context.mock.method(workbenchApi, "messages", async () => [message({ kind: "NOTICE", status: "COMPLETE", chatTask: null,
    task: { id: 7, taskType: "GENERATE", status: "PARTIAL", recoveryInProgress: ++reads === 1, recoveredResultCount: reads > 1 ? 1 : 0, candidates: reads > 1 ? [{ id: 88, kind: "VIDEO" }] : [] } })]);
  context.mock.method(workbenchApi, "get", async () => ({ project: { id: 1 }, selections: [] }));
  context.mock.method(workbenchApi, "context", async () => null); context.mock.method(modelApi, "preferences", async () => []);
  context.mock.method(creativeApi, "designs", async () => []);
  context.mock.method(workbenchApi, "recoverTaskResults", async () => assert.fail("轮询只读GET，不自行重复核实或生成"));
  const { state } = scopeFor(context, () => useWorkbench(ref(1), ref(10))); await settle();
  assert.equal(state.running.value, true); assert.equal(timers.size, 1);
  const [id, callback] = [...timers][0]; timers.delete(id); callback(); await settle();
  assert.equal(reads, 2); assert.equal(state.running.value, false); assert.equal(timers.size, 0);
  assert.equal(state.messages.value[0].task.candidates[0].id, 88);
});

test("真实HTTP SSE使用Bearer GET，正确解析跨UTF-8/CRLF分块、注释和多行data，残缺末帧不发布", async context => {
  let authorization; let method;
  const payload = ": heartbeat\r\n\r\n" + frame("chat.sync", { projectId: 1, drafts: [] })
    + `event: chat.snapshot\r\ndata: {"projectId":1,"taskId":7,\r\ndata: "messageId":20,"revision":1,"content":"你好，逐字显示","progressText":"正在生成回复…"}\r\n\r\n`
    + "event: ignored\r\ndata: invalid-json\r\n\r\n" + "event: chat.finished\r\ndata: {\"projectId\":1}";
  const fixture = createHttpServer(async (request, response) => {
    authorization = request.headers.authorization; method = request.method;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    const bytes = Buffer.from(payload);
    for (let index = 0; index < bytes.length; index += 2) { response.write(bytes.subarray(index, index + 2)); await new Promise(resolve => setImmediate(resolve)); }
    response.end();
  });
  await new Promise(resolve => fixture.listen(0, "127.0.0.1", resolve));
  context.after(() => new Promise(resolve => fixture.close(resolve)));
  const previousWindow = globalThis.window; const previousStorage = globalThis.localStorage;
  globalThis.window = { vimixDesktop: { config: async () => ({ apiBase: `http://127.0.0.1:${fixture.address().port}` }) } };
  globalThis.localStorage = { getItem: () => "fixture-token" };
  context.after(() => { globalThis.window = previousWindow; globalThis.localStorage = previousStorage; });
  await initApiBase();
  const controller = new AbortController(); const received = [];
  await consumeWorkbenchStream(await openEventStream("/api/v1/projects/1/messages/stream", controller.signal), controller.signal, value => received.push(value));
  assert.equal(authorization, "Bearer fixture-token"); assert.equal(method, "GET");
  assert.deepEqual(received.map(value => value.type), ["chat.sync", "chat.snapshot"]);
  assert.equal(received[1].content, "你好，逐字显示");
});

test("流认证失败沿统一401处理；错误内容类型及畸形事件不能进入消息状态", async context => {
  let unauthorized = 0;
  onUnauthorized(() => { unauthorized++; }); context.after(() => onUnauthorized(null));
  context.mock.method(globalThis, "fetch", async () => Response.json({ code: "UNAUTHENTICATED", message: "登录已失效" }, { status: 401 }));
  await assert.rejects(openEventStream("/stream", new AbortController().signal), { code: "UNAUTHENTICATED" });
  assert.equal(unauthorized, 1);
  context.mock.method(globalThis, "fetch", async () => Response.json({ code: "OK", data: {} }));
  await assert.rejects(openEventStream("/stream", new AbortController().signal), { code: "BAD_RESPONSE" });
  assert.throws(() => parseWorkbenchEvent("chat.snapshot", JSON.stringify(draft({ revision: -1 }))), { code: "BAD_RESPONSE" });
  assert.throws(() => parseWorkbenchEvent("chat.sync", JSON.stringify({ projectId: 1, drafts: [draft({ projectId: 2 })] })), { code: "BAD_RESPONSE" });
  assert.throws(() => parseWorkbenchEvent("chat.finished", "null"), { code: "BAD_RESPONSE" });
});

test("临时正文按快照替换，空活动帧不清已收到文字，乱序无效，终态正式内容唯一覆盖", async context => {
  const connection = liveResponse(); let signal; let completed = 0; let reads = 0;
  context.mock.method(workbenchApi, "stream", async (_id, value) => { signal = value; return connection.response; });
  const snapshots = ref([message()]);
  const { state } = scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), snapshots, async () => {
    reads++; snapshots.value = [message({ content: "最终完整回复", status: "SUCCEEDED" })];
  }, async () => { completed++; }));
  connection.emit("chat.sync", { projectId: 1, drafts: [draft({ content: "半截旧输出", revision: 5 })] }); await settle();
  assert.equal(state.messages.value[0].content, "半截旧输出");
  connection.emit("chat.snapshot", draft({ content: "新", revision: 6 })); await settle();
  assert.equal(state.messages.value[0].content, "新");
  connection.emit("chat.snapshot", draft({ content: "旧的迟到快照", revision: 5 })); await settle();
  assert.equal(state.messages.value[0].content, "新");
  connection.emit("chat.snapshot", draft({ content: "", revision: 7 })); await settle();
  assert.equal(state.messages.value[0].content, "新");
  connection.emit("chat.finished", { projectId: 1, taskId: 7, messageId: 20, status: "SUCCEEDED" }); await settle();
  assert.equal(state.messages.value.length, 1); assert.equal(state.messages.value[0].content, "最终完整回复");
  assert.equal(state.messages.value[0].status, "SUCCEEDED"); assert.equal(reads, 1); assert.equal(completed, 1); assert.equal(signal.aborted, true);
});

test("同一绘制帧只提交最新真实快照，不拆字；撤销和终态取消排队内容", async context => {
  const frames = new Map(); let nextFrame = 0;
  const previous = new Map();
  for (const [key, value] of Object.entries({ requestAnimationFrame: callback => { const id = ++nextFrame; frames.set(id, callback); return id; },
    cancelAnimationFrame: id => frames.delete(id) })) {
    previous.set(key, Object.getOwnPropertyDescriptor(globalThis, key));
    Object.defineProperty(globalThis, key, { configurable: true, writable: true, value });
  }
  context.after(() => { for (const [key, value] of previous) {
    if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key];
  } });
  const paint = async () => { const callbacks = [...frames.values()]; frames.clear(); callbacks.forEach(callback => callback()); await settle(); };
  const connection = liveResponse();
  context.mock.method(workbenchApi, "stream", async () => connection.response);
  const project = ref(1); const snapshots = ref([message()]);
  const { scope, state } = scopeFor(context, () => useWorkbenchStream(project, ref(10), snapshots, async () => {
    snapshots.value = [message({ content: "正式完整内容", status: "DONE" })];
  }, async () => {}));
  connection.emit("chat.sync", { projectId: 1, drafts: [] });
  connection.emit("chat.snapshot", draft({ content: "实际", revision: 1 }));
  connection.emit("chat.snapshot", draft({ content: "实际收到整块", revision: 2 }));
  await settle();
  assert.equal(state.messages.value[0].content, "");
  assert.equal(frames.size, 1);
  await paint();
  assert.equal(state.messages.value[0].content, "实际收到整块");
  assert.equal(frames.size, 0, "不创建人工逐字播放队列");
  connection.emit("chat.snapshot", draft({ content: "撤销前", revision: 3 }));
  connection.emit("chat.snapshot", draft({ content: "", revision: 4 }));
  await settle(); await paint();
  assert.equal(state.messages.value[0].content, "撤销前");
  connection.emit("chat.snapshot", draft({ content: "不该晚到的草稿", revision: 5 }));
  connection.emit("chat.finished", { projectId: 1, taskId: 7, messageId: 20, status: "SUCCEEDED" });
  await settle(); await paint();
  assert.equal(state.messages.value[0].content, "正式完整内容");
  assert.equal(frames.size, 0);
  scope.stop();
});

test("终态通知先于正式GET结果时保留已接收正文，确认最终消息后才替换", async context => {
  const connection = liveResponse(); let signal; let reads = 0;
  context.mock.method(workbenchApi, "stream", async (_id, value) => { signal = value; return connection.response; });
  const snapshots = ref([message()]);
  const { state } = scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), snapshots, async () => { reads++; }, async () => {}));
  connection.emit("chat.snapshot", draft({ content: "已经展示给用户的正文" })); await settle();
  connection.emit("chat.finished", { projectId: 1, taskId: 7, messageId: 20, status: "SUCCEEDED" }); await settle();
  assert.equal(reads, 1); assert.equal(state.messages.value[0].content, "已经展示给用户的正文");
  snapshots.value = [message({ status: "DONE", content: "最终正式回复" })]; await settle();
  assert.equal(state.messages.value[0].content, "最终正式回复"); assert.equal(signal.aborted, true);
});

test("两个运行中的会话直接切换会取消旧流并建立新流", async context => {
  const first = liveResponse(); const second = liveResponse(); const calls = [];
  context.mock.method(workbenchApi, "stream", async (id, signal) => { calls.push({ id, signal }); return id === 1 ? first.response : second.response; });
  const project = ref(1); const identity = ref(10); const snapshots = ref([message()]);
  const { state } = scopeFor(context, () => useWorkbenchStream(project, identity, snapshots, async () => {}, async () => {}));
  first.emit("chat.sync", { projectId: 1, drafts: [draft({ content: "旧会话" })] }); await settle();
  project.value = 2;
  snapshots.value = [message({ id: 30, chatTask: { id: 8, status: "RUNNING" } })]; await settle();
  assert.deepEqual(calls.map(call => call.id), [1, 2]);
  assert.equal(calls[0].signal.aborted, true);
  second.emit("chat.sync", { projectId: 2, drafts: [draft({ projectId: 2, taskId: 8, messageId: 30, content: "新会话小块" })] }); await settle();
  assert.equal(state.messages.value[0].content, "新会话小块");
});

test("流断线先GET快照再重连，重连sync可降低revision但不清已接收正文，不调用send", async context => {
  const timers = new Map(); let timerId = 0; const realSet = globalThis.setTimeout; const realClear = globalThis.clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, delay, ...args) => {
    if ([1000, 15000, 45000].includes(delay)) { const id = ++timerId; timers.set(id, { callback, delay }); return id; }
    return realSet(callback, delay, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (!timers.delete(id)) realClear(id); });
  let connections = 0; let reads = 0; let sends = 0;
  const first = liveResponse(); const second = liveResponse();
  context.mock.method(workbenchApi, "stream", async () => ++connections === 1 ? first.response : second.response);
  context.mock.method(workbenchApi, "send", async () => { sends++; });
  const { state } = scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), ref([message()]), async () => { reads++; }, async () => {}));
  first.emit("chat.sync", { projectId: 1, drafts: [draft({ revision: 99, content: "旧进程草稿" })] }); await settle(); first.close(); await settle();
  const timer = [...timers].find(([, value]) => value.delay === 1000); assert.ok(timer);
  timers.delete(timer[0]); timer[1].callback(); await settle();
  assert.equal(reads, 1); assert.equal(connections, 2);
  second.emit("chat.sync", { projectId: 1, drafts: [draft({ revision: 1, content: "新进程草稿" })] }); await settle();
  assert.equal(state.messages.value[0].content, "新进程草稿");
  second.emit("chat.sync", { projectId: 1, drafts: [] }); await settle();
  assert.equal(state.messages.value[0].content, "新进程草稿");
  second.emit("chat.snapshot", draft({ revision: 1, content: "新进程草稿继续输出" })); await settle();
  assert.equal(state.messages.value[0].content, "新进程草稿继续输出"); assert.equal(sends, 0);
});

test("连续连接失败有界停止，期间每次重连只读GET恢复状态", async context => {
  const timers = new Map(); let timerId = 0;
  context.mock.method(globalThis, "setTimeout", (callback, delay) => { const id = ++timerId; timers.set(id, { callback, delay }); return id; });
  context.mock.method(globalThis, "clearTimeout", id => { timers.delete(id); });
  let connections = 0; let reads = 0;
  context.mock.method(workbenchApi, "stream", async () => { connections++; throw new Error("offline"); });
  scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), ref([message()]), async () => { reads++; }, async () => {}));
  await settle();
  for (const delay of [1000, 2000, 4000, 8000, 10000]) {
    const timer = [...timers].find(([, value]) => value.delay === delay); assert.ok(timer, `缺少${delay}退避`);
    timers.delete(timer[0]); timer[1].callback(); await settle();
  }
  assert.equal(connections, 6); assert.equal(reads, 5); assert.equal(timers.size, 0);
});

test("旧流和普通GET的401正文晚到或取消，不能清除新登录会话", async context => {
  const previousStorage = globalThis.localStorage;
  let token = "old-token"; let unauthorized = 0;
  globalThis.localStorage = { getItem: () => token };
  onUnauthorized(() => { unauthorized++; });
  context.after(() => { globalThis.localStorage = previousStorage; onUnauthorized(null); });
  for (const streaming of [true, false]) for (const aborted of [true, false]) {
    token = "old-token";
    let finishBody;
    context.mock.method(globalThis, "fetch", async () => ({ ok: false, status: 401,
      json: () => new Promise(resolve => { finishBody = resolve; }) }));
    const controller = new AbortController();
    const result = (streaming ? openEventStream("/stream", controller.signal)
      : request("/messages", { signal: controller.signal })).catch(cause => cause);
    await settle();
    token = "new-token";
    if (aborted) controller.abort();
    finishBody({ code: "UNAUTHENTICATED", message: "旧会话已失效" });
    assert.equal((await result).code, aborted ? "ABORTED" : "UNAUTHENTICATED");
    assert.equal(unauthorized, 0);
  }
});

test("反复仅收到sync即断开仍有界退避，稳定连接才重置失败预算", async context => {
  const timers = new Map(); let timerId = 0;
  context.mock.method(globalThis, "setTimeout", (callback, delay) => { const id = ++timerId; timers.set(id, { callback, delay }); return id; });
  context.mock.method(globalThis, "clearTimeout", id => { timers.delete(id); });
  let connection; let connections = 0;
  context.mock.method(workbenchApi, "stream", async () => { connections++; connection = liveResponse(); return connection.response; });
  const fire = async delay => {
    const timer = [...timers].find(([, value]) => value.delay === delay); assert.ok(timer, `缺少${delay}时钟`);
    timers.delete(timer[0]); timer[1].callback(); await settle();
  };
  const { scope } = scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), ref([message()]), async () => {}, async () => {}));
  await settle();
  for (const delay of [1000, 2000, 4000, 8000, 10000, null]) {
    connection.emit("chat.sync", { projectId: 1, drafts: [] }); await settle();
    connection.close(); await settle();
    if (delay !== null) await fire(delay);
  }
  assert.equal(connections, 6); assert.equal(timers.size, 0);
  scope.stop();

  // 正常长连接已经同步并稳定10秒，之后换流重新从1秒退避开始。
  scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), ref([message()]), async () => {}, async () => {}));
  await settle(); connection.close(); await settle(); await fire(1000);
  connection.emit("chat.sync", { projectId: 1, drafts: [] }); await settle(); await fire(10000);
  connection.close(); await settle();
  assert.ok([...timers.values()].some(value => value.delay === 1000));
  assert.equal([...timers.values()].some(value => value.delay === 2000), false);
});

test("项目/账号切换取消旧读取和流，迟到响应不能恢复旧消息、资料或模型，退出清理连接", async context => {
  const oldConnection = liveResponse(); const nextConnection = liveResponse(); const signals = []; let finishOldMessages; let finishOldDetail;
  let preferenceCalls = 0; let finishOldPreference;
  context.mock.method(modelApi, "preferences", async () => ++preferenceCalls === 1 ? new Promise(resolve => { finishOldPreference = resolve; }) : [{ kind: "TEXT", selectedModelId: 22 }]);
  context.mock.method(workbenchApi, "get", async id => id === 1 ? new Promise(resolve => { finishOldDetail = resolve; }) : { project: { id }, selections: [] });
  context.mock.method(workbenchApi, "context", async () => null);
  context.mock.method(workbenchApi, "messages", async (id, signal) => {
    signals.push(signal);
    if (id === 1) return new Promise(resolve => { finishOldMessages = resolve; });
    return [message({ id: 30, chatTask: { id: 8, status: "RUNNING" } })];
  });
  const streamSignals = [];
  context.mock.method(workbenchApi, "stream", async (id, signal) => { streamSignals.push(signal); return id === 1 ? oldConnection.response : nextConnection.response; });
  const projectId = ref(1); const identity = ref(10);
  const { scope, state } = scopeFor(context, () => useWorkbench(projectId, identity));
  projectId.value = 2; identity.value = 11; await settle();
  assert.equal(signals[0].aborted, true);
  finishOldMessages([message({ content: "旧账号消息" })]); finishOldDetail({ project: { id: 1 }, selections: [] });
  finishOldPreference([{ kind: "TEXT", selectedModelId: 11 }]); await settle();
  assert.deepEqual(state.messages.value.map(value => value.id), [30]); assert.equal(state.detail.value.project.id, 2); assert.equal(state.textPref.value.selectedModelId, 22);
  nextConnection.emit("chat.sync", { projectId: 2, drafts: [draft({ projectId: 2, taskId: 8, messageId: 30, content: "当前内容" })] }); await settle();
  assert.equal(state.messages.value[0].content, "当前内容");
  identity.value = null; await settle();
  assert.deepEqual(state.messages.value, []); assert.equal(state.detail.value, null); assert.equal(streamSignals.at(-1).aborted, true);
  scope.stop(); assert.equal(nextConnection.cancelled, true);
});

test("断流后的快照GET也失败不会截断重连链，仍只重读原任务", async context => {
  const timers = new Map(); let seq = 0, opens = 0, reads = 0;
  const originalSet = setTimeout, originalClear = clearTimeout, live = liveResponse();
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms === 1000) { const id = ++seq; timers.set(id, callback); return id; }
    return originalSet(callback, ms, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (!timers.delete(id)) originalClear(id); });
  context.mock.method(workbenchApi, "stream", async () => { if (++opens === 1) throw Error("stream lost"); return live.response; });
  const { scope } = scopeFor(context, () => useWorkbenchStream(ref(1), ref(10), ref([message()]), async () => { reads++; throw Error("GET offline"); }, async () => {}));
  await settle(); assert.equal(timers.size, 1);
  const [id, callback] = [...timers][0]; timers.delete(id); callback(); await settle(); await settle();
  assert.equal(reads, 1); assert.equal(opens, 2); scope.stop();
});
