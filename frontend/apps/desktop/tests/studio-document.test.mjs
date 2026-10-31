import assert from 'node:assert/strict';
import { after, beforeEach, test } from 'node:test';
import { resolve } from 'node:path';
import { ref, nextTick } from 'vue';
import { componentServer } from './helpers/component-host.mjs';
import { mountComposableHost } from './helpers/composable-host.mjs';
import { configureStudioFlowDocument } from '../scripts/real-acceptance.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const { emptyStudio, readStudio, studioPlanDraft } = await server.ssrLoadModule('/src/creation/studio-document.ts');
const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule('/src/creation/algorithms.ts');
const { useStudioDocument } = await server.ssrLoadModule('/src/composables/use-studio-document.ts');
const { http, ApiError } = await server.ssrLoadModule('/src/api/http.ts');
const originalStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
const storage = new Map(); let failWrites = false;
Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: {
  getItem: key => storage.get(key) ?? null,
  setItem(key, value) { if (failWrites) throw Error('quota'); storage.set(key, value); },
  removeItem: key => storage.delete(key),
} });
after(() => { if (originalStorage) Object.defineProperty(globalThis, 'localStorage', originalStorage); else delete globalThis.localStorage; });
beforeEach(() => { storage.clear(); storage.set('vimix.token', 'token-a'); failWrites = false; });
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
const key = (owner, project = 'new') => `vimix.studio.v1:${owner}:${project}`;
const draft = script => ({ ...emptyStudio(), script });
const record = (projectId, revision, document = emptyStudio()) => ({ projectId, revision, document, updatedAt: null });
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
function setup(context, project = ref(null), owner = ref(1)) {
  const host = mountComposableHost(context, () => useStudioDocument(project, owner));
  return { ...host.state, host, project, owner };
}

test('只给真正空的新API文档补默认，非空缺字段或坏时间轴不伪装成空稿', () => {
  assert.deepEqual(readStudio({ schemaVersion: 1, script: '', assets: [], shots: [], settings: {} }), emptyStudio());
  assert.throws(() => readStudio({ schemaVersion: 1, script: '已有正文', assets: [], shots: [], settings: {} }), /格式|版本/u);
  const input = completeDocument(); input.shots[0].timeline[0].sourceStart = -1;
  assert.throws(() => readStudio(input), /无效/u);
  const duplicate = completeDocument(); duplicate.assets.push({ ...duplicate.assets[0] });
  assert.throws(() => readStudio(duplicate), /无效/u);
});

test('真实流程先规范化revision0最小文档再配置六秒首帧模式，可由实际草稿保存并重开',async context=>{
  const minimal={schemaVersion:1,script:'',assets:[],shots:[],settings:{}},before=structuredClone(minimal),options={segmentSeconds:6,firstFrame:true};
  let stored=record(10,0,minimal),writes=0;
  context.mock.method(http,'get',async()=>structuredClone(stored));
  context.mock.method(http,'put',async(path,input)=>{
    assert.equal(path,'/api/v1/projects/10/studio');assert.equal(input.expectedRevision,stored.revision);
    stored=record(10,stored.revision+1,readStudio(JSON.parse(JSON.stringify(input.document))));writes++;return structuredClone(stored);
  });
  const document=configureStudioFlowDocument(stored.document,options,readStudio);
  assert.deepEqual(minimal,before);assert.equal(document.analysedScript,'');assert.deepEqual(document.beats,[]);
  assert.equal(document.settings.visualStyle,'电影写实');assert.equal(document.settings.aspectRatio,'9:16');
  assert.equal(document.settings.durationSeconds,6);assert.equal(document.settings.video.duration,6);assert.equal(document.settings.video.referenceMode,'first');
  await http.put('/api/v1/projects/10/studio',{expectedRevision:stored.revision,document});
  const opened=setup(context,ref(10));await settle();assert.equal(opened.ready.value,true);assert.equal(opened.error.value,'');
  opened.document.value.script='成年女子在空房间内缓慢转头，全片6秒，无对白。';assert.equal(await opened.save(),true);opened.host.unmount();
  const reopened=setup(context,ref(10));await settle();assert.equal(reopened.ready.value,true);assert.equal(reopened.error.value,'');
  assert.equal(reopened.document.value.script,stored.document.script);assert.equal(reopened.document.value.settings.video.referenceMode,'first');assert.equal(writes,2);
  for(const bad of [{...minimal,schemaVersion:2},{...minimal,script:'已有正文'},{...minimal,settings:{durationSeconds:6}}])assert.throws(()=>configureStudioFlowDocument(bad,options,readStudio),/格式|版本/);
  assert.throws(()=>configureStudioFlowDocument(completeDocument(),options,readStudio),/after storyboard/);
});

test('本机新草稿按账号保存，切换账号立即清除前账号显示，返回恢复自己数据', async context => {
  const state = setup(context);
  state.document.value.script = '账号甲';
  assert.equal(JSON.parse(storage.get(key(1))).document.script, '账号甲');
  storage.set('vimix.token', 'token-b'); state.owner.value = 2;
  assert.equal(state.document.value.script, '');
  state.document.value.script = '账号乙';
  storage.set('vimix.token', 'token-a'); state.owner.value = 1;
  assert.equal(state.document.value.script, '账号甲');
  assert.equal(JSON.parse(storage.get(key(2))).document.script, '账号乙');
});

test('项目或账号切换后的迟到读取不会覆盖当前文档或写入当前日志', async context => {
  const old = deferred();
  context.mock.method(http, 'get', async path => path.includes('/10/') ? old.promise : record(20, 2, draft('项目乙云稿')));
  const state = setup(context, ref(10));
  state.document.value.script = '项目甲本地输入';
  storage.set('vimix.token', 'token-b'); state.owner.value = 2; state.project.value = 20;
  await settle();
  assert.equal(state.document.value.script, '项目乙云稿');
  old.resolve(record(10, 9, draft('迟到的甲'))); await settle();
  assert.equal(state.document.value.script, '项目乙云稿');
  assert.equal(state.revision.value, 2);
  assert.equal(JSON.parse(storage.get(key(1, 10))).document.script, '项目甲本地输入');
  assert.equal(JSON.parse(storage.get(key(2, 20))).document.script, '项目乙云稿');
});

test('读取中编辑不被GET覆盖，冲突期间日志仍保持旧baseRevision直到明确决定', async context => {
  const pending = deferred(); context.mock.method(http, 'get', async () => pending.promise);
  const state = setup(context, ref(10));
  state.document.value.script = '读取期间输入';
  pending.resolve(record(10, 4, draft('云端版本4'))); await settle();
  assert.equal(state.document.value.script, '读取期间输入');
  assert.equal(state.conflict.value.revision, 4);
  assert.equal(state.revision.value, 0);
  state.document.value.script += '，继续编辑';
  assert.equal(JSON.parse(storage.get(key(1, 10))).baseRevision, 0);
  assert.equal(await state.save(), false);
  state.resolveConflict(false);
  assert.equal(state.document.value.script, '云端版本4');
  assert.equal(state.dirty.value, false);
  assert.equal(JSON.parse(storage.get(key(1, 10))).baseRevision, 4);
});

test('保存串行发送，等待期间的新编辑使用新revision继续保存，不被旧ACK覆盖', async context => {
  context.mock.method(http, 'get', async () => record(10, 1));
  const first = deferred(), second = deferred(), calls = [];
  context.mock.method(http, 'put', async (_path, body) => { calls.push(structuredClone(body)); return calls.length === 1 ? first.promise : second.promise; });
  const state = setup(context, ref(10)); await settle();
  state.document.value.script = '首版'; const saving = state.save();
  state.document.value.script = '第二版'; const sameSave = state.save();
  assert.equal(calls.length, 1);
  first.resolve(record(10, 2, draft('首版'))); await settle();
  assert.equal(calls.length, 2); assert.equal(calls[1].expectedRevision, 2); assert.equal(calls[1].document.script, '第二版');
  second.resolve(record(10, 3, draft('第二版')));
  assert.equal(await saving, true); assert.equal(await sameSave, true);
  assert.equal(state.document.value.script, '第二版'); assert.equal(state.dirty.value, false);
  assert.equal(JSON.parse(storage.get(key(1, 10))).dirty, false);
});

test('旧项目保存未完成不会阻塞新项目保存，旧finally不能清除新项目忙态', async context => {
  context.mock.method(http, 'get', async path => record(Number(path.match(/projects\/(\d+)/)[1]), 1));
  const old = deferred(), current = deferred(), calls = [];
  context.mock.method(http, 'put', async (path, body) => { calls.push({ path, body }); return path.includes('/10/') ? old.promise : current.promise; });
  const state = setup(context, ref(10)); await settle();
  state.document.value.script = '项目10'; const oldSave = state.save();
  state.project.value = 20; await settle();
  state.document.value.script = '项目20'; const newSave = state.save();
  assert.equal(calls.length, 2);
  old.resolve(record(10, 2, draft('项目10'))); assert.equal(await oldSave, false);
  assert.equal(state.saving.value, true); assert.equal(state.revision.value, 1);
  current.resolve(record(20, 2, draft('项目20'))); assert.equal(await newSave, true);
  assert.equal(state.document.value.script, '项目20'); assert.equal(state.saving.value, false);
});

test('409保持本地基线且不自动覆盖，明确采用本机后才以服务端revision重试', async context => {
  context.mock.timers.enable({ apis: ['setTimeout'] });
  let gets = 0, puts = 0; const revisions = [];
  context.mock.method(http, 'get', async () => record(10, ++gets === 1 ? 4 : 5, draft('云端')));
  context.mock.method(http, 'put', async (_path, body) => {
    revisions.push(body.expectedRevision);
    if (++puts === 1) throw new ApiError('CONFLICT', '已有新版本', 409, null, '');
    return record(10, 6, body.document);
  });
  const state = setup(context, ref(10)); await settle(); state.document.value.script = '本机';
  assert.equal(await state.save(), false); assert.equal(state.conflict.value.revision, 5); assert.equal(state.revision.value, 4);
  state.document.value.script = '本机后续编辑'; assert.equal(JSON.parse(storage.get(key(1, 10))).baseRevision, 4);
  assert.equal(await state.save(), false); assert.equal(puts, 1);
  state.resolveConflict(true); context.mock.timers.tick(0); await settle();
  assert.deepEqual(revisions, [4, 5]); assert.equal(state.revision.value, 6); assert.equal(state.dirty.value, false);
});

test('组件卸载时尚未ACK的保存仍记dirty，迟到结果不冒充已同步', async context => {
  context.mock.method(http, 'get', async () => record(10, 1));
  const pending = deferred(); context.mock.method(http, 'put', async () => pending.promise);
  const state = setup(context, ref(10)); await settle();
  state.document.value.script = '正在提交'; const save = state.save(); state.host.unmount();
  assert.equal(JSON.parse(storage.get(key(1, 10))).dirty, true);
  pending.resolve(record(10, 2, draft('正在提交'))); assert.equal(await save, false);
  assert.equal(JSON.parse(storage.get(key(1, 10))).dirty, true);
});

test('坏日志不因读取或卸载而覆盖，首次明确编辑前保留原字节备份', context => {
  const corrupt = '{original broken draft'; storage.set(key(1), corrupt);
  const state = setup(context); assert.equal(storage.get(key(1)), corrupt); state.host.unmount();
  assert.equal(storage.get(key(1)), corrupt);
  const next = setup(context); next.document.value.script = '新编辑';
  assert.equal([...storage].some(([name, value]) => name.startsWith(key(1) + ':unreadable:') && value === corrupt), true);
  assert.equal(JSON.parse(storage.get(key(1))).document.script, '新编辑');
});

test('坏日志备份遇到存储失败时不覆盖原数据，save明确失败', async context => {
  const corrupt = '{broken'; storage.set(key(1), corrupt); const state = setup(context);
  failWrites = true; state.document.value.script = '内存新稿';
  assert.equal(await state.save(), false); assert.equal(storage.get(key(1)), corrupt);
  assert.match(state.error.value, /存储/u); failWrites = false;
});

function completeDocument() {
  const script = '场景：咖啡店\n林夏：你终于来了。\n周远：抱歉，让你久等了。';
  const parsed = parseScreenplay(script);
  return { ...emptyStudio(), script, analysedScript: script, storyboardSourceScript: script,
    beats: parsed.beats, assets: parsed.assets, shots: buildStoryboards(parsed.beats) };
}

test('确认方案使用纯原句copyText，显示汇总与timeline不同或原文被篡改时阻止发布', () => {
  const document = completeDocument();
  const plan = studioPlanDraft(document, '咖啡店');
  assert.equal(plan.shots[0].copyText, '你终于来了。抱歉，让你久等了。');
  assert.deepEqual([...new Set(plan.shots[0].execution.speech.map(item => item.speaker))], ['林夏', '周远']);
  assert.equal(plan.shots[0].execution.speech.map(item => item.text).join(''), plan.shots[0].copyText);
  const altered = structuredClone(document); altered.shots[0].dialogue = '别的台词';
  assert.throws(() => studioPlanDraft(altered, '改台词'), /对白汇总/u);
  const both = structuredClone(document); both.beats[0].text = '恶意改字'; both.shots[0].timeline[0].dialogue = '恶意改字';
  assert.throws(() => studioPlanDraft(both, '改依据'), /原文依据/u);
  const actionsChanged = structuredClone(document); actionsChanged.script += '\n两人走出店门。'; actionsChanged.analysedScript = actionsChanged.script;
  assert.throws(() => studioPlanDraft(actionsChanged, '动作变更'), /原文快照/u);
  const legacy = structuredClone(document); delete legacy.storyboardSourceScript;
  assert.doesNotThrow(() => readStudio(legacy));
  assert.throws(() => studioPlanDraft(legacy, '旧草稿'), /原文快照/u);
});

test('提交参考ID与提示词来自同一绑定，补充要求不能替代当前风格及原对白', () => {
  const document = completeDocument();
  const lin = document.assets.find(asset => asset.name === '林夏');
  lin.assetId = 10; lin.description = '短发，清晰的面部特征';
  const scene = document.assets.find(asset => asset.kind === 'scene'); scene.assetId = 30;
  document.assets.push({ id: 'rain', kind: 'character', name: '林夏雨衣', description: '黄色雨衣', identityId: lin.id, assetId: 20 });
  document.shots[0].characterLooks = { 林夏: 'rain' };
  document.shots[0].prompt = '近景，保留窗外雨滴。';
  document.settings.visualStyle = '水墨动画';
  const plan = studioPlanDraft(document, '雨夜');
  assert.deepEqual(plan.shots[0].assetIds, [20, 30]);
  assert.match(plan.shots[0].prompt, /水墨动画/u);
  assert.match(plan.shots[0].prompt, /林夏 \/ 林夏雨衣/u);
  assert.match(plan.shots[0].prompt, /近景，保留窗外雨滴。/u);
  assert.match(plan.shots[0].prompt, /你终于来了。/u);
  assert.doesNotMatch(plan.shots[0].prompt, /图\d/u);
  assert.match(plan.shots[0].execution.firstFramePrompt, /水墨动画/u);
  assert.match(plan.shots[0].execution.firstFramePrompt, /主身份 林夏：短发，清晰的面部特征/u);
  assert.match(plan.shots[0].execution.firstFramePrompt, /黄色雨衣/u);
  assert.doesNotMatch(plan.shots[0].execution.firstFramePrompt, /你终于来了|抱歉，让你久等了/u);
});
