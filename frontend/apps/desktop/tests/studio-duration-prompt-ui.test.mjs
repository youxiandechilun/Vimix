import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf,settle} from './helpers/component-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});
after(()=>server.close());
const Studio=(await server.ssrLoadModule('/src/components/studio/StoryboardStudio.vue')).default;
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const script='【场景：书店】\n林夏：这本书还在。',parsed=parseScreenplay(script);
const template=buildStoryboards(parsed.beats,{targetDurationSeconds:6})[0];
const shots=[6,6,6,6,6,4,6,6].map((durationSeconds,index)=>({...template,id:`shot-${index+1}`,order:index+1,durationSeconds}));
const button=(view,label)=>view.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
const labelled=(view,label)=>view.nodes().find(node=>node.props['aria-label']===label);
async function setup(context,extra={}){
 const calls=[];
 const view=await mountComponent(context,Studio,{shots,assets:parsed.assets,script,visualStyle:'电影写实',durationSeconds:15,
  aspectRatio:'9:16',valid:true,validationErrors:[],busy:false,stale:false,aiEnabled:true,perShotGenerationEnabled:true,
  targetDurationSeconds:12,onCompose:()=>calls.push('compose'),onPublish:()=>calls.push('publish'),
  'onAi-one-click':()=>calls.push('storyboard'),'onGenerate-shot':()=>calls.push('shot'),...extra});
 return{view,calls};
}

test('12秒目标与46秒分镜不符时明确显示差异，阻止新视频但保留AI重新编排入口',async context=>{
 const {view,calls}=await setup(context);
 assert.match(textOf(view.host),/目标 12s，当前分镜 46s/);
 assert.equal(await click(button(view,'一键生成视频')),false);
 assert.equal(await click(button(view,'生成本镜头视频')),false);
 assert.deepEqual(calls,[]);
 assert.equal(await click(button(view,'AI 一键生成分镜')),true);assert.deepEqual(calls,['storyboard']);
 view.props.value={...view.props.value,targetDurationSeconds:46};await settle();
 assert.equal(await click(button(view,'一键生成视频')),true);assert.deepEqual(calls,['storyboard','publish']);
});

test('时长不符时仍能查看已有正片，不能直接把46秒分镜再次合成',async context=>{
 const generatedVideos=Object.fromEntries(shots.map((shot,index)=>[shot.id,{candidateId:index+1,status:'AVAILABLE',previewUrl:`/clip-${index}.mp4`,isDev:false}]));
 const {view,calls}=await setup(context,{generatedVideos,composeReady:true,finishedFilm:{url:'/old-film.mp4',title:'原46秒成片'}});
 assert.equal(await click(button(view,'合成全部视频')),false);
 assert.equal(await click(button(view,'查看正片')),true);assert.ok(labelled(view,'完整正片'));
 assert.deepEqual(calls,[]);
});

test('普通分镜将画面摘要和可折叠的实际提交全文分开，普通与高级视图各只有一个预览',async context=>{
 const actual='【本镜时长】6秒\n[0–4秒] 放下手机\n[4–6秒] 图1（周屿）：“不拍照？”\n不添加旁白。';
 const {view,calls}=await setup(context,{videoPrompts:{'shot-1':actual},videoPromptErrors:{},videoPromptOrigins:{'shot-1':'ai'}});
 const summary=labelled(view,'分镜画面描述');
 assert.match(textOf(summary.parent),/画面摘要/);assert.equal(summary.props.value,shots[0].visual);
 const ordinaryPreview=labelled(view,'实际视频提示词'),details=ordinaryPreview.parent;
 assert.equal(details.tag,'details');assert.equal(details.props.open,undefined);
 assert.equal(textOf(details.children.find(node=>node.tag==='summary')),'查看实际视频提示词');
 assert.match(textOf(details),/当前提示词来源 · AI 单独生成/);
 assert.equal(ordinaryPreview.props.value,actual);assert.notEqual(ordinaryPreview.props.readonly,undefined);assert.equal(ordinaryPreview.props.onInput,undefined);
 assert.equal(view.nodes().filter(node=>node.props['aria-label']==='实际视频提示词').length,1);
 await click(button(view,'高级编辑'));await click(button(view,'提示词'));
 const preview=labelled(view,'实际视频提示词');assert.equal(preview.props.value,actual);assert.notEqual(preview.props.readonly,undefined);
 assert.equal(view.nodes().filter(node=>node.props['aria-label']==='实际视频提示词').length,1);
 assert.ok(labelled(view,'分镜完整提示词'));assert.deepEqual(calls,[]);
});

test('普通分镜切到提示词已过时的镜头时，实际预览只显示本镜校验原因',async context=>{
 const error='分镜或素材已变化，请先优化本镜的视频提示词';
 const {view,calls}=await setup(context,{videoPrompts:{'shot-1':'首镜实际提示词'},
  videoPromptOrigins:{'shot-1':'manual','shot-2':'ai'},videoPromptErrors:{'shot-2':error}});
 assert.match(textOf(labelled(view,'实际视频提示词').parent),/当前提示词来源 · 手动编辑/);
 await click(labelled(view,'选择分镜 2'));
 const details=view.nodes().find(node=>node.tag==='details'&&node.children.some(child=>child.tag==='summary'&&textOf(child)==='查看实际视频提示词'));
 assert.ok(details);assert.ok(details.children.some(node=>node.props.role==='alert'&&textOf(node)===error));
 assert.equal(labelled(view,'实际视频提示词'),undefined);assert.doesNotMatch(textOf(details),/首镜实际提示词/);assert.deepEqual(calls,[]);
});

test('逐镜说明区分独立首帧、实际尾帧和手动首帧，旧纯文本设置也必须使用首帧',async context=>{
 const rows=shots.slice(0,4).map((shot,index)=>index===3
  ? {...shot,firstFrameAssetId:41,firstFrameSource:'MANUAL'}
  : {...shot,firstFrameDecision:{mode:index===2?'PREVIOUS_TAIL':'GENERATE',reason:'固定动作起点'}});
 const {view,calls}=await setup(context,{shots:rows,targetDurationSeconds:24});
 assert.match(textOf(view.host),/每个镜头都从首帧图生成。续接镜头使用前一镜交付视频的实际尾帧/);
 assert.match(textOf(view.host),/使用本镜首帧，缺少时自动生成/);

 await click(labelled(view,'选择分镜 2'));
 assert.match(textOf(view.host),/使用本镜首帧，缺少时自动生成/);
 await click(labelled(view,'选择分镜 3'));
 assert.match(textOf(view.host),/前一镜视频交付后，提取其实际尾帧作为本镜首帧/);
 await click(labelled(view,'选择分镜 4'));
 assert.match(textOf(view.host),/使用手动固定的首帧生成本镜视频/);

 view.props.value={...view.props.value,settings:{video:{referenceMode:'text'}}};await settle();
 assert.match(textOf(view.host),/每个镜头都从首帧图生成/);
 assert.match(textOf(view.host),/使用手动固定的首帧生成本镜视频/);
 await click(button(view,'高级编辑'));
 const mode=labelled(view,'参考模式');
 assert.equal(mode.props.value,'first');
 assert.deepEqual(mode.children.filter(node=>node.tag==='option').map(node=>node.props.value),['all','first']);
 assert.ok(button(view,'上传首帧'));
 await click(labelled(view,'选择分镜 3'));
 assert.match(textOf(view.host),/制作时自动采用前镜实际尾帧/);
 assert.equal(button(view,'上传首帧'),undefined);
 assert.equal(button(view,'素材库首帧'),undefined);
 assert.deepEqual(calls,[]);
});

test('AI正文原文单独可编辑，实际提交只追加映射，优化只请求当前镜头',async context=>{
 const body='  [0–6秒] 林夏保持书店内的固定机位中景，抬眼说：“这本书还在。”\r\n';
 const actual=body+'\n\n参考图对应：图1=林夏';
 const refined=[];
 const {view,calls}=await setup(context,{shots:[{...shots[0],videoPrompt:body}],targetDurationSeconds:6,
  videoPrompts:{'shot-1':actual},videoPromptOrigins:{'shot-1':'ai'},'onAi-video-prompt':ids=>refined.push(ids)});
 await click(button(view,'高级编辑'));await click(button(view,'提示词'));
 assert.match(textOf(view.host),/AI 视频提示词/);
 assert.doesNotMatch(textOf(view.host),/尚无 AI 专属/);
 assert.equal(labelled(view,'分镜完整提示词').props.value,body);
 assert.equal(labelled(view,'实际视频提示词').props.value,actual);
 assert.deepEqual(refined,[]);assert.deepEqual(calls,[]);
 assert.equal(await click(button(view,'AI 优化视频提示词')),true);assert.deepEqual(refined,[['shot-1']]);
 assert.deepEqual(calls,[]);
});

test('历史描述明确说明尚无AI正文，过时的AI正文仍保留供查看',async context=>{
 const {view}=await setup(context,{targetDurationSeconds:46,videoPrompts:{'shot-1':'旧镜头事实'},videoPromptOrigins:{'shot-1':'legacy'}});
 await click(button(view,'高级编辑'));await click(button(view,'提示词'));
 assert.match(textOf(view.host),/旧分镜描述/);assert.match(textOf(view.host),/尚无 AI 专属视频提示词/);
 const preserved='[0–6秒] 林夏在书店翻书。';
 view.props.value={...view.props.value,shots:[{...shots[0],videoPrompt:preserved}],videoPrompts:{'shot-1':''},
  videoPromptOrigins:{'shot-1':'ai'},videoPromptErrors:{'shot-1':'分镜或素材已变化，请先AI优化本镜的视频提示词；原正文与已有视频保留'}};
 await settle();assert.equal(labelled(view,'分镜完整提示词').props.value,preserved);
 assert.match(textOf(view.host),/分镜或素材已变化/);
});
