import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { parseAccessConfig, parseDevMailbox } = await server.ssrLoadModule("/src/modules/access/contracts.ts");
const { channelDraft, channelInput, parseHeaders } = await server.ssrLoadModule("/src/modules/access/channel-config.ts");
const { parseModels, parseModelView } = await server.ssrLoadModule("/src/modules/models/contracts.ts");
const { blankModel } = await server.ssrLoadModule("/src/modules/models/types.ts");
const { parsePaymentChannels, paymentDraft } = await server.ssrLoadModule("/src/modules/payments/contracts.ts");

const instant = "2026-10-19T00:00:00Z";
const channel = {
  channel: "EMAIL", provider: "SMTP", status: "VERIFIED", sender: "noreply@example.com", secretEnv: "SMTP_PASSWORD",
  configJson: '{"host":"smtp.example.com","port":465,"security":"SSL","username":"mail@example.com","fromName":"Vimix"}',
  lastTestAt: instant, lastTestResult: "服务商已受理",
};
const access = {
  methods: [{ method: "PASSWORD", enabled: true }], channels: [channel],
  policy: { codeLength: 6, ttlSeconds: 300, resendSeconds: 60, maxAttempts: 5 },
};
const textModel = { ...blankModel("TEXT"), id: 1, code: "text-model", displayName: "测试模型", provider: "openai", modelId: "model", baseUrl: "https://example.com/v1", updatedAt: instant };
const textPrice = { id: 1, versionNo: 1, rateUncachedInput: 0, rateOutput: 1.5, rateCacheRead: 0, rateCacheWrite: 0, unitPriceMicro: null, costEvidence: "真实价格记录", effectiveAt: instant, enabled: true };
const payment = { channel: "ONLINE", provider: "EPAY", status: "ACTIVE", merchantId: "merchant", secretEnv: "EPAY_KEY", configJson: '{"gateway":"https://pay.example.com/","payTypes":["alipay","wxpay"],"notifyBaseUrl":null,"returnUrl":null}' };

test("登录注册配置拒绝缺失字段、未知状态、通道错配和无效策略", () => {
  assert.deepEqual(parseAccessConfig(access), access);
  for (const invalid of [null, {}, { ...access, methods: [{ method: "UNKNOWN", enabled: true }] },
    { ...access, methods: [{ method: "PASSWORD", enabled: "true" }] },
    { ...access, channels: [{ ...channel, status: "ENABLED" }] },
    { ...access, channels: [{ ...channel, provider: "HTTP_SMS" }] },
    { ...access, channels: [{ ...channel, sender: undefined }] },
    { ...access, policy: { ...access.policy, resendSeconds: 9 } },
    { ...access, policy: { ...access.policy, ttlSeconds: Infinity } },
    { ...access, methods: [...access.methods, ...access.methods] }]) assert.throws(() => parseAccessConfig(invalid));
});

test("消息配置完整回填且请求头逐项校验，异常 JSON 不生成空配置", () => {
  const draft = channelDraft(channel);
  assert.equal(draft.host, "smtp.example.com");
  assert.deepEqual(channelInput(draft, "更新配置").config, JSON.parse(channel.configJson));
  assert.deepEqual(parseHeaders("Authorization: Bearer {secret}\nX-Trace: a:b"), { Authorization: "Bearer {secret}", "X-Trace": "a:b" });
  for (const configJson of ["{", "null", "[]", '{"host":123}', '{"port":"465"}', '{"headers":{"Authorization":12}}', '{"security":"INVALID"}']) {
    assert.throws(() => channelDraft({ ...channel, configJson }));
  }
  assert.throws(() => parseHeaders("Authorization Bearer token"));
  assert.throws(() => parseHeaders("Bad Header: x"));
});

test("开发信箱只接受合法通道和时间，不将未知响应显示成空记录", () => {
  const mail = { id: 1, channel: "EMAIL", target: "admin-test", content: "测试消息", createdAt: instant };
  assert.deepEqual(parseDevMailbox([mail]), [mail]);
  for (const invalid of [null, [{ ...mail, channel: "PUSH" }], [{ ...mail, createdAt: "not-a-date" }], [{ ...mail, content: null }]]) assert.throws(() => parseDevMailbox(invalid));
});

test("模型与价格按类型校验，并保留零费率和字符串微积分", () => {
  assert.equal(parseModelView({ model: textModel, prices: [textPrice] }).prices[0].rateUncachedInput, 0);
  const media = { model: { ...blankModel("IMAGE"), id: 2, code: "image-model", displayName: "图片模型", provider: "ark", modelId: "image", updatedAt: instant }, prices: [{ ...textPrice, rateUncachedInput: null, rateOutput: null, rateCacheRead: null, rateCacheWrite: null, unitPriceMicro: "9223372036854775807" }] };
  assert.equal(parseModelView(media).prices[0].unitPriceMicro, "9223372036854775807");
  assert.equal(parseModelView({ ...media, prices: [{ ...media.prices[0], unitPriceMicro: 1000000 }] }).prices[0].unitPriceMicro, "1000000");
  for (const invalid of [null, [{ model: { ...textModel, kind: "AUDIO" }, prices: [] }],
    [{ model: { ...textModel, enabled: 1 }, prices: [] }],
    [{ model: { ...textModel, id: Number.MAX_SAFE_INTEGER + 1 }, prices: [] }],
    [{ model: textModel, prices: [{ ...textPrice, rateOutput: null }] }],
    [{ model: textModel, prices: [{ ...textPrice, rateOutput: -1 }] }],
    [{ ...media, prices: [{ ...media.prices[0], unitPriceMicro: 0 }] }],
    [{ ...media, prices: [{ ...media.prices[0], unitPriceMicro: Number.MAX_SAFE_INTEGER + 1 }] }]]) assert.throws(() => parseModels(invalid));
});

test("支付配置拒绝未知服务商、无效 JSON 和不支持的支付方式，保留合法空值", () => {
  assert.deepEqual(parsePaymentChannels([payment]), [payment]);
  const draft = paymentDraft(payment);
  assert.equal(draft.gateway, "https://pay.example.com/");
  assert.equal(draft.notifyBaseUrl, "");
  assert.deepEqual(draft.payTypes, ["alipay", "wxpay"]);
  for (const invalid of [[{ ...payment, provider: "UNKNOWN" }], [{ ...payment, status: "VERIFIED" }], [{ ...payment, configJson: {} }], [{ ...payment, merchantId: undefined }]]) assert.throws(() => parsePaymentChannels(invalid));
  for (const configJson of ["{", "null", "[]", '{"gateway":123}', '{"payTypes":"alipay"}', '{"payTypes":["alipay",123]}', '{"payTypes":["unsupported"]}']) assert.throws(() => paymentDraft({ ...payment, configJson }));
});
