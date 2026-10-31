import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const { default: MessageAttachments } = await server.ssrLoadModule('/src/components/workbench/MessageAttachments.vue');
const { assetApi } = await server.ssrLoadModule('/src/api/modules.ts');
const attachment = (id, assetType, changes = {}) => ({ id, assetType, name: `文件${id}`, mimeType: null, url: null, thumbnailUrl: null, ...changes });

test('消息图片和文件显示真实缩略图与名称，无移除控件，不读取未展开的文本', async context => {
  const requests = [];
  context.mock.method(assetApi, 'get', async id => { requests.push(id); throw Error('must not read'); });
  const view = await mountComponent(context, MessageAttachments, { attachments: [
    attachment(1, 'IMAGE', { name: '人物参考.png', url: '/signed/full.png', thumbnailUrl: '/signed/thumb.png' }),
    attachment(2, 'AUDIO', { name: '配音.wav', url: '/signed/audio.wav' }), attachment(3, 'TEXT', { name: '剧本.txt' }),
  ] });
  assert.equal(view.nodes().find(node => node.tag === 'img').props.src, '/signed/thumb.png');
  const full = view.nodes().find(node => node.tag === 'a' && node.props['aria-label'] === '查看图片 人物参考.png');
  assert.equal(full.props.href, '/signed/full.png'); assert.match(full.props.rel, /noopener/);
  assert.match(textOf(view.host), /配音.wav/); assert.match(textOf(view.host), /剧本.txt/);
  assert.equal(view.nodes().some(node => String(node.props['aria-label']).includes('移除')), false);
  assert.deepEqual(requests, []);
});

test('文本附件主动展开实际保存内容，失败可见，换附件后忽略旧响应', async context => {
  const before = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { getItem: () => 'attachment-test' } });
  context.after(() => { if (before) Object.defineProperty(globalThis, 'localStorage', before); else delete globalThis.localStorage; });
  let resolve;
  context.mock.method(assetApi, 'get', async id => id === 1 ? new Promise(yes => { resolve = yes; }) : { asset: { id, assetType: 'TEXT' }, textContent: '新附件真实内容' });
  const view = await mountComponent(context, MessageAttachments, { attachments: [attachment(1, 'TEXT')] });
  const reading = view.nodes().find(node => node.tag === 'button').props.onClick(); await settle();
  view.props.value = { attachments: [attachment(2, 'TEXT')] }; await settle();
  await click(view.nodes().find(node => node.tag === 'button'));
  assert.match(textOf(view.host), /新附件真实内容/);
  resolve({ asset: { id: 1, assetType: 'TEXT' }, textContent: '旧响应不应覆盖' }); await reading; await settle();
  assert.doesNotMatch(textOf(view.host), /旧响应不应覆盖/);
  assert.match(textOf(view.host), /新附件真实内容/);
});

test('不把异常URL渲染成可点击附件或图片', async context => {
  const view = await mountComponent(context, MessageAttachments, { attachments: [attachment(1, 'IMAGE', { url: 'javascript:alert(1)', thumbnailUrl: '//third-party.invalid/x.png' })] });
  assert.equal(view.nodes().some(node => node.tag === 'img' || node.tag === 'a'), false);
  assert.match(textOf(view.host), /附件暂不可读取/);
});
