import assert from "node:assert/strict";
import { test } from "node:test";
import { businessIntegration } from "../tools.js";
import type { BackendClient } from "../backend-client.js";

test("画布整理按当前工作单元转发，不访问媒体生成接口", async () => {
  const calls: unknown[][] = [];
  const backend = { callTool: async (...args: unknown[]) => {
    calls.push(args); return { content: [{ type: "text", text: "已保存画布" }], isError: false };
  } } as unknown as BackendClient;
  const integration = businessIntegration(backend, "unit-current", "unit-token", ["vimix_canvas_save"], { reportProgress: false });
  const tools = await integration.tools!({} as never);
  assert.equal(tools.length, 1);
  const tool = tools[0]!;
  assert.equal(tool.name, "vimix_canvas_save");
  assert.equal(tool.scheduling?.parallelSafe, false);
  const input = { expectedRevision: "a".repeat(64), elements: [
    { type: "CHARACTER", name: "同一人物", description: "两个效果", assetIds: [1, 2], shotNos: [1] },
    { type: "SCENE", name: "文字场景", description: "没有参考图", assetIds: [], shotNos: [2] },
  ] };
  const result = await tool.execute("call-1", input, new AbortController().signal);
  assert.equal(result.isError, false);
  assert.deepEqual(calls[0]?.slice(0, 4), ["unit-current", "unit-token", "vimix_canvas_save", input]);
});

test("未被当前单元授权的画布写工具不向模型注册", async () => {
  const integration = businessIntegration({} as BackendClient, "u", "t", ["vimix_project_get"]);
  assert.deepEqual((await integration.tools!({} as never)).map(tool => tool.name), ["vimix_project_get"]);
});
