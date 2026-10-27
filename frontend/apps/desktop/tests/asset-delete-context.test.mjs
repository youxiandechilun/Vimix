import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';
const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: AssetsPage } = await server.ssrLoadModule('/src/pages/assets/AssetsPage.vue');
const { assetApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { useToast } = await server.ssrLoadModule('/src/stores/toast.ts');
const asset = id => ({ id, name: `素材${id}`, assetType: 'IMAGE', url: null, createdAt: '2026-01-01T00:00:00Z' });
const deferred = () => { let resolve, reject; const promise = new Promise((a,b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
const flush = async () => { for (let i=0; i<8; i++) await settle(); };
const label = (view, value) => view.nodes().find(n => n.props['aria-label'] === value);
const button = (view, value) => view.nodes().find(n => n.tag === 'button' && textOf(n).trim() === value);
const page = rows => ({ list: rows, total: rows.length, page: 1, pageSize: 20 });
async function mount(context) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  const data = new Map([['vimix.token','old']]);
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { getItem: k => data.get(k) ?? null, setItem: (k,v) => data.set(k,v), removeItem: k => data.delete(k) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, 'localStorage', previous); else delete globalThis.localStorage; });
  const pinia = createPinia(), session = useSession(pinia), toast = useToast(pinia);
  const router = createRouter({history:createMemoryHistory(),routes:[{path:'/assets',component:AssetsPage},{path:'/elsewhere',component:{template:'<div />'}}]});
  await router.push('/assets'); await router.isReady();
  const view = await mountComponent(context, AssetsPage, {}, {plugins:[pinia,router]});
  await flush(); return {view, router, session, toast, data};
}
function mocks(context, list) {
  context.mock.method(assetApi, 'list', list);
  context.mock.method(assetApi, 'spec', async () => ({usage:{images:2,imageLimit:20,videos:0,videoLimit:20,audios:0,audioLimit:20,texts:0,textLimit:20,storageBytes:0,storageLimit:100}}));
  context.mock.method(assetApi, 'get', async id => ({asset:asset(id),references:[]}));
}
test('旧账号读取晚到不会覆盖新账号素材或缓存', async context => {
  const old = deferred(); let calls = 0;
  mocks(context, async () => ++calls === 1 ? old.promise : page([asset(2)]));
  const {view,session,data} = await mount(context);
  data.set('vimix.token','new'); session.token = 'new'; await flush();
  assert.ok(label(view,'删除 素材2'));
  old.resolve(page([asset(1)])); await flush();
  assert.ok(label(view,'删除 素材2')); assert.equal(label(view,'删除 素材1'),undefined);
});
test('批量删除期间切换账号停止余下请求，旧响应不影响新账号', async context => {
  const gate = deferred(), calls = [];
  mocks(context, async () => page([asset(1),asset(2)]));
  context.mock.method(assetApi, 'remove', async id => { calls.push(id); if (id===1) await gate.promise; });
  const {view,session,toast,data} = await mount(context);
  await click(label(view,'选择 素材1')); await click(label(view,'选择 素材2')); await click(button(view,'删除素材')); await flush();
  await click(button(view,'确认删除')); assert.deepEqual(calls,[1]);
  data.set('vimix.token','new'); session.token = 'new'; await flush();
  gate.resolve(); await flush(); assert.deepEqual(calls,[1]); assert.equal(toast.items.length,0);
  assert.ok(label(view,'删除 素材1'));
});
test('批量删除期间离开页面停止余下请求和旧提示', async context => {
  const gate = deferred(), calls = [];
  mocks(context, async () => page([asset(1),asset(2)]));
  context.mock.method(assetApi, 'remove', async id => { calls.push(id); if (id===1) await gate.promise; });
  const {view,router,toast} = await mount(context);
  await click(label(view,'选择 素材1')); await click(label(view,'选择 素材2')); await click(button(view,'删除素材')); await flush();
  await click(button(view,'确认删除')); await router.push('/elsewhere'); await flush();
  gate.resolve(); await flush(); assert.deepEqual(calls,[1]); assert.equal(toast.items.length,0);
});
