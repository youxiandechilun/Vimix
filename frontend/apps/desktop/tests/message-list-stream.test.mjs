import assert from "node:assert/strict";
import { after, test } from "node:test";
import { createServer } from "node:http";
import { resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { defineComponent, h, ref } from "vue";
import { componentServer, mountComponent, settle, textOf } from "./helpers/component-host.mjs";

const vite = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => vite.close());
const { default: MessageList } = await vite.ssrLoadModule("/src/components/workbench/MessageList.vue");
const { useWorkbenchStream } = await vite.ssrLoadModule("/src/composables/use-workbench-stream.ts");
const { workbenchApi } = await vite.ssrLoadModule("/src/api/modules.ts");
const frame = (type, value) => `event: ${type}\ndata: ${JSON.stringify(value)}\n\n`;
const message = content => ({ id: 20, role: "AGENT", kind: "TEXT", content, status: "RUNNING", createdAt: "2026-10-26T00:00:00Z",
  plan: null, task: null, chatTask: { id: 7, status: "RUNNING", progressText: "正在连接模型…" } });

test("真实HTTP小块经SSE解码和composable在MessageList逐次绘制，终态之前可见且不重建消息节点", async context => {
  const previousResize = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class {
    constructor() { globalThis.HTMLElement.prototype.scrollTo = function () {}; }
    observe() {} disconnect() {}
  } });
  context.after(() => { if (previousResize) Object.defineProperty(globalThis, "ResizeObserver", previousResize); else delete globalThis.ResizeObserver; });
  let response;
  const http = createServer((_request, output) => {
    response = output;
    output.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-store" });
    output.write(frame("chat.sync", { projectId: 1, drafts: [] }));
  });
  await new Promise(resolve => http.listen(0, "127.0.0.1", resolve));
  context.after(() => new Promise(resolve => { http.close(resolve); http.closeAllConnections(); }));
  context.mock.method(workbenchApi, "stream", async (_id, signal) => fetch(`http://127.0.0.1:${http.address().port}/stream`, { signal }));
  const snapshots = ref([message("")]); let finished = 0;
  const Root = defineComponent({ setup() {
    const state = useWorkbenchStream(ref(1), ref(10), snapshots, async () => {
      snapshots.value = [{ ...message("真实🙂逐块"), status: "DONE" }];
    }, async () => { finished++; });
    return () => h(MessageList, { messages: state.messages.value, userName: "本机测试", userAvatar: null, latestPlanId: null, focusMessageId: null });
  } });
  const view = await mountComponent(context, Root, {});
  const waitUntil = async condition => {
    for (let i = 0; i < 200; i++) { if (condition()) return; await delay(10); await settle(); }
    assert.fail("应在终态到来前绘制当前真实小块");
  };
  await waitUntil(() => Boolean(response));
  const row = () => view.nodes().find(node => node.props["data-mid"] === 20);
  const initialRow = row();
  let text = ""; let revision = 0;
  for (const delta of ["真", "实", "🙂", "逐", "块"]) {
    await delay(45); text += delta;
    response.write(frame("chat.snapshot", { projectId: 1, taskId: 7, messageId: 20, revision: ++revision,
      content: text, progressText: "正在生成回复…" }));
    await waitUntil(() => textOf(row()).includes(text));
    assert.equal(row(), initialRow, "真实增量更新已有消息而不触发整段进入动画");
    assert.equal(response.writableEnded, false);
    assert.equal(finished, 0);
  }
  response.write(frame("chat.finished", { projectId: 1, taskId: 7, messageId: 20, status: "SUCCEEDED" }));
  await waitUntil(() => finished === 1 && !textOf(row()).includes("正在生成回复"));
  assert.ok(textOf(row()).includes("真实🙂逐块"));
});
