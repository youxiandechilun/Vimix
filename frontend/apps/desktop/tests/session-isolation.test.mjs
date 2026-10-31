import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { createPinia } from "pinia";
import { componentServer } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {useSession}=await server.ssrLoadModule("/src/stores/session.ts"),{useLibrary}=await server.ssrLoadModule("/src/stores/library.ts");
const {accountApi,creatorApi,workbenchApi}=await server.ssrLoadModule("/src/api/modules.ts");
const {getToken,setToken}=await server.ssrLoadModule("/src/api/http.ts");
const {zoneLabel}=await server.ssrLoadModule("/src/utils/format.ts");
const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return{promise,resolve,reject};};
function setup(context){
 const old=Object.getOwnPropertyDescriptor(globalThis,"localStorage"),map=new Map();
 Object.defineProperty(globalThis,"localStorage",{configurable:true,value:{getItem:k=>map.get(k)??null,setItem:(k,v)=>map.set(k,v),removeItem:k=>map.delete(k)}});
 setToken(null);
 context.after(()=>{setToken(null);if(old)Object.defineProperty(globalThis,"localStorage",old);else delete globalThis.localStorage;});
 const pinia=createPinia();return{session:useSession(pinia),library:useLibrary(pinia)};
}
test("旧账号资料晚到不能覆盖新账号资料、显示时区或新的加载状态",async context=>{
 const {session,library}=setup(context),old=deferred();
 context.mock.method(accountApi,"profile",()=>getToken()==="old"?old.promise:Promise.resolve({id:2,nickname:"新账号",displayTimezone:"Asia/Shanghai"}));
 context.mock.method(accountApi,"settings",async()=>({displayTimezone:getToken()==="old"?"Asia/Tokyo":"Asia/Shanghai"}));
 const a=session.signIn("old");library.creators=[{id:1}];library.projects=[{id:11}];
 await session.signIn("new");assert.equal(library.creators.length,0);assert.equal(library.projects.length,0);
 old.resolve({id:1,nickname:"旧账号",displayTimezone:"Asia/Tokyo"});await a;
 assert.equal(session.profile.id,2);assert.equal(session.token,"new");assert.equal(session.loading,false);assert.equal(zoneLabel(),"北京时间");
});
test("退出会清空所有账号缓存，晚到的资料和侧栏列表不能重新填回",async context=>{
 const {session,library}=setup(context),profile=deferred(),list=deferred();
 context.mock.method(accountApi,"profile",()=>profile.promise);context.mock.method(accountApi,"settings",async()=>({displayTimezone:"Asia/Tokyo"}));
 context.mock.method(creatorApi,"list",()=>list.promise);context.mock.method(workbenchApi,"projects",()=>list.promise);
 const login=session.signIn("old"),refresh=library.refresh();library.workGroups=[{key:"old"}];
 session.clear();profile.resolve({id:1,nickname:"旧账号"});list.resolve([{id:10}]);await Promise.all([login,refresh]);
 assert.equal(session.profile,null);assert.equal(session.token,null);assert.equal(session.loading,false);
 for(const key of ["creators","projects","studioProjects","workGroups"])assert.deepEqual(library[key],[]);
 assert.equal(library.loaded,false);assert.equal(zoneLabel(),"北京时间");
});
test("旧退出请求晚到不能清除已经登录的新账号及其缓存",async context=>{
 const {session,library}=setup(context),logout=deferred();
 context.mock.method(accountApi,"profile",async()=>({id:getToken()==="old"?1:2,nickname:getToken()}));
 context.mock.method(accountApi,"settings",async()=>({displayTimezone:"Asia/Shanghai"}));
 context.mock.method(accountApi,"logout",()=>logout.promise);
 await session.signIn("old");const pending=session.signOut();await session.signIn("new");
 library.creators=[{id:2}];logout.resolve(null);await pending;
 assert.equal(getToken(),"new");assert.equal(session.profile.id,2);assert.deepEqual(library.creators,[{id:2}]);
});
test("当前账号资料失败仍报告错误，过期账号失败静默丢弃",async context=>{
 const {session}=setup(context),old=deferred();
 context.mock.method(accountApi,"profile",()=>getToken()==="old"?old.promise:Promise.reject(Error("当前读取失败")));
 context.mock.method(accountApi,"settings",async()=>({}));
 const pending=session.signIn("old");await assert.rejects(session.signIn("new"),/当前读取失败/);
 old.reject(Error("旧账号读取失败"));await pending;
 assert.equal(session.token,"new");assert.equal(session.profile,null);assert.equal(session.loading,false);
});
