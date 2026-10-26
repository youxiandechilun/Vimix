import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { componentServer } from './helpers/component-host.mjs';
const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {clearDeletedProjectCaches}=await server.ssrLoadModule('/src/utils/deleted-project-cache.ts');
const {workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
const {ApiError}=await server.ssrLoadModule('/src/api/http.ts');
function store(context) {
  const data=new Map([['vimix.token','test-token'],['vimix.workbench.draft.v1.7.project.1','被删除的草稿'],['vimix.workbench.sent-context.v1.7.1','["ASSET:10"]'],
    ['vimix.workbench.draft.v1.7.project.2','归档草稿'],['vimix.workbench.draft.v1.8.project.1','其他用户草稿']]);
  const previous=Object.getOwnPropertyDescriptor(globalThis,'localStorage');
  Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{get length(){return data.size;},key:i=>[...data.keys()][i]??null,getItem:k=>data.get(k)??null,removeItem:k=>data.delete(k),setItem:(k,v)=>data.set(k,v)}});
  context.after(()=>{if(previous)Object.defineProperty(globalThis,'localStorage',previous);else delete globalThis.localStorage;});
  return data;
}
test('只清理业务确认已删除的本人项目，归档、其他账号和新建草稿保留',async context=>{
  const data=store(context);
  context.mock.method(workbenchApi,'get',async id=>{if(id===1)throw new ApiError('NOT_FOUND','不存在',404,null,'');return {id};});
  assert.deepEqual(await clearDeletedProjectCaches(7),[1]);
  assert.equal(data.has('vimix.workbench.draft.v1.7.project.1'),false);assert.equal(data.has('vimix.workbench.sent-context.v1.7.1'),false);
  assert.equal(data.get('vimix.workbench.draft.v1.7.project.2'),'归档草稿');assert.equal(data.get('vimix.workbench.draft.v1.8.project.1'),'其他用户草稿');
});
test('网络、权限或普通404错误不能被当成删除',async context=>{
  const data=store(context);
  for(const error of [new Error('断网'),new ApiError('FORBIDDEN','无权限',403,null,''),new ApiError('HTTP_404','无效路由',404,null,'')]){
    context.mock.method(workbenchApi,'get',async()=>{throw error;});assert.deepEqual(await clearDeletedProjectCaches(7),[]);
    assert.equal(data.get('vimix.workbench.draft.v1.7.project.1'),'被删除的草稿');
  }
});
test('身份变化后迟到的删除响应不能清理草稿',async context=>{
  const data=store(context);
  context.mock.method(workbenchApi,'get',async()=>{data.set('vimix.token','another-token');throw new ApiError('NOT_FOUND','不存在',404,null,'');});
  assert.deepEqual(await clearDeletedProjectCaches(7),[]);assert.equal(data.get('vimix.workbench.draft.v1.7.project.1'),'被删除的草稿');
});
