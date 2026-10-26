import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..')); after(() => server.close());
const { default: Editor } = await server.ssrLoadModule('/src/components/workbench/ShotExecutionEditor.vue');
const { default: Reviews } = await server.ssrLoadModule('/src/components/workbench/VideoQualityReviews.vue');
const { default: Confirm } = await server.ssrLoadModule('/src/components/workbench/ConfirmGenerateDialog.vue');
const { default: TaskCard } = await server.ssrLoadModule('/src/components/workbench/TaskCard.vue');
const { workbenchApi, modelApi } = await server.ssrLoadModule('/src/api/modules.ts');
const execution = () => ({ transition: 'REBUILD', scene: '客厅', camera: '平视中景', firstFramePrompt: '人物甲站在桌前',
  startState: '面向镜头', endState: '完成转身', motionRequired: true,
  speech: [{ speaker: '人物甲', voice: 'ash', text: '你好。', startMs: 100, endMs: 2000, source: 'SYNTHESIZED', kind: 'NARRATION', speed: 1 }], effects: [], acceptance: ['转身动作完整'] });
const button = (view, text) => view.nodes().find(n => n.tag === 'button' && textOf(n).trim() === text);

test('配音时长暂停后将后续步骤显示为未提交，配音运行中不冒充视频生成中', async context => {
  const task={id:60,taskType:'GENERATE',generationStage:'SMART',status:'PARTIAL',progressDone:3,progressTotal:3,candidates:[],qualityReviews:[],steps:[
    {stepNo:1,stepType:'SPEECH',shotNo:1,status:'SUCCEEDED'},
    {stepNo:2,stepType:'IMAGE',shotNo:1,status:'FAILED',errorCode:'AUDIO_TIMING_BLOCKED'},
    {stepNo:3,stepType:'VIDEO',shotNo:1,status:'FAILED',errorCode:'AUDIO_TIMING_BLOCKED'}]};
  const view=await mountComponent(context,TaskCard,{task});
  assert.match(textOf(view.host),/2 个步骤未提交/); assert.doesNotMatch(textOf(view.host),/2 个步骤未交付/);
  await click(button(view,'展开步骤'));
  const skipped=view.nodes().filter(n=>n.tag==='span' && textOf(n)==='未提交');
  assert.equal(skipped.length,2); assert.equal(skipped.every(n=>JSON.stringify(n.props.class).includes('gray')),true);
  view.props.value={...view.props.value,task:{...task,status:'RUNNING',steps:[{...task.steps[0],status:'RUNNING'},...task.steps.slice(1).map(step=>({...step,status:'QUEUED',errorCode:null}))]}};
  await settle(); assert.match(textOf(view.host),/配音处理中/);
});

test('镜头执行编辑保留原对象，声音原文与口播一起修改，镜内秒数转换为毫秒', async context => {
  const original = execution(), changes = [], copies = [];
  const view = await mountComponent(context, Editor, { modelValue: original, durationMs: 3000, copy: '你好。',
    'onUpdate:modelValue': value => changes.push(value), 'onUpdate:copy': text => copies.push(text) });
  const label = view.nodes().find(n => n.tag === 'label' && textOf(n).startsWith('本句原文'));
  const input = label.children.find(n => n.tag === 'textarea');
  await input.props.onInput({ target: { value: '欢迎。' } }); await settle();
  assert.equal(changes.at(-1).speech[0].text, '欢迎。'); assert.deepEqual(copies, ['欢迎。']);
  assert.equal(original.speech[0].text, '你好。');
  const start = view.nodes().find(n => n.tag === 'label' && textOf(n).startsWith('开始（秒）')).children.find(n => n.tag === 'input');
  await start.props.onInput({ target: { value: '0.4' } }); await settle();
  assert.equal(changes.at(-1).speech[0].startMs, 400);
  view.props.value = { ...view.props.value, readonly: true }; await settle();
  assert.equal(button(view, '添加旁白'), undefined); assert.equal(button(view, '添加人物对白'), undefined);
  await input.props.onInput({ target: { value: '不该写入' } }); assert.equal(changes.length, 2);
});

test('旁白默认独立配音，画内人物默认视频原声，改为画外对白后改用独立配音', async context => {
  const updates=[];
  const model=execution(); model.speech=[];
  const view=await mountComponent(context, Editor, {modelValue:model,durationMs:3000,copy:'你好。','onUpdate:modelValue':value=>updates.push(value)});
  await click(button(view,'添加旁白')); assert.equal(updates.at(-1).speech[0].source,'SYNTHESIZED'); assert.equal(updates.at(-1).speech[0].kind,'NARRATION');
  await click(button(view,'添加人物对白')); const dialogue=updates.at(-1); assert.equal(dialogue.speech[0].source,'NATIVE'); assert.equal(dialogue.speech[0].kind,'DIALOGUE');
  view.props.value={...view.props.value,modelValue:dialogue}; await settle();
  const label=view.nodes().find(n=>n.tag==='label' && textOf(n).startsWith('声音类型'));
  await label.children.find(n=>n.tag==='select').props.onChange({target:{value:'OFFSCREEN_DIALOGUE'}}); await settle();
  assert.equal(updates.at(-1).speech[0].source,'SYNTHESIZED'); assert.equal(updates.at(-1).speech[0].kind,'OFFSCREEN_DIALOGUE');
});

test('验收决定通过居中弹窗预览并确认，接受只保存决定，取消或失败不启动生成', async context => {
  const accepted = [], calls = []; let fail = true;
  const task = { id: 60, status: 'PARTIAL', candidates: [{ id: 20, kind: 'VIDEO', shotNo: 1, url: '/test-clip.mp4', status: 'AVAILABLE' }],
    qualityReviews: [{ stepId: 61, stepNo: 2, shotNo: 1, state: 'NEEDS_REVIEW', report: { verdict: 'NEEDS_REVIEW', summary: '动作衔接需要复核',
      checks: [{ name: 'CONTINUITY', result: 'UNCERTAIN', detail: '下一段出现姿态重置，请查看两段交界' }] } }] };
  context.mock.method(workbenchApi, 'acceptVideoReview', async (...args) => { calls.push(args); if (fail) throw new Error('保存失败'); return task; });
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('接受不能提交生成'));
  context.mock.method(workbenchApi, 'generationResume', async () => assert.fail('接受不能自动继续'));
  const view = await mountComponent(context, Reviews, { task, onAccepted: () => accepted.push(true) });
  await click(button(view, '查看意见与片段')); assert.equal(view.nodes().filter(n => n.props.role === 'dialog').length, 1);
  assert.match(textOf(view.body), /姿态重置/); assert.equal(view.nodes().find(n => n.tag === 'video').props.src, '/test-clip.mp4');
  await click(button(view, '返回查看')); assert.equal(calls.length, 0);
  await click(button(view, '查看意见与片段')); await click(button(view, '接受当前片段'));
  assert.match(textOf(view.body), /保存失败/); assert.equal(accepted.length, 0);
  fail = false; await click(button(view, '接受当前片段')); assert.deepEqual(calls.at(-1), [60, 61]);
  assert.deepEqual(accepted, [true]); await settle(); await settle();
  assert.equal(button(view, '接受当前片段'), undefined);
});

test('自动成片确认逐项列出独立配音和验收上限，提交冻结这些费用及模型', async context => {
  const review = { modelId: 40, modelName: '看图验收模型', priceVersionId: 41, unitBudgetMicro: '2000000', units: 1, maxMicro: '2000000', reasoningEffort: 'high', fingerprint: 'a'.repeat(64), isDev: false };
  const plan = { plan: { id: 6, projectId: 8, versionNo: 1, status: 'DRAFT', title: '测试方案', scriptText: '你好。', outputKind: 'VIDEO', aspectRatio: '16:9' },
    shots: [{ id: 50, shotNo: 1, durationMs: 3000, visual: '人物甲转身', copyText: '你好。', subtitle: '', generationMethod: 'IMAGE_TO_VIDEO', prompt: '转身动作', executionJson: JSON.stringify(execution()) }], shotAssets: {} };
  const quote = { planVersionId: 6, stage: 'SMART', totalMicro: '6000000', availableMicro: '20000000', shortfallMicro: '0', blockers: [], review,
    lines: [{ kind: 'IMAGE', modelId: 10, modelName: '首帧', unitPriceMicro: '1000000', units: 1, subtotalMicro: '1000000' },
      { kind: 'VIDEO', modelId: 20, modelName: '视频', unitPriceMicro: '3000000', units: 1, subtotalMicro: '3000000' },
      { kind: 'SPEECH', modelId: 30, modelName: '本机配音', unitPriceMicro: '0', units: 1, subtotalMicro: '0' }],
    units: [{ shotId: 50, stepType: 'IMAGE' }, { shotId: 50, stepType: 'SPEECH' }, { shotId: 50, stepType: 'VIDEO' }] };
  context.mock.method(workbenchApi, 'plan', async () => plan); context.mock.method(workbenchApi, 'quote', async () => quote);
  context.mock.method(modelApi, 'preferences', async () => ['IMAGE', 'VIDEO', 'SPEECH'].map((kind, i) => ({ kind, selectedModelId: (i + 1) * 10, options: [{ id: (i + 1) * 10, displayName: kind, priceReady: true }] })));
  const calls = []; context.mock.method(workbenchApi, 'confirm', async (...args) => calls.push(args));
  const view = await mountComponent(context, Confirm, { open: true, planId: 6, stage: 'SMART' });
  assert.match(textOf(view.body), /本机配音/); assert.match(textOf(view.body), /看图验收模型/); assert.match(textOf(view.body), /按实际用量结算/);
  assert.match(textOf(view.body), /每段文字模型授权最多 2 积分/); assert.equal(calls.length, 0);
  await click(button(view, '确认费用并自动成片'));
  assert.equal(calls.length, 1); assert.equal(calls[0][2], '6000000'); assert.equal(calls[0][3], 'SMART');
  assert.equal(calls[0][5].speechModelId, 30); assert.deepEqual(calls[0][5].expectedReview, review);
});
