import assert from "node:assert/strict";
import { after,test } from "node:test";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const {usePayment}=await server.ssrLoadModule("/src/composables/usePayment.ts");
const {billingApi}=await server.ssrLoadModule("/src/api/modules.ts");
const {setToken}=await server.ssrLoadModule("/src/api/http.ts");
const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return{promise,resolve,reject};};
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function until(predicate){const end=Date.now()+1200;while(!predicate()&&Date.now()<end)await delay(3);assert.ok(predicate());}
const order=(no,status="CREATED")=>({id:1,orderNo:no,status,orderType:"CREDIT_PACKAGE",skuName:"本地测试",amountMinor:100,currency:"CNY",creditMicro:"100",isDev:true,expiresAt:"2099-01-01T00:00:00Z",createdAt:"2026-10-28T00:00:00Z",creditedAt:null});
const sandbox={available:true,devSandbox:true,provider:"DEV_SANDBOX",payTypes:[],reason:null};
const epay={...sandbox,devSandbox:false,provider:"EPAY",payTypes:["alipay"]};
function setup(context,callback,options={}){
 const prior=new Map(["localStorage","window"].map(k=>[k,Object.getOwnPropertyDescriptor(globalThis,k)])),data=new Map(),opened=[];
 Object.defineProperty(globalThis,"localStorage",{configurable:true,value:{getItem:k=>data.get(k)??null,setItem:(k,v)=>data.set(k,v),removeItem:k=>data.delete(k)}});
 Object.defineProperty(globalThis,"window",{configurable:true,value:{vimixDesktop:{openExternal:async url=>opened.push(url)}}});
 setToken("payment-fixture");
 context.after(()=>{setToken(null);for(const[k,d]of prior)if(d)Object.defineProperty(globalThis,k,d);else delete globalThis[k];});
 const host=mountComposableHost(context,()=>usePayment(callback,{intervalMs:5,timeoutMs:400,...options}));
 return{host,flow:host.state,opened};
}
test("慢订单查询串行执行，重复支付点击不重复请求，到账回调仅一次",async context=>{
 const first=deferred(),callbacks=[];let devCalls=0,reads=0,concurrent=0,maxConcurrent=0;
 context.mock.method(billingApi,"devPay",async()=>{devCalls++;});
 context.mock.method(billingApi,"order",async no=>{reads++;concurrent++;maxConcurrent=Math.max(maxConcurrent,concurrent);try{return reads===1?await first.promise:order(no,"CREDITED");}finally{concurrent--;}});
 const {flow}=setup(context,value=>callbacks.push(value.orderNo));
 await flow.pay(order("A"),sandbox,null);await flow.pay(order("A"),sandbox,null);await until(()=>reads===1);await delay(25);
 assert.equal(reads,1);assert.equal(devCalls,1);first.resolve(order("A"));await until(()=>callbacks.length===1);
 assert.equal(maxConcurrent,1);assert.equal(flow.waiting.value,false);assert.equal(flow.order.value.status,"CREDITED");await delay(15);assert.equal(callbacks.length,1);
});
test("卸载或关闭期间返回的支付链接不打开浏览器，不启动旧订单轮询",async context=>{
 const gate=deferred();let reads=0;
 context.mock.method(billingApi,"pay",()=>gate.promise);context.mock.method(billingApi,"order",async no=>{reads++;return order(no);});
 const {host,flow,opened}=setup(context,()=>{throw Error("不能执行过期回调");});
 const pending=flow.pay(order("A"),epay,"alipay");host.unmount();gate.resolve({orderNo:"A",payUrl:"https://example.test/pay"});await pending;await delay(15);
 assert.deepEqual(opened,[]);assert.equal(reads,0);assert.equal(flow.waiting.value,false);
});
test("切换订单时取消旧查询，即使旧服务忽略取消也不能覆盖新订单",async context=>{
 const gate=deferred(),callbacks=[];let oldSignal;
 context.mock.method(billingApi,"devPay",async()=>{});
 context.mock.method(billingApi,"order",async(no,signal)=>{if(no==="A"){oldSignal=signal;return gate.promise;}return order(no,"CREDITED");});
 const {flow}=setup(context,value=>callbacks.push(value.orderNo));
 await flow.pay(order("A"),sandbox,null);await until(()=>!!oldSignal);
 await flow.pay(order("B"),sandbox,null);assert.equal(oldSignal.aborted,true);
 gate.resolve(order("A","CREDITED"));await until(()=>callbacks.length===1);
 assert.deepEqual(callbacks,["B"]);assert.equal(flow.order.value.orderNo,"B");
});
test("账号变化后的订单结果不再写回或触发到账行为",async context=>{
 const gate=deferred(),callbacks=[];let reads=0;
 context.mock.method(billingApi,"devPay",async()=>{});
 context.mock.method(billingApi,"order",async()=>{reads++;return gate.promise;});
 const {flow}=setup(context,value=>callbacks.push(value.orderNo));await flow.pay(order("A"),sandbox,null);await until(()=>reads===1);
 setToken("new-account");gate.resolve(order("A","CREDITED"));await delay(20);
 assert.deepEqual(callbacks,[]);assert.equal(flow.order.value.status,"CREATED");assert.equal(flow.waiting.value,false);
});
test("轮询期限结束不能把未到账订单标记为完成，关闭的订单停止查询",async context=>{
 let reads=0,finished=0;
 context.mock.method(billingApi,"devPay",async()=>{});
 context.mock.method(billingApi,"order",async no=>{reads++;return order(no);});
 const {flow}=setup(context,()=>finished++,{timeoutMs:22});
 await flow.pay(order("A"),sandbox,null);await until(()=>!flow.waiting.value);
 assert.equal(finished,0);assert.match(flow.error.value,/尚未确认/);assert.equal(flow.order.value.status,"CREATED");
 const calls=reads;await delay(20);assert.equal(reads,calls);
 await flow.pay(order("B","CLOSED"),sandbox,null);assert.equal(finished,1);assert.equal(flow.waiting.value,false);
});
test("支付目标校验和失败回调不会打开错误链接或产生未处理拒绝",async context=>{
 context.mock.method(billingApi,"pay",async()=>({orderNo:"other",payUrl:"https://example.test/pay"}));
 const {flow,opened}=setup(context,async()=>{throw Error("刷新余额失败");});
 await flow.pay(order("A"),epay,null);assert.deepEqual(opened,[]);assert.match(flow.error.value,/当前订单/);
 context.mock.method(billingApi,"devPay",async()=>{});
 context.mock.method(billingApi,"order",async no=>order(no,"CREDITED"));
 await flow.pay(order("B"),sandbox,null);await until(()=>!!flow.error.value&&!flow.waiting.value);assert.match(flow.error.value,/刷新余额失败/);
});

test("状态查询本身卡住时到期仍取消读取，不保留无限等待或迟到的到账回调",async context=>{
 const gate=deferred();let signal,finished=0;
 context.mock.method(billingApi,"devPay",async()=>{});
 context.mock.method(billingApi,"order",async(_no,current)=>{signal=current;return gate.promise;});
 const {flow}=setup(context,()=>finished++,{timeoutMs:35});
 await flow.pay(order("A"),sandbox,null);await until(()=>!!signal);await until(()=>!flow.waiting.value);
 assert.equal(signal.aborted,true);gate.resolve(order("A","CREDITED"));await delay(12);
 assert.equal(finished,0);assert.equal(flow.order.value.status,"CREATED");assert.match(flow.error.value,/尚未确认/);
});


test("切换账号后不能从残留页面重新打开旧订单支付链接",async context=>{
 const gate=deferred();let signal,finished=0;
 context.mock.method(billingApi,"pay",async no=>({orderNo:no,payUrl:"https://example.test/old-account"}));
 context.mock.method(billingApi,"order",async(_no,current)=>{signal=current;return gate.promise;});
 const {flow,opened}=setup(context,()=>finished++);
 await flow.pay(order("A"),epay,null);await until(()=>!!signal);
 assert.equal(opened.length,1);setToken("another-account");flow.reopen();
 assert.equal(opened.length,1);assert.equal(signal.aborted,true);assert.equal(flow.payUrl.value,null);assert.equal(flow.waiting.value,false);
 gate.resolve(order("A","CREDITED"));await delay(12);assert.equal(finished,0);
});
