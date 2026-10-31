import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: WorkbenchPage } = await server.ssrLoadModule('/src/pages/workbench/WorkbenchPage.vue');
const { creatorApi, referenceApi, assetApi, modelApi, workbenchApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { creativeApi } = await server.ssrLoadModule('/src/api/creative.ts');
const { taskApi } = await server.ssrLoadModule('/src/pages/tasks/task-api.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const { useUi } = await server.ssrLoadModule('/src/stores/ui.ts');
const { useToast } = await server.ssrLoadModule('/src/stores/toast.ts');
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const labeled = (view, label) => view.nodes().find(node => node.props['aria-label'] === label);
const rules = [71, 72].map((id, index) => ({ rule: { id: index + 1, creatorId: 3, seriesName: index ? '规则乙' : '规则甲' },
  current: { id, versionNo: 2, sampleCount: 4 }, versions: [{ id, versionNo: 2 }] }));
const creators = [{ id: 3, nickname: '博主甲', tags: [], avatarUrl: null }, { id: 4, nickname: '博主乙', tags: [], avatarUrl: null }];
const video = { id: 11, title: '视频甲', coverUrl: null, description: '发布描述', analysisStatus: 'DONE', durationMs: 6000 };
const uploaded = { asset: { id: 91, assetType: 'IMAGE', name: '上传图片', url: null } };
const choice = (type, itemId, projectId = 8) => ({ projectId, itemType: type, itemId });
function detail(id = 8, changes = {}) {
  const { selections, ...projectChanges } = changes;
  return { project: { id, creatorId: 3, mode: 'SAME_STYLE', replaceMode: 'NONE', title: `项目 ${id}`, status: 'ACTIVE',
    referenceVideoId: null, ruleVersionId: 71, draftText: '', textModelId: 41, reasoningEffort: null, ...projectChanges },
    selections: selections ?? [choice('RULE', 71, id)], latestPlan: null };
}
let ownerSequence = 800;

async function mount(context, options = {}) {
  // 仅补轻量宿主缺少的浏览器布局API，实际页面和所有交互组件仍使用正式源码。
  const descriptors = new Map();
  const storage = new Map([['vimix.token', 'isolated-workbench-test']]);
  const globals = { localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) },
    ResizeObserver: class { constructor() { globalThis.HTMLElement.prototype.scrollTo = function () {}; globalThis.HTMLElement.prototype.scrollIntoView = function () {}; } observe() {} disconnect() {} },
    cancelAnimationFrame: handle => clearImmediate(handle) };
  for (const [key, value] of Object.entries(globals)) { descriptors.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { configurable: true, writable: true, value }); }
  context.after(() => { for (const [key, previous] of descriptors) { if (previous) Object.defineProperty(globalThis, key, previous); else delete globalThis[key]; } });
  context.mock.method(globalThis, 'fetch', async () => { throw new Error('Unexpected external request'); });
  const calls = { create: [], select: [], setup: [], send: [], upload: [], get: [], draft: [] };
  const successes = [], errors = [];
  const snapshots = new Map([[8, options.initial ?? detail(8)], [9, detail(9, { ruleVersionId: null, selections: [] })]]);
  context.mock.method(modelApi, 'preferences', async () => [{ kind: 'TEXT', selectedModelId: 41, reasoningEffort: null,
    options: [{ id: 41, displayName: '可用文本模型', priceReady: true, reasoningEfforts: [], acceptsImages: false }] },
    ...(options.transcriptionLocal ? [{ kind: 'TRANSCRIPTION', status: 'LOCAL', selectedModelId: null, effective: null, options: [] }] : [])]);
  context.mock.method(creatorApi, 'list', async () => creators);
  context.mock.method(creatorApi, 'rules', async () => rules);
  context.mock.method(creatorApi, 'transcripts', async () => []);
  context.mock.method(referenceApi, 'list', async () => ({ list: options.videos ?? [video], total: (options.videos ?? [video]).length }));
  context.mock.method(referenceApi, 'get', async id => (options.videos ?? [video]).find(item => item.id === id) ?? video);
  context.mock.method(referenceApi, 'analyses', async () => ({ versions: [], latestTask: null }));
  context.mock.method(assetApi, 'list', async () => ({ list: options.assets ?? [], total: options.assets?.length ?? 0 }));
  context.mock.method(assetApi, 'get', async id => options.assetGet ? options.assetGet(id) : uploaded);
  context.mock.method(workbenchApi, 'projects', async () => [...snapshots.values()].map(row => row.project));
  context.mock.method(workbenchApi, 'get', async id => { calls.get.push(id); return structuredClone(snapshots.get(id)); });
  context.mock.method(workbenchApi, 'messages', async () => options.messages ?? []);
  context.mock.method(workbenchApi, 'context', async () => null);
  context.mock.method(workbenchApi, 'draft', async (id, value) => { calls.draft.push([id, value]); return null; });
  context.mock.method(workbenchApi, 'send', async (...args) => { calls.send.push(args); return options.send ? options.send(...args) : []; });
  context.mock.method(workbenchApi, 'select', async (...args) => { calls.select.push(args); return options.select ? options.select(...args) : []; });
  context.mock.method(workbenchApi, 'setup', async (...args) => { calls.setup.push(args); return options.setup ? options.setup(...args) : snapshots.get(args[0]); });
  context.mock.method(workbenchApi, 'create', async (...args) => {
    calls.create.push(args);
    const created = options.create ? await options.create(...args) : options.created ?? detail(55, { ruleVersionId: 72, selections: [choice('RULE', 72, 55)] });
    snapshots.set(created.project.id, created);
    return structuredClone(created);
  });
  context.mock.method(assetApi, 'upload', async (...args) => { calls.upload.push(args); return options.upload ? options.upload(...args) : uploaded; });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/workbench/new', component: { render: () => null } },
    { path: '/workbench/:projectId(\\d+)', component: { render: () => null } }] });
  await router.push(options.path ?? '/workbench/8');
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: ++ownerSequence, nickname: '隔离测试用户', avatarUrl: null };
  const library = useLibrary(pinia); library.creators = creators; library.loaded = true;
  const ui = useUi(pinia); ui.sidePanelOpen = true;
  const toast = useToast(pinia);
  context.mock.method(toast, 'success', text => successes.push(text));
  context.mock.method(toast, 'error', text => errors.push(text));
  const view = await mountComponent(context, WorkbenchPage, {}, { plugins: [pinia, router] });
  await settle(); await settle();
  return { view, router, session, calls, successes, errors, snapshots, storage };
}
async function type(view, value) { labeled(view, '对话输入').props.onInput({ target: { value } }); await settle(); }
async function upload(view) {
  const input = view.nodes().find(node => node.tag === 'input' && node.props.type === 'file');
  input.props.onChange({ target: { files: [new File(['fixture'], 'image.png', { type: 'image/png' })], value: 'image.png' } });
  await settle();
}

for (const outputKind of ['VIDEO', 'POSTER']) test(`工作台${outputKind}方案选择正确的默认生成流程，浏览方案不提交收费任务`, async context => {
  const plan = { id: 6, projectId: 8, versionNo: 1, status: 'DRAFT', title: '测试创作', outputKind, shotCount: 1, totalDurationMs: 5000 };
  const quoted = [], submitted = [];
  context.mock.method(workbenchApi, 'plan', async () => ({ plan: { ...plan, scriptText: '测试文案' }, shots: [], shotAssets: {} }));
  context.mock.method(workbenchApi, 'quote', async (_id, stage) => {
    quoted.push(stage);
    return { planVersionId: 6, stage, totalMicro: '0', availableMicro: '0', shortfallMicro: '0', blockers: [], lines: [], units: [] };
  });
  context.mock.method(workbenchApi, 'confirm', async (...args) => { submitted.push(args); });
  const state = await mount(context, { initial: { ...detail(), latestPlan: plan }, messages: [{ id: 101, role: 'AGENT', kind: 'PLAN', status: 'COMPLETE', content: '', createdAt: '2026-10-26T00:00:00Z', plan, task: null, chatTask: null }] });
  await click(button(state.view, outputKind === 'VIDEO' ? '生成完整视频' : '确认并生成图片'));
  assert.deepEqual(quoted, [outputKind === 'VIDEO' ? 'SMART' : 'IMAGES']);
  assert.deepEqual(submitted, []);
});

test('暂停NOTICE显示原任务真实交付数量、大图入口与继续按钮，打开续跑只报价缺失部分', async context => {
  const task = { id: 7, taskType: 'GENERATE', planVersionId: 1, generationStage: 'CONTINUOUS', status: 'PARTIAL', canResume: true,
    continuationTaskId: null, progressDone: 10, progressTotal: 10, errorMessage: '部分片段未交付', progressText: null, isDev: false,
    steps: [{ stepNo: 1, stepType: 'IMAGE', status: 'SUCCEEDED', shotNo: 1 }, { stepNo: 2, stepType: 'VIDEO', status: 'FAILED', shotNo: 1, errorCode: 'MEDIA_RECONCILIATION_EXPIRED' },
      ...Array.from({ length: 8 }, (_, i) => ({ stepNo: i + 3, stepType: 'VIDEO', status: 'FAILED', shotNo: i + 2, errorCode: 'DEPENDENCY_FAILED' }))],
    candidates: [{ id: 77, kind: 'IMAGE', shotId: 50, shotNo: 1, status: 'AVAILABLE', title: '已交付首帧', url: '/local-test.png', expiresAt: '2099-01-01T00:00:00Z', isDev: false }] };
  const messages = [{ id: 100, role: 'AGENT', kind: 'NOTICE', status: 'COMPLETE', content: '自动成片暂停', createdAt: '2026-10-26T00:00:00Z', plan: null, task, chatTask: null }];
  const quotes = [], submissions = [];
  context.mock.method(workbenchApi, 'plan', async id => ({ plan: { id, projectId: 8, title: '原确认方案', versionNo: 1, scriptText: '原冻结文案' }, shots: [], shotAssets: {} }));
  context.mock.method(workbenchApi, 'generationResumeQuote', async id => { quotes.push(id); return { planVersionId: 1, stage: 'CONTINUOUS', totalMicro: '9000000', availableMicro: '10000000', shortfallMicro: '0', blockers: [], lines: [], units: [{ stepNo: 2, stepType: 'VIDEO', shotId: 50 }] }; });
  context.mock.method(workbenchApi, 'generationResume', async (...args) => { submissions.push(args); return { id: 9 }; });
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('不能按最新v2重新全价生成'));
  const state = await mount(context, { messages });
  assert.match(textOf(state.view.host), /已处理 10 \/ 10/); assert.doesNotMatch(textOf(state.view.host), /已完成 10 \/ 10/);
  assert.match(textOf(state.view.host), /已交付 1 张图片/);
  assert.match(textOf(state.view.host), /1 个步骤未交付，8 个步骤未提交/);
  const results = state.view.nodes().find(node => node.tag === 'details' && String(node.props.class).includes('process-results'));
  assert.equal(Boolean(results.props.open), false);
  // Native details expansion belongs to the browser; the lightweight host still
  // exposes its children, so explicitly activate the summary before checking them.
  assert.equal(await click(results.children.find(node => node.tag === 'summary')), true);
  assert.ok(labeled(state.view, '查看大图：已交付首帧')); assert.ok(button(state.view, '查看原方案'));
  await click(button(state.view, '继续生成'));
  assert.deepEqual(quotes, [7]); assert.deepEqual(submissions, []);
  assert.match(textOf(state.view.body), /原确认方案/);
  await click(button(state.view, '确认费用并继续生成'));
  assert.equal(submissions.length, 1); assert.equal(submissions[0][0], 7); assert.equal(submissions[0][2], '9000000');
});

test('原任务免费核实入口贯通页面并刷新找回视频，核实期间不能另开续跑报价', async context => {
  const pending = deferred(); let updated = false;
  const task = { id: 7, taskType: 'GENERATE', planVersionId: 1, generationStage: 'CONTINUOUS', status: 'PARTIAL', canResume: true, canRecoverResult: true,
    continuationTaskId: null, progressDone: 1, progressTotal: 2, errorMessage: '原核实截止未交付', progressText: null, isDev: false,
    steps: [{ stepNo: 1, stepType: 'IMAGE', status: 'SUCCEEDED', shotNo: 1 }, { stepNo: 2, stepType: 'VIDEO', status: 'FAILED', shotNo: 1, errorCode: 'MEDIA_RECONCILIATION_EXPIRED', errorMessage: '已免扣费' }], candidates: [] };
  const message = value => ({ id: 100, role: 'AGENT', kind: 'NOTICE', status: 'COMPLETE', content: '自动成片暂停', createdAt: '2026-10-26T00:00:00Z', plan: null, task: value, chatTask: null });
  const recover = context.mock.method(workbenchApi, 'recoverTaskResults', () => pending.promise);
  for (const method of ['confirm', 'generationResume', 'generationResumeQuote']) context.mock.method(workbenchApi, method, () => assert.fail('免费核实不允许收费生成或报价'));
  const state = await mount(context, { messages: [message(task)] });
  context.mock.method(workbenchApi, 'messages', async () => [message(updated ? { ...task, canRecoverResult: false, recoveredResultCount: 1, recoveryNote: '已找回原视频，未扣费',
    steps: task.steps.map(s => s.stepNo === 2 ? { ...s, resultRecovered: true } : s), candidates: [{ id: 88, kind: 'VIDEO', title: '找回的第一段视频', shotNo: 1, shotId: 12,
      planVersionId: 1, status: 'AVAILABLE', url: '/isolated-late-video.mp4', expiresAt: '2099-01-01T00:00:00Z', isDev: false }] } : task)]);
  await click(button(state.view, '核实并找回结果'));
  assert.equal(recover.mock.calls.length, 1); assert.deepEqual(recover.mock.calls[0].arguments, [7]);
  assert.equal(button(state.view, '正在核实并取回…').props.disabled, true); assert.equal(button(state.view, '继续生成').props.disabled, true);
  assert.equal(state.view.nodes().filter(node => node.props.role === 'dialog').length, 0);
  updated = true; pending.resolve({ taskId: 7, items: [{ stepNo: 2, status: 'RECOVERED', candidateId: 88, message: '已取回', retrievedAt: null, expiresAt: null }] });
  await settle(); await settle(); await settle();
  assert.doesNotMatch(textOf(state.view.host), /已找回原视频，未扣费/); assert.match(textOf(state.view.host), /已交付 1 段视频/);
  assert.ok(state.view.nodes().some(node => node.tag === 'video' && node.props.src === '/isolated-late-video.mp4#t=0.5'));
  assert.doesNotMatch(textOf(state.view.host), /原截止记录|原核实截止未交付/); assert.deepEqual(state.calls.send, []);
});

test('待核实任务不提供继续生成，已续跑的旧任务只引导后续任务，普通通知不猜测任务ID', async context => {
  const activityReads = [];
  context.mock.method(taskApi, 'activity', async id => { activityReads.push(id); return { task: { id, title: '原后续视频任务', status: 'SUCCEEDED',
    progressText: '原任务已完成', createdAt: '2026-10-26T00:00:00Z', updatedAt: '2026-10-26T00:00:01Z' }, steps: [], errorCode: null }; });
  const task = { id: 7, taskType: 'GENERATE', planVersionId: 1, generationStage: 'CONTINUOUS', status: 'UNKNOWN', canResume: false,
    resumeUnavailableReason: '原视频结果仍待核实', continuationTaskId: null, progressDone: 1, progressTotal: 2, steps: [], candidates: [], isDev: false };
  const messages = [{ id: 100, role: 'AGENT', kind: 'NOTICE', status: 'COMPLETE', content: '任务 999 暂停', createdAt: '2026-10-26T00:00:00Z', plan: null, task, chatTask: null },
    { id: 101, role: 'AGENT', kind: 'NOTICE', status: 'COMPLETE', content: '任务 888 暂停', createdAt: '2026-10-26T00:00:00Z', plan: null, task: null, chatTask: null }];
  const state = await mount(context, { messages });
  assert.equal(button(state.view, '继续生成'), undefined); assert.match(textOf(state.view.host), /原视频结果仍待核实/);
  assert.equal(state.view.nodes().filter(node => node.tag === 'button' && textOf(node).trim() === '查看原方案').length, 1);
  task.status = 'PARTIAL'; task.continuationTaskId = 9;
  task.candidates = [{ id: 77, kind: 'IMAGE', shotId: 50, shotNo: 1, status: 'AVAILABLE', title: '未发送引用', url: '/local.png', expiresAt: '2099-01-01T00:00:00Z', isDev: false }];
  messages.push({ id: 102, role: 'AGENT', kind: 'TASK', status: 'COMPLETE', content: '后续任务', createdAt: '2026-10-26T00:00:00Z', plan: null, task: { ...task, id: 9, status: 'SUCCEEDED', continuationTaskId: null, candidates: [] }, chatTask: null });
  await state.router.push('/workbench/9'); await settle(); await state.router.push('/workbench/8'); await settle();
  assert.equal(button(state.view, '继续生成'), undefined);
  // 轻量宿主不实现 document.querySelector，引用完成后的焦点操作不影响本项状态断言。
  globalThis.document.querySelector = () => null;
  await click(labeled(state.view, '未发送引用 的操作')); await click(button(state.view, '引用到对话')); await type(state.view, '尚未发送的修改要求');
  assert.ok(labeled(state.view, '取消引用 未发送引用'));
  const originalPath = state.router.currentRoute.value.fullPath;
  await click(button(state.view, '查看后续任务'));
  assert.equal(state.router.currentRoute.value.fullPath, originalPath);
  assert.deepEqual(activityReads, [9]);
  assert.match(textOf(state.view.body), /原后续视频任务/);
  assert.equal(String(state.view.nodes().find(node => node.props['data-mid'] === 102).props.class).includes('focused'), false);
  assert.ok(labeled(state.view, '取消引用 未发送引用')); assert.equal(labeled(state.view, '对话输入').props.value, '尚未发送的修改要求');
  await click(button(state.view, '查看后续任务')); assert.ok(labeled(state.view, '取消引用 未发送引用'));
});

test('运行中对话的查看任务打开实际日志和保存步骤，不仅给原消息加黑框且不发起模型', async context => {
  const activityReads = [];
  context.mock.method(taskApi, 'activity', async id => { activityReads.push(id); return { task: { id, title: '参考视频逐镜方案', status: 'RUNNING',
    progressText: '已保存 12 个分镜 · 72 / 378.58 秒，正在继续…', createdAt: '2026-10-29T03:31:00Z', updatedAt: '2026-10-29T03:32:00Z' },
    steps: [{ id: 501, stepNo: 1, stepType: 'PLAN_SAVE', status: 'RUNNING', progressText: '正在继续分批保存', errorMessage: null, startedAt: null, finishedAt: null }], errorCode: null }; });
  const state = await mount(context, { messages: [{ id: 159, role: 'AGENT', kind: 'TEXT', content: '正在编排方案', status: 'RUNNING',
    createdAt: '2026-10-29T03:31:00Z', plan: null, task: null, chatTask: { id: 86, status: 'RUNNING', progressText: '正在继续分批保存' } }] });
  globalThis.document.querySelector = () => null;
  await type(state.view, '保留我正在输入的文字');
  await click(button(state.view, '查看任务')); await settle();
  assert.deepEqual(activityReads, [86]);
  assert.match(textOf(state.view.body), /参考视频逐镜方案/);
  assert.match(textOf(state.view.body), /保存可编辑方案/);
  assert.match(textOf(state.view.body), /已保存 12 个分镜/);
  assert.equal(labeled(state.view, '对话输入').props.value, '保留我正在输入的文字');
  assert.deepEqual(state.calls.send, []);
  await state.router.push('/workbench/9'); await settle(); await new Promise(resolve => setTimeout(resolve, 250));
  assert.doesNotMatch(textOf(state.view.body), /参考视频逐镜方案/);
});

test('真实页面setup延迟期间，取消资料、发送及再次切换来源均不发写请求，输入继续保留', async context => {
  const pending = deferred();
  const state = await mount(context, { setup: () => pending.promise });
  await type(state.view, '来源修改期间保留这段输入');
  await click(button(state.view, '参考视频复刻'));
  assert.equal(state.calls.setup.length, 1);
  const remove = labeled(state.view, '移除创作规则 规则甲 · v2');
  assert.equal(remove.props.disabled, true);
  assert.equal(labeled(state.view, '发送').props.disabled, true);
  await click(remove);
  // 同时验证页面写入互斥，即使子组件事件被程序触发也不能绕过。
  remove.props.onClick(); labeled(state.view, '发送').props.onClick();
  await click(button(state.view, '同风格创作'));
  await settle();
  assert.deepEqual(state.calls.select, []);
  assert.deepEqual(state.calls.send, []);
  assert.equal(state.calls.setup.length, 1);
  assert.equal(labeled(state.view, '对话输入').props.value, '来源修改期间保留这段输入');
  pending.resolve(detail(8)); await settle(); await settle();
});
test('延迟setup在换项目后返回不会刷新或覆盖原项目资料', async context => {
  const pending = deferred();
  const state = await mount(context, { setup: () => pending.promise });
  await click(button(state.view, '参考视频复刻'));
  await state.router.push('/workbench/9'); await settle(); await settle();
  const oldReads = state.calls.get.filter(id => id === 8).length;
  pending.resolve(detail(8, { mode: 'REFERENCE' })); await settle(); await settle();
  assert.equal(state.router.currentRoute.value.path, '/workbench/9');
  assert.equal(state.calls.get.filter(id => id === 8).length, oldReads);
  assert.deepEqual(state.successes, []);
});
for (const transition of ['换项目', '换账号']) test(`上传开始就互斥；上传延迟返回在${transition}后不选用、不提示成功`, async context => {
  const pending = deferred();
  const state = await mount(context, { upload: () => pending.promise });
  await type(state.view, '上传期间的输入');
  await upload(state.view);
  assert.equal(state.calls.upload.length, 1);
  assert.equal(labeled(state.view, '发送').props.disabled, true);
  assert.equal(labeled(state.view, '移除创作规则 规则甲 · v2').props.disabled, true);
  if (transition === '换项目') await state.router.push('/workbench/9');
  else state.session.profile = { ...state.session.profile, id: ++ownerSequence };
  await settle(); await settle();
  pending.resolve(uploaded); await settle(); await settle();
  assert.deepEqual(state.calls.select, []);
  assert.deepEqual(state.calls.create, []);
  assert.deepEqual(state.successes, []);
  assert.deepEqual(state.errors, []);
});
test('上传已完成但加入资料失败时不提示已加入，保留输入和实际选择', async context => {
  const state = await mount(context, { select: async () => { throw new Error('上传完成，但资料加入失败'); } });
  await type(state.view, '上传加入失败仍保留输入');
  await upload(state.view); await settle();
  assert.deepEqual(state.calls.select, [[8, 'ASSET', 91, true]]);
  assert.deepEqual(state.successes, []);
  assert.deepEqual(state.errors, ['上传完成，但资料加入失败']);
  assert.ok(labeled(state.view, '移除创作规则 规则甲 · v2'));
  assert.equal(labeled(state.view, '对话输入').props.value, '上传加入失败仍保留输入');
});
test('新建成功但选资料失败后导航真实项目，输入迁移保留，再操作不会使用旧新建缓存', async context => {
  let fail = true;
  const state = await mount(context, { path: '/workbench/new?creator=3', select: async () => { if (fail) throw new Error('资料选择失败'); return []; } });
  await type(state.view, '创建成功而资料失败时不能丢的草稿');
  const picker = state.view.nodes().find(node => node.tag === 'button' && String(node.props.class ?? '').includes('pick') && textOf(node).includes('系列与规则'));
  await click(picker); await click(button(state.view, '规则乙 v2'));
  await click(button(state.view, '加入'));
  for (let tick = 0; tick < 6; tick++) await settle();
  assert.equal(state.calls.create.length, 1);
  assert.equal(state.calls.create[0][0].ruleVersionId, 72);
  assert.deepEqual(state.calls.select, [[55, 'REFERENCE', 11, true]]);
  assert.equal(state.router.currentRoute.value.path, '/workbench/55');
  assert.equal(labeled(state.view, '对话输入').props.value, '创建成功而资料失败时不能丢的草稿');
  assert.equal(state.storage.get(`vimix.workbench.draft.v1.${state.session.profile.id}.project.55`), '创建成功而资料失败时不能丢的草稿');
  assert.deepEqual(state.errors, ['资料选择失败']);
  assert.deepEqual(state.successes, []);
  fail = false;
  await click(labeled(state.view, '移除创作规则 规则乙 · v2'));
  await settle();
  assert.equal(state.calls.create.length, 1);
  assert.deepEqual(state.calls.select.at(-1), [55, 'RULE', 72, false]);
  assert.equal(labeled(state.view, '对话输入').props.value, '创建成功而资料失败时不能丢的草稿');
});
test('真实侧栏切换规则只提交一次RULE原子选择，中央标签和取消操作使用实际版本ID', async context => {
  let removing = false;
  const state = await mount(context, { select: async () => removing ? [] : [choice('RULE', 72)] });
  await type(state.view, '切换规则不改输入');
  await click(button(state.view, '创作规则'));
  await click(button(state.view, '选用'));
  assert.deepEqual(state.calls.select, [[8, 'RULE', 72, true]]);
  assert.deepEqual(state.calls.setup, []);
  assert.deepEqual(state.calls.create, []);
  assert.ok(labeled(state.view, '移除创作规则 规则乙 · v2'));
  assert.equal(labeled(state.view, '移除创作规则 规则甲 · v2'), undefined);
  assert.equal(labeled(state.view, '对话输入').props.value, '切换规则不改输入');
  removing = true;
  const picker = state.view.nodes().find(node => node.tag === 'button' && String(node.props.class ?? '').includes('pick') && textOf(node).includes('系列与规则'));
  await click(picker); await click(button(state.view, '不选用规则'));
  assert.deepEqual(state.calls.select.at(-1), [8, 'RULE', 72, false]);
});
test('已有会话不在输入和聊天区重复展示主参考，移除本轮文件不解除项目参考', async context => {
  const initial = detail(8, { mode: 'REFERENCE', referenceVideoId: 11, selections: [choice('REFERENCE', 11), choice('RULE', 71)] });
  const state = await mount(context, { initial, select: async () => [choice('RULE', 71)] });
  await type(state.view, '继续当前视频');
  assert.equal(labeled(state.view, '移除参考视频 视频甲'), undefined);
  assert.ok(labeled(state.view, '移除创作规则 规则甲 · v2'));
  assert.equal(state.snapshots.get(8).project.referenceVideoId, 11);
  assert.equal(state.view.nodes().filter(node => node.tag === 'button' && textOf(node).trim() === '更换参考').length, 1);
  assert.equal(labeled(state.view, '对话输入').props.value, '继续当前视频');
  assert.deepEqual(state.calls.select, []);
});

test('主参考只在右栏更换，取消保留原参考和输入，不回填输入视频标签', async context => {
  const initial = detail(8, { mode: 'REFERENCE', referenceVideoId: 11, selections: [choice('REFERENCE', 11)] });
  const state = await mount(context, { initial });
  await type(state.view, '更换前保留这段文字');
  let buttons = state.view.nodes().filter(node => node.tag === 'button' && textOf(node).trim() === '更换参考');
  assert.equal(buttons.length, 1);
  await click(buttons[0]);
  assert.ok(button(state.view, '取消更换'));
  assert.ok(labeled(state.view, '参考视频链接'));
  assert.deepEqual(state.calls.setup, []);
  assert.equal(labeled(state.view, '移除参考视频 视频甲'), undefined);
  await click(button(state.view, '取消更换'));
  buttons = state.view.nodes().filter(node => node.tag === 'button' && textOf(node).trim() === '更换参考');
  await click(buttons[0]);
  assert.ok(button(state.view, '取消更换'));
  await click(button(state.view, '取消更换'));
  assert.deepEqual(state.calls.setup, []);
  assert.equal(labeled(state.view, '对话输入').props.value, '更换前保留这段文字');
  assert.equal(labeled(state.view, '参考视频链接'), undefined);
});

test('新参考保存失败保留旧参考及选择区，重试成功才替换；提交中禁止取消和重复选择', async context => {
  const pending = deferred();
  const videos = [video, { ...video, id: 12, title: '视频乙' }];
  let attempts = 0;
  const initial = detail(8, { mode: 'REFERENCE', referenceVideoId: 11, selections: [choice('REFERENCE', 11)] });
  const state = await mount(context, { initial, videos, setup: async () => {
    attempts++;
    if (attempts === 1) return pending.promise;
    const updated = detail(8, { mode: 'REFERENCE', referenceVideoId: 12, selections: [choice('REFERENCE', 12)] });
    state.snapshots.set(8, updated);
    return updated;
  } });
  await type(state.view, '保存失败也不能丢');
  await click(button(state.view, '更换参考'));
  const candidate = state.view.nodes().find(node => node.tag === 'button' && String(node.props.class ?? '') === 'pick' && textOf(node).includes('视频乙'));
  await click(candidate);
  assert.equal(state.calls.setup[0][1].referenceVideoId, 12);
  assert.equal(button(state.view, '取消更换').props.disabled, true);
  assert.equal(candidate.props.disabled, true);
  candidate.props.onClick();
  assert.equal(state.calls.setup.length, 1);
  assert.equal(labeled(state.view, '移除参考视频 视频甲'), undefined);
  pending.reject(new Error('参考保存失败，请重试'));
  await settle(); await settle();
  assert.deepEqual(state.errors, ['参考保存失败，请重试']);
  assert.equal(labeled(state.view, '移除参考视频 视频甲'), undefined);
  assert.ok(button(state.view, '取消更换'));
  await click(candidate);
  await settle(); await settle();
  assert.equal(state.calls.setup.length, 2);
  assert.equal(labeled(state.view, '参考视频链接'), undefined);
  assert.equal(labeled(state.view, '移除参考视频 视频甲'), undefined);
  assert.equal(labeled(state.view, '移除参考视频 视频乙'), undefined);
  assert.equal(state.snapshots.get(8).project.referenceVideoId, 12);
  assert.equal(labeled(state.view, '对话输入').props.value, '保存失败也不能丢');
});

test('新建复刻页更换参考不清空旧参数或切为同风格，选定后只更新草稿来源', async context => {
  const videos = [video, { ...video, id: 12, title: '视频乙' }];
  const state = await mount(context, { path: '/workbench/new?reference=11', videos });
  await type(state.view, '新建页参考草稿');
  await click(button(state.view, '更换参考'));
  assert.equal(state.router.currentRoute.value.query.reference, '11');
  assert.ok(button(state.view, '取消更换'));
  await click(button(state.view, '取消更换'));
  assert.equal(state.router.currentRoute.value.query.reference, '11');
  await click(button(state.view, '更换参考'));
  await click(state.view.nodes().find(node => node.tag === 'button' && String(node.props.class ?? '') === 'pick' && textOf(node).includes('视频乙')));
  await settle(); await settle();
  assert.equal(state.router.currentRoute.value.query.reference, '12');
  assert.match(labeled(state.view, '对话输入').props.placeholder, /保留和修改/);
  assert.equal(labeled(state.view, '对话输入').props.value, '新建页参考草稿');
  assert.deepEqual(state.calls.setup, []);
  assert.deepEqual(state.calls.create, []);
});

test('查看博主资料的两个入口只打开右栏，返回恢复焦点、页签和输入，会话路径不变', async context => {
  const reads = [];
  context.mock.method(creatorApi, 'get', async id => { reads.push(id); return { creator: { ...creators[0], signature: '只读博主简介' }, syncJobs: [], series: [] }; });
  const state = await mount(context); useUi().sidePanelOpen = false;
  await type(state.view, '浏览资料时继续保留输入');
  for (const source of ['首页', '侧栏']) {
    if (source === '侧栏') await click(button(state.view, '视频文案'));
    const entry = state.view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === '查看博主资料'
      && (source === '首页' || String(node.props.class).includes('small')));
    entry.focus(); await click(entry); await settle();
    assert.match(textOf(state.view.host), /只读博主简介/);
    assert.equal(document.activeElement.tag, 'h2');
    assert.equal(state.router.currentRoute.value.fullPath, '/workbench/8');
    await click(button(state.view, '返回创作资料')); await settle();
    assert.equal(document.activeElement, entry);
    assert.equal(labeled(state.view, '对话输入').props.value, '浏览资料时继续保留输入');
    if (source === '侧栏') assert.equal(button(state.view, '视频文案').props['aria-selected'], true);
  }
  assert.deepEqual(reads, [3, 3]);
  for (const action of ['create', 'setup', 'select', 'send', 'upload']) assert.deepEqual(state.calls[action], []);
});

test('更换图片设计参考图后只准备明确引用与设计草稿，保留原输入并等待主动发送', async context => {
  const design = { id: 12, planVersionId: 70, outputKind: 'POSTER', aspectRatio: '1:1', title: '新品海报', sourceAssetIds: [91], visibleElements: ['旧瓶身'], colorPalette: [], composition: '居中', visibleText: [], uncertainties: [], headline: '新品', body: '商品事实', prompt: '海报要求' };
  const newImage = { id: 92, assetType: 'IMAGE', name: '新商品参考图', url: '/new-product.png' };
  context.mock.method(creativeApi, 'designs', async () => [design]);
  let edits = 0; context.mock.method(creativeApi, 'saveDesign', async () => { edits++; });
  const state = await mount(context, { assets: [newImage], assetGet: async id => ({ asset: id === 92 ? newImage : uploaded.asset }),
    messages: [{ id: 100, role: 'AGENT', kind: 'PLAN', content: '图片设计已准备好', status: 'COMPLETE', createdAt: '2026-10-26T00:00:00Z', plan: { id: 70, outputKind: 'POSTER', versionNo: 1 } }],
    select: async (id, kind, itemId) => [choice('RULE', 71, id), choice(kind, itemId, id)] });
  // 轻量宿主只需补这一条标准DOM查找，验证正式引用动作恢复输入焦点。
  document.querySelector = () => labeled(state.view, '对话输入');
  await type(state.view, '保留我先前写下的创作想法');
  await click(button(state.view, '编辑设计'));
  await click(state.view.nodes().find(node => node.tag === 'button' && textOf(node).startsWith('添加商品／参考图片')));
  await click(button(state.view, '清空选择')); await click(button(state.view, '新商品参考图'));
  await click(button(state.view, '重新分析并设计')); await settle(); await settle();
  assert.equal(edits, 0); assert.deepEqual(state.calls.send, []);
  assert.deepEqual(state.calls.select, [[8, 'ASSET', 92, true]]);
  assert.ok(labeled(state.view, '取消引用 新商品参考图'));
  const draft = labeled(state.view, '对话输入').props.value;
  assert.match(draft, /^保留我先前写下的创作想法/); assert.match(draft, /设计名称：新品海报/); assert.match(draft, /商品事实/);
  await click(labeled(state.view, '发送'));
  assert.equal(state.calls.send.length, 1); assert.deepEqual(state.calls.send[0][1].references, [{ type: 'ASSET', id: 92 }]);
});

test('发送成功收起本轮素材和资料标签，保留项目选择与请求等待期间的新输入，下一轮不再次转写旧音频', async context => {
  const pending = deferred();
  const assets = [{ id: 91, assetType: 'IMAGE', name: '人物参考图', url: '/reference.png' },
    { id: 95, assetType: 'AUDIO', name: '口播参考', url: '/voice.wav' }];
  const initial = detail(8, { selections: [choice('RULE', 71), choice('ASSET', 91), choice('ASSET', 95)] });
  const state = await mount(context, { initial, assetGet: async id => ({ asset: assets.find(asset => asset.id === id) }),
    send: () => pending.promise });
  assert.ok(labeled(state.view, '移除 人物参考图'));
  assert.ok(labeled(state.view, '移除创作规则 规则甲 · v2'));
  await type(state.view, '按参考图整理方案');
  await click(labeled(state.view, '发送'));
  await type(state.view, '下一条还没发送的新想法');
  pending.resolve([]); await settle(); await settle();
  assert.equal(labeled(state.view, '移除 人物参考图'), undefined);
  assert.equal(labeled(state.view, '移除 口播参考'), undefined);
  assert.equal(labeled(state.view, '移除创作规则 规则甲 · v2'), undefined);
  assert.equal(labeled(state.view, '对话输入').props.value, '下一条还没发送的新想法');
  assert.deepEqual(state.calls.select, []);
  assert.deepEqual(state.snapshots.get(8).selections, initial.selections);
  assert.deepEqual(state.calls.send[0][1].audioAssetIds, []);
  assert.deepEqual(state.calls.send[0][1].attachmentAssetIds, [91, 95]);
  await click(labeled(state.view, '发送'));
  assert.deepEqual(state.calls.send[1][1].attachmentAssetIds, []);
  assert.deepEqual(state.calls.send[1][1].audioAssetIds, []);
  assert.equal(state.calls.send[1][1].audioIntent, 'ARRANGE');
});

test('发送失败保留文字和附件，允许原样重试', async context => {
  let fail = true;
  const state = await mount(context, { initial: detail(8, { selections: [choice('ASSET', 91)] }),
    send: async () => { if (fail) throw new Error('模拟连接失败'); return []; } });
  await type(state.view, '失败后保留');
  await click(labeled(state.view, '发送')); await settle();
  assert.equal(labeled(state.view, '对话输入').props.value, '失败后保留');
  assert.ok(labeled(state.view, '移除 上传图片'));
  assert.match(state.errors.at(-1), /模拟连接失败/);
  fail = false;
  await click(labeled(state.view, '发送')); await settle();
  assert.equal(labeled(state.view, '移除 上传图片'), undefined);
  assert.equal(labeled(state.view, '对话输入').props.value, '');
});

test('素材卡拖入真实输入框只选用一次；格式不合法和发送期间的拖入均不提交', async context => {
  const pending = deferred();
  const state = await mount(context, { select: async (_pid, type, id) => [choice(type, id)], send: () => pending.promise });
  document.querySelector = () => labeled(state.view, '对话输入');
  const composer = () => state.view.nodes().find(node => String(node.props.class).includes('composer card'));
  const transfer = data => ({ dataTransfer: { types: ['application/x-vimix-source'], getData: () => JSON.stringify(data) }, preventDefault() {} });
  composer().props.onDrop(transfer({ kind: 'ASSET', id: -1, type: 'IMAGE', name: '非法资料', url: null }));
  await settle(); assert.deepEqual(state.calls.select, []);
  composer().props.onDrop(transfer({ kind: 'ASSET', id: 91, type: 'IMAGE', name: '上传图片', url: null }));
  await settle(); await settle();
  assert.deepEqual(state.calls.select, [[8, 'ASSET', 91, true]]);
  assert.ok(labeled(state.view, '移除 上传图片'));
  await type(state.view, '开始分析'); await click(labeled(state.view, '发送'));
  composer().props.onDrop(transfer({ kind: 'PROFILE', id: 12, type: 'PERSON', name: '人物', url: null }));
  await settle(); assert.equal(state.calls.select.length, 1);
  pending.resolve([]); await settle(); await settle();
  composer().props.onDrop(transfer({ kind: 'ASSET', id: 91, type: 'IMAGE', name: '上传图片', url: null }));
  await settle(); await settle();
  assert.ok(labeled(state.view, '移除 上传图片'), '再次拖入已选素材可重新加入本轮');
});

test('转写只提交本轮待发音频，成功后的普通对话不再次提交历史音频', async context => {
  const state = await mount(context, { transcriptionLocal: true, initial: detail(8, { selections: [choice('ASSET', 95)] }),
    assetGet: async () => ({ asset: { id: 95, assetType: 'AUDIO', name: '待转写人声', url: '/fixture.wav' } }) });
  await type(state.view, '请转写这个人声');
  await click(button(state.view, '转写人声')); await settle();
  assert.equal(labeled(state.view, '发送').props.disabled, false);
  await click(labeled(state.view, '发送')); await settle();
  assert.equal(state.calls.send[0][1].audioIntent, 'TRANSCRIBE');
  assert.deepEqual(state.calls.send[0][1].audioAssetIds, [95]);
  await type(state.view, '把文案写短一点'); await click(labeled(state.view, '发送'));
  assert.equal(state.calls.send[1][1].audioIntent, 'ARRANGE');
  assert.deepEqual(state.calls.send[1][1].audioAssetIds, []);
});

test('五个用于音轨编排的音频不会被误当成超过四个转写附件', async context => {
  const ids = [95, 96, 97, 98, 99];
  const state = await mount(context, { initial: detail(8, { selections: ids.map(id => choice('ASSET', id)) }),
    assetGet: async id => ({ asset: { id, assetType: 'AUDIO', name: `编排音轨${id}`, url: '/fixture.wav' } }) });
  await type(state.view, '把这些音轨加入方案'); await click(labeled(state.view, '发送'));
  assert.equal(state.calls.send[0][1].audioIntent, 'ARRANGE');
  assert.deepEqual(state.calls.send[0][1].audioAssetIds, []);
});

test('输入附件的移除只收起当前一轮，保留项目素材和主参考，不再发送被移除文件', async context => {
  const image = { id: 91, assetType: 'IMAGE', name: '人物图.png', url: '/person.png' };
  const initial = detail(8, { mode: 'REFERENCE', referenceVideoId: 11,
    selections: [choice('REFERENCE', 11), choice('ASSET', 91)] });
  const state = await mount(context, { initial, assetGet: async () => ({ asset: image }) });
  document.querySelector = () => labeled(state.view, '对话输入');
  await click(labeled(state.view, '引用图片 人物图.png'));
  assert.ok(labeled(state.view, '取消引用 人物图.png'));
  await click(labeled(state.view, '移除 人物图.png'));
  assert.equal(labeled(state.view, '移除 人物图.png'), undefined);
  assert.equal(labeled(state.view, '取消引用 人物图.png'), undefined);
  assert.equal(state.snapshots.get(8).project.referenceVideoId, 11);
  assert.deepEqual(state.snapshots.get(8).selections, initial.selections);
  assert.deepEqual(state.calls.select, []);
  await type(state.view, '继续讨论当前视频'); await click(labeled(state.view, '发送'));
  assert.deepEqual(state.calls.send[0][1].attachmentAssetIds, []);
  assert.deepEqual(state.calls.send[0][1].references, []);
});

test('粘贴图片后使用本轮附件ID发送，成功即收起输入缩略图', async context => {
  const state = await mount(context, { select: async (_id, type, id) => [choice(type, id)] });
  const file = { name: 'clipboard.png', type: 'image/png', size: 100 };
  let prevented = false;
  labeled(state.view, '对话输入').props.onPaste({ clipboardData: { files: [file] }, preventDefault() { prevented = true; } });
  await settle(); await settle(); await settle();
  assert.equal(prevented, true); assert.deepEqual(state.calls.upload[0], ['IMAGE', file]);
  assert.ok(labeled(state.view, '移除 上传图片'));
  await type(state.view, '请看看这张图'); await click(labeled(state.view, '发送')); await settle();
  assert.deepEqual(state.calls.send[0][1].attachmentAssetIds, [91]);
  assert.equal(labeled(state.view, '移除 上传图片'), undefined);
});

test('文本文件按实际UTF8内容创建附件，无正文也可发送且不冒充媒体上传', async context => {
  const content = '【场景：咖啡店】\n女主：等雨停了再走。';
  const textAsset = { asset: { id: 119, assetType: 'TEXT', name: '剧本.txt', url: null }, textContent: content };
  const state = await mount(context, { select: async (_id, type, id) => [choice(type, id)], assetGet: async () => textAsset });
  const created = [];
  context.mock.method(assetApi, 'createText', async (...args) => { created.push(args); return textAsset; });
  const bytes = new TextEncoder().encode(content);
  const file = { name: '剧本.txt', type: 'text/plain', size: bytes.length, arrayBuffer: async () => bytes.buffer };
  const input = state.view.nodes().find(node => node.tag === 'input' && node.props.type === 'file' && String(node.props.accept).includes('.txt'));
  input.props.onChange({ target: { files: [file], value: '剧本.txt' } });
  await settle(); await settle(); await settle();
  assert.deepEqual(created, [['剧本.txt', content]]); assert.deepEqual(state.calls.upload, []);
  assert.equal(labeled(state.view, '发送').props.disabled, false);
  await click(labeled(state.view, '发送')); await settle();
  assert.deepEqual(state.calls.send[0][1].attachmentAssetIds, [119]);
  assert.equal(state.calls.send[0][1].text, '', '没有用户输入时不凭空新增一段分析请求');
  assert.equal(labeled(state.view, '移除 剧本.txt'), undefined);
});

test('纯图片消息发送空正文与实际附件ID，发送成功输入区不再留缩略图', async context => {
  const state = await mount(context, { initial: detail(8, { selections: [choice('ASSET', 91)] }),
    assetGet: async () => ({ asset: { id: 91, assetType: 'IMAGE', name: '仅图片.png', url: '/image.png' } }) });
  assert.equal(labeled(state.view, '对话输入').props.value, '');
  assert.equal(labeled(state.view, '发送').props.disabled, false);
  await click(labeled(state.view, '发送')); await settle();
  assert.equal(state.calls.send.length, 1);
  assert.equal(state.calls.send[0][1].text, '');
  assert.deepEqual(state.calls.send[0][1].attachmentAssetIds, [91]);
  assert.equal(labeled(state.view, '移除 仅图片.png'), undefined);
  assert.equal(labeled(state.view, '对话输入').props.value, '');
  assert.deepEqual(state.calls.select, []);
});

test('新建聊天等待期间切换项目不发送旧流程，也不改写新项目草稿', async context => {
  const pending = deferred();
  const state = await mount(context, { path: '/workbench/new', create: () => pending.promise });
  await type(state.view, '新建页尚未发出的内容'); await click(labeled(state.view, '发送'));
  assert.equal(state.calls.create.length, 1);
  await state.router.push('/workbench/9'); await settle();
  await type(state.view, '项目九的新内容');
  pending.resolve(detail(55)); await settle(); await settle();
  assert.deepEqual(state.calls.send, []);
  assert.equal(labeled(state.view, '对话输入').props.value, '项目九的新内容');
  assert.equal(state.router.currentRoute.value.path, '/workbench/9');
  assert.deepEqual(state.errors, []);
});

test('发送接口在换项目后迟到失败不弹出旧错误、不影响新输入', async context => {
  const pending = deferred();
  const state = await mount(context, { send: () => pending.promise });
  await type(state.view, '旧项目内容'); await click(labeled(state.view, '发送'));
  await state.router.push('/workbench/9'); await settle();
  await type(state.view, '保留项目九输入');
  pending.reject(new Error('旧请求失败')); await settle(); await settle();
  assert.deepEqual(state.errors, []);
  assert.equal(labeled(state.view, '对话输入').props.value, '保留项目九输入');
});

test('总体方案生成视频在后台准备，真实保存后只自动打开一次费用确认，不越过确认生成', async context => {
  const outline = { id: 20, projectId: 8, title: '总体方案', summary: '完整故事方向', script: '保留原文', scriptSource: 'INHERITED', targetDurationSec: 6,
    aspectRatio: '9:16', segments: [{ title: '开场', content: '人物在新咖啡店重逢', startSec: 0, endSec: 6 }], keepNotes: '保留节奏', changeNotes: '替换人物与场景',
    detailTaskId: null, detailedPlanId: null, detailStatus: 'IDLE' };
  let remote = outline; const preparations = [], quotes = [];
  const messages = [{ id: 160, role: 'AGENT', kind: 'OUTLINE', content: '总体方案已保存', status: 'DONE', createdAt: '2026-10-29T00:00:00Z', plan: null, task: null, chatTask: null, outline }];
  context.mock.method(workbenchApi, 'outline', async () => remote);
  context.mock.method(workbenchApi, 'prepareOutlineVideo', async (id, body) => { preparations.push([id, body]); remote = { ...outline, detailTaskId: 70, detailStatus: 'RUNNING' }; return remote; });
  context.mock.method(workbenchApi, 'plan', async id => ({ plan: { id, projectId: 8, versionNo: 1, title: '系统准备的完整方案', status: 'DRAFT', outputKind: 'VIDEO', aspectRatio: '9:16', scriptText: '保留原文' }, shots: [], shotAssets: {} }));
  context.mock.method(workbenchApi, 'quote', async (id, stage) => { quotes.push([id, stage]); return { stage, lines: [], units: [], blockers: [], totalMicro: '1000000', shortfallMicro: '0', availableMicro: '20000000' }; });
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('准备完成不能自动确认费用'));
  const app = await mount(context, { messages });
  await click(button(app.view, '生成视频')); await settle(); await settle();
  assert.equal(preparations.length, 1); assert.equal(preparations[0][0], 20); assert.deepEqual(quotes, []);
  assert.equal(button(app.view, '正在准备视频…').props.disabled, true);
  remote = { ...outline, detailTaskId: 70, detailStatus: 'SUCCEEDED', detailedPlanId: 77 };
  const plan = { id: 77, versionNo: 1, title: '系统准备的完整方案', status: 'DRAFT', outputKind: 'VIDEO', aspectRatio: '9:16', shotCount: 1, totalDurationMs: 6000 };
  app.snapshots.get(8).latestPlan = plan;
  for (let index = 0; index < 100 && !quotes.length; index++) { await new Promise(resolve => setTimeout(resolve, 30)); await settle(); }
  assert.deepEqual(quotes, [[77, 'SMART']]); assert.ok(app.view.nodes().find(node => node.props.role === 'dialog' && node.props['aria-label'] === '确认并生成完整视频'));
  assert.equal(workbenchApi.confirm.mock.calls.length, 0); assert.equal(preparations.length, 1);
  await click(button(app.view, '返回修改')); await settle();
  assert.equal(app.view.nodes().some(node => node.props.role === 'dialog' && node.props['aria-label'] === '确认并生成完整视频'), false);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});
