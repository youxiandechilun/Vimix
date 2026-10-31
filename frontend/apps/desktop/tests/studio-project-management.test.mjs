import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';
const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: Page } = await server.ssrLoadModule('/src/pages/studio/StudioProjectsPage.vue');
const { workbenchApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { ApiError } = await server.ssrLoadModule('/src/api/http.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const project = id => ({ id, title: `项目${id}`, creatorId: null, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' });
const flush = async () => { for (let i = 0; i < 8; i++) await settle(); };
const deferred = () => { let resolve, reject; const promise = new Promise((a,b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
const label = (view, value) => view.nodes().find(n => n.props['aria-label'] === value);
const button = (view, value) => view.nodes().find(n => n.tag === 'button' && textOf(n).trim() === value);
const modal = view => view.nodes().find(n => n.props.role === 'dialog' && !n.props.inert);
async function mount(context) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  const data = new Map([['vimix.token','old'], ['vimix.studio.projects.pageSize', '20']]);
  Object.defineProperty(globalThis, 'localStorage', { configurable:true, value:{ getItem:k=>data.get(k) ?? null, setItem:(k,v)=>data.set(k,v), removeItem:k=>data.delete(k) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, 'localStorage', previous); else delete globalThis.localStorage; });
  const pinia = createPinia(), session = useSession(pinia), library = useLibrary(pinia);
  context.mock.method(library, 'refresh', async () => {});
  const router = createRouter({ history:createMemoryHistory(), routes:[{path:'/studio/projects',component:Page},{path:'/studio/:id',component:{template:'<div />'}},{path:'/other',component:{template:'<div />'}}] });
  await router.push('/studio/projects'); await router.isReady();
  const view = await mountComponent(context, Page, {}, {plugins:[pinia,router]}); await flush();
  return {view, session, router, data, library};
}
test('服务端分页覆盖超过 200 个项目，删除末页后回退有效页', async context => {
  let total = 201; const requests = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => {
    requests.push({keyword, archived, page, pageSize});
    const start = (page-1)*pageSize+1, end = Math.min(total,page*pageSize);
    return {list:Array.from({length:Math.max(0,end-start+1)},(_,i)=>project(start+i)),total,page,pageSize};
  });
  context.mock.method(workbenchApi, 'remove', async () => { total--; });
  const {view, library} = await mount(context);
  library.studioProjects = [project(1), project(201)]; library.projects = [{...project(300), workspace:'WORKBENCH'}];
  await click(label(view, '第 11 页')); await flush();
  assert.ok(label(view, '删除项目：项目201'));
  await click(label(view, '删除项目：项目201'));
  assert.match(textOf(modal(view)), /工坊草稿与 AI 结果、创作方案/);
  await click(button(view, '确认删除')); await flush();
  assert.equal(requests.at(-1).page, 10); assert.equal(requests.at(-1).pageSize, 20);
  assert.ok(label(view, '删除项目：项目200'));
  assert.deepEqual(library.studioProjects.map(row => row.id), [1]);
  assert.deepEqual(library.projects.map(row => row.id), [300]);
});

test('项目管理按真实工作区显示入口，工作台项目不再提供错误工坊链接',async context=>{
 context.mock.method(workbenchApi,'manageProjects',async()=>({list:[{...project(44),workspace:'WORKBENCH'},{...project(43),workspace:'STUDIO'}],total:2,page:1,pageSize:20}));
 const {view}=await mount(context);
 const links=view.nodes().filter(n=>n.tag==='a').map(n=>({label:textOf(n).trim(),href:n.props.href}));
 assert.ok(links.some(n=>n.label==='打开工作台'&&n.href==='/workbench/44'));
 assert.equal(links.some(n=>String(n.href).startsWith('/studio/44')),false);
 assert.ok(links.some(n=>n.label==='创作工坊'&&n.href==='/studio/43?section=creative&tab=script'));
});

test('批量选择和确认显示项目及影响，部分失败可重试而不重复删除成功项目', async context => {
  let rows = [project(1), project(2), project(3)], calls = [], fail = true;
  const gate = deferred();
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => ({list:rows,total:rows.length,page,pageSize}));
  context.mock.method(workbenchApi, 'remove', async id => {
    calls.push(id);
    if (id === 1) await gate.promise;
    if (id === 2 && fail) throw new ApiError('CONFLICT','项目仍有运行中的任务',409,null,'');
    rows = rows.filter(row => row.id !== id);
  });
  const {view} = await mount(context);
  label(view, '选择当前页全部项目').props.onChange(); await flush();
  await click(button(view, '批量删除（3）'));
  assert.match(textOf(modal(view)), /项目1.*项目2.*项目3/);
  assert.match(textOf(modal(view)), /画布与音轨设置.*未保存的结果.*素材库原素材、已保存作品、任务和账单保留/);
  await click(button(view, '取消')); assert.deepEqual(calls, []);
  await click(button(view, '批量删除（3）')); await click(button(view, '确认删除'));
  assert.equal(button(view, '处理中…').props.disabled, true);
  button(view, '处理中…').props.onClick(); gate.resolve(); await flush();
  assert.deepEqual(calls, [1, 2, 3]);
  assert.match(textOf(modal(view)), /项目2.*项目仍有运行中的任务/);
  assert.doesNotMatch(textOf(modal(view)), /项目1（#1）/);
  fail = false; await click(button(view, '重试未删除项目')); await flush();
  assert.deepEqual(calls, [1, 2, 3, 2]); assert.equal(modal(view), undefined);
});

test('网络结果不明确时停止余下删除，禁止重复提交并要求刷新核实', async context => {
  let rows = [project(1),project(2),project(3)], calls = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => ({list:rows,total:rows.length,page,pageSize}));
  context.mock.method(workbenchApi, 'remove', async id => { calls.push(id); if (id === 2) throw new ApiError('NETWORK','连接中断',0,null,''); rows = rows.filter(row => row.id !== id); });
  const {view} = await mount(context);
  label(view, '选择当前页全部项目').props.onChange(); await flush();
  await click(button(view, '批量删除（3）')); await click(button(view, '确认删除')); await flush();
  assert.deepEqual(calls,[1,2]); assert.match(textOf(modal(view)), /项目2.*删除结果暂未确认.*刷新列表核实/);
  assert.equal(button(view, '确认删除').props.disabled,true);
  await click(button(view, '关闭并刷新')); await flush();
  assert.equal(modal(view),undefined); assert.equal(label(view, '选择项目：项目1'),undefined);
});

test('批量删除中切换账号或离开页面，旧响应不能触发后续删除', async context => {
  const gate = deferred(), calls = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => ({list:[project(1),project(2)],total:2,page,pageSize}));
  context.mock.method(workbenchApi, 'remove', async id => { calls.push(id); await gate.promise; });
  const {view, data, session, router} = await mount(context);
  label(view, '选择当前页全部项目').props.onChange(); await flush();
  await click(button(view, '批量删除（2）')); await click(button(view, '确认删除')); await flush();
  data.set('vimix.token','new'); session.token = 'new'; await flush(); gate.resolve(); await flush();
  assert.deepEqual(calls,[1]); assert.equal(modal(view),undefined);
  await router.push('/other'); await flush(); assert.deepEqual(calls,[1]);
});

test('离开页面立即停止批量删除的后续请求', async context => {
  const gate = deferred(), calls = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => ({list:[project(1),project(2)],total:2,page,pageSize}));
  context.mock.method(workbenchApi, 'remove', async id => { calls.push(id); await gate.promise; });
  const {view, router} = await mount(context);
  label(view, '选择当前页全部项目').props.onChange(); await flush();
  await click(button(view, '批量删除（2）')); await click(button(view, '确认删除')); await flush();
  await router.push('/other'); await flush(); gate.resolve(); await flush();
  assert.deepEqual(calls,[1]); assert.equal(modal(view),undefined);
});

test('仅选择当前页，批量删除末页后回到有效页', async context => {
  let rows = Array.from({length:22},(_,i)=>project(i+1)), calls = [], queries = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => {
    queries.push(page); return {list:rows.slice((page-1)*pageSize,page*pageSize),total:rows.length,page,pageSize};
  });
  context.mock.method(workbenchApi, 'remove', async id => { calls.push(id); rows = rows.filter(row => row.id !== id); });
  const {view} = await mount(context);
  label(view, '选择项目：项目1').props.onChange(); await flush();
  await click(label(view, '第 2 页')); await flush();
  assert.equal(button(view, '批量删除（1）'),undefined);
  label(view, '选择当前页全部项目').props.onChange(); await flush();
  await click(button(view, '批量删除（2）')); await click(button(view, '确认删除')); await flush();
  assert.deepEqual(calls,[21,22]); assert.equal(queries.at(-1),1); assert.ok(label(view,'选择项目：项目1'));
});
test('账号切换和离开后旧读取不能覆盖新项目或继续发布旧内容', async context => {
  const gate = deferred(); let calls = 0;
  context.mock.method(workbenchApi, 'manageProjects', async () => ++calls === 1 ? gate.promise : {list:[project(2)],total:1,page:1,pageSize:20});
  const {view, session, data, router} = await mount(context);
  data.set('vimix.token','new'); session.token = 'new'; await flush();
  assert.ok(label(view, '删除项目：项目2'));
  gate.resolve({list:[project(1)],total:1,page:1,pageSize:20}); await flush();
  assert.equal(label(view, '删除项目：项目1'), undefined);
  await router.push('/other'); await flush();
  assert.equal(label(view, '删除项目：项目2'), undefined);
});
test('归档和恢复使用当前项目，删除前取消不发请求', async context => {
  const archives = [], deletes = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => ({list:[project(1)],total:1,page,pageSize}));
  context.mock.method(workbenchApi, 'archive', async (id, value) => { archives.push([id,value]); });
  context.mock.method(workbenchApi, 'remove', async id => { deletes.push(id); });
  const {view} = await mount(context);
  await click(label(view,'删除项目：项目1')); await click(button(view,'取消')); await flush(); assert.deepEqual(deletes,[]);
  await click(label(view,'归档项目：项目1')); await flush();
  await click(button(view,'已归档')); await flush();
  await click(label(view,'恢复项目：项目1')); await flush();
  assert.deepEqual(archives,[[1,true],[1,false]]);
});
test('重命名调用独立接口，不修改项目来源；新建后打开所选工坊', async context => {
  const renamed = [], created = [];
  context.mock.method(workbenchApi, 'manageProjects', async (keyword, archived, page, pageSize) => ({list:[project(1)],total:1,page,pageSize}));
  context.mock.method(workbenchApi, 'renameProject', async (id,title) => { renamed.push([id,title]); return {...project(id),title}; });
  context.mock.method(workbenchApi, 'create', async setup => { created.push(setup); return {project:project(88)}; });
  const {view, router} = await mount(context);
  await click(label(view,'重命名项目：项目1')); await flush();
  let input = view.nodes().find(node => node.tag === 'input' && node.props.maxlength === '100');
  input.props['onUpdate:modelValue']('新名称'); await click(button(view,'保存')); await flush();
  assert.deepEqual(renamed,[[1,'新名称']]);
  await click(button(view,'新建项目')); await flush();
  input = view.nodes().find(node => node.tag === 'input' && node.props.maxlength === '100');
  input.props['onUpdate:modelValue']('新项目'); await click(button(view,'创建项目')); await flush();
  assert.equal(created[0].title,'新项目'); assert.equal(created[0].creatorId,null); assert.equal(created[0].workspace,'STUDIO');
  assert.equal(router.currentRoute.value.path,'/studio/88'); assert.equal(router.currentRoute.value.query.section,'creative');
});
