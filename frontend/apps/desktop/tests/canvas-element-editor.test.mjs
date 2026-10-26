import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { Handle } from '@vue-flow/core';
import { h } from 'vue';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';
const server = await componentServer(resolve(import.meta.dirname, '..')); after(() => server.close());
const Editor = (await server.ssrLoadModule('/src/components/canvas/CanvasElementEditor.vue')).default;
const Node = (await server.ssrLoadModule('/src/components/canvas/ElementNode.vue')).default;
const Material = (await server.ssrLoadModule('/src/components/canvas/CanvasMaterialNode.vue')).default;
const canvas = { revision: 'v1', planId: 70, planVersionNo: 2, source: 'CREATION', shots: [{ no: 1, startSec: 0, endSec: 3, caption: '人物进场' }, { no: 2, startSec: 3, endSec: 6, caption: '第二位人物' }] };
const assets = [{ id: 21, name: '人物正面照片', assetType: 'IMAGE', previewUrl: '/a.jpg' }, { id: 22, name: '人物侧面照片', assetType: 'IMAGE', previewUrl: '/b.jpg' }];
const entity = { element: { id: 'stable-person-b', type: 'CHARACTER', name: '阿哲', description: '原人物描述', shots: [2] }, origin: 'MODEL', assets, planVersionId: 70, action: 'KEEP', replacement: null, stale: false };
const labeled = (view, label) => view.nodes().find(node => node.props['aria-label'] === label);
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node) === label);

test('编辑真实元素保留独立ID、多素材和当前镜头；保存原始revision且不被后台刷新覆盖输入', async context => {
  const saves = []; const view = await mountComponent(context, Editor, { canvas, view: entity, library: assets, busy: false, disabled: false, onSave: (...args) => saves.push(args) });
  assert.equal(labeled(view, '元素类型').props.disabled, true);
  labeled(view, '元素名称').props['onUpdate:modelValue']('阿哲 · 成年');
  labeled(view, '元素描述').props['onUpdate:modelValue']('保留白色外套，独立修改这个人物');
  await settle(); view.props.value = { ...view.props.value, canvas: { ...canvas, revision: 'v2' } }; await settle();
  await click(button(view, '保存元素'));
  assert.deepEqual(saves, [[{ id: 'stable-person-b', type: 'CHARACTER', name: '阿哲 · 成年', description: '保留白色外套，独立修改这个人物', assetIds: [21, 22], shotNos: [2] }, 'v1']]);
});

test('旧版本元素不默认选中新版本同号镜头；文字场景可无图保存', async context => {
  const saves = []; const view = await mountComponent(context, Editor, { canvas, view: { ...entity, element: { ...entity.element, type: 'SCENE', name: '雨夜街道', description: '霓虹灯映在积水里' }, assets: [], planVersionId: 69 }, library: [], busy: false, disabled: false, onSave: (...args) => saves.push(args) });
  assert.ok(view.nodes().filter(node => node.props.type === 'checkbox').every(node => !node.props.checked));
  await click(button(view, '保存元素')); assert.deepEqual(saves[0][0].assetIds, []); assert.deepEqual(saves[0][0].shotNos, []);
});

test('未分类图片不猜人物或场景，用户选择分类和描述后才可保存；保存中禁重复', async context => {
  const saves = []; const material = { kind: 'ASSET', id: 21, name: '上传照片', type: 'IMAGE', previewUrl: '/a.jpg', assetIds: [21], classified: false };
  const view = await mountComponent(context, Editor, { canvas, material, library: assets, busy: false, disabled: false, onSave: (...args) => saves.push(args) });
  assert.equal(button(view, '保存元素').props.disabled, true);
  labeled(view, '元素类型').props['onUpdate:modelValue']('CHARACTER'); labeled(view, '元素描述').props['onUpdate:modelValue']('第二个人物'); await settle();
  await click(button(view, '保存元素')); assert.equal(saves[0][0].type, 'CHARACTER'); assert.deepEqual(saves[0][0].assetIds, [21]); assert.equal(saves[0][0].id, undefined);
  view.props.value = { ...view.props.value, busy: true }; await settle(); assert.equal(button(view, '保存中…').props.disabled, true);
});

test('元素节点展示各自真实照片，多图不复用别的人物；无图场景显示文字而不是假封面', async context => {
  context.mock.method(Handle, 'setup', () => () => h('handle'));
  const data = { view: entity, frame: null, active: false, source: 'CREATION', onDropSource() {} };
  const view = await mountComponent(context, Node, { data });
  assert.deepEqual(view.nodes().filter(node => node.tag === 'img').map(node => node.props.src), ['/a.jpg', '/b.jpg']);
  assert.match(textOf(view.host), /2 份关联素材.*参考图/); assert.doesNotMatch(textOf(view.host), /stable-person-b|未设置/);
  view.props.value = { data: { ...data, view: { ...entity, assets: [], element: { ...entity.element, type: 'SCENE', name: '雨夜街道' } } } }; await settle();
  assert.equal(view.nodes().filter(node => node.tag === 'img').length, 0); assert.match(textOf(view.host), /文字场景 · 未关联参考图/);
});

test('待分类素材拖出遵守现有协议，主动分类不会自动生成', async context => {
  const data = { material: { kind: 'PROFILE', id: 7, name: '小雨人物资料', type: 'PERSON', previewUrl: '/person.jpg', assetIds: [21, 22], classified: false }, onClassify: context.mock.fn() };
  const view = await mountComponent(context, Material, { data }); const transferred = [];
  const node = view.nodes().find(node => node.props.draggable);
  node.props.onDragstart({ dataTransfer: { setData: (...args) => transferred.push(args) } });
  assert.equal(transferred[0][0], 'application/x-vimix-source'); assert.deepEqual(JSON.parse(transferred[0][1]), { kind: 'PROFILE', id: 7, name: '小雨人物资料', type: 'PERSON', url: '/person.jpg' });
  await click(button(view, '分类为独立元素')); assert.equal(data.onClassify.mock.calls.length, 1);
});
