import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {effectScope,ref} from 'vue';
import {componentServer,settle} from './helpers/component-host.mjs';
const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {useStudioFilm,studioFilmSource}=await server.ssrLoadModule('/src/composables/use-studio-film.ts');
const {emptyStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
const plain=value=>JSON.parse(JSON.stringify(value));
const reversedKeys=value=>Array.isArray(value)?value.map(reversedKeys):value&&typeof value==='object'
  ?Object.fromEntries(Object.entries(value).reverse().map(([key,item])=>[key,reversedKeys(item)])):value;
const gate=()=>{let resolve;return{promise:new Promise(yes=>resolve=yes),resolve};};
const video=(id=51)=>({candidateId:id,kind:'VIDEO',status:'AVAILABLE',previewUrl:'/shot.mp4',isDev:false});
const composed={id:91,kind:'VIDEO',status:'AVAILABLE',url:'/whole.mp4',shotNo:null,shotId:null,isDev:false};
const task={id:70,taskType:'COMPOSE',status:'SUCCEEDED',isDev:false};
function setup(context,overrides={}){
  const storage=overrides.storage??new Map([['vimix.token','same-user']]);
  const prior=Object.getOwnPropertyDescriptor(globalThis,'localStorage');
  Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value)}});
  context.after(()=>prior?Object.defineProperty(globalThis,'localStorage',prior):delete globalThis.localStorage);
  const ownerId=ref(1),projectId=ref(8),ready=ref(overrides.ready??true),revision=ref(3),document=ref({...emptyStudio(),script:'柜台上的怀表',storyboardSourceScript:'柜台上的怀表',shots:[{id:'s1',order:1,durationSeconds:6,title:'怀表',visual:'递出怀表',timeline:[]}]});
  const videos=ref(overrides.videos??{}),calls={generate:0,compose:[],task:[],messages:[],save:0},scope=effectScope();
  let film;scope.run(()=>film=useStudioFilm({ownerId,projectId,ready,revision,document,videos,pollIntervalMs:60_000,
    save:async()=>{calls.save++;revision.value++;return true;},refresh:async()=>{},generate:async()=>{calls.generate++;if(overrides.generate)return overrides.generate({videos,document});videos.value.s1=video();return true;},
    transport:{compose:async(id,input)=>{calls.compose.push({id,input:plain(input)});return overrides.compose?overrides.compose(calls):task;},task:async(id)=>{calls.task.push(id);return task;},messages:async(id)=>{calls.messages.push(id);return overrides.messages?overrides.messages(calls):[{task:{...task,candidates:[composed]}}];}}
  }));context.after(()=>scope.stop());return{film,scope,storage,calls,ownerId,projectId,ready,revision,document,videos};
}
test('全片生成完成后平台按真实顺序合成，展示真实成片且再次点击不重复生成',async context=>{
  const state=setup(context);assert.equal(await state.film.start(),true);
  assert.equal(state.calls.generate,1);assert.equal(state.calls.compose.length,1);
  assert.deepEqual(state.calls.compose[0].input.items,[{shotId:'s1',candidateId:51}]);assert.equal(state.calls.compose[0].input.expectedRevision,4);
  assert.equal(state.film.result.value.id,91);assert.equal(await state.film.start(),true);assert.equal(state.calls.generate,1);assert.equal(state.calls.compose.length,1);
});
test('一键出片在独立镜自动生成首帧后继续合成',async context=>{
  const state=setup(context,{generate:async({document,videos})=>{
    Object.assign(document.value.shots[0],{firstFrameAssetId:73,firstFrameSource:'GENERATED',firstFrameUrl:'/generated.png'});
    videos.value.s1=video();
    return true;
  }});
  assert.equal(await state.film.start(),true,state.film.error.value);
  assert.equal(state.calls.generate,1);
  assert.deepEqual(state.calls.compose[0].input.items,[{shotId:'s1',candidateId:51}]);
  assert.equal(state.film.result.value.id,91);
});
test('部分镜头未交付不会拼不完整的视频，原生成进度保留',async context=>{
  const state=setup(context,{generate:async()=>false});assert.equal(await state.film.start(),false);
  assert.equal(state.calls.compose.length,0);assert.equal(state.film.result.value==null,true);
  assert.equal(JSON.parse(state.storage.get('vimix.studio.film.v1:1:8')).stage,'GENERATING');
});
test('合成提交响应未知继续只复用冻结key和body，不重做镜头',async context=>{
  const state=setup(context,{compose:calls=>{if(calls.compose.length===1)throw Error('response lost');return task;}});
  assert.equal(await state.film.start(),false);const request=state.calls.compose[0];assert.equal(await state.film.start(),true);
  assert.deepEqual(state.calls.compose[1],request);assert.equal(state.calls.generate,1);assert.equal(state.calls.save,1);
});
test('刷新后的合成读取原任务，不新建生成或合成请求',async context=>{
  const state=setup(context,{ready:false,storage:new Map([['vimix.token','same-user'],['vimix.studio.film.v1:1:8',JSON.stringify({version:1,source:'old',stage:'COMPOSING',taskId:70,request:{expectedRevision:3,idempotencyKey:'same-request',items:[{shotId:'s1',candidateId:51}]}})]])});
  state.ready.value=true;for(let i=0;i<10;i++)await settle();
  assert.deepEqual(state.calls.task,[70]);assert.equal(state.calls.generate,0);assert.equal(state.calls.compose.length,0);
});
test('付费视频生成期间修改剧本，原结果保留而不合成旧新混合片',async context=>{
  const waiting=gate(),state=setup(context,{generate:()=>waiting.promise});const operation=state.film.start();await settle();state.document.value.script='新剧本';waiting.resolve(true);
  assert.equal(await operation,false);assert.equal(state.calls.compose.length,0);assert.match(state.film.error.value,/分镜内容已更新/);
});
test('切换账号后的迟到合成响应不污染新用户结果或进度',async context=>{
  const waiting=gate(),state=setup(context,{compose:()=>waiting.promise});const operation=state.film.start();for(let i=0;i<5;i++)await settle();
  state.ownerId.value=2;waiting.resolve(task);assert.equal(await operation,false);assert.equal(state.film.result.value==null,true);assert.equal(state.storage.has('vimix.studio.film.v1:2:8'),false);
});
test('已有全部视频的合成重试不重新调用付费媒体',async context=>{
  const state=setup(context,{videos:{s1:video()},compose:calls=>calls.compose.length===1?{...task,status:'FAILED',errorMessage:'local compose error'}:task});
  assert.equal(await state.film.start(),false);assert.equal(await state.film.start(),true);assert.equal(state.calls.generate,0);
  assert.notEqual(state.calls.compose[0].input.idempotencyKey,state.calls.compose[1].input.idempotencyKey);
});
test('损坏的持久进度保留原文，禁止覆盖后发起另一条流程',async context=>{
  const raw='{broken',state=setup(context,{storage:new Map([['vimix.token','same-user'],['vimix.studio.film.v1:1:8',raw]])});
  assert.equal(state.film.storageBlocked.value,true);assert.equal(await state.film.start(),false);assert.equal(state.storage.get('vimix.studio.film.v1:1:8'),raw);assert.equal(state.calls.generate,0);
});
test('完成后更换实际首帧使原成片失效，继续按当前首帧生成新版本',async context=>{
  let sequence=50;const state=setup(context,{generate:async({videos})=>{videos.value.s1=video(++sequence);return true;}});
  assert.equal(await state.film.start(),true);state.document.value.shots[0].firstFrameAssetId=92;state.videos.value={};
  assert.equal(state.film.result.value==null,true);assert.equal(await state.film.start(),true);
  assert.equal(state.calls.generate,2);assert.equal(state.calls.compose.length,2);assert.equal(state.calls.compose[1].input.items[0].candidateId,52);
});
test('旧纯文本设置也区分手动首帧与自动产物，尾帧绑定不改变整片来源',context=>{
  const state=setup(context),document=state.document.value;
  document.settings.video={referenceMode:'text'};const text=studioFilmSource(document);
  Object.assign(document.shots[0],{firstFrameAssetId:73,firstFrameSource:'GENERATED'});
  assert.equal(studioFilmSource(document),text);
  document.shots[0].firstFrameSource='MANUAL';assert.notEqual(studioFilmSource(document),text);
  document.settings.video={referenceMode:'all',carryTail:true};Object.assign(document.shots[0],{sceneName:'修表店',characters:['沈知'],characterLooks:{},transition:'rebuild'});
  document.shots.push({...plain(document.shots[0]),id:'s2',order:2,transition:'continue',firstFrameAssetId:undefined});
  const before=studioFilmSource(document);document.shots[1].firstFrameAssetId=90;document.shots[1].firstFrameSource='PREVIOUS_TAIL';assert.equal(studioFilmSource(document),before);
  document.shots[0].firstFrameAssetId=74;assert.notEqual(studioFilmSource(document),before);
});
test('已完成成片刷新只读任务并获取新签名，绝不重新生成或沿用旧链接',async context=>{
  const original=setup(context);assert.equal(await original.film.start(),true);original.scope.stop();
  const state=setup(context,{storage:original.storage,ready:false,messages:()=>[{task:{...task,candidates:[{...composed,url:'/whole-new-signed.mp4'}]}}]});
  assert.equal(state.film.result.value==null,true);state.ready.value=true;for(let i=0;i<12;i++)await settle();
  assert.equal(state.film.result.value.url,'/whole-new-signed.mp4');assert.deepEqual(state.calls.task,[70]);assert.equal(state.calls.generate,0);assert.equal(state.calls.compose.length,0);
});

test('后端重排对象字段后重开旧v1成片，仍显示原候选且不重新生成或合成',async context=>{
  const original=setup(context);assert.equal(await original.film.start(),true);original.scope.stop();
  const key='vimix.studio.film.v1:1:8',saved=JSON.parse(original.storage.get(key));
  const source=JSON.parse(saved.source);delete source.firstFramePolicy;source.firstFrames=[73];
  saved.source=JSON.stringify(reversedKeys(source));original.storage.set(key,JSON.stringify(saved));
  const state=setup(context,{storage:original.storage,ready:false});
  Object.assign(state.document.value.shots[0],{firstFrameAssetId:73,firstFrameSource:'GENERATED'});
  state.ready.value=true;
  for(let i=0;i<12;i++)await settle();
  assert.equal(state.film.result.value.id,91);assert.deepEqual(state.calls.task,[70]);
  assert.equal(await state.film.start(),true);assert.equal(state.calls.generate,0);assert.equal(state.calls.compose.length,0);
  state.document.value.shots[0].visual='不同的动作';assert.equal(state.film.result.value,null);
});

test('旧v1待核合成遇字段顺序变化仍只读原任务，冻结请求键和输入不变',async context=>{
  const original=setup(context,{compose:()=>{throw Error('response lost');}});assert.equal(await original.film.start(),false);original.scope.stop();
  const key='vimix.studio.film.v1:1:8',saved=JSON.parse(original.storage.get(key)),request=plain(saved.request);
  const source=JSON.parse(saved.source);delete source.firstFramePolicy;
  saved.source=JSON.stringify(reversedKeys(source));saved.taskId=70;original.storage.set(key,JSON.stringify(saved));
  const state=setup(context,{storage:original.storage,ready:false});state.ready.value=true;
  for(let i=0;i<12;i++)await settle();
  assert.equal(state.film.result.value.id,91);assert.deepEqual(state.calls.task,[70]);
  assert.equal(state.calls.generate,0);assert.equal(state.calls.compose.length,0);
  assert.deepEqual(JSON.parse(state.storage.get(key)).request,request);
});

test('仅合成缺少片段时不调用付费生成，已有视频则按顺序合成',async context=>{
 const missing=setup(context);assert.equal(await missing.film.composeOnly(),false);assert.equal(missing.calls.generate,0);assert.equal(missing.calls.compose.length,0);assert.match(missing.film.error.value,/缺少/);
 const complete=setup(context,{videos:{s1:video()}});assert.equal(await complete.film.composeOnly(),true);assert.equal(complete.calls.generate,0);assert.equal(complete.calls.compose.length,1);assert.deepEqual(complete.calls.compose[0].input.items,[{shotId:'s1',candidateId:51}]);
});
test('已有素材片段直接合成，保留真实assetId且不触发付费生成',async context=>{
 const state=setup(context);state.document.value.shots[0].videoAssetId=77;state.document.value.shots[0].videoUrl='/imported.mp4';
 assert.equal(await state.film.composeOnly(),true);assert.equal(state.calls.generate,0);
 assert.deepEqual(state.calls.compose[0].input.items,[{shotId:'s1',assetId:77}]);
 state.document.value.shots[0].videoAssetId=78;assert.equal(state.film.result.value,null);
 assert.equal(await state.film.composeOnly(),true);assert.deepEqual(state.calls.compose[1].input.items,[{shotId:'s1',assetId:78}]);
});

test('全片目标不匹配时单独合成和整片生成均不提交，也不覆盖原日志',async context=>{
 const state=setup(context,{videos:{s1:video()}});state.document.value.settings.targetDurationSeconds=12;
 const before=state.storage.get('vimix.studio.film.v1:1:8');
 assert.equal(await state.film.composeOnly(),false);assert.match(state.film.error.value,/12 秒.*6 秒/);
 assert.equal(await state.film.start(),false);assert.equal(state.calls.generate,0);assert.equal(state.calls.compose.length,0);
 assert.equal(state.storage.get('vimix.studio.film.v1:1:8'),before);
 state.document.value.settings.targetDurationSeconds=6;assert.equal(await state.film.composeOnly(),true);
});

test('旧已完成成片可继续只读观看，即使当前全片目标已改也不自动重做',async context=>{
 const original=setup(context);assert.equal(await original.film.start(),true);original.scope.stop();
 const state=setup(context,{storage:original.storage,ready:false});state.document.value.settings.targetDurationSeconds=12;
 state.ready.value=true;for(let i=0;i<12;i++)await settle();
 assert.equal(state.film.result.value.id,91);assert.equal(await state.film.start(),true);
 assert.equal(state.calls.generate,0);assert.equal(state.calls.compose.length,0);assert.deepEqual(state.calls.task,[70,70]);
});
