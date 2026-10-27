import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { effectScope, ref } from 'vue';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';
const server = await componentServer(resolve(import.meta.dirname, '..')); after(() => server.close());
const { useTaskResultRecovery } = await server.ssrLoadModule('/src/composables/use-task-result-recovery.ts');
const { workbenchApi } = await server.ssrLoadModule('/src/api/modules.ts');
const TaskCard = (await server.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
const task = { id: 7, taskType: 'GENERATE', generationStage: 'CONTINUOUS', planVersionId: 10, status: 'PARTIAL', canResume: true, canRecoverResult: true,
  progressDone: 1, progressTotal: 3, errorMessage: '视频超过原核实期限', recoveryNote: null, candidates: [], steps: [
    { stepNo: 1, stepType: 'IMAGE', shotNo: 1, status: 'SUCCEEDED' },
    { stepNo: 2, stepType: 'VIDEO', shotNo: 1, status: 'FAILED', errorCode: 'MEDIA_RECONCILIATION_EXPIRED', errorMessage: '五分钟内未能核实，已免扣费' },
    { stepNo: 3, stepType: 'VIDEO', shotNo: 2, status: 'FAILED', errorCode: 'DEPENDENCY_FAILED' },
  ] };
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const result = (status, message = '') => ({ taskId: 7, items: [{ stepNo: 2, status, candidateId: status === 'RECOVERED' ? 88 : null, message, retrievedAt: null, expiresAt: null }] });
function setup(context, recover) {
  const scope = effectScope(); const identity = ref('user1:token1:project8'); const refresh = context.mock.fn(async () => {});
  const api = context.mock.method(workbenchApi, 'recoverTaskResults', recover);
  const state = scope.run(() => useTaskResultRecovery(identity, refresh)); context.after(() => scope.stop());
  return { state, identity, refresh, api, scope };
}
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);

test('核实只调用原任务找回API，忙态防重，已找回后刷新原任务结果', async context => {
  const pending = deferred(); const app = setup(context, () => pending.promise);
  for (const method of ['confirm', 'generationResume', 'generationResumeQuote', 'send']) context.mock.method(workbenchApi, method, () => assert.fail('免费核实不能创建生成或费用授权'));
  const running = app.state.recover(task); await app.state.recover(task);
  assert.deepEqual(app.state.busyIds.value, [7]); assert.equal(app.api.mock.calls.length, 1); assert.deepEqual(app.api.mock.calls[0].arguments, [7]);
  pending.resolve(result('RECOVERED')); await running;
  assert.equal(app.refresh.mock.calls.length, 1); assert.deepEqual(app.state.busyIds.value, []);
  assert.match(app.state.feedback.value[7].text, /已找回 1 个结果.*未发起新生成，未扣费/);
});

for (const [status, pattern, failed] of [['RUNNING', /原请求仍在处理/, false], ['CHECKING', /原请求仍在处理/, false], ['UNKNOWN', /暂时无法核实/, true], ['FAILED', /暂未找回.*上游没有结果/, true], ['UNAVAILABLE', /暂未找回/, true]]) {
  test(`核实${status}明确保留原结果状态和免费说明`, async context => {
    const app = setup(context, async () => result(status, '上游没有结果')); await app.state.recover(task);
    assert.match(app.state.feedback.value[7].text, pattern); assert.match(app.state.feedback.value[7].text, /未扣费/);
    assert.equal(app.state.feedback.value[7].failed, failed); assert.equal(app.refresh.mock.calls.length, 1);
  });
}

for (const status of ['RUNNING', 'UNKNOWN']) test(`核实${status}的下载等待显示上游已完成，且不回显原始详情`, async context => {
  const app=setup(context,async()=>result(status,'上游已完成，但视频文件尚未取回；private https://example.invalid/?token=secret'));
  await app.state.recover(task);
  const feedback=app.state.feedback.value[7].text;
  assert.match(feedback,/上游已完成，文件尚未取回/); assert.match(feedback,/按原请求重试下载/);
  assert.doesNotMatch(feedback,/仍在处理|暂时无法核实|private|token=secret/);
  assert.match(feedback,/未扣费/); assert.equal(app.api.mock.calls.length,1);
});

test('账号或项目变化后迟到核实结果不刷新新会话，不恢复旧反馈', async context => {
  const pending = deferred(); const app = setup(context, () => pending.promise);
  const running = app.state.recover(task); app.identity.value = 'user2:token2:project9';
  pending.resolve(result('RECOVERED')); await running;
  assert.equal(app.refresh.mock.calls.length, 0); assert.deepEqual(app.state.feedback.value, {}); assert.deepEqual(app.state.busyIds.value, []);
});

test('断线显示未完成并允许再次核实原请求，不声称上游失败', async context => {
  const app = setup(context, async () => { throw new Error('连接中断'); }); await app.state.recover(task);
  assert.match(app.state.feedback.value[7].text, /核实暂未完成.*连接中断/); assert.match(app.state.feedback.value[7].text, /可稍后再次核实原请求/);
  assert.equal(app.refresh.mock.calls.length, 0); await app.state.recover(task); assert.equal(app.api.mock.calls.length, 2);
});

test('任务卡核实忙态阻止同时续跑，找回后仅显示结果与简短步骤状态', async context => {
  const recovery = context.mock.fn(); const resume = context.mock.fn(); const view = await mountComponent(context, TaskCard, { task, onRecover: recovery, onResume: resume });
  assert.doesNotMatch(textOf(view.host), /只查询原请求.*不发起新生成、不扣费/);
  await click(button(view, '核实并找回结果')); assert.equal(recovery.mock.calls.length, 1); assert.equal(resume.mock.calls.length, 0);
  view.props.value = { ...view.props.value, recoveryBusy: true }; await settle();
  assert.equal(button(view, '正在核实并取回…').props.disabled, true); assert.equal(button(view, '继续生成').props.disabled, true);
  view.props.value = { ...view.props.value, recoveryBusy: false, task: { ...task, canRecoverResult: false, recoveredResultCount: 1, recoveryNote: '已找回 1 个原视频结果，未新增扣费', steps: task.steps.map(s => s.stepNo === 2 ? { ...s, resultRecovered: true } : s) } }; await settle();
  await click(button(view, '展开步骤'));
  assert.match(textOf(view.host), /已找回/);
  assert.doesNotMatch(textOf(view.host), /未新增扣费|未扣费|原截止原因|原截止记录|五分钟内未能核实|视频超过原核实期限/);
  assert.doesNotMatch(textOf(view.host), /1 个步骤未交付/); assert.equal(button(view, '核实并找回结果'), undefined);
});

test('任务卡隐藏恢复成功反馈，真实未恢复步骤错误和恢复失败仍可见', async context => {
  const view = await mountComponent(context, TaskCard, { task: { ...task, recoveredResultCount: 1,
    recoveryNote: '已找回 1 项结果，原截止记录保持不变，未新增扣费',
    steps: [...task.steps.slice(0, 2).map(step => ({ ...step, resultRecovered: step.stepNo === 2 })),
      { stepNo: 3, stepType: 'VIDEO', shotNo: 2, status: 'FAILED', errorMessage: '当前视频模型不可用' }] },
    recoveryFeedback: { text: '已找回 1 个结果，本次未扣费', failed: false } });
  await click(button(view, '展开步骤'));
  assert.doesNotMatch(textOf(view.host), /原截止记录|未新增扣费|本次未扣费|五分钟内未能核实/);
  assert.match(textOf(view.host), /当前视频模型不可用/);
  view.props.value = { ...view.props.value, recoveryFeedback: { text: '网络连接失败，请重试', failed: true } }; await settle();
  assert.ok(view.nodes().find(node => node.props.role === 'alert' && textOf(node).includes('网络连接失败')));
});
