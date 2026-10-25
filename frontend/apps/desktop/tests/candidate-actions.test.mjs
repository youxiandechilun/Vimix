import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { ref } from "vue";
import { createServer } from "vite";
import { mountComposableHost } from "./helpers/composable-host.mjs";
const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useCandidateActions } = await server.ssrLoadModule("/src/composables/use-candidate-actions.ts");
const { workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");

test("批量找回报告部分失败并保留可重试结果；单项忙态防止重复提交", async context => {
  const calls = []; let release; const notices = [];
  context.mock.method(workbenchApi, "restore", async id => {
    calls.push(id); if (id === 1) await new Promise(resolve => { release = resolve; });
    if (id === 2) throw new Error("文件缺失");
  });
  let refreshed = 0;
  const host = mountComposableHost(context, () => useCandidateActions(ref("7:8"), async () => { refreshed++; }, (...args) => notices.push(args)));
  const request = host.state.run("restore", [{ id: 1 }, { id: 2 }]);
  await host.state.run("restore", [{ id: 1 }]);
  assert.deepEqual(calls, [1]);
  release(); await request;
  assert.deepEqual(calls, [1, 2]);
  assert.equal(refreshed, 1);
  assert.equal(notices[0][1], true);
  assert.match(notices[0][0], /已完成 1 项，1 项未完成：文件缺失/);
  assert.deepEqual(host.state.busyIds.value, []);
});

for (const transition of ["切换会话", "卸载"]) test(`批量丢弃期间${transition}停止余下写入，晚到结果不刷新新会话`, async context => {
  const calls = []; let release; let refreshed = 0; let notices = 0;
  context.mock.method(workbenchApi, "discard", async id => { calls.push(id); await new Promise(resolve => { release = resolve; }); });
  const scope = ref("7:8");
  const host = mountComposableHost(context, () => useCandidateActions(scope, async () => { refreshed++; }, () => { notices++; }));
  const request = host.state.run("discard", [{ id: 1 }, { id: 2 }]);
  if (transition === "卸载") host.unmount(); else scope.value = "7:9";
  release(); await request;
  assert.deepEqual(calls, [1]); assert.equal(refreshed, 0); assert.equal(notices, 0);
});
