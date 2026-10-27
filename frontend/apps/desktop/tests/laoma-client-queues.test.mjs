import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";
import { eA, Gp, SC, po } from "./fixtures/laoma-client-queues.mjs";

const server=await componentServer(resolve(import.meta.dirname,"..")); after(()=>server.close());
const ported=await server.ssrLoadModule("/src/creation/laoma-queue.ts");
const tick=async()=>{ for(let index=0;index<8;index++) await Promise.resolve(); };
const gate=()=>{ let resolve,reject; return { promise:new Promise((yes,no)=>{resolve=yes;reject=no;}),resolve,reject }; };

async function queueTrace(runQueue,scenario) {
  const trace=[], gates=Array.from({length:7},gate); let stopped=false, caught="";
  const pending=runQueue([0,1,2,3,4,5,6],{concurrency:3,maximum:50,isStopped:()=>stopped,run:async item=>{
    trace.push(`start:${item}`); await gates[item].promise; trace.push(`done:${item}`);
  }}).catch(error=>{caught=error.message;trace.push(`failed:${caught}`);});
  await tick(); assert.deepEqual(trace,["start:0","start:1","start:2"]);
  if(scenario==="stop") stopped=true;
  if(scenario==="failure") gates[1].reject(Error("worker-one")); else gates[1].resolve();
  await tick(); const before=trace.slice();
  // Even on failure it must wait for other already started workers.
  assert.equal(caught,"");
  gates.forEach(value=>value.resolve()); await pending;
  return {before,trace,caught};
}
for(const scenario of ["normal","stop","failure"]) test(`Gp 原函数差分：${scenario}领取顺序与等待在途`,async()=>{
  assert.deepEqual(await queueTrace(ported.runClientQueue,scenario),await queueTrace(Gp,scenario));
});

test("Gp 原函数差分：首错误停止领取，最终按worker创建顺序返回拒绝，不抢先返回",async()=>{
  async function inspect(queue){
    const first=gate(),second=gate(),seen=[];
    const pending=queue([0,1,2],{concurrency:2,isStopped:()=>false,run:item=>{seen.push(item);return item===0?first.promise:second.promise;}}).catch(error=>error.message);
    await tick(); second.reject(Error("chronologically-first")); await tick(); first.reject(Error("worker-zero"));
    return {error:await pending,seen};
  }
  assert.deepEqual(await inspect(ported.runClientQueue),await inspect(Gp));
  assert.deepEqual(await inspect(Gp),{error:"worker-zero",seen:[0,1]});
});

test("eA 原函数差分：返回同一个Promise，失败清理，旧finally不删新操作",async()=>{
  for(const dedup of [eA,ported.deduplicateClientOperation]) {
    const operations=new Map(), deferred=gate(); let calls=0;
    const one=dedup(operations,"character:main",()=>{calls++;return deferred.promise;});
    assert.equal(dedup(operations,"character:main",()=>{throw Error("duplicate");}),one);
    await tick(); assert.equal(calls,1);
    const replacement=Promise.resolve("replacement"); operations.set("character:main",replacement);
    deferred.reject(Error("failed")); await assert.rejects(one,/failed/); await tick();
    assert.equal(operations.get("character:main"),replacement);
  }
});

async function identityTrace(generateIdentity) {
  const operations=new Map(), trace=[], main=gate(), unrelated=gate();
  let items=[{id:"main",name:"林夏"},{id:"look1",name:"雨衣",identityId:"main"},{id:"look2",name:"西装",identityId:"main"},{id:"other",name:"慢角色"}];
  const options={operations,getItems:()=>items,onWaiting:(id,name)=>trace.push(`wait:${id}:${name}`),generate:async(item,parent)=>{
    trace.push(`start:${item.id}:${parent?.imageUrl??""}`);
    const value=item.id==="main"?await main.promise:item.id==="other"?await unrelated.promise:`/${item.id}.png`;
    items=items.map(valueItem=>valueItem.id===item.id?{...valueItem,imageUrl:value}:valueItem); return value;
  }};
  const pending=[generateIdentity("look1",options),generateIdentity("look2",options),generateIdentity("other",options)];
  assert.equal(generateIdentity("look1",options),pending[0]); await tick();
  assert.equal(trace.filter(value=>value.startsWith("start:main")).length,1);
  main.resolve("/identity.png"); await tick(); const beforeOther=trace.slice();
  assert.ok(beforeOther.includes("start:look1:/identity.png")); assert.ok(beforeOther.includes("start:look2:/identity.png"));
  unrelated.resolve("/other.png"); const result=await Promise.all(pending); await tick();
  return {trace,beforeOther,result,remaining:operations.size};
}
test("po 原函数差分：共同主身份只生成一次，造型不等无关慢角色整波完成",async()=>{
  assert.deepEqual(await identityTrace(ported.generateClientIdentity),await identityTrace(po));
});

test("po 原函数差分：等待期间改关联/删角色拒绝旧父图，不覆盖新选择",async()=>{
  for(const generate of [po,ported.generateClientIdentity]) {
    const main=gate(), calls=[]; let items=[{id:"main",name:"林夏"},{id:"look",name:"雨衣",identityId:"main"}];
    const pending=generate("look",{operations:new Map(),getItems:()=>items,generate:item=>{calls.push(item.id);return main.promise;}});
    await tick(); items=[items[0],{...items[1],identityId:"other"}]; main.resolve("/original.png");
    await assert.rejects(pending,/造型关联已修改/); assert.deepEqual(calls,["main"]);
  }
});

const response=(code,status=429,retryAfter=null,extra={})=>({status,headers:{get:()=>retryAfter},async json(){return {code,...extra};}});
for(const retryAfter of [null,"0","0.1","61","1.3"]) test(`SC 原函数差分：Retry-After=${retryAfter}上限、下限与500ms切片`,async()=>{
  async function inspect(sendCapacity){
    const sleeps=[],messages=[],sent=[]; const body="frozen-body",key="frozen-key";
    const result=await sendCapacity({isStopped:()=>false,sleep:async value=>sleeps.push(value),onWaiting:value=>messages.push(value),send:async()=>{
      sent.push({body,key});return sent.length===1?response("video_user_capacity",429,retryAfter):response("ok",200);
    }});
    return {sleeps,messages,sent,payload:result.payload};
  }
  assert.deepEqual(await inspect(ported.sendClientVideoRequest),await inspect(SC));
});
test("SC 原函数差分：普通429不重发，停止在等待切片内生效",async()=>{
  for(const sendCapacity of [SC,ported.sendClientVideoRequest]) {
    let sent=0,stopped=false; const sleeps=[];
    const failed=await sendCapacity({isStopped:()=>false,send:async()=>{sent++;return response("some_other_429");}});
    assert.equal(sent,1);assert.equal(failed.payload.code,"some_other_429");
    const ended=await sendCapacity({isStopped:()=>stopped,send:async()=>{sent++;return response("video_global_capacity");},sleep:async value=>{sleeps.push(value);stopped=true;}});
    assert.equal(ended,null);assert.deepEqual(sleeps,[500]);assert.equal(sent,2);
  }
});
test("ov容量分支：只重试无taskId的concurrency_limit，144次两秒等待沿同请求发送",async()=>{
  let sends=0; const waits=[];
  await assert.rejects(ported.sendClientImageRequest({stillCurrent:()=>true,send:async()=>{sends++;return response("concurrency_limit");},sleep:async value=>waits.push(value)}),/图片仍在排队/);
  assert.equal(sends,145);assert.equal(waits.length,144);assert.ok(waits.every(value=>value===2000));
  for(const [code,extra] of [["concurrency_limit",{taskId:"original"}],["unrelated",{}]]) {
    sends=0;const result=await ported.sendClientImageRequest({stillCurrent:()=>true,send:async()=>{sends++;return response(code,429,null,extra);},sleep:async()=>assert.fail("must not retry")});
    assert.equal(sends,1);assert.equal(result.payload.code,code);
  }
});
test("视频实际并发规则：普通批量最多50，末帧承接或发送间隔强制顺序",()=>{
  const concurrency=ported.clientVideoConcurrency;
  assert.equal(concurrency({concurrency:100,carryTail:false,referenceMode:"all"}),50);
  assert.equal(concurrency({concurrency:50,carryTail:true,referenceMode:"all"}),1);
  assert.equal(concurrency({concurrency:50,carryTail:true,referenceMode:"text"}),50);
  assert.equal(concurrency({concurrency:50,carryTail:false,referenceMode:"all",intervalMs:1}),1);
});
