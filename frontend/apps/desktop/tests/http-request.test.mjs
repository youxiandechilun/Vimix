import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {request,getToken,setToken,onUnauthorized}=await server.ssrLoadModule("/src/api/http.ts");
const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return{promise,resolve,reject};};
const response=(data,status=200,code="OK")=>Response.json({code,message:"测试响应",data,traceId:"local-test"},{status});
function storage(context){
 const old=Object.getOwnPropertyDescriptor(globalThis,"localStorage"),map=new Map();
 let broken=false;
 Object.defineProperty(globalThis,"localStorage",{configurable:true,value:{getItem:k=>map.get(k)??null,
 setItem:(k,v)=>{if(broken)throw Error("storage unavailable");map.set(k,v);},removeItem:k=>{if(broken)throw Error("storage unavailable");map.delete(k);}}});
 setToken("fixture-token");
 context.after(()=>{broken=false;setToken(null);onUnauthorized(()=>{});if(old)Object.defineProperty(globalThis,"localStorage",old);else delete globalThis.localStorage;});
 return{map,fail:value=>broken=value};
}
test("预先取消的请求和无效超时在网络发送之前被阻止",async context=>{
 storage(context);let calls=0;
 context.mock.method(globalThis,"fetch",async()=>{calls++;return response({});});
 await assert.rejects(request("/test",{signal:AbortSignal.abort(),method:"POST",body:{a:1}}),{code:"ABORTED"});
 for(const timeoutMs of [0,-1,NaN,Infinity,2147483648])await assert.rejects(request("/test",{timeoutMs}),{code:"BAD_REQUEST"});
 assert.equal(calls,0);
});
test("收到响应头后仍对正文执行超时，区分用户取消和网络失败",async context=>{
 storage(context);
 context.mock.method(globalThis,"fetch",async(_url,{signal})=>({ok:true,status:200,json:()=>new Promise((_,reject)=>signal.addEventListener("abort",()=>reject(new DOMException("Aborted","AbortError")),{once:true}))}));
 await assert.rejects(request("/slow-body",{timeoutMs:8}),{code:"TIMEOUT"});
 const controller=new AbortController(),pending=request("/slow-body",{signal:controller.signal});
 controller.abort();await assert.rejects(pending,{code:"ABORTED"});
});
test("忽略取消的旧正文完成后也不会进入业务层或影响新登录",async context=>{
 storage(context);const body=deferred();let unauthorized=0;
 onUnauthorized(()=>unauthorized++);
 context.mock.method(globalThis,"fetch",async()=>({ok:false,status:401,json:()=>body.promise}));
 const controller=new AbortController(),pending=request("/old",{signal:controller.signal});
 controller.abort();setToken("new-session");body.resolve({code:"UNAUTHENTICATED",message:"旧登录已失效"});
 await assert.rejects(pending,{code:"ABORTED"});assert.equal(getToken(),"new-session");assert.equal(unauthorized,0);
});
test("完成请求总是移除取消监听；无效请求内容也不留下监听或发送网络",async context=>{
 storage(context);const controller=new AbortController();let added=0,removed=0,requests=0;
 const add=controller.signal.addEventListener.bind(controller.signal),remove=controller.signal.removeEventListener.bind(controller.signal);
 context.mock.method(controller.signal,"addEventListener",(...args)=>{added++;return add(...args);});
 context.mock.method(controller.signal,"removeEventListener",(...args)=>{removed++;return remove(...args);});
 context.mock.method(globalThis,"fetch",async()=>{requests++;return response(42);});
 for(let i=0;i<12;i++)assert.equal(await request("/item",{signal:controller.signal}),42);
 const circular={};circular.self=circular;
 await assert.rejects(request("/item",{signal:controller.signal,method:"POST",body:circular}),{code:"BAD_REQUEST"});
 assert.equal(added,removed);assert.equal(requests,12);
});
test("失败 HTTP 状态不能凭 OK 信封伪装成功，成功数据缺失明确拒绝",async context=>{
 storage(context);
 context.mock.method(globalThis,"fetch",async()=>response({wrong:true},503));
 await assert.rejects(request("/bad-status"),{code:"HTTP_ERROR",status:503});
 context.mock.method(globalThis,"fetch",async()=>Response.json({code:"OK"}));
 await assert.rejects(request("/bad-data"),{code:"BAD_RESPONSE"});
});
test("本机存储写入不可用时本次登录仍可用，退出和恢复存储不会复活旧令牌",async context=>{
 const s=storage(context);s.fail(true);
 setToken("memory-session");assert.equal(getToken(),"memory-session");
 setToken(null);assert.equal(getToken(),null);
 s.fail(false);setToken("persisted-session");assert.equal(getToken(),"persisted-session");assert.equal(s.map.get("vimix.token"),"persisted-session");
});
test("非 JSON 401 通知当前会话失效，登录错误不清理其他有效会话",async context=>{
 storage(context);let unauthorized=0;onUnauthorized(()=>unauthorized++);
 context.mock.method(globalThis,"fetch",async()=>new Response("proxy",{status:401}));
 await assert.rejects(request("/profile"),{code:"UNAUTHENTICATED"});assert.equal(unauthorized,1);
 context.mock.method(globalThis,"fetch",async()=>response(null,401,"LOGIN_FAILED"));
 await assert.rejects(request("/api/v1/auth/login/password",{method:"POST",body:{identifier:"fixture",password:"fixture"}}),{code:"LOGIN_FAILED"});
 assert.equal(unauthorized,1);assert.equal(getToken(),"fixture-token");
});
