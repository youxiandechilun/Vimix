import assert from "node:assert/strict";
import { test } from "node:test";
import type { FoundationEvent } from "@local/agent-foundation";
import { ChatStreamState } from "../chat-stream-state.js";
import { CHAT_PROCESS_JSON_LIMIT, CHAT_PROCESS_LABELS, ChatPublicProcessState } from "../chat-public-process.js";
import { PLAN_ARGUMENT_CHAR_LIMIT, PlanArgumentScanner } from "../plan-argument-preview.js";

function event(type: string, data: Record<string, unknown>): FoundationEvent {
  return { type, data, seq: null, schemaVersion: 1, id: "event-public", runId: "run-public", sessionId: "session-public",
    timestamp: "2026-10-29T00:00:00Z" };
}
function shot(text = "主角把杯子放在桌上。") {
  return { durationSec: 6, prompt: text, copy: "原句", subtitle: "可见字幕", audioNote: "杯子轻触桌面", execution: {
    firstFramePrompt: "桌前静态构图，杯子在手中。", speech: [{ speaker: "甲", text: "原句" }],
    startState: "private-start-state", endState: "private-end-state", acceptance: ["private-check"],
  } };
}
function delta(text: string, call = "call-one", message = "message-one"): FoundationEvent {
  return event("tool.arguments.delta", { messageId: message, toolCallId: call, text });
}
function args(shots: unknown[] = [shot()], startShot = 1) {
  return { startShot, finalBatch: false, title: "可编辑方案", targetDurationSec: 24, shots };
}

test("SDK实际delta无name：严格方案形状仅发布完整闭合镜头，rawJSON和未闭合字符串从不公开", () => {
  const state = new ChatStreamState([], { planTools: ["vimix_plan_save_batch"] });
  const first = JSON.stringify(shot("动作含花括号{不是对象}，引号\"及换行\n均是业务文字。"));
  const prefix = '{"startShot":1,"finalBatch":false,"title":"公开标题","targetDurationSec":24,"shots":[';
  for (const char of prefix) state.apply(delta(char));
  assert.equal(state.snapshot(1).process?.draft, null);
  assert.ok(state.snapshot(1).process?.activities.some(item => item.label === "正在编写分镜（未保存）"));
  for (const char of first.slice(0, -1)) state.apply(delta(char));
  assert.equal(state.snapshot(2).process?.draft, null);
  state.apply(delta("}"));
  const draft = state.snapshot(3).process?.draft; assert.ok(draft);
  assert.equal(draft.shots.length, 1);
  assert.equal(draft.shots[0]?.action, "动作含花括号{不是对象}，引号\"及换行\n均是业务文字。");
  assert.equal(draft.shots[0]?.visual, "桌前静态构图，杯子在手中。");
  assert.equal(draft.shots[0]?.state, "WRITING");
  assert.equal(draft.savedShots, 0); assert.equal(draft.complete, false);
  const visible = JSON.stringify(state.snapshot(4));
  for (const hidden of ["private-start-state", "private-end-state", "private-check", "execution", "toolCallId", "startShot"])
    assert.equal(visible.includes(hidden), false, hidden);
});

test("未知形状、缺tool权限、非方案参数、半个镜头和越界时长均不投影", () => {
  for (const source of [JSON.stringify({ shots: [shot()] }), JSON.stringify(args([{}])), JSON.stringify({ ...args(), finalBatch: "bad" }),
    JSON.stringify(args([{ ...shot(), durationSec: 61 }])), JSON.stringify(args()).slice(0, -3)]) {
    const process = new ChatPublicProcessState([], ["vimix_plan_save_batch"]);
    process.apply(delta(source)); assert.equal(process.snapshot().draft, null);
  }
  const unauthorized = new ChatPublicProcessState([], []);
  unauthorized.apply(delta(JSON.stringify(args()))); assert.equal(unauthorized.snapshot().draft, null);
  const unknown = new ChatPublicProcessState([], ["vimix_plan_save_batch"]);
  unknown.apply(delta('{"path":"private-internal-path","secret":"private-secret"}'));
  assert.equal(JSON.stringify(unknown.snapshot()).includes("private"), false);
});

test("finalBatch/title/script后置与任意分块不阻塞首个闭合镜头，后续批只用startShot定位", () => {
  const prefix = '{"startShot":17,"shots":[' + JSON.stringify(shot());
  const tail = '],"title":"后置标题","targetDurationSec":120,"finalBatch":false}';
  for (const width of [1, 2, 7, 31]) {
    const process = new ChatPublicProcessState([], ["vimix_plan_save_batch"]);
    for (let i = 0; i < prefix.length; i += width) process.apply(delta(prefix.slice(i, i + width)));
    assert.equal(process.snapshot().draft?.shots[0]?.shotNo, 17);
    assert.equal(process.snapshot().draft?.title, null);
    assert.equal(process.snapshot().draft?.complete, false);
    for (let i = 0; i < tail.length; i += width) process.apply(delta(tail.slice(i, i + width)));
    assert.equal(process.snapshot().draft?.title, "后置标题");
    assert.equal(process.snapshot().draft?.targetDurationSec, 120);
  }
  const full = new ChatPublicProcessState([], ["vimix_plan_save"]);
  full.apply(delta('{"shots":[' + JSON.stringify(shot())));
  assert.equal(full.snapshot().draft?.shots[0]?.shotNo, 1);
  full.apply(delta('],"title":"整案后置标题","script":"private-script"}'));
  assert.equal(full.snapshot().draft?.title, "整案后置标题");
  assert.equal(JSON.stringify(full.snapshot()).includes("private-script"), false);
});

test("完整方案旧工具、后置元数据与后续批次均可投影，参数只提取业务白名单", () => {
  const scanner = new PlanArgumentScanner();
  scanner.append(JSON.stringify({ shots: [shot()], title: "旧工具方案", script: "private-script" }));
  const old = scanner.preview([], "vimix_plan_save"); assert.ok(old);
  assert.equal(old.shots[0]?.shotNo, 1); assert.equal(JSON.stringify(old).includes("private-script"), false);
  const process = new ChatPublicProcessState([], ["vimix_plan_save_batch"]);
  process.apply(delta(JSON.stringify(args())));
  process.apply(event("assistant.message.committed", { messageId: "message-one", message: { role: "assistant", content: [
    { type: "toolCall", id: "call-one", name: "vimix_plan_save_batch", arguments: args() },
  ] } }));
  process.apply(event("tool.settled", { toolCallId: "call-one", name: "vimix_plan_save_batch", isError: false }));
  process.apply(delta(JSON.stringify({ startShot: 5, finalBatch: false, shots: [{ ...shot(), copy: undefined }] }), "call-two", "message-two"));
  const draft = process.snapshot().draft; assert.ok(draft);
  assert.equal(draft.title, "可编辑方案"); assert.equal(draft.targetDurationSec, 24);
  assert.deepEqual(draft.shots.map(item => item.shotNo), [1, 5]);
  assert.equal(draft.shots[1]?.copy, "原句");
});

test("失败/丢弃保留公开WRITING镜头，成功参数或finalBatch不冒充保存，只有可信回执带保存数字", () => {
  const state = new ChatStreamState([], { planTools: ["vimix_plan_save_batch"] });
  state.apply(delta(JSON.stringify({ ...args(), finalBatch: true })));
  state.apply(event("assistant.reasoning.delta", { messageId: "message-one", text: "private-reasoning" }));
  state.apply(event("tool.started", { toolCallId: "call-one", name: "vimix_plan_save_batch" }));
  state.apply(event("tool.settled", { toolCallId: "call-one", name: "vimix_plan_save_batch", isError: true,
    result: { content: [{ type: "text", text: "private-error-file-and-key" }] } }));
  state.apply(event("assistant.message.discarded", { messageId: "message-one" }));
  const failed = state.snapshot(1).process; assert.ok(failed?.draft);
  assert.equal(failed.draft.shots[0]?.state, "WRITING"); assert.equal(failed.draft.complete, false);
  assert.ok(failed.activities.some(item => item.status === "FAILED"));
  assert.equal(JSON.stringify(failed).includes("private"), false);
  state.apply(event("tool.settled", { name: "vimix_plan_save_batch", isError: false, result: { content: [{ type: "text", text: JSON.stringify({
    draftSaved: true, savedShots: 4, durationSec: 24, targetDurationSec: 24, nextStartShot: 5, complete: true,
  }) }] } }));
  assert.equal(state.snapshot(2).process?.draft?.savedShots, 4);
  assert.equal(state.snapshot(2).process?.draft?.complete, true);
  assert.equal(state.snapshot(2).process?.draft?.shots[0]?.state, "WRITING", "SAVED镜头由后端DB投影校正");
});

test("公开正文保持原流，思考只固定阶段；终态或异常stop不留下RUNNING，时间仅相对起点", () => {
  let now = 1000;
  const state = new ChatStreamState([], { planTools: ["vimix_plan_save_batch"], now: () => now });
  state.apply(event("assistant.message.started", { messageId: "m" })); now += 321;
  state.apply(event("assistant.reasoning.delta", { messageId: "m", text: "private-hidden-thought" }));
  state.apply(event("assistant.message.delta", { messageId: "m", text: "用户应看到的完整公开回复" }));
  state.apply(event("run.status", { status: "completed" }));
  assert.equal(state.snapshot(1).messages[0]?.text, "用户应看到的完整公开回复");
  assert.ok(state.snapshot(1).process?.activities.every(item => item.status !== "RUNNING"));
  assert.equal(JSON.stringify(state.snapshot(1)).includes("private-hidden-thought"), false);
  assert.ok(state.snapshot(1).process?.activities.some(item => item.elapsedMs === 321));
  state.clear(); state.apply(event("assistant.message.started", { messageId: "next" })); state.finish();
  assert.ok(state.snapshot(2).process?.activities.every(item => item.status !== "RUNNING"));
});

test("业务字段凭据/URL/路径脱敏，120镜与64活动及JSON预算有界，调用buffer溢出不改变业务流", () => {
  const process = new ChatPublicProcessState(["private-api-secret"], ["vimix_plan_save_batch"]);
  const text = "private-api-secret Bearer private-bearer https://private.example/a C:\\private\\file /tmp/private/file " + "\n\t\"".repeat(300);
  for (let batch = 0; batch < 10; batch++) {
    const call = `call-${batch}`, message = `message-${batch}`;
    process.apply(delta(JSON.stringify(args(Array.from({ length: 12 }, () => ({ ...shot(text), subtitle: text, audioNote: text,
      execution: { firstFramePrompt: text, speech: [{ text }] } })), batch * 12 + 1)), call, message));
    process.apply(event("tool.settled", { toolCallId: call, name: "vimix_plan_save_batch", isError: false }));
  }
  for (let i = 0; i < 100; i++) {
    process.apply(event("assistant.message.started", { messageId: `m-${i}` }));
    process.apply(event("assistant.message.delta", { messageId: `m-${i}`, text: "公开回复" }));
  }
  const value = process.snapshot(), serialized = JSON.stringify(value);
  assert.equal(value.draft?.shots.length, 120); assert.equal(value.activities.length, 64);
  assert.ok(value.activities.every(item => CHAT_PROCESS_LABELS.includes(item.label) && item.id.length <= 100 && item.elapsedMs <= 86_400_000));
  assert.ok(serialized.length <= CHAT_PROCESS_JSON_LIMIT, String(serialized.length));
  for (const secret of ["private-api-secret", "private-bearer", "private.example", "private\\file", "/tmp/private/file"])
    assert.equal(serialized.includes(secret), false, secret);
  const scanner = new PlanArgumentScanner();
  assert.doesNotThrow(() => scanner.append("x".repeat(PLAN_ARGUMENT_CHAR_LIMIT + 1)));
  assert.equal(scanner.preview([]), null);
  process.clear(); assert.deepEqual(process.snapshot(), { activities: [], draft: null });
});

test("assistant.started与route相邻同连接阶段合并，后续模型步骤仍各自记录", () => {
  const process = new ChatPublicProcessState([], []);
  process.apply(event("assistant.message.started", { messageId: "m-one" }));
  process.apply(event("model.route.selected", {}));
  assert.equal(process.snapshot().activities.length, 1);
  process.apply(event("assistant.message.delta", { messageId: "m-one", text: "公开内容" }));
  process.apply(event("assistant.message.started", { messageId: "m-two" }));
  process.apply(event("model.route.selected", {}));
  assert.equal(process.snapshot().activities.filter(item => item.label === "正在连接模型").length, 2);
});
