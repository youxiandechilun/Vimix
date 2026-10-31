import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer} from './helpers/component-host.mjs';
const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {studioWorkspaceRedirect}=await server.ssrLoadModule('/src/router/project-workspace.ts');
const target={path:'/studio/44',params:{projectId:'44'}};
test('工作台项目误入工坊时按真实归属替换到原工作台，不携带工坊查询参数',async()=>{
 assert.deepEqual(await studioWorkspaceRedirect(target,{token:()=> 'session',project:async id=>({project:{id,workspace:'WORKBENCH'}})}),{path:'/workbench/44',replace:true});
 assert.equal(await studioWorkspaceRedirect(target,{token:()=> 'session',project:async id=>({project:{id,workspace:'STUDIO'}})}),undefined);
});
test('账号切换、无权限与网络错误不会通过迟到结果跳转到旧账号项目',async()=>{
 let token='old',finish;const pending=studioWorkspaceRedirect(target,{token:()=>token,project:()=>new Promise(resolve=>{finish=resolve;})});
 token='new';finish({project:{id:44,workspace:'WORKBENCH'}});assert.equal(await pending,false);
 assert.equal(await studioWorkspaceRedirect(target,{token:()=>token,project:async()=>{throw Error('NOT_FOUND');}}),undefined);
 assert.equal(await studioWorkspaceRedirect(target,{token:()=>null,project:async()=>{throw Error('must not request');}}),undefined);
});
test('项目管理与无项目工坊入口不发起无关归属请求',async()=>{
 for(const path of ['/studio','/studio/projects','/workbench/44'])assert.equal(await studioWorkspaceRedirect({...target,path},{token:()=> 'session',project:async()=>{throw Error('must not request');}}),undefined);
});
