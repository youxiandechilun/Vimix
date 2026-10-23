import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useTranscriptionPrice } = await server.ssrLoadModule("/src/composables/useTranscriptionPrice.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
const response = preferences => new Response(JSON.stringify({ code: "OK", data: preferences }));
const model = { displayName: "测试转写", priceReady: true, unitPriceMicro: "1234567" };
const preference = { kind: "TRANSCRIPTION", status: "OK", effective: model };

test("只有涉及音频时获取价格，展示当前模型精确到微积分的单次费用", async context => {
  let calls = 0;
  context.mock.method(globalThis, "fetch", async () => { calls++; return response([preference]); });
  const scope = effectScope();
  context.after(() => scope.stop());
  const enabled = ref(false);
  const state = scope.run(() => useTranscriptionPrice(enabled));
  assert.equal(calls, 0);
  enabled.value = true;
  await settle();
  assert.equal(calls, 1);
  assert.match(state.notice.value, /测试转写.*1\.234567.*缓存复用不重复计费/);
});

test("只有明确选择本机才免费，未选择、失效与读取错误均阻止转写", async context => {
  const scope = effectScope();
  context.after(() => scope.stop());
  let result = [];
  context.mock.method(globalThis, "fetch", async () => response(result));
  const enabled = ref(true);
  const state = scope.run(() => useTranscriptionPrice(enabled));
  await settle();
  assert.match(state.notice.value, /请先在设置中选择/);
  assert.equal(state.unitPriceMicro.value, null);
  enabled.value = false;
  await nextTick();
  result = [{ ...preference, status: "LOCAL", effective: null }];
  enabled.value = true;
  await settle();
  assert.match(state.notice.value, /已选择本机 Whisper.*不扣积分/);
  assert.equal(state.unitPriceMicro.value, 0n);
  enabled.value = false;
  await nextTick();
  result = [{ ...preference, status: "UNAVAILABLE", effective: null }];
  enabled.value = true;
  await settle();
  assert.match(state.notice.value, /已不可用/);
  enabled.value = false;
  await nextTick();
  context.mock.method(globalThis, "fetch", async () => { throw new Error("network unavailable"); });
  enabled.value = true;
  await settle();
  assert.match(state.notice.value, /暂未取得语音转写价格/);
  assert.doesNotMatch(state.notice.value, /不扣积分/);
});

test("关闭后取消请求，迟到的旧价格不能覆盖重新打开后的价格", async context => {
  let completeOld;
  let oldSignal;
  let calls = 0;
  context.mock.method(globalThis, "fetch", async (_url, options) => {
    calls++;
    if (calls === 1) {
      oldSignal = options.signal;
      return await new Promise(resolve => { completeOld = resolve; });
    }
    return response([{ ...preference, effective: { ...model, displayName: "新转写模型" } }]);
  });
  const scope = effectScope();
  context.after(() => scope.stop());
  const enabled = ref(true);
  const state = scope.run(() => useTranscriptionPrice(enabled));
  enabled.value = false;
  await nextTick();
  assert.equal(oldSignal.aborted, true);
  enabled.value = true;
  await settle();
  completeOld(response([preference]));
  await settle();
  assert.match(state.notice.value, /新转写模型/);
});
