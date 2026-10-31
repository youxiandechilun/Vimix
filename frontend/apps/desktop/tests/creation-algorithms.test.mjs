import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { componentServer } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const {
  compileImagePrompt, optimizeImageDescription, compileReferenceMentions,
  assetGenerationOrder, parseScreenplay, splitDialogueByDuration,
  buildStoryboards, validateDialogueCoverage, canCarryPreviousTail, compileShotPrompt, compileFirstFramePrompt, resolveShotAssets,
} = await server.ssrLoadModule('/src/creation/algorithms.ts');

test('显式静态首帧全文不混入后续动作、对白或终点，旧分镜仍按起点编译',()=>{
  const parsed=parseScreenplay('场景：空房间\n成年女子从左侧走向窗边。'),shot=buildStoryboards(parsed.beats,{targetDurationSeconds:6})[0];
  const exact='  第0秒：成年女子站在画面左侧；米色墙面与右侧窗户，柔和侧光，平视中景。\n';
  const authored={...shot,firstFramePrompt:exact,visual:'女子走向窗边，镜头推进',endState:'站到窗前',dialogue:'结束了'};
  assert.equal(compileFirstFramePrompt(authored,parsed.assets,'写实'),exact);
  assert.match(compileShotPrompt(authored,parsed.assets,'写实'),/女子走向窗边/);
  assert.doesNotMatch(compileFirstFramePrompt({...authored,firstFramePrompt:undefined,startState:'站在左侧'},parsed.assets,'写实'),/走向窗边|站到窗前|结束了/);
  assert.throws(()=>compileFirstFramePrompt({...authored,firstFramePrompt:'字'.repeat(2001)},parsed.assets),/2000/);
});

test('图片描述编译可重复执行，明确规则补全且按完整提交长度限制', () => {
  const input = { description: '雨中的咖啡店', style: '电影感', composition: '中景', lighting: '侧逆光', avoidText: true };
  const prompt = compileImagePrompt(input);
  assert.match(prompt, /^雨中的咖啡店\n电影感\n中景\n侧逆光/u);
  assert.match(prompt, /不添加文字/u);
  const expanded = optimizeImageDescription(input.description);
  assert.equal(optimizeImageDescription(expanded), expanded);
  assert.equal(optimizeImageDescription(''), '');
  assert.throws(() => compileImagePrompt({ description: '字'.repeat(3995), style: '很长的风格配置内容' }), /4000/u);
  assert.equal(input.description, '雨中的咖啡店');
});

test('删除参考图后按稳定编号重新映射，不将旧编号误绑给其他图', () => {
  assert.equal(compileReferenceMentions('@图片3拿着@图片1中的杯子', ['图片1', '图片3']), '图2拿着图1中的杯子');
  assert.throws(() => compileReferenceMentions('@图片2的人物', ['图片1', '图片3']), /已被移除/u);
  assert.throws(() => compileReferenceMentions('一个人物', ['图片1', '图片1']), /重复/u);
});

test('角色变体按身份依赖排序，重复ID、缺少主角色和循环都拒绝', () => {
  const variant = { id: 'coat', kind: 'character', name: '林夏雨衣', description: '', identityId: 'lin' };
  const original = { id: 'lin', kind: 'character', name: '林夏', description: '' };
  const list = [variant, original];
  assert.deepEqual(assetGenerationOrder(list).map(asset => asset.id), ['lin', 'coat']);
  assert.equal(list[0], variant);
  assert.throws(() => assetGenerationOrder([variant]), /不存在/u);
  assert.throws(() => assetGenerationOrder([original, { ...original }]), /重复/u);
  assert.throws(() => assetGenerationOrder([variant, { ...original, identityId: 'coat' }]), /循环/u);
});

test('本地剧本解析只识别明确标记，未标记描述保留为动作并明确警告', () => {
  const result = parseScreenplay('人物：林夏（青年，短发）、周远\n道具：雨伞、杯子\n场景：咖啡店·夜\n林夏：你终于来了。\n周远：抱歉，让你久等了。\n雨滴打在窗上。');
  assert.deepEqual(result.assets.filter(asset => asset.kind === 'character').map(asset => asset.name), ['林夏', '周远']);
  assert.equal(result.assets.find(asset => asset.name === '林夏').description, '青年，短发');
  assert.equal(result.assets.filter(asset => asset.kind === 'prop').length, 2);
  assert.deepEqual(result.beats.map(beat => beat.kind), ['dialogue', 'dialogue', 'action']);
  assert.deepEqual(result.beats[0].characters, ['林夏', '周远']);
  assert.match(result.warnings[0], /不推测/u);
  const plain = parseScreenplay('一个年轻人走进店里。');
  assert.deepEqual(plain.assets, []);
  assert.equal(plain.beats[0].text, '一个年轻人走进店里。');
  assert.match(plain.warnings.join(''), /没有找到明确场景/u);
});

test('对白分配保留标点、空白、表情和全部原句，容量不足返回null', () => {
  const text = '你好，朋友！🙂 今天  一起走吧。';
  const fragments = splitDialogueByDuration(text, [2, 3]);
  assert.equal(fragments.join(''), text);
  for (const [index, fragment] of fragments.entries())
    assert.ok(Array.from(fragment).filter(char => /[\p{L}\p{N}]/u.test(char)).length <= Math.floor([2, 3][index] * 5.5));
  assert.equal(splitDialogueByDuration('一二三四五六', [1]), null);
  assert.throws(() => splitDialogueByDuration('你好', [0]), /正数/u);
  const long = '一二三四五六七八九十。'.repeat(200);
  const many = splitDialogueByDuration(long, Array(40).fill(10));
  assert.equal(many.join(''), long);
});

test('已明确出现的人物在后场动作中按姓名字面匹配，旁白不作为画面人物', () => {
  const result = parseScreenplay('场景：咖啡店\n林夏：我明白了。\n场景：站台\n林夏站在站台上，攥着那封信。\n旁白：列车即将到站。');
  assert.deepEqual(result.beats.at(-1).characters, ['林夏']);
  assert.equal(result.assets.some(asset => asset.name === '旁白'), false);
  assert.match(result.warnings.join(''), /字面匹配/u);
  const shots = buildStoryboards(result.beats);
  assert.deepEqual(shots.at(-1).characters, ['林夏']);
  assert.equal(shots.at(-1).timeline.some(beat => beat.speaker === '旁白'), true);
});

test('固定时长分镜跨场景分开，超长对白拆镜而不截断，时间轴连续覆盖', () => {
  const source = parseScreenplay(`场景：店内\n林夏：${'这是必须保留的原句。'.repeat(15)}\n场景：街道\n周远：我们走吧。`);
  const shots = buildStoryboards(source.beats, { targetDurationSeconds: 5 });
  assert.ok(shots.length > 2);
  assert.equal(validateDialogueCoverage(source.beats, shots).valid, true);
  assert.equal(new Set(shots.map(shot => shot.id)).size, shots.length);
  for (const shot of shots) {
    assert.equal(shot.timeline[0].startSeconds, 0);
    assert.equal(shot.timeline.at(-1).endSeconds, 5);
    assert.equal(new Set(shot.timeline.map(beat => source.beats.find(original => original.id === beat.sourceBeatId).sceneName)).size, 1);
  }
  assert.equal(shots.at(-1).sceneName, '街道');
  assert.equal(shots.at(-1).transition, 'rebuild');
});

test('生产分镜按实际时间窗口自然分配原句，保留字词、出处与口播容量', () => {
  const text = '你好，朋友。今天我们一起出发吧。明天，还有新的故事在等着我们。';
  const parsed = parseScreenplay(`场景：车站\n林夏：${text}`);
  const shots = buildStoryboards(parsed.beats, { targetDurationSeconds: 5, maxSegments: 3 });
  const windows = shots.flatMap(shot => shot.timeline).filter(beat => beat.dialogue);
  assert.ok(windows.length > 2);
  assert.equal(windows.map(beat => beat.dialogue).join(''), text);
  assert.ok(windows.slice(0, -1).some(beat => /[，。]$/u.test(beat.dialogue)));
  for (const beat of windows) {
    assert.equal(beat.dialogue, text.slice(beat.sourceStart, beat.sourceEnd));
    const spoken = Array.from(beat.dialogue).filter(char => /[\p{L}\p{N}]/u.test(char)).length;
    assert.ok(spoken <= Math.floor((beat.endSeconds - beat.startSeconds) * 5.5 + 1e-8));
  }
});

test('相同句子不能掩盖漏句、调换说话人或重复源区间', () => {
  const source = parseScreenplay('场景：店内\n甲：你好。\n乙：你好。');
  const shots = buildStoryboards(source.beats);
  const changedSpeaker = structuredClone(shots);
  changedSpeaker[0].timeline[0].speaker = '乙';
  assert.equal(validateDialogueCoverage(source.beats, changedSpeaker).valid, false);
  const repeated = structuredClone(shots);
  repeated[0].timeline[1].sourceBeatId = repeated[0].timeline[0].sourceBeatId;
  assert.equal(validateDialogueCoverage(source.beats, repeated).valid, false);
  const truncated = structuredClone(shots);
  truncated[0].timeline[1].dialogue = '你好';
  assert.equal(validateDialogueCoverage(source.beats, truncated).valid, false);
});

test('超长动作仅首段执行原动作，后镜承接进度而不重复起身或开门', () => {
  const source = [{ id: 'a1', kind: 'action', text: '林夏起身，缓慢打开沉重的大门。', sceneName: '门厅', sourceOrder: 0, durationSeconds: 35, characters: ['林夏'] }];
  const shots = buildStoryboards(source, { targetDurationSeconds: 15 });
  assert.equal(shots.length, 3);
  assert.equal(new Set(shots.map(shot => shot.id)).size, 3);
  assert.equal(shots.flatMap(shot => shot.timeline).filter(beat => beat.action.includes('起身')).length, 1);
  assert.equal(shots[1].timeline[0].actionContinuation, true);
  assert.match(shots[1].timeline[0].action, /不重新开始/u);
  assert.equal(validateDialogueCoverage(source, shots).valid, true);
  const duplicate = structuredClone(shots); duplicate[1].timeline[0].actionContinuation = false;
  assert.equal(validateDialogueCoverage(source, duplicate).valid, false);
  assert.equal(validateDialogueCoverage(source, []).valid, false);
});

test('人物、造型、场景、日夜或明确转场变化阻止复用前镜尾帧', () => {
  const source = parseScreenplay('场景：店内\n林夏：你好。');
  const previous = buildStoryboards(source.beats)[0];
  const next = { ...structuredClone(previous), transition: 'continue' };
  assert.equal(canCarryPreviousTail(previous, next), true);
  assert.equal(canCarryPreviousTail(previous, { ...next, characters: ['周远'] }), false);
  assert.equal(canCarryPreviousTail(previous, { ...next, characterLooks: { 林夏: '雨衣' } }), false);
  assert.equal(canCarryPreviousTail(previous, { ...next, visual: '次日，林夏回到店里。' }), false);
  assert.equal(canCarryPreviousTail({ ...previous, visual: '午后' }, { ...next, visual: '深夜' }), false);
  assert.equal(canCarryPreviousTail(previous, { ...next, transition: 'rebuild' }), false);
});

test('分镜提示词只引用本镜相关资产，原句与说话人完整进入请求', () => {
  const source = parseScreenplay('场景：店内\n林夏：我等你很久了。');
  const shot = buildStoryboards(source.beats)[0];
  const assets = [{ id: 'lin', kind: 'character', name: '林夏', description: '短发青年', imageUrl: 'https://example.test/lin.png', assetId: 10, voiceDescription: '轻柔女声' },
    { id: 'unrelated', kind: 'character', name: '无关角色', description: '不应该进入请求', imageUrl: 'https://example.test/no.png' }];
  const prompt = compileShotPrompt(shot, assets);
  assert.match(prompt, /林夏：我等你很久了。/u);
  assert.match(prompt, /关联参考素材：林夏/u);
  assert.doesNotMatch(prompt, /图\d/u);
  assert.match(prompt, /轻柔女声/u);
  assert.doesNotMatch(prompt, /无关角色|不应该进入请求/u);
});

test('参考素材统一解析当前造型、场景和道具，只绑定真正上传ID且同ID去重', () => {
  const parsed = parseScreenplay('场景：店内\n林夏：你好。\n林夏拿起信，坐在椅子上。');
  const shot = buildStoryboards(parsed.beats)[0];
  shot.characterLooks = { 林夏: 'rain' };
  const assets = [
    { id: 'lin', kind: 'character', name: '林夏', description: '旧衣服', assetId: 10 },
    { id: 'rain', kind: 'character', name: '林夏雨衣', identityId: 'lin', lookStage: '雨衣', description: '黄色雨衣', assetId: 20 },
    { id: 'scene', kind: 'scene', name: '店内', description: '小店', assetId: 30 },
    { id: 'letter', kind: 'prop', name: '信', description: '一封信', assetId: 30 },
    { id: 'chair', kind: 'prop', name: '椅子', description: '', imageUrl: 'https://example.test/preview-only.png' },
  ];
  const bindings = resolveShotAssets(shot, assets);
  assert.deepEqual(bindings.map(binding => binding.assetId), [20, 30]);
  assert.deepEqual(bindings[1].labels, ['店内', '信']);
  assert.equal(bindings.flatMap(binding => binding.assets).some(asset => asset.id === 'lin' || asset.id === 'chair'), false);
  const prompt = compileShotPrompt({ ...shot, prompt: '近景，缓慢推镜。' }, assets, '水墨风格');
  assert.match(prompt, /视觉风格：水墨风格/u);
  assert.match(prompt, /镜头补充要求\n近景/u);
  assert.match(prompt, /林夏 \/ 林夏雨衣/u);
  assert.match(prompt, /关联参考素材：店内、信/u);
  assert.match(prompt, /林夏：你好。/u);
  assert.doesNotMatch(prompt, /旧衣服|图\d/u);
  assert.throws(() => resolveShotAssets({ ...shot, characters: ['林夏', '林夏雨衣'], characterLooks: {} }, assets), /多个造型/u);
});

test('静态首帧包含当前风格、主身份和起始姿态，不将对白或动作结束态提前画入', () => {
  const parsed = parseScreenplay('场景：店内\n林夏：你终于来了。\n林夏起身将信递给朋友。');
  const shot = buildStoryboards(parsed.beats)[0];
  shot.characterLooks = { 林夏: 'rain' };
  shot.startState = '林夏坐在桌前，信封尚在自己手中';
  shot.endState = '朋友已经拿到信封';
  const assets = [{ id: 'lin', kind: 'character', name: '林夏', description: '短发、清晰的面部特征', assetId: 10 },
    { id: 'rain', kind: 'character', name: '林夏雨衣', description: '黄色雨衣', identityId: 'lin', assetId: 20 }];
  const prompt = compileFirstFramePrompt(shot, assets, '水墨动画');
  assert.match(prompt, /0 秒/u); assert.match(prompt, /水墨动画/u);
  assert.match(prompt, /主身份 林夏：短发、清晰的面部特征/u);
  assert.match(prompt, /黄色雨衣/u); assert.match(prompt, /信封尚在自己手中/u);
  assert.doesNotMatch(prompt, /你终于来了|朋友已经拿到信封|起身将信递给朋友/u);
  assert.throws(() => compileFirstFramePrompt(shot, [{ ...assets[0], description: '很长的身份描述'.repeat(500) }, assets[1]], '水墨动画'), /2000/u);
});
