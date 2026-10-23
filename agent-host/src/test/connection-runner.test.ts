import assert from "node:assert/strict";
import { mkdtemp, readdir, rm } from "node:fs/promises";
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import path from "node:path";
import { test } from "node:test";
import { BackendClient } from "../backend-client.js";
import type { HostConfig } from "../config.js";
import { parseUnitRequest, type UnitResult } from "../contracts.js";
import { StreamGuard } from "../stream-guard.js";
import { UnitRunner } from "../unit-runner.js";

test("后台连接的 Key 可供 SDK 真实调用，共享连接下两个模型分别使用自己的模型 ID", { timeout: 30000 }, async context => {
  const root = await mkdtemp(path.join(tmpdir(), "vimix-model-connection-test-"));
  const requests: { auth: string | undefined; model: string; effort: unknown; reasoning: unknown; thinking: unknown }[] = [];
  const upstream = createServer((req, res) => {
    void (async () => {
      let body = "";
      for await (const chunk of req) body += String(chunk);
      const parsed = JSON.parse(body) as { model: string; reasoning_effort?: unknown; reasoning?: unknown; thinking?: unknown };
      requests.push({ auth: req.headers.authorization, model: parsed.model, effort: parsed.reasoning_effort, reasoning: parsed.reasoning, thinking: parsed.thinking });
      const frame = (delta: object, finish: string | null) => `data: ${JSON.stringify({ id: "chat-test", object: "chat.completion.chunk", created: 1, model: parsed.model, choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;
      res.writeHead(200, { "Content-Type": "text/event-stream" });
      res.end(frame({ role: "assistant", content: "连接成功" }, null) + frame({}, "stop") + "data: [DONE]\n\n");
    })().catch(() => { res.writeHead(500); res.end(); });
  });
  await new Promise<void>(resolve => upstream.listen(0, "127.0.0.1", resolve));
  let guard: StreamGuard;
  const host = createServer((req, res) => void guard.handle(req, res));
  await new Promise<void>(resolve => host.listen(0, "127.0.0.1", resolve));
  const port = (host.address() as AddressInfo).port;
  guard = new StreamGuard(port);
  context.after(async () => {
    upstream.closeAllConnections(); upstream.close(); host.closeAllConnections(); host.close();
    assert.equal(path.dirname(root), path.resolve(tmpdir()));
    assert.ok(path.basename(root).startsWith("vimix-model-connection-test-"));
    await rm(root, { recursive: true, force: true });
  });
  const results: UnitResult[] = [];
  const config: HostConfig = { port, internalToken: "test", backendUrl: "http://127.0.0.1:1", unitsRoot: root, environment: "local", skillsDir: root };
  class ConnectionBackend extends BackendClient {
    override async authorizeBilling(): Promise<void> {}
    override async recordBilling(): Promise<void> {}
    override async result(result: UnitResult): Promise<void> { results.push(result); }
  }
  const backend = new ConnectionBackend(config);
  const runner = new UnitRunner(config, backend, guard);
  for (const model of ["model-a", "model-b"]) {
    const request = parseUnitRequest({
      unitId: "u_connection_" + model.replaceAll("-", "_"), unitToken: "test-token", billingAccount: "user:42", purpose: "CHAT", instructions: "直接回复", text: "hi", maxSteps: 2,
      route: { adapter: "openai-completions", model, baseUrl: `http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`,
        apiKey: "shared-connection-key", contextWindow: 32000, maxOutputTokens: 4096, acceptsImages: false,
        reasoningEffort: model === 'model-b' ? 'high' : null, supportedReasoningEfforts: model === 'model-b' ? ['high'] : [] },
    });
    await runner.run(request);
  }
  assert.equal(results.length, 2);
  for (const result of results) {
    assert.equal(result.status, "completed", result.error ?? "");
    assert.equal(result.finalText, "连接成功");
    assert.equal(result.cleaned, true);
  }
  assert.deepEqual(requests, [
    { auth: "Bearer shared-connection-key", model: "model-a", effort: undefined, reasoning: undefined, thinking: undefined },
    { auth: "Bearer shared-connection-key", model: "model-b", effort: 'high', reasoning: undefined, thinking: undefined },
  ]);
  assert.deepEqual(await readdir(root), []);
});
