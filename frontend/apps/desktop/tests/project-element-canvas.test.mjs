import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { effectScope, h, ref } from 'vue';
import { useVueFlow } from '@vue-flow/core';
import { createPinia, setActivePinia } from 'pinia';
import { componentServer, mountComponent, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const { useProjectElementCanvas } = await server.ssrLoadModule('/src/composables/use-project-element-canvas.ts');
const { useElementCanvasGraph } = await server.ssrLoadModule('/src/composables/use-element-canvas-graph.ts');
const { canvasApi, assetApi, modelApi, workbenchApi, referenceApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useToast } = await server.ssrLoadModule('/src/stores/toast.ts');
const { ApiError } = await server.ssrLoadModule('/src/api/http.ts');
const flush = async () => { await settle(); await settle(); await settle(); };
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const generate = async state => { await state.prepareGenerate(); await state.generate(); };
const generateLegacy = async state => { await state.prepareGenerate(true); await state.generate(); };
const legacyFailure = { id: 80, role: 'AGENT', kind: 'TEXT', status: 'FAILED', chatTask: { id: 79, taskType: 'CHAT', status: 'FAILED', steps: [{ stepType: 'PLAN_SAVE', status: 'FAILED', errorCode: 'PLAN_NOT_SAVED' }] } };
let canvasOwnerSequence = 61000;
const element = text => ({ element: { id: 'person', type: 'CHARACTER', name: '人物', description: '创作人物', shots: [] },
  action: text ? 'REPLACE' : 'KEEP', replacement: text ? { kind: 'TEXT', text } : null, stale: false });
const snapshot = (id = 8, overrides = {}) => ({ projectId: id, projectTitle: `项目 ${id}`, source: 'CREATION', projectMode: 'SAME_STYLE',
  referenceId: null, referenceTitle: null, analysis: null, report: null, planId: null, planVersionNo: null, shots: [], elements: [element()], ...overrides });
function setup(context, options = {}) {
  setActivePinia(createPinia());
  const errors = []; const successes = []; const calls = { get: [], bind: [], saveElements: [], upload: [], send: [], generated: 0 };
  const projectId = ref(8); const ownerId = ref(++canvasOwnerSequence); const token = ref('isolated-token'); const refreshKey = ref(0);
  context.mock.method(useToast(), 'error', value => errors.push(value));
  context.mock.method(useToast(), 'success', value => successes.push(value));
  context.mock.method(assetApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(assetApi, 'profiles', async () => []);
  context.mock.method(assetApi, 'upload', async (...args) => { calls.upload.push(args); return { asset: { id: 99 } }; });
  context.mock.method(canvasApi, 'get', async id => { calls.get.push(id); return options.get ? options.get(id, calls.get.length) : snapshot(id); });
  context.mock.method(canvasApi, 'bind', async (id, elementId, body) => {
    calls.bind.push([id, elementId, body]); return options.bind ? options.bind(id, body) : snapshot(id, { elements: [element(body.text)] });
  });
  context.mock.method(canvasApi, 'saveElements', async (id, body) => {
    calls.saveElements.push([id, body]); return options.saveElements ? options.saveElements(id, body) : snapshot(id, { revision: 'saved', elements: body.elements.map(draft => ({ ...element(), element: { ...draft, shots: draft.shotNos }, origin: 'USER' })) });
  });
  context.mock.method(modelApi, 'preferences', async () => options.preferences ? options.preferences() : [{ kind: 'TEXT', selectedModelId: 3,
    options: [{ id: 3, priceReady: true }], reasoningEffort: 'high' }]);
  context.mock.method(workbenchApi, 'messages', async () => options.messages ? options.messages() : []);
  context.mock.method(workbenchApi, 'send', async (...args) => { calls.send.push(args); return options.send?.(...args); });
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useProjectElementCanvas({ projectId, ownerId, token, refreshKey, onGenerated: () => { calls.generated++; } }));
  return { state, scope, projectId, ownerId, token, refreshKey, calls, errors, successes };
}

test('后台刷新保留画布，多个GET只接受最后一次响应，方案版本更新不改变画布来源标识', async context => {
  const slow = deferred(); const fast = deferred();
  const app = setup(context, { get: (id, count) => count === 1 ? snapshot(id) : count === 2 ? slow.promise : fast.promise });
  await flush(); const initial = app.state.canvas.value; const key = app.state.graphKey.value;
  app.refreshKey.value++; await flush();
  assert.equal(app.state.loading.value, false); assert.equal(app.state.refreshing.value, true);
  assert.equal(app.state.canvas.value, initial);
  app.refreshKey.value++; await flush();
  fast.resolve(snapshot(8, { planId: 55, planVersionNo: 2 })); await flush();
  slow.resolve(snapshot(8, { planId: 12, planVersionNo: 1 })); await flush();
  assert.equal(app.state.canvas.value.planId, 55); assert.equal(app.state.graphKey.value, key);
  assert.equal(app.state.refreshing.value, false);
});

test('保存设置使写入前GET失效，写入期间刷新排队，旧快照不会覆盖新设置', async context => {
  const old = deferred(); const write = deferred(); let committed = false;
  const app = setup(context, { get: (id, count) => count === 2 ? old.promise : snapshot(id, { elements: [element(committed ? '新人物要求' : '')] }),
    bind: () => write.promise });
  await flush(); void app.state.load(); await flush();
  const saving = app.state.bind(app.state.views.value[0], { action: 'REPLACE', text: '新人物要求' });
  app.refreshKey.value++; await flush(); assert.equal(app.calls.get.length, 2);
  committed = true; write.resolve(snapshot(8, { elements: [element('新人物要求')] })); await saving; await flush();
  assert.equal(app.calls.get.length, 3);
  old.resolve(snapshot(8)); await flush();
  assert.equal(app.state.canvas.value.elements[0].replacement.text, '新人物要求');
});

test('后台读取失败保留当前数据并允许重试，初次失败显示可恢复错误', async context => {
  const app = setup(context, { get: (id, count) => { if (count === 1 || count === 3) throw new Error('网络暂不可用'); return snapshot(id); } });
  await flush(); assert.equal(app.state.canvas.value, null); assert.ok(app.state.loadError.value);
  await app.state.load(); const loaded = app.state.canvas.value;
  app.refreshKey.value++; await flush();
  assert.equal(app.state.canvas.value, loaded); assert.equal(app.state.loadError.value, ''); assert.ok(app.state.refreshError.value);
  await app.state.load(); assert.equal(app.state.refreshError.value, '');
});

for (const field of ['projectId', 'ownerId', 'token']) test(`切换${field}后清理旧画布且不接受旧读取/保存结果`, async context => {
  const oldRead = deferred(); const oldWrite = deferred();
  const app = setup(context, { get: (id, count) => count === 2 ? oldRead.promise : snapshot(id, { projectTitle: `新上下文 ${count}` }), bind: () => oldWrite.promise });
  await flush(); void app.state.load(); await flush();
  const write = app.state.bind(app.state.views.value[0], { action: 'REPLACE', text: '旧账号设置' });
  const oldKey = app.state.graphKey.value;
  app[field].value = field === 'token' ? 'new-token' : 9; await flush();
  const latest = app.state.canvas.value;
  oldRead.resolve(snapshot(8, { projectTitle: '迟到的读取' }));
  oldWrite.resolve(snapshot(8, { projectTitle: '迟到的保存', elements: [element('旧账号设置')] }));
  await write; await flush();
  assert.equal(app.state.canvas.value, latest); assert.notEqual(app.state.graphKey.value, oldKey);
  assert.equal(app.state.busy.value, false); assert.deepEqual(app.successes, []);
});

test('实际来源或分析版本改变时更新图上下文，普通设置刷新保持图上下文', async context => {
  const versions = [snapshot(), snapshot(8, { elements: [element('修改要求')] }), snapshot(8, { source: 'REFERENCE', referenceId: 4, analysis: { id: 12 } }),
    snapshot(8, { source: 'REFERENCE', referenceId: 4, analysis: { id: 13 } })];
  const app = setup(context, { get: () => versions.shift() }); await flush();
  const creationKey = app.state.graphKey.value; await app.state.load(); assert.equal(app.state.graphKey.value, creationKey);
  await app.state.load(); const referenceKey = app.state.graphKey.value; assert.notEqual(referenceKey, creationKey);
  await app.state.load(); assert.notEqual(app.state.graphKey.value, referenceKey);
});

test('生成使用已选文本模型且防重复提交，成功只通知父组件一次，不操作路由', async context => {
  const pending = deferred(); const app = setup(context, { send: () => pending.promise }); await flush();
  const generating = generate(app.state); await flush(); await generate(app.state);
  assert.equal(app.calls.send.length, 1); assert.equal(app.calls.generated, 0);
  assert.equal(app.calls.send[0][0], 8); assert.equal(app.calls.send[0][1].textModelId, 3);
  assert.equal(app.calls.send[0][1].reasoningEffort, 'high');
  pending.resolve([]); await generating; assert.equal(app.calls.generated, 1); assert.equal(app.state.generating.value, false);
});

test('旧详细稿恢复先读取任务和模型并等待明确确认，取消不收费，确认提交专用意图', async context => {
  const app = setup(context, { messages: () => [legacyFailure] }); await flush();
  await app.state.prepareGenerate(true);
  assert.equal(app.state.generationDialogOpen.value, true); assert.equal(app.calls.send.length, 0);
  assert.equal(app.state.generationPreview.value.body.maxPoints, 20);
  app.state.generationDialogOpen.value = false; await app.state.generate(); assert.equal(app.calls.send.length, 0);
  await app.state.prepareGenerate(true); await app.state.generate();
  assert.equal(app.calls.send.length, 1); assert.equal(app.calls.send[0][1].intent, 'CANVAS_PLAN');
  await app.state.prepareGenerate(true); await app.state.generate(); assert.equal(app.calls.send.length, 1);
});

test('聊天补全入口刷新当前来源后复用画布方案请求，空音轨可按原生对白或无声规划', async context => {
  let fail = true;
  const app = setup(context, { messages: () => [legacyFailure], get: id => snapshot(id, { source: 'REFERENCE', referenceId: 11, revision: 'a' }),
    send: () => { if (fail) throw new Error('连接断开'); return []; } });
  await flush();
  await app.state.preparePlan(true);
  assert.equal(app.calls.send.length, 0);
  const request = app.state.generationPreview.value.body;
  assert.equal(request.intent, 'CANVAS_PLAN');
  assert.match(request.text, /当前项目来源.*已确认的修改、过渡与声音处理/);
  assert.match(request.text, /保存为可编辑方案/);
  assert.match(request.text, /独立音轨为空不阻塞方案保存.*视频原生对白、待生成的独立配音或无声镜头/);
  await app.state.generate();
  app.state.generationDialogOpen.value = false;
  await app.state.preparePlan(true); fail = false; await app.state.generate();
  assert.equal(app.calls.send.length, 2);
  assert.deepEqual(app.calls.send[1], app.calls.send[0], '未知结果重开补全入口仍使用原请求键和参数');
});

test('续写预览保留原项目和画布，显示真实断点且不重写已保存镜头，未知响应重试复用原授权请求', async context => {
  const recovery = { id: 88, role: 'AGENT', kind: 'TEXT', status: 'FAILED', content: '未完成', chatTask: { id: 96, taskType: 'CHAT', status: 'FAILED',
    steps: [{ stepType: 'PLAN_SAVE', errorCode: 'PLAN_NOT_SAVED' }] }, process: { activities: [], draft: {
      title: '旧信', savedShots: 33, durationSec: 196.312, targetDurationSec: 378.58, complete: false, shots: [] } } };
  let fail = true;
  const app = setup(context, { messages: () => [recovery], get: id => snapshot(id, { source: 'REFERENCE', referenceId: 11, revision: 'same-canvas', elements: [element('已确认的人物设定')] }),
    send: () => { if (fail) throw new Error('连接断开'); return []; } });
  await flush(); await app.state.preparePlan(true);
  const preview = app.state.generationPreview.value;
  assert.equal(preview.recovery.buttonLabel, '继续未完成方案');
  assert.match(preview.recovery.description, /已保存 33 个分镜，累计 196.312 秒（目标 378.58 秒）/);
  assert.match(preview.body.text, /服务端已保存的方案进度.*从第 34 镜继续编写.*不重写已保存镜头/);
  assert.equal(preview.body.intent, 'CANVAS_PLAN'); assert.equal(preview.body.maxPoints, 20);
  assert.deepEqual(app.calls.send, []); assert.deepEqual(app.calls.bind, []); assert.deepEqual(app.calls.saveElements, []); assert.deepEqual(app.calls.upload, []);
  assert.equal(app.state.canvas.value.projectId, 8); assert.equal(app.state.canvas.value.referenceId, 11);
  assert.equal(app.state.canvas.value.elements[0].replacement.text, '已确认的人物设定');
  await app.state.generate(); app.state.generationDialogOpen.value = false;
  await app.state.preparePlan(true); fail = false; await app.state.generate();
  assert.equal(app.calls.send.length, 2); assert.equal(app.calls.send[0][0], 8);
  assert.deepEqual(app.calls.send[1], app.calls.send[0], '网络结果未知时仍是同一次冻结请求');
  assert.equal(app.projectId.value, 8); assert.deepEqual(app.calls.bind, []); assert.deepEqual(app.calls.saveElements, []);
});

test('仅WRITING或没有持久稿的失败仍走补全，任意正文不能伪造断点', async context => {
  const failed = { id: 1, role: 'AGENT', kind: 'TEXT', status: 'FAILED', content: 'Run time limit reached，已保存88镜',
    chatTask: { id: 96, taskType: 'CHAT', status: 'FAILED', steps: [{ stepType: 'PLAN_SAVE', errorCode: 'PLAN_NOT_SAVED' }] },
    process: { activities: [], draft: { savedShots: 0, durationSec: 0, targetDurationSec: 378.58, complete: false, shots: [{ shotNo: 1, state: 'WRITING' }] } } };
  const app = setup(context, { messages: () => [failed] }); await flush(); await app.state.preparePlan(true);
  assert.equal(app.state.generationPreview.value.recovery.buttonLabel, '补全可编辑方案');
  assert.doesNotMatch(app.state.generationPreview.value.body.text, /从第|已保存88镜|服务端已保存的方案进度/);
  assert.equal(app.calls.send.length, 0);
});

test('运行、待核实或暂停任务均阻止画布新建方案，已有结果仍能读取', async context => {
  const task = { id: 7, taskType: 'GENERATE', generationStage: 'CONTINUOUS', status: 'PARTIAL', canResume: true };
  let messages = [{ task, chatTask: null }]; const app = setup(context, { messages: () => messages }); await flush();
  assert.equal(app.state.blockingTask.value.id, 7); assert.ok(app.state.canvas.value);
  await app.state.prepareGenerate(); assert.equal(app.state.generationDialogOpen.value, false);
  for (const status of ['RUNNING', 'UNKNOWN']) {
    messages = [{ task: { ...task, status, canResume: false }, chatTask: null }];
    await app.state.load(); await app.state.prepareGenerate(); assert.equal(app.state.blockingTask.value.status, status);
  }
  assert.equal(app.calls.send.length, 0);
  messages = [{ task: { ...task, continuationTaskId: 9 }, chatTask: null }, { task: { ...task, id: 9, status: 'SUCCEEDED', canResume: false }, chatTask: null }];
  await app.state.load(); await app.state.prepareGenerate(); assert.equal(app.state.generationDialogOpen.value, false); assert.equal(app.calls.send[0][1].intent, 'QUICK_PLAN');
});

test('确认前其他入口启动任务则复检拦截，任务读取失败也不提交', async context => {
  let messages = [legacyFailure]; let fail = false;
  const app = setup(context, { messages: () => { if (fail) throw new Error('状态读取失败'); return messages; } }); await flush();
  await app.state.prepareGenerate(true);
  messages = [{ task: null, chatTask: { id: 11, taskType: 'CHAT', status: 'RUNNING' } }];
  await app.state.generate(); assert.equal(app.calls.send.length, 0); assert.match(app.state.generationError.value, /仍在执行/);
  messages = []; fail = true; await app.state.generate();
  assert.equal(app.calls.send.length, 0); assert.match(app.state.generationError.value, /状态读取失败/);
});

test('画布未知提交结果重开后保留原请求键，画布变更不得提交旧预览', async context => {
  let fail = true;
  const app = setup(context, { messages: () => [legacyFailure], get: id => snapshot(id, { revision: 'a' }), send: () => { if (fail) throw new Error('连接断开'); return []; } }); await flush();
  await generateLegacy(app.state); assert.match(app.state.generationError.value, /连接断开/);
  app.state.generationDialogOpen.value = false; await app.state.prepareGenerate(true); fail = false; await app.state.generate();
  assert.equal(app.calls.send.length, 2); assert.deepEqual(app.calls.send[0], app.calls.send[1]);
  await app.state.load(); await app.state.prepareGenerate(true); app.state.canvas.value.revision = 'b';
  await app.state.generate(); assert.equal(app.calls.send.length, 2); assert.match(app.state.generationError.value, /画布已更新/);
});

test('明确4xx拒绝丢弃旧授权请求键，重新确认使用新key；5xx仍保留同次请求', async context => {
  let status = 409;
  const app = setup(context, { messages: () => [legacyFailure], send: () => { if (status) throw new ApiError('VERSION_CONFLICT', '原任务执行中', status, null, ''); return []; } }); await flush();
  await generateLegacy(app.state);
  assert.equal(app.state.generationPreview.value, null); assert.equal(app.state.generationDialogOpen.value, false);
  assert.match(app.errors.at(-1), /原任务执行中/);
  const firstKey = app.calls.send[0][1].clientMessageId;
  status = 503; await app.state.retryPrepareGenerate(); await app.state.generate();
  assert.notEqual(app.calls.send[1][1].clientMessageId, firstKey);
  assert.equal(app.calls.send[1][1].intent, 'CANVAS_PLAN', '页内重试仍延续旧详细稿，不切换成总体方案');
  assert.ok(app.state.generationPreview.value); assert.equal(app.state.generationDialogOpen.value, true);
  status = 0; await app.state.generate();
  assert.equal(app.calls.send[2][1].clientMessageId, app.calls.send[1][1].clientMessageId);
});

test('模型偏好或生成响应迟到时，不向新会话提交或通知；无可用模型保留画布', async context => {
  const preference = deferred(); const app = setup(context, { preferences: () => preference.promise }); await flush();
  const generating = generate(app.state); app.projectId.value = 9; await flush();
  preference.resolve([{ kind: 'TEXT', selectedModelId: 3, options: [{ id: 3, priceReady: true }] }]); await generating;
  assert.deepEqual(app.calls.send, []); assert.equal(app.calls.generated, 0);
  context.mock.method(modelApi, 'preferences', async () => []); await generate(app.state);
  assert.equal(app.calls.send.length, 0); assert.ok(app.errors[0].includes('文本模型')); assert.equal(app.state.canvas.value.projectId, 9);
  const pendingSend = deferred(); context.mock.method(modelApi, 'preferences', async () => [{ kind: 'TEXT', selectedModelId: 3, options: [{ id: 3, priceReady: true }] }]);
  context.mock.method(workbenchApi, 'send', () => pendingSend.promise);
  const sending = generate(app.state); await flush(); app.ownerId.value = 10; await flush(); pendingSend.resolve([]); await sending;
  assert.equal(app.calls.generated, 0);
});

test('卸载后所有待处理读取与生成均不能发布结果或事件', async context => {
  const result = deferred(); const app = setup(context, { get: () => result.promise });
  app.scope.stop(); result.resolve(snapshot()); await flush(); assert.equal(app.state.canvas.value, null); assert.equal(app.calls.generated, 0);
});

test('读取模型偏好期间更换参考视频时，不再提交旧来源方案', async context => {
  const preference = deferred(); let source = snapshot();
  const app = setup(context, { get: () => source, preferences: () => preference.promise }); await flush();
  const generating = generate(app.state); source = snapshot(8, { source: 'REFERENCE', referenceId: 4, analysis: { id: 12 } });
  await app.state.load(); preference.resolve([{ kind: 'TEXT', selectedModelId: 3, options: [{ id: 3, priceReady: true }] }]); await generating;
  assert.deepEqual(app.calls.send, []); assert.equal(app.calls.generated, 0); assert.equal(app.state.generating.value, false);
});

test('刷新来源已发出但新画布尚未返回时，迟到的模型偏好不能继续提交旧来源方案', async context => {
  const preference = deferred(); const refreshedCanvas = deferred();
  const app = setup(context, { get: (id, count) => count === 1 ? snapshot(id) : refreshedCanvas.promise,
    preferences: () => preference.promise }); await flush();
  const initial = app.state.canvas.value; const generating = generate(app.state);
  app.refreshKey.value++; await flush();
  assert.equal(app.state.canvas.value, initial); assert.equal(app.state.refreshing.value, true);
  preference.resolve([{ kind: 'TEXT', selectedModelId: 3, options: [{ id: 3, priceReady: true }] }]); await generating;
  assert.deepEqual(app.calls.send, []); assert.equal(app.calls.generated, 0); assert.equal(app.state.generating.value, false);
  refreshedCanvas.resolve(snapshot(8, { source: 'REFERENCE', referenceId: 4, analysis: { id: 12 } })); await flush();
  assert.equal(app.state.canvas.value.referenceId, 4);
});

test('来源变更后已经受理的生成响应仍通知同账号项目，工作台可读取已提交任务', async context => {
  const accepted = deferred(); const app = setup(context, { send: () => accepted.promise }); await flush();
  const generating = generate(app.state); await flush(); assert.equal(app.calls.send.length, 1);
  app.refreshKey.value++; await flush();
  accepted.resolve([]); await generating;
  assert.equal(app.calls.generated, 1); assert.equal(app.state.generating.value, false);
});

test('新来源读取中或失败后旧画布只能浏览，重试成功恢复保存、上传与生成；同key刷新不禁用写入', async context => {
  const pending = deferred(); const sameSource = deferred();
  const app = setup(context, { get: (id, count) => count === 2 ? pending.promise : count === 4 ? sameSource.promise : snapshot(id) }); await flush();
  const oldCanvas = app.state.canvas.value; const view = app.state.views.value[0]; assert.equal(app.state.writable.value, true);
  app.refreshKey.value++; await flush();
  assert.equal(app.state.canvas.value, oldCanvas); assert.equal(app.state.writable.value, false);
  async function tryStaleWrites() {
    await app.state.bind(view, { action: 'REPLACE', text: '旧来源设置' });
    await app.state.dropOn(view, { kind: 'ASSET', id: 9, type: 'IMAGE', name: '素材', url: null });
    await app.state.uploadFor(view, 'IMAGE', new File(['test'], 'source.jpg', { type: 'image/jpeg' }));
    await generate(app.state);
    assert.deepEqual(app.calls.bind, []); assert.deepEqual(app.calls.upload, []); assert.deepEqual(app.calls.send, []);
  }
  await tryStaleWrites(); pending.reject(new Error('新来源读取失败')); await flush();
  assert.equal(app.state.refreshing.value, false); assert.ok(app.state.refreshError.value);
  assert.equal(app.state.canvas.value, oldCanvas); assert.equal(app.state.writable.value, false); await tryStaleWrites();
  await app.state.load(); assert.equal(app.state.writable.value, true); assert.equal(app.state.refreshError.value, '');
  void app.state.load(); await flush(); assert.equal(app.state.refreshing.value, true); assert.equal(app.state.writable.value, true);
  await app.state.bind(app.state.views.value[0], { action: 'REPLACE', text: '已同步的新设置' });
  assert.equal(app.calls.bind.length, 1); assert.equal(app.state.canvas.value.elements[0].replacement.text, '已同步的新设置');
  sameSource.resolve(snapshot()); await flush(); assert.equal(app.state.canvas.value.elements[0].replacement.text, '已同步的新设置');
});

test('图视口只在来源改变时初始化，刷新、布局尺寸变化和重复初始化事件保留拖动位置与选择', async context => {
  context.mock.method(referenceApi, 'frames', async () => []);
  const canvas = ref(snapshot()); const graphKey = ref('creation'); const selectedId = ref('person');
  let graph; let flow; const viewportCalls = [];
  await mountComponent(context, { setup() {
    graph = useElementCanvasGraph({ id: 'canvas-persist-test', canvas, graphKey, selectedId, dropOn: async () => {} });
    flow = useVueFlow('canvas-persist-test'); flow.dimensions.value = { width: 900, height: 600 };
    context.mock.method(flow, 'fitView', async value => { viewportCalls.push(['fit', value]); return true; });
    context.mock.method(flow, 'setViewport', async value => { viewportCalls.push(['set', value]); return true; });
    return () => h('div');
  } }, {});
  await flow.emits.nodesInitialized([]); assert.equal(viewportCalls.length, 1);
  graph.onDragStop({ node: { id: 'el-person', position: { x: 788, y: 944 } } });
  canvas.value = snapshot(8, { planId: 12, planVersionNo: 2, elements: [element('新设置')] }); await flush();
  flow.dimensions.value = { width: 380, height: 600 }; await flow.emits.nodesInitialized([]);
  assert.equal(viewportCalls.length, 1); assert.equal(selectedId.value, 'person');
  assert.deepEqual(graph.nodes.value.find(node => node.id === 'el-person').position, { x: 788, y: 944 });
  canvas.value = snapshot(8, { source: 'REFERENCE', referenceId: 4, analysis: { id: 12 } }); graphKey.value = 'reference:4:12'; await flush();
  await flow.emits.nodesInitialized([]); assert.equal(viewportCalls.length, 2);
  assert.notDeepEqual(graph.nodes.value.find(node => node.id === 'el-person').position, { x: 788, y: 944 });
});

test('创作画布按当前方案累加分段时间并带原口播、方式和编辑位置，刷新版本不维护另一个方案副本', async context => {
  context.mock.method(referenceApi, 'frames', async () => []);
  const plan = { plan: { id: 70, aspectRatio: '16:9' }, shots: [
    { id: 701, shotNo: 1, durationMs: 2000, visual: '用户指定开场', copyText: '第一段原文', subtitle: '字幕一', generationMethod: 'IMAGE_TO_VIDEO', prompt: '开场提示词' },
    { id: 702, shotNo: 2, durationMs: 3000, visual: '用户指定收尾', copyText: '第二段原文', subtitle: '字幕二', generationMethod: 'TEXT_TO_VIDEO', prompt: '收尾提示词' },
  ] };
  const canvas = ref(snapshot(8, { planId: 70, creativeState: { latestPlan: plan }, shots: [] }));
  let graph;
  await mountComponent(context, { setup() {
    graph = useElementCanvasGraph({ id: 'canvas-plan-timeline-test', canvas, graphKey: ref('creation'), selectedId: ref(null), dropOn: async () => {} });
    return () => h('div');
  } }, {});
  const nodes = () => graph.nodes.value.filter(node => node.type === 'shot');
  assert.deepEqual(nodes().map(node => [node.data.start, node.data.end]), [[0, 2], [2, 5]]);
  assert.equal(nodes()[1].data.planShot.copyText, '第二段原文');
  assert.equal(nodes()[1].data.planShot.generationMethod, 'TEXT_TO_VIDEO');
  assert.equal(nodes()[1].data.aspectRatio, '16:9');
  assert.equal(nodes()[1].data.editTo, '/workbench/8/plan?plan=70&shot=702');
  canvas.value = snapshot(8, { planId: 71, creativeState: { latestPlan: { plan: { id: 71, aspectRatio: '9:16' }, shots: [
    { ...plan.shots[0], id: 711, durationMs: 1000 }, { ...plan.shots[1], id: 712 },
  ] } } }); await flush();
  assert.deepEqual(nodes().map(node => [node.data.start, node.data.end]), [[0, 1], [1, 4]]);
  assert.equal(nodes()[1].data.editTo, '/workbench/8/plan?plan=71&shot=712');
  assert.equal(nodes()[1].data.aspectRatio, '9:16');
});

test('独立元素保存只提交选中的稳定ID及素材，不调用生成；拒绝旧revision编辑', async context => {
  const app = setup(context, { get: id => snapshot(id, { revision: 'v1' }) }); await flush();
  const draft = { id: 'character-b', type: 'CHARACTER', name: '第二个人物', description: '独立要求', assetIds: [21, 22], shotNos: [2] };
  assert.equal(await app.state.saveElement(draft, 'v1'), true);
  assert.deepEqual(app.calls.saveElements, [[8, { expectedRevision: 'v1', elements: [draft] }]]);
  assert.deepEqual(app.calls.send, []); assert.equal(app.calls.generated, 0);
  assert.equal(await app.state.saveElement(draft, 'v1'), false);
  assert.equal(app.calls.saveElements.length, 1); assert.match(app.errors.at(-1), /画布已更新/);
});

for (const field of ['projectId', 'ownerId', 'token']) test(`元素保存中切换${field}不污染新上下文、不误报保存成功`, async context => {
  const pending = deferred(); const app = setup(context, { get: id => snapshot(id, { revision: 'v1' }), saveElements: () => pending.promise }); await flush();
  const saving = app.state.saveElement({ type: 'SCENE', name: '旧场景', description: '旧内容', assetIds: [], shotNos: [] }, 'v1');
  app[field].value = field === 'token' ? 'new-token' : 9; await flush(); const latest = app.state.canvas.value;
  pending.resolve(snapshot(8, { projectTitle: '旧项目保存响应' })); assert.equal(await saving, false);
  assert.equal(app.state.canvas.value, latest); assert.deepEqual(app.successes, []); assert.equal(app.state.busy.value, false);
});

test('画布以稳定ID显示两个人物和多个场景，未分类素材单独可见，旧版本关联不误连新镜头', async context => {
  context.mock.method(referenceApi, 'frames', async () => []);
  const entity = (id, type, name, assets = [], planVersionId = 70) => ({ ...element(), element: { id, type, name, description: `${name}独立描述`, shots: [1] }, assets, origin: 'MODEL', planVersionId });
  const people = [entity('person-a', 'CHARACTER', '小雨', [{ id: 21, name: '小雨照片', assetType: 'IMAGE', previewUrl: '/a.jpg' }]), entity('person-b', 'CHARACTER', '阿哲', [{ id: 22, name: '阿哲照片', assetType: 'IMAGE', previewUrl: '/b.jpg' }])];
  const unclassified = { kind: 'ASSET', id: 24, name: '用户已选未分类图片', type: 'IMAGE', previewUrl: '/other.jpg', assetIds: [24], classified: false };
  const canvas = ref(snapshot(8, { planId: 70, shots: [{ no: 1, startSec: 0, endSec: 3 }],
    elements: [...people, entity('scene-a', 'SCENE', '雨夜街道'), entity('scene-b', 'SCENE', '咖啡馆', [], 69)],
    selectedMaterials: [unclassified, { ...unclassified, id: 21, classified: true }] }));
  let graph; const classify = []; const selectedId = ref(null);
  await mountComponent(context, { setup() {
    graph = useElementCanvasGraph({ id: 'canvas-entities-test', canvas, graphKey: ref('creation'), selectedId, dropOn: async () => {}, classify: material => classify.push(material) });
    return () => h('div');
  } }, {});
  assert.deepEqual(graph.nodes.value.filter(node => node.type === 'element').map(node => node.id), ['el-person-a', 'el-person-b', 'el-scene-a', 'el-scene-b']);
  assert.deepEqual(graph.nodes.value.find(node => node.id === 'lane-character').data, { label: '人物', count: 2 });
  assert.deepEqual(graph.nodes.value.find(node => node.id === 'lane-scene').data, { label: '场景', count: 2 });
  assert.equal(graph.nodes.value.find(node => node.id === 'el-person-b').data.view.assets[0].previewUrl, '/b.jpg');
  assert.equal(graph.nodes.value.filter(node => node.type === 'material').length, 1);
  graph.nodes.value.find(node => node.type === 'material').data.onClassify(); assert.equal(classify[0].id, 24);
  assert.deepEqual(graph.edges.value, [], '创作画布默认隐藏跨镜头连线，避免多个角色与场景同时交叉');
  selectedId.value = 'person-a'; await flush();
  assert.deepEqual(graph.edges.value.map(edge => [edge.source, edge.target]), [['el-person-a', 'shot-1']]);
  selectedId.value = 'scene-a'; await flush();
  assert.deepEqual(graph.edges.value.map(edge => [edge.source, edge.target]), [['el-scene-a', 'shot-1']]);
  selectedId.value = 'scene-b'; await flush();
  assert.deepEqual(graph.edges.value, [], '旧方案的同号镜头不应映射到新方案，即使用户选中该场景');
  selectedId.value = null; await flush();
  assert.deepEqual(graph.edges.value, [], '取消选择后恢复清晰画布');
  canvas.value = snapshot(8, { elements: [], selectedMaterials: [unclassified] }); await flush();
  assert.equal(graph.nodes.value.filter(node => node.type === 'element').length, 0, '不伪造七个分类占位');
  assert.equal(graph.nodes.value.filter(node => node.type === 'material').length, 1, '尚未识别时素材仍真实可见');
});
