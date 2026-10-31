import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { effectScope, ref } from 'vue';
import { createServer } from 'vite';

const root = resolve(import.meta.dirname, '..');
const server = await createServer({ root, configFile: false, appType: 'custom', logLevel: 'silent',
  resolve: { alias: { '@': resolve(root, 'src') } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useWorkbenchPendingContext } = await server.ssrLoadModule('/src/composables/use-workbench-pending-context.ts');
const storage = new Map();
const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: {
  getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value),
} });
after(() => { if (previous) Object.defineProperty(globalThis, 'localStorage', previous); else delete globalThis.localStorage; });
let user = 100;
const item = (itemType, itemId) => ({ itemType, itemId });
function mount(context, ownerId = ref(user++), projectId = ref(8)) {
  const scope = effectScope();
  const state = scope.run(() => useWorkbenchPendingContext({ ownerId, projectId }));
  context.after(() => scope.stop());
  return { ...state, ownerId, projectId, scope };
}

test('成功发送只收起提交的资料；项目上下文对象不变，重建组件不重新出现', context => {
  const state = mount(context);
  const selections = [item('ASSET', 91), item('PROFILE', 12), item('RULE', 7)];
  const unchanged = structuredClone(selections);
  state.complete(state.capture(selections), 8);
  assert.deepEqual(selections, unchanged);
  for (const value of selections) assert.equal(state.pending(value.itemType, value.itemId), false);
  assert.equal(state.pending('ASSET', 92), true);
  const next = mount(context, state.ownerId, state.projectId);
  assert.equal(next.pending('ASSET', 91), false);
  state.include('ASSET', 91);
  assert.equal(state.pending('ASSET', 91), true);
  assert.equal(mount(context, state.ownerId, state.projectId).pending('ASSET', 91), true);
});

test('提交后新增或重新加入的同一资料不会被迟到成功清空', context => {
  const state = mount(context);
  const snapshot = state.capture([item('ASSET', 91)]);
  state.include('ASSET', 91);
  state.include('PROFILE', 15);
  state.complete(snapshot, 8);
  assert.equal(state.pending('ASSET', 91), true);
  assert.equal(state.pending('PROFILE', 15), true);
});

for (const change of ['project', 'owner', 'return']) test(`切换${change}使旧请求失效，不污染新输入`, context => {
  const state = mount(context);
  const snapshot = state.capture([item('ASSET', 91)]);
  if (change === 'owner') state.ownerId.value = user++;
  else { state.projectId.value = 9; if (change === 'return') state.projectId.value = 8; }
  state.complete(snapshot, 8);
  assert.equal(state.pending('ASSET', 91), true);
});

test('新建页发送时迁移至实际项目，账号与项目之间分别保存', context => {
  const state = mount(context, ref(user++), ref(null));
  state.complete(state.capture([item('RULE', 7)]), 55);
  state.projectId.value = 55;
  assert.equal(state.pending('RULE', 7), false);
  state.projectId.value = 56;
  assert.equal(state.pending('RULE', 7), true);
  state.projectId.value = 55;
  state.ownerId.value = user++;
  assert.equal(state.pending('RULE', 7), true);
});

test('损坏或未知存储不导致所有附件消失', context => {
  const id = user++;
  storage.set(`vimix.workbench.sent-context.v1.${id}.8`, '{broken');
  assert.equal(mount(context, ref(id)).pending('ASSET', 91), true);
  const other = user++;
  storage.set(`vimix.workbench.sent-context.v1.${other}.8`, JSON.stringify([null, {}, 'wrong:91', 'ASSET:-1', 'ASSET:91']));
  const state = mount(context, ref(other));
  assert.equal(state.pending('ASSET', 91), false);
  assert.equal(state.pending('ASSET', 92), true);
});

test('手动移除只收起本轮附件，重新加入可恢复，并隔离发送期间的新选择', context => {
  const state = mount(context);
  const before = state.capture([item('ASSET', 91)]);
  state.dismiss('ASSET', 91);
  assert.equal(state.pending('ASSET', 91), false);
  assert.equal(mount(context, state.ownerId, state.projectId).pending('ASSET', 91), false);
  state.include('ASSET', 91);
  state.complete(before, 8);
  assert.equal(state.pending('ASSET', 91), true);
});
