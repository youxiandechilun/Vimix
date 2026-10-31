import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { h, ref } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const MessageList = (await server.ssrLoadModule('/src/components/workbench/MessageList.vue')).default;
const ChatHeader = (await server.ssrLoadModule('/src/components/workbench/ChatHeader.vue')).default;
const ProjectElementCanvas = (await server.ssrLoadModule('/src/components/canvas/ProjectElementCanvas.vue')).default;
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { workbenchApi, canvasApi, assetApi, modelApi, referenceApi } = await server.ssrLoadModule('/src/api/modules.ts');
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const message = (id, changes = {}) => ({ id, role: 'AGENT', kind: 'TEXT', content: '已给出方案骨架，请确认可以生成。',
  status: 'COMPLETE', createdAt: '2026-10-29T00:00:00Z', plan: null, task: null, chatTask: null, ...changes });
const failed = id => message(id, { status: 'FAILED', chatTask: { id: 30, taskType: 'CHAT', status: 'FAILED',
  errorMessage: '本次未保存可编辑方案，请补全后再生成。',
  steps: [{ stepNo: 1, stepType: 'PLAN_SAVE', status: 'FAILED', errorCode: 'PLAN_NOT_SAVED' }] } });
const partial = (id, savedShots = 33) => ({ ...failed(id), process: { activities: [], draft: { title: '未完成草稿',
  targetDurationSec: 378.58, savedShots, durationSec: 196.312, complete: false, shots: [] } } });
async function mountMessages(context, messages, changes = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'ResizeObserver');
  Object.defineProperty(globalThis, 'ResizeObserver', { configurable: true, value: class {
    constructor() { globalThis.HTMLElement.prototype.scrollTo = () => {}; globalThis.HTMLElement.prototype.scrollIntoView = () => {}; }
    observe() {} disconnect() {}
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, 'ResizeObserver', previous); else delete globalThis.ResizeObserver; });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/workbench/:id', component: { render: () => null } }] });
  await router.push('/workbench/8');
  return mountComponent(context, MessageList, { messages, userName: '用户', userAvatar: null, latestPlanId: null,
    focusMessageId: null, ...changes }, { plugins: [router] });
}

test('普通文字成功不能冒充可编辑方案或启动视频', async context => {
  context.mock.method(workbenchApi, 'plan', async () => assert.fail('纯文字不能被当成方案读取'));
  const view = await mountMessages(context, [message(1)]);
  assert.equal(button(view, '生成完整视频'), undefined);
  assert.equal(button(view, '补全可编辑方案'), undefined);
  assert.equal(workbenchApi.plan.mock.calls.length, 0);
});

test('无方案的旧会话页头有明确方案入口，点击只准备方案', async context => {
  const events = [];
  const header = await mountComponent(context, ChatHeader, { crumbs: ['参考视频复刻'], plan: null, mode: 'REFERENCE',
    hasProject: true, panelOpen: false, onPreparePlan: () => events.push('prepare') });
  await click(button(header, '生成方案'));
  assert.deepEqual(events, ['prepare']);
});

test('结构化保存失败显示真实错误和补全入口，重试不直接提交媒体任务', async context => {
  const events = [];
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('补全方案不能启动媒体生成'));
  const view = await mountMessages(context, [failed(1)], { onPreparePlan: () => events.push('prepare') });
  assert.match(textOf(view.host), /本次未保存可编辑方案，请补全后再生成/);
  await click(button(view, '补全可编辑方案'));
  assert.deepEqual(events, ['prepare']);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  view.props.value = { ...view.props.value, planPreparationBusy: true }; await settle();
  assert.equal(button(view, '补全可编辑方案').props.disabled, true);
});

test('后续方案已经保存时移除旧失败恢复入口，运行中的原请求阻止重复补全', async context => {
  const original = failed(1);
  const view = await mountMessages(context, [original, message(2, { status: 'RUNNING', chatTask: { id: 31, taskType: 'CHAT', status: 'RUNNING' } })]);
  assert.equal(button(view, '补全可编辑方案').props.disabled, true);
  const plan = { id: 6, versionNo: 1, title: '完整方案', status: 'DRAFT', shotCount: 1, totalDurationMs: 5000, outputKind: 'VIDEO' };
  context.mock.method(workbenchApi, 'plan', async () => ({ plan, shots: [], shotAssets: {} }));
  view.props.value = { ...view.props.value, messages: [original, message(3, { kind: 'PLAN', content: '方案已保存', plan })], latestPlanId: 6 };
  await settle();
  assert.equal(button(view, '补全可编辑方案'), undefined);
  assert.ok(button(view, '生成完整视频'));
});

test('有真实持久稿的失败入口明确镜头数与续写位置，点击仅发出原补全事件', async context => {
  const events = [];
  context.mock.method(workbenchApi, 'send', async () => assert.fail('消息按钮只进入已有确认路径'));
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('继续方案不能直接生成媒体'));
  const view = await mountMessages(context, [partial(1)], { onPreparePlan: () => events.push('prepare') });
  assert.match(textOf(view.host), /已保存 33 个分镜，累计 196.312 秒（目标 378.58 秒）/);
  assert.match(textOf(view.host), /将保留已保存分镜，从第 34 镜继续编写/);
  assert.equal(button(view, '补全可编辑方案'), undefined);
  await click(button(view, '继续未完成方案')); assert.deepEqual(events, ['prepare']);
  assert.equal(workbenchApi.send.mock.calls.length, 0); assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});

test('原CHAT仍运行或待核实时不能重复续写，按钮保留恢复进度提示', async context => {
  const events = [];
  const view = await mountMessages(context, [partial(1), message(2, { status: 'RUNNING', chatTask: { id: 97, taskType: 'CHAT', status: 'RUNNING' } })],
    { onPreparePlan: () => events.push('prepare') });
  assert.equal(button(view, '继续未完成方案').props.disabled, true);
  await click(button(view, '继续未完成方案')); assert.deepEqual(events, []);
  view.props.value = { ...view.props.value, messages: [partial(1), message(2, { status: 'RUNNING', chatTask: { id: 97, taskType: 'CHAT', status: 'UNKNOWN' } })] };
  await settle(); assert.equal(button(view, '继续未完成方案').props.disabled, true);
});

test('不从普通错误正文猜恢复能力，完整方案不再显示旧续写入口', async context => {
  const source = partial(1);
  source.content = 'Run time limit reached，已保存33镜，从34镜继续';
  source.chatTask.steps = [];
  const view = await mountMessages(context, [source]);
  assert.equal(button(view, '继续未完成方案'), undefined); assert.equal(button(view, '补全可编辑方案'), undefined);
  view.props.value = { ...view.props.value, messages: [{ ...partial(1), process: { activities: [], draft: { ...partial(1).process.draft, complete: true } } }] };
  await settle(); assert.equal(button(view, '继续未完成方案'), undefined);
});

test('达到120镜上限时继续校验保存，不编造第121镜的续写位置', async context => {
  const view = await mountMessages(context, [partial(1, 120)]);
  assert.match(textOf(view.host), /已保存 120 个分镜/); assert.match(textOf(view.host), /继续完成方案校验与保存/);
  assert.doesNotMatch(textOf(view.host), /第 121 镜/); assert.ok(button(view, '继续未完成方案'));
});

test('实际画布确认预览展示同一保存断点，返回不提交，继续仍只发送原项目CANVAS_PLAN', async context => {
  const pinia = createPinia(); setActivePinia(pinia); const session = useSession(pinia);
  session.profile = { id: 1, nickname: '恢复测试' }; session.token = 'isolated-continuation';
  const sends = [];
  context.mock.method(workbenchApi, 'messages', async () => [partial(1)]);
  context.mock.method(canvasApi, 'get', async () => ({ projectId: 8, projectTitle: '原项目', source: 'REFERENCE', projectMode: 'REFERENCE',
    referenceId: 11, referenceTitle: '原视频', analysis: null, report: null, planId: null, revision: 'same', elements: [], shots: [] }));
  context.mock.method(canvasApi, 'bind', async () => assert.fail('恢复预览不得改写画布'));
  context.mock.method(canvasApi, 'saveElements', async () => assert.fail('恢复预览不得写入元素'));
  context.mock.method(assetApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(assetApi, 'profiles', async () => []); context.mock.method(referenceApi, 'frames', async () => []);
  context.mock.method(modelApi, 'preferences', async () => [{ kind: 'TEXT', selectedModelId: 3, reasoningEffort: 'high',
    options: [{ id: 3, displayName: '已选文本模型', priceReady: true }] }]);
  context.mock.method(workbenchApi, 'send', async (...args) => { sends.push(args); return []; });
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('方案续写不能调用媒体生成'));
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/workbench/:id', component: { render: () => null } }] });
  await router.push('/workbench/8');
  let canvas;
  const view = await mountComponent(context, { setup() { const child = ref(); canvas = child;
    return () => h(ProjectElementCanvas, { ref: child, projectId: 8, embedded: true, refreshKey: 'same' }); } }, {}, { plugins: [pinia, router] });
  await canvas.value.preparePlan(true); await settle();
  const dialog = () => view.nodes().find(node => node.props.role === 'dialog' && node.props['aria-label'] === '继续未完成方案');
  assert.ok(dialog()); assert.match(textOf(dialog()), /从已保存的断点继续补全方案/);
  assert.match(textOf(dialog()), /已保存 33 个分镜，累计 196.312 秒（目标 378.58 秒）/);
  assert.match(textOf(dialog()), /从第 34 镜继续编写/); assert.doesNotMatch(textOf(dialog()), /生成一版可审阅/);
  assert.deepEqual(sends, []);
  await click(button(view, '返回画布')); assert.deepEqual(sends, []);
  await canvas.value.preparePlan(true); await settle(); await click(button(view, '继续未完成方案'));
  assert.equal(sends.length, 1); assert.equal(sends[0][0], 8); assert.equal(sends[0][1].intent, 'CANVAS_PLAN');
  assert.equal(router.currentRoute.value.path, '/workbench/8'); assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});
