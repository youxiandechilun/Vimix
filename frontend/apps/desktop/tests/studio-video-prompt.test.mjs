import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));
after(()=>server.close());
const {studioVideoInput,studioVideoPrompt,studioVideoPromptOrigin}=await server.ssrLoadModule('/src/creation/studio-video-input.ts');
const {compileShotPrompt}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const {bindStudioVideoPrompts}=await server.ssrLoadModule('/src/creation/studio-video-prompt-source.ts');
const {originalEditorFingerprint}=await server.ssrLoadModule('/src/creation/original-storyboard-state.ts');
const clone=value=>JSON.parse(JSON.stringify(value));
function fixture(mode='all',withFrame=true) {
  const shot={id:'timed-1',order:1,title:'举起又放下手机',sceneName:'后门',characters:['小满','周屿'],characterLooks:{},durationSeconds:6,
    shotSize:'双人中景',camera:'固定镜头',cameraPosition:'机位在两人连线外侧，小满画左、周屿画右',
    visual:'小满右手将手机举到一半又放下，周屿看完后提问。',dialogue:'周屿：不拍照？',
    startState:'小满右手手机垂下，周屿左手持帽',endState:'手机重新放回身侧，周屿问完等待回答',transition:'rebuild',sourceBeatIds:['a','d'],
    timeline:[{startSeconds:0,endSeconds:4,action:'小满右手将手机举到一半又放下。',dialogue:'',sourceBeatId:'a',sourceStart:0,sourceEnd:17,actionContinuation:false},
      {startSeconds:4,endSeconds:6,action:'',dialogue:'不拍照？',speaker:'周屿',sourceBeatId:'d',sourceStart:0,sourceEnd:4,actionContinuation:false}]};
  if(withFrame)shot.firstFrameAssetId=99;
  return {schemaVersion:1,script:'小满右手将手机举到一半又放下。\n周屿：不拍照？',beats:[],shots:[shot],
    assets:[{id:'c1',kind:'character',name:'小满',description:'齐肩黑发，白色棉质卫衣，蓝色长裤。',assetId:11,imageUrl:'/xiaoman.png',voiceDescription:'清亮自然女声'},
      {id:'c2',kind:'character',name:'周屿',description:'短黑发，深灰夹克，黑色棒球帽。',assetId:12,imageUrl:'/zhouyu.png',voiceDescription:'温润青年男声'},
      {id:'s1',kind:'scene',name:'后门',description:'灰色双开门，右侧连接步道。',assetId:13,imageUrl:'/door.png'}],
    settings:{visualStyle:'真人现代短剧',durationSeconds:15,aspectRatio:'9:16',video:{referenceMode:mode}}};
}

test('默认作者提示词保持历史逐字输出，已有结果与首帧签名不会随视频编译增强失效',()=>{
  const shot=fixture().shots[0];
  const expected=[`场景：${shot.sceneName}`,`时长：${shot.durationSeconds} 秒`,`景别：${shot.shotSize}`,`运镜：${shot.camera}`,`机位：${shot.cameraPosition}`,
    `画面人物：${shot.characters.join('、')}`,`画面：${shot.visual}`,`起始状态：${shot.startState}`,`结束状态：${shot.endState}`,
    '按当前场景与全部关联素材建立新的镜头画面。',`原句对白（保持原字与说话人，不添加对白）\n${shot.dialogue}`,
    '人物身份与造型保持对应；参考图不是拼贴画面，不出现参考图边框、分屏或画中画。'].join('\n\n');
  assert.equal(compileShotPrompt(shot,[]),expected);
  const assets=[{id:'s1',kind:'scene',name:'后门',description:'  保留旧空白  '}];
  assert.match(compileShotPrompt(shot,assets),/后门：  保留旧空白  /);
  assert.notEqual(studioVideoPrompt(fixture(),shot),expected);
});
function attachSnapshot(document,provenance='VIMIX_COMPAT',prompt='旧时间轴中重复整镜起点的文本') {
  const shot=document.shots[0],native={...clone(shot),prompt};
  native.timeline.forEach(piece=>{piece.continuityState={start:shot.startState,end:shot.endState,changeAt:'end',evidence:'旧整镜状态'};});
  document.originalStoryboard={version:1,provenance,sourceScript:document.script,sourceRevision:1,template:'标准分镜',responseText:'原始保存回复',
    rawShots:[clone(native)],packed:{version:1,durationSeconds:15,rawShots:[clone(native)],shots:[clone(native)]},currentShots:[native],
    shotIds:[shot.id],editorFingerprint:originalEditorFingerprint(document.shots)};
  return document;
}

test('AI专属正文逐字作为提交主体，仅追加本次真实图片对应，不再拼通用规则',()=>{
  const d=fixture(),shot=d.shots[0];
  const body='  双人中景，固定机位，小满画左、周屿画右。\n[0–4秒]小满右手将手机举到一半又放下，周屿左手继续持帽。\n[4–6秒]周屿看完动作后问：“不拍照？”小满保持手机垂下。 \n';
  shot.videoPrompt=body;d.shots=bindStudioVideoPrompts(d,d.shots);
  const input=studioVideoInput(d,d.shots[0]);
  assert.equal(studioVideoPromptOrigin(d,d.shots[0]),'ai');assert.ok(input.prompt.includes(body));
  assert.equal(input.prompt,'输入首帧：本镜第0秒画面。开场沿用这张图的取景、人物位置与大小、姿态及持物状态。从图中已有的状态开始表演，再按镜内时序完成动作。\n\n'+body+'\n\n参考图对应：图1=小满；图2=周屿；图3=后门');
  assert.equal(input.prompt,studioVideoPrompt(d,d.shots[0]));assert.equal(input.prompt.split('不拍照？').length-1,1);
  assert.doesNotMatch(input.prompt,/动作执行：|摄影与动作分别执行：|全镜起始状态只用于|严格依下列时间轴/);
});

test('修改时长/摄影/素材后AI正文保留但不能静默提交，也不回退通用模板',()=>{
  const d=fixture('text');d.shots[0].videoPrompt='[0–4秒]小满举手机又放下。[4–6秒]周屿：“不拍照？”';
  d.shots=bindStudioVideoPrompts(d,d.shots);const valid=clone(d);
  for(const change of [value=>value.shots[0].durationSeconds=5,value=>value.shots[0].camera='向左平移',value=>value.assets[0].description+='红色外套']){
    const changed=clone(valid);change(changed);const body=changed.shots[0].videoPrompt;
    assert.throws(()=>studioVideoPrompt(changed,changed.shots[0]),/分镜或素材已变化/);assert.equal(changed.shots[0].videoPrompt,body);
  }
});

test('历史纯文本设置与仅首帧模式保留当前人物造型、场景和声线文字，不冒称发送了参考图',()=>{
  for(const mode of ['text','first']) {
    const d=fixture(mode),shot=d.shots[0];
    const input=studioVideoInput(d,shot);
    assert.match(input.prompt,/齐肩黑发，白色棉质卫衣/);assert.match(input.prompt,/灰色双开门，右侧连接步道/);
    assert.match(input.prompt,/温润青年男声/);assert.doesNotMatch(input.prompt,/参考素材绑定|图\d|参考图边框/);
    assert.deepEqual(input.referenceAssetIds,[]);assert.equal(input.firstFrameAssetId,99);assert.equal(input.prompt,studioVideoPrompt(d,shot));
  }
  const d=fixture('first',false);assert.match(studioVideoPrompt(d,d.shots[0]),/\[0–4秒\]/);
  assert.throws(()=>studioVideoInput(d,d.shots[0]),/先生成并固定本镜首帧/);
});

test('场景设定图的空镜制作说明不覆盖当前出镜人物，空镜本身的描述仍可保留',()=>{
  const d=fixture('text');d.assets[2].description='视觉画面：(空镜头), (无人物)。灰色双开门，右侧连接步道。';
  assert.doesNotMatch(studioVideoPrompt(d,d.shots[0]),/空镜头|无人物/);assert.match(studioVideoPrompt(d,d.shots[0]),/灰色双开门/);
  assert.match(compileShotPrompt(d.shots[0],d.assets),/空镜头/,'历史作者编译不改写');
  const empty={...d.shots[0],characters:[],visual:'灰色双开门的空镜',timeline:[]};
  assert.match(studioVideoPrompt(d,empty),/空镜头/);
});

test('兼容旧快照用当前逐段动作编译，不把整镜起止重复插入各段或写回历史快照',()=>{
  const d=attachSnapshot(fixture()),before=clone(d),shot=d.shots[0],input=studioVideoInput(d,shot);
  assert.doesNotMatch(input.prompt,/旧时间轴中重复整镜起点/);
  assert.equal(input.prompt.split(shot.startState).length-1,1);assert.equal(input.prompt.split(shot.endState).length-1,1);
  assert.match(input.prompt,/图1=小满/);assert.match(input.prompt,/图2=周屿/);assert.match(input.prompt,/图3=后门/);
  assert.deepEqual(input.referenceAssetIds,[11,12,13]);assert.equal(input.prompt,studioVideoPrompt(d,shot));assert.deepEqual(d,before);
  shot.prompt=d.originalStoryboard.currentShots[0].prompt;d.originalStoryboard.editorFingerprint=originalEditorFingerprint(d.shots);
  assert.doesNotMatch(studioVideoPrompt(d,shot),/旧时间轴中重复整镜起点/);
  shot.visual+='用户已修改当前表演';
  assert.match(studioVideoPrompt(d,shot),/用户已修改当前表演/);assert.doesNotMatch(studioVideoPrompt(d,shot),/旧时间轴中重复整镜起点/);
  shot.firstFrameAssetId=11;d.originalStoryboard.editorFingerprint=originalEditorFingerprint(d.shots);
  const withFrame=studioVideoInput(d,shot);assert.deepEqual(withFrame.referenceAssetIds,[12,13]);
  assert.match(withFrame.prompt,/图1=周屿/);assert.match(withFrame.prompt,/图2=后门/);assert.doesNotMatch(withFrame.prompt,/图\d=小满/);
});

test('真实原版原生提示词与完整手写提示词继续原样提交，不自动增删原文',()=>{
  const exact='  原版已保存的全部导演指令。\n角色及动作按原始正文执行。 \n';
  const native=attachSnapshot(fixture('text'),'LAOMA_ORIGINAL',exact);
  assert.equal(studioVideoPrompt(native,native.shots[0]),exact);assert.equal(studioVideoInput(native,native.shots[0]).prompt,exact);
  for(const mode of ['all','text','first']) {
    const d=fixture(mode),shot=d.shots[0];shot.promptOverride=true;shot.prompt=exact;shot.firstFrameAssetId=99;
    assert.equal(studioVideoPrompt(d,shot),exact);assert.equal(studioVideoInput(d,shot).prompt,exact);
  }
  const compatible=attachSnapshot(fixture('text'),'VIMIX_COMPAT',exact),shot=compatible.shots[0];
  shot.prompt=exact;shot.promptOverride=true;
  compatible.originalStoryboard.editorFingerprint=originalEditorFingerprint(compatible.shots);
  assert.equal(studioVideoPrompt(compatible,shot),exact,'手写全文恰好等于native文本时仍属于用户手写内容');
  assert.equal(studioVideoInput(compatible,shot).prompt,exact);
});

test('历史隐藏统一时长不覆盖可见分镜，4秒镜头与6秒镜头按各自长度提交',()=>{
  const d=fixture();d.settings.video.duration=6;const four={...clone(d.shots[0]),durationSeconds:4,timeline:[{...d.shots[0].timeline[0],endSeconds:4}]};
  assert.equal(studioVideoInput(d,four).durationSeconds,4);assert.match(studioVideoInput(d,four).prompt,/本镜4秒/);
  d.settings.video.duration=4;assert.equal(studioVideoInput(d,d.shots[0]).durationSeconds,6);
  const fixed={...clone(d.shots[0]),prompt:'【短剧专用｜15秒】完整原文',promptOverride:true,durationSeconds:15};
  assert.equal(studioVideoInput(d,fixed).durationSeconds,15);
  assert.throws(()=>studioVideoInput(d,{...fixed,durationSeconds:6}),/固定为15秒/);
});

test('提示词超限明确拒绝，完整手写20000字符不被截断',()=>{
  const d=fixture('text'),shot=d.shots[0];shot.promptOverride=true;shot.prompt='字'.repeat(20000);
  assert.equal(studioVideoInput(d,shot).prompt.length,20000);
  shot.prompt+='字';assert.throws(()=>studioVideoPrompt(d,shot),/20000/);
  delete shot.promptOverride;delete shot.prompt;d.assets[0].description='外观'.repeat(11000);
  assert.throws(()=>compileShotPrompt(shot,d.assets),/20000/);
});

test('旧分镜只整理已有事实并标记为legacy，风格不再自动覆盖镜头摄影',()=>{
  const d=fixture('text'),shot=d.shots[0],prompt=studioVideoPrompt(d,shot);
  assert.equal(studioVideoPromptOrigin(d,shot),'legacy');assert.ok(prompt.includes(shot.visual));
  assert.match(prompt,/双人中景；机位在两人连线外侧，小满画左、周屿画右；固定镜头/);
  assert.doesNotMatch(prompt,/缓推突出情绪|正反打|动作执行：|摄影与动作分别执行：/);
  assert.match(compileShotPrompt(shot,d.assets,d.settings.visualStyle),/缓推突出情绪/,'历史作者输出保持旧媒体签名');
});

test('首帧与参考图只追加真实角色映射，缺少首帧时预览不伪称已输入',()=>{
  const d=fixture('first',false);d.shots[0].videoPrompt='[0–4秒]小满放下手机。[4–6秒]周屿问：“不拍照？”';
  d.shots=bindStudioVideoPrompts(d,d.shots);const body=d.shots[0].videoPrompt;
  assert.equal(studioVideoPrompt(d,d.shots[0]),body);assert.throws(()=>studioVideoInput(d,d.shots[0]),/先生成并固定本镜首帧/);
  d.shots[0].firstFrameAssetId=99;
  assert.equal(studioVideoPrompt(d,d.shots[0]),'输入首帧：本镜第0秒画面。开场沿用这张图的取景、人物位置与大小、姿态及持物状态。从图中已有的状态开始表演，再按镜内时序完成动作。\n\n'+body);
  assert.equal(studioVideoInput(d,d.shots[0]).prompt,studioVideoPrompt(d,d.shots[0]));
});
