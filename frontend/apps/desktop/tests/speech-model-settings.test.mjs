import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { componentServer, mountComponent, textOf } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const { default: ModelsSection } = await server.ssrLoadModule('/src/components/settings/ModelsSection.vue');
const { modelApi } = await server.ssrLoadModule('/src/api/modules.ts');

test('配音设置按成功段展示价格，已就绪的零价可选而缺少价格仍不可选', async context => {
  const options = [
    { id: 1, displayName: '本机配音', kind: 'SPEECH', isDev: false, priceReady: true, unitPriceMicro: '0' },
    { id: 2, displayName: '云配音', kind: 'SPEECH', isDev: false, priceReady: true, unitPriceMicro: '2500000' },
    { id: 3, displayName: '未定价配音', kind: 'SPEECH', isDev: false, priceReady: false, unitPriceMicro: null },
  ];
  context.mock.method(modelApi, 'preferences', async () => [{ kind: 'SPEECH', status: 'OK', selectedModelId: 1,
    effective: options[0], options }]);
  context.mock.method(modelApi, 'update', async () => { throw new Error('查看设置不应改默认模型'); });
  const view = await mountComponent(context, ModelsSection, {}, { plugins: [createPinia()] });
  const speech = view.nodes().find(node => node.tag === 'select' && node.props.id === 'model-SPEECH');
  const byId = id => speech.children.find(node => node.tag === 'option' && node.props.value === id);
  assert.match(textOf(byId(1)), /本机配音.*0 积分 \/ 段成功配音/);
  assert.equal(byId(1).props.disabled, false);
  assert.match(textOf(byId(2)), /云配音.*2\.5 积分 \/ 段成功配音/);
  assert.equal(byId(3).props.disabled, true);
  assert.match(textOf(byId(3)), /价格未配置/);
  assert.doesNotMatch(textOf(view.host), /千字符/);
  assert.equal(modelApi.update.mock.calls.length, 0);
});
