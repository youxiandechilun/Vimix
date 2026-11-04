import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf} from './helpers/component-host.mjs';
const server=await componentServer(resolve(import.meta.dirname,'..'),{hoistStatic:false});after(()=>server.close());
const Studio=(await server.ssrLoadModule('/src/components/studio/StoryboardStudio.vue')).default;
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const source='场景：修表店\n沈知：修好了吗？\n周岚：修好了。';
const parsed=parseScreenplay(source),shots=buildStoryboards(parsed.beats,{targetDurationSeconds:6});
const base={shots,assets:parsed.assets,script:source,visualStyle:'电影写实',durationSeconds:12,aspectRatio:'9:16',
 valid:true,validationErrors:[],busy:false,stale:false,aiEnabled:true,perShotGenerationEnabled:true};
const button=(view,label)=>view.nodes().find(n=>n.tag==='button'&&textOf(n).trim()===label);
const partialShots=()=>Array.from({length:28},(_,index)=>({...shots[0],id:`partial-${index+1}`,order:index+1,title:`镜头 ${index+1}`,
 videoUrl:index<12?`/delivered-${index+1}.mp4`:undefined,videoAssetId:index<12?600+index:undefined}));
test('AI一键生成分镜在空项目和已有镜头时均直接可见，点击调用真实编排入口',async context=>{
 const calls=[],view=await mountComponent(context,Studio,{...base,shots:[], 'onAi-one-click':()=>calls.push('build')});
 assert.ok(button(view,'AI 一键生成分镜'));await click(button(view,'AI 一键生成分镜'));assert.deepEqual(calls,['build']);
 view.props.value={...view.props.value,shots};await new Promise(resolve=>setImmediate(resolve));
 assert.ok(button(view,'AI 一键生成分镜'));await click(button(view,'AI 一键生成分镜'));assert.deepEqual(calls,['build','build']);
 view.props.value={...view.props.value,queueBusy:true};await new Promise(resolve=>setImmediate(resolve));
 assert.equal(button(view,'AI 一键生成分镜').props.disabled,true);
});
test('当前镜头独立生成按钮在其他镜头执行时仍可加入队列，重复镜头禁用',async context=>{
 const calls=[],view=await mountComponent(context,Studio,{...base,queueBusy:true,queuedShotIds:[], 'onGenerate-shot':(shot,stage)=>calls.push([shot.id,stage])});
 assert.equal(button(view,'生成本镜头视频').props.disabled,false);
 await click(button(view,'生成本镜头视频'));assert.deepEqual(calls,[[shots[0].id,'video']]);
 view.props.value={...view.props.value,queuedShotIds:[shots[0].id]};await new Promise(resolve=>setImmediate(resolve));
 assert.equal(button(view,'已加入任务队列').props.disabled,true);
 assert.equal(view.nodes().some(n=>n.props.role==='dialog'),false);
});
test('首帧已显示时新交付的视频默认切到回放，主动选中的首帧继续显示',async context=>{
 const still={...shots[0],firstFrameAssetId:143,firstFrameUrl:'/bound-143.png',firstFrameSource:'GENERATED'};
 const view=await mountComponent(context,Studio,{...base,shots:[still]});
 const mediaTab=label=>view.nodes().find(node=>node.props['aria-label']===label);
 assert.equal(mediaTab('显示分镜图').props['aria-selected'],true);
 assert.match(textOf(view.host),/首帧来源 · 本镜独立生成/);
 view.props.value={...view.props.value,shots:[{...still,videoUrl:'/delivered-332.mp4'}]};
 await new Promise(resolve=>setImmediate(resolve));
 assert.equal(mediaTab('显示分镜视频').props['aria-selected'],true);
 assert.match(textOf(view.host),/本镜生成视频 · 回放/);
 await click(mediaTab('显示分镜图'));
 view.props.value={...view.props.value,shots:[{...still,videoUrl:'/updated-preview.mp4'}]};
 await new Promise(resolve=>setImmediate(resolve));
 assert.equal(mediaTab('显示分镜图').props['aria-selected'],true);
 assert.ok(view.nodes().some(node=>node.tag==='img'&&node.props.alt?.endsWith(' · 本镜绑定首帧')));
});
test('同场重建展示分镜起止文字，真正绑定前镜末帧时明确标注来源',async context=>{
 const previous={...shots[0],id:'previous',order:1,endState:'她手中仍是手机。'};
 const independent={...shots[0],id:'current',order:2,transition:'rebuild',startState:'她已经拿着收起的伞。',
  firstFrameAssetId:143,firstFrameUrl:'/generated.png',firstFrameSource:'GENERATED'};
 const view=await mountComponent(context,Studio,{...base,shots:[previous,independent]});
 await click(view.nodes().find(node=>node.props['aria-label']==='选择分镜 2'));
 assert.match(textOf(view.host),/首帧来源 · 本镜独立生成/);
 assert.equal(view.nodes().some(node=>node.tag==='summary'&&textOf(node).includes('查看同场前后镜')),false);
 await click(button(view,'高级编辑'));
 const details=view.nodes().find(node=>node.tag==='details'&&textOf(node).includes('查看同场前后镜的分镜状态'));
 assert.match(textOf(details),/前一镜结束她手中仍是手机。/);
 assert.match(textOf(details),/本镜起始她已经拿着收起的伞。/);
 view.props.value={...view.props.value,shots:[previous,{...independent,transition:'continue',startState:previous.endState,
  firstFrameSource:'PREVIOUS_TAIL',firstFrameSourceCandidateId:330}]};
 await new Promise(resolve=>setImmediate(resolve));
 assert.match(textOf(view.host),/首帧来源 · 前镜实际末帧/);
 assert.equal(view.nodes().some(node=>node.tag==='summary'&&textOf(node).includes('查看同场前后镜')),false);
});
test('查看正片复用右侧播放器，返回镜头即卸载正片；合成全部视频有独立事件',async context=>{
 const prior=Object.getOwnPropertyDescriptor(globalThis,'ResizeObserver');Object.defineProperty(globalThis,'ResizeObserver',{configurable:true,value:class {observe(){} disconnect(){}}});context.after(()=>prior?Object.defineProperty(globalThis,'ResizeObserver',prior):delete globalThis.ResizeObserver);
 const calls=[],currentShots=shots.map((shot,index)=>({...shot,videoUrl:'/shot-'+index+'.mp4',videoAssetId:20+index}));
 const view=await mountComponent(context,Studio,{...base,shots:currentShots,composeReady:true,finishedFilm:{url:'/whole.mp4',title:'成片'},onCompose:()=>calls.push('compose')});
 const patchMedia=()=>view.nodes().filter(n=>n.tag==='video').forEach(n=>{n.pause=()=>{};n.load=()=>{};n.removeAttribute=()=>{};});patchMedia();
 assert.ok(button(view,'合成全部视频'));await click(button(view,'合成全部视频'));assert.deepEqual(calls,['compose']);
 assert.equal(view.nodes().some(n=>n.props['aria-label']==='完整正片'),false);
 await click(button(view,'查看正片'));assert.equal(view.nodes().find(n=>n.props['aria-label']==='完整正片').props.src,'/whole.mp4');
 assert.equal(view.nodes().some(n=>n.props.role==='dialog'),false);
 await click(view.nodes().find(n=>n.props['aria-label']==='选择分镜 1'));
 assert.equal(view.nodes().some(n=>n.props['aria-label']==='完整正片'),false);
 patchMedia();assert.ok(button(view,'查看正片'));assert.doesNotMatch(textOf(view.host),/导入前的生成记录/);
});

test('默认页面直接显示12/28的剩余镜头和失败重试入口，成功片段不加入重试',async context=>{
 const rows=partialShots(),calls=[];
 const view=await mountComponent(context,Studio,{...base,shots:rows,queueFailedIds:rows.slice(12).map(shot=>shot.id),queueStage:'video',
  'onGenerate-range':value=>calls.push(value),onPublish:()=>calls.push('publish')});
 assert.deepEqual(calls,[]);assert.ok(button(view,'高级编辑'));assert.match(textOf(view.host),/12 \/ 28 镜已生成/);assert.match(textOf(view.host),/16 镜待重试/);
 assert.ok(button(view,'继续生成剩余 16 镜'));await click(button(view,'重试失败镜头 16'));
 assert.deepEqual(calls,[{stage:'video',shotIds:rows.slice(12).map(shot=>shot.id),skipExisting:true,retryFailed:true}]);
 assert.equal(view.nodes().filter(node=>node.props['data-state']==='done').length,12);
 assert.equal(view.nodes().filter(node=>node.props['data-state']==='failed').length,16);
 assert.equal(view.nodes().some(node=>node.props.role==='dialog'),false);
});

test('首帧未交付时说明是哪一镜，重试只选择失败镜头',async context=>{
 const rows=partialShots().slice(11,14),failed=rows[1],calls=[];
 const view=await mountComponent(context,Studio,{...base,shots:rows,queueFailedIds:[failed.id],queueStage:'video',
  queueFailure:{shotId:failed.id,stage:'image',state:'FAILED',errorCode:'MEDIA_RECONCILIATION_EXPIRED',message:'未交付的结果已自动结束并释放积分'},
  'onGenerate-range':value=>calls.push(value)});
 assert.match(textOf(view.host),/第 02 镜首帧未交付，原请求已结束并释放积分/);
 assert.match(textOf(view.host),/1 \/ 3 镜已生成/);
 await click(button(view,'重试失败镜头 1'));
 assert.deepEqual(calls,[{stage:'video',shotIds:[failed.id],skipExisting:true,retryFailed:true}]);
});

test('已交付素材可合成，预览暂缺时仍计入进度；旧完成状态不覆盖当前镜头',async context=>{
 const rows=Array.from({length:8},(_,index)=>({...shots[0],id:`shot-${index+1}`,order:index+1,videoAssetId:600+index}));
 const calls=[],view=await mountComponent(context,Studio,{...base,shots:rows,queueStatus:'全部镜头视频已交付',composeReady:true,
  onCompose:()=>calls.push('compose'),onPublish:()=>calls.push('publish')});
 assert.match(textOf(view.host),/8 \/ 8 镜已生成/);
 assert.match(textOf(view.host),/全部镜头视频已交付/);
 assert.equal(button(view,'一键生成视频'),undefined);
 await click(button(view,'合成全部视频'));
 await click(view.nodes().find(node=>node.props['aria-label']==='显示分镜视频'));
 assert.match(textOf(view.host),/本镜视频已交付，暂无预览/);
 assert.equal(view.nodes().some(node=>node.tag==='video'),false);

 view.props.value={...view.props.value,shots:rows.map(shot=>({...shot,videoAssetId:undefined})),composeReady:false};
 await new Promise(resolve=>setImmediate(resolve));
 assert.match(textOf(view.host),/0 \/ 8 镜已生成/);
 assert.doesNotMatch(textOf(view.host),/全部镜头视频已交付/);
 assert.equal(button(view,'合成全部视频').props.disabled,true);
 assert.ok(button(view,'一键生成视频'));
 assert.deepEqual(calls,['compose']);
});

test('结果待核实优先免费找回，不出现付费失败重试，当前未完成镜头也能核实',async context=>{
 const rows=partialShots(),calls=[];
 const view=await mountComponent(context,Studio,{...base,shots:rows,queueFailedIds:rows.slice(12).map(shot=>shot.id),queueRecoverable:true,
  'onRecover-queue':()=>calls.push('recover'),'onGenerate-range':()=>calls.push('retry'),'onGenerate-shot':()=>calls.push('generate')});
 assert.match(textOf(view.host),/16 镜待核实/);assert.equal(button(view,'重试失败镜头 16'),undefined);
 assert.ok(button(view,'核实并找回结果'));await click(button(view,'核实并找回结果'));assert.deepEqual(calls,['recover']);
 await click(view.nodes().find(node=>node.props['aria-label']==='选择分镜 13'));
 await click(button(view,'核实本镜头结果'));assert.deepEqual(calls,['recover','recover']);
 await click(button(view,'高级编辑'));assert.equal(button(view,'重试失败视频 16'),undefined);assert.equal(button(view,'重试失败首帧 16'),undefined);
 assert.equal(view.nodes().some(node=>node.props.role==='dialog'),false);
});

test('核实进行中禁止重复找回和重新生成，旧按钮回调也检查当前状态',async context=>{
 const rows=partialShots(),calls=[];
 const view=await mountComponent(context,Studio,{...base,shots:rows,queueRecoverable:true,'onRecover-queue':()=>calls.push('recover'),onPublish:()=>calls.push('publish')});
 const recover=button(view,'核实并找回结果'),publish=button(view,'继续生成剩余 16 镜');
 view.props.value={...view.props.value,queueRecovering:true};await new Promise(resolve=>setImmediate(resolve));
 assert.equal(button(view,'正在核实原结果…').props.disabled,true);assert.equal(button(view,'继续生成剩余 16 镜').props.disabled,true);
 recover.props.onClick();publish.props.onClick();assert.deepEqual(calls,[]);
});

test('暂停队列里的失败镜头能直接重试，只有执行中的排队镜头才禁用',async context=>{
 const calls=[],id=shots[0].id;
 const view=await mountComponent(context,Studio,{...base,queuePending:true,queueBusy:false,queueFailedIds:[id],queuedShotIds:[id],
  'onGenerate-shot':(shot,stage)=>calls.push([shot.id,stage])});
 assert.equal(button(view,'重试本镜头视频').props.disabled,false);await click(button(view,'重试本镜头视频'));assert.deepEqual(calls,[[id,'video']]);
 view.props.value={...view.props.value,queueBusy:true};await new Promise(resolve=>setImmediate(resolve));
 assert.equal(button(view,'已加入任务队列').props.disabled,true);
});
