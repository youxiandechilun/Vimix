import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const vite = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent", resolve: { alias: { "@": resolve(root, "src") } },
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => vite.close());
const { parseWorkbenchEvent } = await vite.ssrLoadModule("/src/composables/workbench-stream.ts");
const { shareChatProcess } = await vite.ssrLoadModule("/src/composables/chat-process-state.ts");
const { useWorkbenchStream } = await vite.ssrLoadModule("/src/composables/use-workbench-stream.ts");
const { workbenchApi } = await vite.ssrLoadModule("/src/api/modules.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); await nextTick(); };
const shot = (shotNo, state = "SAVED", changes = {}) => ({ shotNo, durationSec: 6, visual: "雨中的咖啡店", action: "拆信", copy: "好久不见", subtitle: "三年后", audioNote: "雨声", state, ...changes });
const process = (changes = {}) => ({ activities: [{ id: "plan", label: "编写分镜", status: "RUNNING", elapsedMs: 2000 }],
  draft: { title: "旧信", targetDurationSec: 30, savedShots: 1, durationSec: 6, complete: false, shots: [shot(1), shot(2,"WRITING")] }, ...changes });
const draft = (changes = {}) => ({ projectId: 1, taskId: 7, messageId: 20, revision: 1, content: "正文", progressText: "正在编写分镜", ...changes });
const message = (changes = {}) => ({ id: 20, role: "AGENT", kind: "TEXT", content: "", status: "RUNNING", createdAt: "2026-10-29T00:00:00Z", plan: null, task: null, chatTask: { id: 7, status: "RUNNING" }, ...changes });
function connection() {
  let wire;
  const response = new Response(new ReadableStream({ start(controller) { wire = controller; } }), { headers: { "Content-Type": "text/event-stream" } });
  return { response, async emit(type, value) { wire.enqueue(new TextEncoder().encode(`event: ${type}\ndata: ${JSON.stringify(value)}\n\n`)); await settle(); }, close() { wire.close(); } };
}
function scopeFor(context, callback) { const scope = effectScope(); context.after(() => scope.stop()); return { scope, state: scope.run(callback) }; }

test("流兼容老版本缺失或null的process，并严格验证公开过程的数组、数字、文本和枚举边界", () => {
  const parse = value => parseWorkbenchEvent("chat.snapshot", JSON.stringify(draft({ process: value })));
  assert.equal(parseWorkbenchEvent("chat.snapshot", JSON.stringify(draft())).process, undefined);
  assert.equal(parse(null).process, null); assert.deepEqual(parse(process()).process, process());
  const boundary = process({ activities: Array.from({ length: 64 },(_,i)=>({ id: `phase${i}`, label: "阶".repeat(160), status: "DONE", elapsedMs: 86_400_000 })),
    draft: { title: "题".repeat(100), targetDurationSec: 7200, savedShots: 120, durationSec: 7200, complete: true,
      shots: Array.from({ length: 120 },(_,i)=>shot(i+1,"SAVED",{ durationSec: 60, visual: "画".repeat(1000), action: "动".repeat(1000), copy: "词".repeat(1000), subtitle: "字".repeat(500), audioNote: "声".repeat(500) })) } });
  assert.equal(parse(boundary).process.draft.shots.length, 120);
  const changeDraft = change => process({ draft: { ...process().draft, ...change } });
  const invalid = [[], {}, process({ activities: [...boundary.activities, { id: "extra", label: "额外", status: "DONE", elapsedMs: 0 }] }),
    process({ activities: [{ id: "a", label: "阶", status: "RAW_TOOL", elapsedMs: 0 }] }),
    process({ activities: [{ id: "a", label: "阶".repeat(161), status: "DONE", elapsedMs: 0 }] }),
    process({ activities: [{ id: "a".repeat(101), label: "阶", status: "DONE", elapsedMs: 0 }] }),
    process({ activities: [{ id: "a", label: "阶", status: "DONE", elapsedMs: 86_400_001 }] }),
    process({ activities: [{ id: "a", label: "阶", status: "DONE", elapsedMs: -1 }] }),
    process({ activities: [process().activities[0],process().activities[0]] }),
    changeDraft({ shots: [...boundary.draft.shots, shot(121)] }), changeDraft({ shots: [shot(121)] }),
    changeDraft({ shots: [shot(1),shot(1)] }), changeDraft({ shots: [shot(1,"HIDDEN_REASONING")] }),
    changeDraft({ title: "长".repeat(101) }), changeDraft({ savedShots: 121 }), changeDraft({ savedShots: 1.2 }),
    changeDraft({ durationSec: 7201 }), changeDraft({ durationSec: -1 }), changeDraft({ targetDurationSec: 7201 }), changeDraft({ targetDurationSec: 0.5 }),
    changeDraft({ shots: [shot(1,"WRITING",{ durationSec: 0 })] }), changeDraft({ shots: [shot(1,"SAVED",{ durationSec: 61 })] }),
    ...["visual","action","copy"].map(key=>changeDraft({ shots: [shot(1,"SAVED",{ [key]: "文".repeat(1001) })] })),
    ...["subtitle","audioNote"].map(key=>changeDraft({ shots: [shot(1,"SAVED",{ [key]: "文".repeat(501) })] }))];
  for (const value of invalid) assert.throws(()=>parse(value), { code: "BAD_RESPONSE" });
  assert.throws(()=>parseWorkbenchEvent("chat.sync",JSON.stringify({ projectId:1, drafts:[draft({ process:{ activities:[], draft:undefined } })] })),{ code:"BAD_RESPONSE" });
});

test("相同过程结构复用对象，活动时间或某镜头变化只替换变化部分", () => {
  const before = process();
  assert.equal(shareChatProcess(before, JSON.parse(JSON.stringify(before))), before);
  assert.equal(shareChatProcess(before, undefined), before); assert.equal(shareChatProcess(before, null), before);
  const time = process({ activities: [{ ...before.activities[0], elapsedMs: 3000 }] });
  const timed = shareChatProcess(before,time); assert.equal(timed.draft,before.draft);
  const edited = shareChatProcess(before,process({ draft: { ...before.draft, shots:[shot(1),shot(2,"WRITING",{ visual:"新增画面" })] } }));
  assert.equal(edited.activities,before.activities); assert.equal(edited.draft.shots[0],before.draft.shots[0]);
  assert.notEqual(edited.draft.shots[1],before.draft.shots[1]);
});

test("正文delta、缺失process活动帧及重连sync都保留过程，乱序不覆盖，正式GET校正最终方案", async context => {
  const wire=connection(); context.mock.method(workbenchApi,"stream",async()=>wire.response);
  context.mock.method(workbenchApi,"send",async()=>assert.fail("读取进度不能提交新任务"));
  const snapshots=ref([message()]);
  const { state }=scopeFor(context,()=>useWorkbenchStream(ref(1),ref(10),snapshots,async()=>{},async()=>{}));
  await wire.emit("chat.snapshot",draft({ revision:8,process:process() }));
  const original=state.messages.value[0].process;
  await wire.emit("chat.snapshot",draft({ revision:9,content:"继续正文",process:JSON.parse(JSON.stringify(process())) }));
  assert.equal(state.messages.value[0].process,original);
  await wire.emit("chat.snapshot",draft({ revision:10,content:"继续到下一段" }));
  await wire.emit("chat.snapshot",draft({ revision:9,process:process({ draft:null }) }));
  assert.equal(state.messages.value[0].process,original);
  await wire.emit("chat.sync",{ projectId:1,drafts:[draft({ revision:0,process:null })] });
  await wire.emit("chat.sync",{ projectId:1,drafts:[] });
  assert.equal(state.messages.value[0].process,original);
  const official=process({ draft:{ ...process().draft,savedShots:2,durationSec:12,complete:true,shots:[shot(1),shot(2)] } });
  snapshots.value=[message({ status:"DONE",content:"正式回复",process:official })]; await settle();
  assert.deepEqual(state.messages.value[0].process,official); assert.equal(state.messages.value[0].content,"正式回复");
  assert.equal(workbenchApi.send.mock.calls.length,0);
});

test("终态GET先于排队绘制时仍保留最后过程，停止不会清空，切项目或账号才清理", async context => {
  const frames=new Map(); let frameId=0;
  const previous=new Map();
  for (const [key,value] of Object.entries({ requestAnimationFrame:callback=>{ const id=++frameId;frames.set(id,callback);return id; },
    cancelAnimationFrame:id=>frames.delete(id) })) {
    previous.set(key,Object.getOwnPropertyDescriptor(globalThis,key));
    Object.defineProperty(globalThis,key,{ configurable:true,writable:true,value });
  }
  context.after(()=>{for(const [key,descriptor] of previous) { if(descriptor)Object.defineProperty(globalThis,key,descriptor);else delete globalThis[key]; }});
  const wire=connection(); context.mock.method(workbenchApi,"stream",async()=>wire.response);
  const project=ref(1), owner=ref(10), snapshots=ref([message()]);
  const { state }=scopeFor(context,()=>useWorkbenchStream(project,owner,snapshots,async()=>{},async()=>{}));
  await wire.emit("chat.snapshot",draft({ process:process() }));
  assert.equal(frames.size,1); assert.equal(state.messages.value[0].process,undefined);
  snapshots.value=[message({ status:"FAILED",content:"任务已停止" })]; await settle();
  assert.equal(frames.size,0); assert.equal(state.messages.value[0].process.draft.savedShots,1);
  assert.equal(state.messages.value[0].content,"任务已停止");
  owner.value=11; snapshots.value=[message({ status:"DONE",chatTask:null,content:"另一个账号" })]; await settle();
  assert.equal(state.messages.value[0].process,undefined);
  project.value=2; snapshots.value=[]; await settle(); assert.deepEqual(state.messages.value,[]);
});

test("运行中的GET已保存结果立即校正旧WRITING预览，迟到帧不降级已保存镜头", async context => {
  const wire=connection(); context.mock.method(workbenchApi,"stream",async()=>wire.response);
  const snapshots=ref([message()]);
  const { state }=scopeFor(context,()=>useWorkbenchStream(ref(1),ref(10),snapshots,async()=>{},async()=>{}));
  await wire.emit("chat.snapshot",draft({ process:process() }));
  const official=process({ draft:{ ...process().draft,savedShots:2,durationSec:12,shots:[shot(1),shot(2)] } });
  snapshots.value=[message({ process:official })]; await settle();
  assert.equal(state.messages.value[0].process.draft.savedShots,2);
  assert.equal(state.messages.value[0].process.draft.shots[1].state,"SAVED");
  await wire.emit("chat.snapshot",draft({ revision:2,process:process() }));
  assert.equal(state.messages.value[0].process.draft.savedShots,2);
  assert.equal(state.messages.value[0].process.draft.shots[1].state,"SAVED");
  // A terminal authoritative correction wins even if it contains fewer shots than the provisional preview.
  snapshots.value=[message({ status:"FAILED",process:process({ draft:{ ...process().draft,shots:[shot(1)] } }) })]; await settle();
  assert.equal(state.messages.value[0].process.draft.savedShots,1);
});

test("真实断线重连只GET并订阅原任务，服务端暂略process的sync不清已展示方案", async context => {
  const timers=new Map(); let timerId=0; const realSet=globalThis.setTimeout, realClear=globalThis.clearTimeout;
  context.mock.method(globalThis,"setTimeout",(callback,delay,...args)=>{
    if ([1000,15000,45000].includes(delay)) { const id=++timerId;timers.set(id,{callback,delay});return id; }
    return realSet(callback,delay,...args);
  });
  context.mock.method(globalThis,"clearTimeout",id=>{if(!timers.delete(id))realClear(id);});
  const first=connection(),second=connection(); let connects=0, reads=0;
  context.mock.method(workbenchApi,"stream",async()=>++connects===1?first.response:second.response);
  context.mock.method(workbenchApi,"send",async()=>assert.fail("重连不能再次提交任务"));
  const { state }=scopeFor(context,()=>useWorkbenchStream(ref(1),ref(10),ref([message()]),async()=>{reads++;},async()=>{}));
  await first.emit("chat.snapshot",draft({ revision:99,process:process() })); first.close(); await settle();
  const timer=[...timers].find(([,item])=>item.delay===1000); assert.ok(timer);
  timers.delete(timer[0]); timer[1].callback(); await settle();
  await second.emit("chat.sync",{projectId:1,drafts:[draft({revision:0,process:null})]});
  assert.equal(connects,2); assert.equal(reads,1);
  assert.equal(state.messages.value[0].process.draft.savedShots,1);
  assert.equal(workbenchApi.send.mock.calls.length,0);
});
