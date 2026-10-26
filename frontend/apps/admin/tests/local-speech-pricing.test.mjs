import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), configFile: false, appType: 'custom',
  logLevel: 'silent', server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { isLocalSpeechUrl, allowsFreeLocalSpeech, unitPriceIssue } = await server.ssrLoadModule('/src/modules/models/local-speech-price.ts');
const { parseModelView } = await server.ssrLoadModule('/src/modules/models/contracts.ts');
const { blankImportPrice, importPriceIssue, selectedPrices, retainedImportPrice } = await server.ssrLoadModule('/src/modules/models/catalog/import-pricing.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const local = { ...blankModel('SPEECH'), id: 12, connectionId: 9, code: 'local-voice', displayName: '本机口播',
  modelId: 'any-local-tts', baseUrl: 'http://127.0.0.1:18176/v1', enabled: true };
const zeroPrice = { id: 21, versionNo: 1, rateUncachedInput: null, rateOutput: null, rateCacheRead: null,
  rateCacheWrite: null, unitPriceMicro: '0', costEvidence: null, effectiveAt: '2026-10-26T00:00:00Z', enabled: true };
const free = { ...blankImportPrice(), configured: true, unitPrice: 0 };

test('本机地址只接受明确的 HTTP loopback，不能通过 URL 归一化或凭据扩展范围', () => {
  for (const url of ['http://localhost', 'http://localhost:80/v1', 'http://127.0.0.1:65535/v1/audio', 'http://[::1]:18176/v1']) {
    assert.equal(isLocalSpeechUrl(url), true, url);
  }
  for (const url of [null, '', 'https://localhost/v1', 'http://127.0.0.2/v1', 'http://127.1/v1', 'http://2130706433/v1',
    'http://0x7f000001/v1', 'http://0177.0.0.1/v1', 'http://localhost.example/v1', 'http://localhost./v1',
    'http://remote.invalid/v1', 'http://user@localhost/v1', 'http://@localhost/v1', 'http://localhost@remote.invalid/v1',
    'http://localhost:0/v1', 'http://localhost:65536/v1', 'http://localhost:-1/v1', 'http://localhost/v1?token=x',
    'http://localhost/v1?', 'http://localhost/v1#', 'http://localhost/v1#fragment', ' http://localhost/v1',
    'http://localhost\\@remote.invalid/v1', 'http://LOCALHOST/v1', 'HTTP://localhost/v1', 'http://localhost/%GG']) {
    assert.equal(isLocalSpeechUrl(url), false, String(url));
  }
});

test('本机配音允许零价格且与模型名称无关，云端和其他媒体类型保留最低价格', () => {
  assert.equal(allowsFreeLocalSpeech(local), true);
  assert.equal(unitPriceIssue(local, 0), null);
  assert.equal(unitPriceIssue({ ...local, modelId: 'a-different-model' }, 0), null);
  for (const value of [null, undefined, NaN, Infinity, -1, 0.0000001]) assert.notEqual(unitPriceIssue(local, value), null);
  for (const patch of [{ baseUrl: 'https://cloud.invalid/v1' }, { protocol: 'other-speech' }, { isDev: true },
    { kind: 'IMAGE' }, { kind: 'VIDEO' }, { kind: 'TRANSCRIPTION' }]) {
    const model = { ...local, ...patch };
    assert.equal(allowsFreeLocalSpeech(model), false);
    assert.notEqual(unitPriceIssue(model, 0), null);
    assert.equal(unitPriceIssue(model, 0.000001), null);
  }
});

test('模型响应保留本机配音的零微积分，拒绝同样零价的云模型和无效价格', () => {
  assert.equal(parseModelView({ model: local, prices: [zeroPrice] }).prices[0].unitPriceMicro, '0');
  assert.equal(parseModelView({ model: local, prices: [{ ...zeroPrice, unitPriceMicro: 0 }] }).prices[0].unitPriceMicro, '0');
  for (const model of [{ ...local, baseUrl: 'https://cloud.invalid/v1' }, { ...local, isDev: true },
    { ...local, kind: 'IMAGE' }, { ...local, protocol: 'other-speech' }]) {
    assert.throws(() => parseModelView({ model, prices: [zeroPrice] }), /价格配置不完整/);
  }
  for (const unitPriceMicro of [null, '-1', Number.NaN]) {
    assert.throws(() => parseModelView({ model: local, prices: [{ ...zeroPrice, unitPriceMicro }] }));
  }
  const retained = retainedImportPrice({ model: local, prices: [zeroPrice] }, Date.parse('2026-10-26T01:00:00Z'));
  assert.equal(retained.unitPrice, 0);
  assert.equal(importPriceIssue(local, retained), null);
});

test('新导入零价使用实际供应商地址，行内伪造 URL 不能把云配音变为免费', () => {
  const draft = { ...local, id: 0, connectionId: null };
  assert.notEqual(importPriceIssue(draft, free), null, '新草稿没有实际供应商上下文');
  assert.notEqual(importPriceIssue(draft, free, 'https://cloud.invalid/v1'), null);
  assert.equal(importPriceIssue(draft, free, local.baseUrl), null);
  const prices = new Map([[draft.modelId, free]]);
  assert.throws(() => selectedPrices([draft], prices, 'https://cloud.invalid/v1'), /至少/);
  const selected = selectedPrices([draft], prices, local.baseUrl);
  assert.equal(selected[0].price.unitPricePointsDecimal, 0);
  assert.equal(importPriceIssue({ ...draft, baseUrl: 'https://spoof.invalid' }, free, local.baseUrl), null,
    '以真实供应商地址为准，不使用候选自带地址');
});
