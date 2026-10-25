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
const { parsePaymentChannels, paymentDraft, paymentInput } = await server.ssrLoadModule("/src/modules/payments/contracts.ts");
const { defaultSmsFields, readSmsTemplate, smsBody, smsHeaders, smsGatewayUrl, replaceSmsGatewayBase, validateSmsFields } = await server.ssrLoadModule("/src/modules/access/sms/sms-template.ts");

const instant = "2026-10-19T00:00:00Z";
const channel = {
  channel: "EMAIL", provider: "SMTP", status: "VERIFIED", sender: "noreply@example.com", hasSecret: true,
  configJson: '{"host":"smtp.example.com","port":465,"security":"SSL","username":"mail@example.com","fromName":"Vimix"}',
  lastTestAt: instant, lastTestResult: "服务商已受理",
};
const access = {
  methods: [{ method: "PASSWORD", enabled: true }], channels: [channel],
  policy: { codeLength: 6, ttlSeconds: 300, resendSeconds: 60, maxAttempts: 5 },
};
const textModel = { ...blankModel("TEXT"), id: 1, code: "text-model", displayName: "测试模型", provider: "openai", modelId: "model", baseUrl: "https://example.com/v1", updatedAt: instant };
const textPrice = { id: 1, versionNo: 1, rateUncachedInput: 0, rateOutput: 1.5, rateCacheRead: 0, rateCacheWrite: 0, unitPriceMicro: null, costEvidence: "真实价格记录", effectiveAt: instant, enabled: true };
const payment = { channel: "ONLINE", provider: "EPAY", status: "ACTIVE", merchantId: "merchant", secretConfigured: true, configJson: '{"gateway":"https://pay.example.com/","payTypes":["alipay","wxpay"],"notifyBaseUrl":null,"returnUrl":null}' };

test("登录注册配置拒绝缺失字段、未知状态、通道错配和无效策略", () => {
  assert.deepEqual(parseAccessConfig(access), access);
  for (const invalid of [null, {}, { ...access, methods: [{ method: "UNKNOWN", enabled: true }] },
    { ...access, methods: [{ method: "PASSWORD", enabled: "true" }] },
    { ...access, channels: [{ ...channel, status: "ENABLED" }] },
    { ...access, channels: [{ ...channel, provider: "HTTP_SMS" }] },
    { ...access, channels: [{ ...channel, sender: undefined }] },
    { ...access, channels: [{ ...channel, hasSecret: undefined }] },
    { ...access, channels: [{ ...channel, hasSecret: "true" }] },
    { ...access, policy: { ...access.policy, resendSeconds: 9 } },
    { ...access, policy: { ...access.policy, ttlSeconds: Infinity } },
    { ...access, methods: [...access.methods, ...access.methods] }]) assert.throws(() => parseAccessConfig(invalid));
});

test("消息配置完整回填且请求头逐项校验，异常 JSON 不生成空配置", () => {
  const draft = channelDraft(channel);
  assert.equal(draft.host, "smtp.example.com");
  assert.equal(draft.secret, "", "已配置密码不回填到编辑草稿");
  assert.deepEqual(channelInput(draft, "更新配置").config, JSON.parse(channel.configJson));
  assert.equal(channelInput(draft, "更新配置").secret, null, "留空时保留原密码");
  const updated = channelInput({ ...draft, secret: "mail-test-key" }, "更换密码");
  assert.equal(updated.secret, "mail-test-key");
  assert.deepEqual(updated.config, JSON.parse(channel.configJson), "密码独立写入，不混入连接配置");
  for (const provider of ["NONE", "DEV_MAILBOX"]) {
    assert.equal(channelInput({ ...draft, provider, secret: "mail-test-key" }, "切换通道").secret, null);
  }
  assert.deepEqual(parseAccessConfig({ ...access, channels: [{ ...channel, secret: "never-return", secretCiphertext: "never-return", secretEnv: "legacy" }] }), access, "响应边界不携带任何多余密钥字段");
  assert.deepEqual(parseHeaders("Authorization: Bearer {secret}\nX-Trace: a:b"), { Authorization: "Bearer {secret}", "X-Trace": "a:b" });
  for (const configJson of ["{", "null", "[]", '{"host":123}', '{"port":"465"}', '{"headers":{"Authorization":12}}', '{"extra":1e309}']) {
    assert.throws(() => channelDraft({ ...channel, configJson }));
  }
  assert.throws(() => parseHeaders("Authorization Bearer token"));
  assert.throws(() => parseHeaders("Bad Header: x"));
  assert.throws(() => parseHeaders("Authorization: one\nauthorization: two"));
});

test("中文短信映射生成结构化和表单内容，动态占位符不被错误转义", () => {
  const fields = defaultSmsFields();
  const body = smsBody(fields, "JSON");
  assert.deepEqual(JSON.parse(body), { mobile: "{phone}", code: "{code}", signName: "{sender}" });
  const headers = smsHeaders([{ name: "Authorization", source: "bearerSecret", constant: "" }]);
  const parsed = readSmsTemplate("POST", "JSON", body, headers, "https://sms.example.com/send");
  assert.equal(parsed.supported, true);
  assert.deepEqual(parsed.fields, fields);
  assert.equal(parsed.headers[0].source, "bearerSecret");
  const formFields = [...fields, { name: "note", source: "constant", constant: "中文 & 固定文字" }, { name: "token", source: "bearerSecret", constant: "" }];
  const encoded = smsBody(formFields, "FORM");
  assert.match(encoded, /mobile=\{phone\}/);
  assert.match(encoded, /Bearer%20\{secret\}/);
  assert.deepEqual(readSmsTemplate("POST", "FORM", encoded, "", "https://sms.example.com/send").fields, formFields);
  assert.equal(smsBody(fields, "NONE"), "");
});

test("地址请求发送保留动态参数并独立修改服务地址", () => {
  const url = smsGatewayUrl("https://sms.example.com/send", [{ name: "mobile", source: "phone", constant: "" }, { name: "text", source: "constant", constant: "确认?编号" }]);
  const parsed = readSmsTemplate("GET", "NONE", "", "", url);
  assert.equal(parsed.supported, true);
  assert.equal(parsed.queryFields[0].source, "phone");
  assert.equal(parsed.queryFields[1].constant, "确认?编号");
  assert.equal(replaceSmsGatewayBase("https://another.example.com/send", url), url.replace("sms.example.com", "another.example.com"));
  assert.equal(readSmsTemplate("GET", "NONE", "", "", "https://sms.example.com/{secret}/send").supported, false);
});

test("历史复杂短信模板和扩展连接配置只读保留，修改签名不重写原模板", () => {
  const original = { url: "https://sms.example.com/send?apiKey={secret}", method: "PATCH", contentType: "JSON", headers: { Authorization: "Signature {secret}={sender}", "X-Custom": "fixed" }, body: '{"templateParam":{"code":"{code}"},"mobile":"{phone}"}', successContains: "accepted", vendorOptions: { retries: 2, metadata: ["a", true, null] } };
  const draft = channelDraft({ ...channel, channel: "SMS", provider: "HTTP_SMS", sender: "原签名", configJson: JSON.stringify(original) });
  assert.equal(readSmsTemplate(draft.method, draft.contentType, draft.body, draft.headers, draft.url).supported, false);
  const input = channelInput({ ...draft, sender: "新签名" }, "更新签名");
  assert.equal(input.secret, null, "不修改密钥时保留原值");
  assert.equal(channelInput({ ...draft, secret: "sms-test-key" }, "更换密钥").secret, "sms-test-key");
  assert.deepEqual(input.config, original);
  assert.equal(input.sender, "新签名");
  const custom = readSmsTemplate("POST", "JSON", '{"vendorCustom":"fixed"}', "X-Vendor: fixed", "https://sms.example.com/send");
  assert.equal(custom.supported, true);
  assert.equal(custom.fields[0].name, "vendorCustom");
  assert.equal(custom.headers[0].name, "X-Vendor");
});

test("短信映射拒绝重复名称和请求头换行，不把模板当作固定文字写入", () => {
  assert.notEqual(validateSmsFields([{ name: "", source: "code", constant: "" }]), "");
  assert.notEqual(validateSmsFields([{ name: "code", source: "code", constant: "" }, { name: "code", source: "phone", constant: "" }]), "");
  assert.notEqual(validateSmsFields([{ name: "Authorization", source: "constant", constant: "a\nb" }], true), "");
  assert.notEqual(validateSmsFields([{ name: "fixed", source: "constant", constant: "{unknown}" }]), "");
  assert.equal(validateSmsFields(defaultSmsFields()), "");
});

test("开发信箱只接受合法通道和时间，不将未知响应显示成空记录", () => {
  const mail = { id: 1, channel: "EMAIL", target: "admin-test", content: "测试消息", createdAt: instant };
  assert.deepEqual(parseDevMailbox([mail]), [mail]);
  for (const invalid of [null, [{ ...mail, channel: "PUSH" }], [{ ...mail, createdAt: "not-a-date" }], [{ ...mail, content: null }]]) assert.throws(() => parseDevMailbox(invalid));
});

test("模型与价格按类型校验，并保留零费率和字符串微积分", () => {
  assert.equal(parseModelView({ model: textModel, prices: [textPrice] }).prices[0].rateUncachedInput, 0);
  assert.equal(parseModelView({ model: textModel, prices: [{ ...textPrice, costEvidence: null }] }).prices[0].costEvidence, null);
  assert.equal(parseModelView({ model: textModel, prices: [textPrice] }).prices[0].costEvidence, "真实价格记录", "历史依据原样保留，新增价格不再要求填写");
  const media = { model: { ...blankModel("IMAGE"), id: 2, code: "image-model", displayName: "图片模型", provider: "ark", modelId: "image", updatedAt: instant }, prices: [{ ...textPrice, rateUncachedInput: null, rateOutput: null, rateCacheRead: null, rateCacheWrite: null, unitPriceMicro: "9223372036854775807" }] };
  assert.equal(parseModelView(media).prices[0].unitPriceMicro, "9223372036854775807");
  assert.equal(parseModelView({ ...media, prices: [{ ...media.prices[0], unitPriceMicro: 1000000 }] }).prices[0].unitPriceMicro, "1000000");
  const transcription = { model: { ...blankModel("TRANSCRIPTION"), id: 3, code: "transcription-model", displayName: "语音转写", provider: "openai-compatible", modelId: "configured-transcription", updatedAt: instant }, prices: [{ ...media.prices[0], unitPriceMicro: "1234567" }] };
  assert.equal(parseModelView(transcription).model.kind, "TRANSCRIPTION");
  assert.equal(parseModelView(transcription).prices[0].unitPriceMicro, "1234567");
  assert.throws(() => parseModelView({ ...transcription, prices: [{ ...transcription.prices[0], unitPriceMicro: null }] }));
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
  assert.equal(draft.secret, "", "已配置密钥不回填到编辑草稿");
  assert.deepEqual(draft.payTypes, ["alipay", "wxpay"]);
  for (const invalid of [[{ ...payment, provider: "UNKNOWN" }], [{ ...payment, status: "VERIFIED" }], [{ ...payment, configJson: {} }], [{ ...payment, merchantId: undefined }], [{ ...payment, secretConfigured: undefined }], [{ ...payment, secretConfigured: "true" }]]) assert.throws(() => parsePaymentChannels(invalid));
  for (const configJson of ["{", "null", "[]", '{"gateway":123}', '{"payTypes":"alipay"}', '{"payTypes":["alipay",123]}', '{"payTypes":["unsupported"]}']) assert.throws(() => paymentDraft({ ...payment, configJson }));
});

test("支付密钥只随写请求发送，空值保留原密钥且开发沙箱不发送密钥", () => {
  const draft = paymentDraft(payment);
  assert.equal(paymentInput(draft, "修改配置").secret, null);
  assert.equal(paymentInput({ ...draft, secret: "merchant-test-key" }, "更新密钥").secret, "merchant-test-key");
  assert.equal(paymentInput({ ...draft, provider: "DEV_SANDBOX", secret: "merchant-test-key" }, "切换沙箱").secret, null);
  const parsed = parsePaymentChannels([{ ...payment, secret: "never-return", secretCiphertext: "never-return", secretEnv: "legacy" }]);
  assert.deepEqual(parsed, [payment], "响应边界不携带任何多余密钥字段");
});
