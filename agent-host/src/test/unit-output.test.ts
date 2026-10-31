import assert from "node:assert/strict";
import { test } from "node:test";
import { Kernel, parseConfig, type FoundationEvent } from "@local/agent-foundation";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { collectUnitOutput } from "../unit-output.js";

function event(seq: number, type: string, data: Record<string, unknown>): FoundationEvent {
  return { seq, type, data, schemaVersion: 1, id: `event-${seq}`, runId: "run-test", sessionId: "session-test", timestamp: "2026-10-31T00:00:00Z" };
}

test("大事件流按有界页面收集尾部正式回复，诊断只保留最近状态", () => {
  const events = Array.from({ length: 1500 }, (_, index) => event(index + 1, "tool.started", { name: "vimix_project_get" }));
  events.push(event(1501, "assistant.message.committed", { message: { content: [{ type: "text", text: "最终回复" }] } }));
  let pages = 0;
  const result = collectUnitOutput({ eventCursor: () => 1501,
    replay: (_runId, after = 0, limit, until, maxBytes) => {
      assert.ok(limit !== undefined && limit <= 128);
      assert.equal(maxBytes, 512 * 1024);
      assert.equal(until, 1501);
      pages++;
      return events.filter(item => item.seq! > after && item.seq! <= until!).slice(0, limit);
    },
  }, "run-test");
  assert.equal(result.finalText, "最终回复");
  assert.ok(pages > 1);
  assert.equal(result.trace.split(" | ").length, 256);
});

test("工具原始错误正文和非标识状态不进入宿主诊断", () => {
  for (const reason of ["Bearer private-token-value", "private-token-value"]) {
    const events = [event(1, "tool.settled", { name: "vimix_project_get", isError: true, reason,
      result: { content: [{ type: "text", text: "private-request https://private.test/?key=secret" }] } })];
    const result = collectUnitOutput({ eventCursor: () => 1, replay: () => events }, "run-test");
    assert.equal(result.trace, "tool.settled:vimix_project_get::failed");
    assert.equal(result.trace.includes("private"), false);
  }
});

test("没有推进游标的异常回放不形成死循环", () => {
  let pages = 0;
  const result = collectUnitOutput({ eventCursor: () => 10, replay: () => { pages++; return [event(0, "tool.started", {})]; } }, "run-test");
  assert.equal(pages, 1);
  assert.equal(result.finalText, "");
});

test("真实SDK回放仍交付超过分页字节预算的首个事件，不丢后续正式回复", async context => {
  const root = await mkdtemp(path.join(tmpdir(), "vimix-unit-output-test-"));
  let kernel: Kernel | undefined;
  context.after(async () => {
    await kernel?.close();
    assert.equal(path.dirname(root), path.resolve(tmpdir()));
    assert.ok(path.basename(root).startsWith("vimix-unit-output-test-"));
    await rm(root, { recursive: true, force: true });
  });
  kernel = new Kernel(parseConfig({ dataDir: path.join(root, "sdk"), workspaceRoots: [root],
    routes: { main: { kind: "text", adapter: "openai-completions", model: "fixture", baseUrl: "http://127.0.0.1:1" } },
    defaultRoutes: { chat: "main", code: "main", office: "main" }, memory: { enabled: false, autoExtract: false },
  }));
  const store = kernel.store, runId = "run-large-event";
  store.put("runs", { id: runId, sessionId: "session-large-event" });
  store.emit(runId, "tool.settled", { name: "vimix_project_get", isError: false,
    result: { content: [{ type: "text", text: "x".repeat(600 * 1024) }] } });
  store.emit(runId, "assistant.message.committed", { message: { content: [{ type: "text", text: "大工具结果之后的正式回复" }] } });
  const first = store.replay(runId, 0, 128, store.eventCursor(runId), 512 * 1024);
  assert.equal(first.length, 1, "超大首项单独交付，下一事件留待后续页");
  assert.equal(first[0]?.type, "tool.settled");
  assert.ok(Buffer.byteLength(JSON.stringify(first), "utf8") > 512 * 1024);
  assert.equal(collectUnitOutput(store, runId).finalText, "大工具结果之后的正式回复");
});
