import assert from 'node:assert/strict';
import {after,test} from 'node:test';
import {resolve} from 'node:path';
import {ref,nextTick} from 'vue';
import {componentServer} from './helpers/component-host.mjs';
import {mountComposableHost} from './helpers/composable-host.mjs';

const server=await componentServer(resolve(import.meta.dirname,'..'));after(()=>server.close());
const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
const {emptyStudio,readStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
const {studioFilmSource}=await server.ssrLoadModule('/src/composables/use-studio-film.ts');
const {originalEditorFingerprint}=await server.ssrLoadModule('/src/creation/original-storyboard-state.ts');
const {resizeCreationShot}=await server.ssrLoadModule('/src/creation/shot-editing.ts');
const {http}=await server.ssrLoadModule('/src/api/http.ts');
const {assetWorkflowSignature,assetWorkflowSignatureMatches}=await server.ssrLoadModule('/src/creation/asset-workflow.ts');
const {parseScreenplay,buildStoryboards}=await server.ssrLoadModule('/src/creation/algorithms.ts');
const expired=id=>`http://127.0.0.1:18080/api/v1/public/files/${id}?exp=1&sig=old`;
const futureExpiry=Math.floor(Date.now()/1000)+3600;
const fresh=id=>`http://127.0.0.1:18080/api/v1/public/files/${id}?exp=${futureExpiry}&sig=fresh`;
const settle=async()=>{await nextTick();await new Promise(done=>setImmediate(done));};
const wait=async predicate=>{for(let n=0;n<100&&!predicate();n++)await settle();assert.ok(predicate());};
const deferred=()=>{let resolve;return {promise:new Promise(done=>resolve=done),resolve};};
function document(url=expired(801)) {
  return {...emptyStudio(),assets:[{id:'person-a',kind:'character',name:'甲',description:'已固定的完整设定',assetId:71,imageUrl:url,imageSource:'GENERATED',identityLocked:true,
    mainReferenceAssetId:72,mainReferenceImageUrl:'blob:old-session',referenceAssetIds:[71],referenceImages:[url]}]};
}
function setup(context,{body=document(),getAsset}={}) {
  const prior=Object.getOwnPropertyDescriptor(globalThis,'localStorage'),storage=new Map([['vimix.token','owner-a']]);
  Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value)}});
  context.after(()=>prior?Object.defineProperty(globalThis,'localStorage',prior):delete globalThis.localStorage);
  const gets=[],puts=[];
  context.mock.method(http,'get',async path=>{gets.push(path);if(path.endsWith('/studio'))return {projectId:Number(path.split('/')[4]),revision:5,document:structuredClone(body),updatedAt:null};
    const id=Number(path.split('/').at(-1));return getAsset?getAsset(id):{asset:{id,assetType:'IMAGE',url:fresh(id)}};});
  context.mock.method(http,'put',async(...args)=>{puts.push(args);throw Error('unexpected write');});
  const project=ref(91),owner=ref(4),host=mountComposableHost(context,()=>useStudioDocument(project,owner));
  return {...host.state,project,owner,storage,gets,puts};
}

test('重新读取过期封面和上一会话blob时按素材ID恢复，不解锁设定、不写新版本或重复读取同一素材',async context=>{
  const original=document(),state=setup(context,{body:original});
  await wait(()=>state.document.value.assets[0]?.mainReferenceImageUrl===fresh(72));
  const asset=state.document.value.assets[0];
  assert.equal(asset.imageUrl,fresh(71));assert.equal(asset.referenceImages[0],fresh(71));
  assert.equal(asset.identityLocked,true);assert.equal(asset.description,original.assets[0].description);assert.equal(asset.assetId,71);
  assert.equal(state.gets.filter(path=>path==='/api/v1/assets/71').length,1);
  assert.equal(state.revision.value,5);assert.equal(state.dirty.value,false);assert.deepEqual(state.puts,[]);
  const saved=JSON.parse(state.storage.get('vimix.studio.v1:4:91'));assert.equal(saved.dirty,false);assert.equal(saved.document.assets[0].imageUrl,fresh(71));
});

test('仍有效的封面无需重新读取，素材不可用保留原绑定与记录，不触发生成',async context=>{
  const body=document(fresh(71));delete body.assets[0].mainReferenceAssetId;delete body.assets[0].mainReferenceImageUrl;
  const state=setup(context,{body});await wait(()=>state.ready.value);await settle();
  assert.deepEqual(state.gets,['/api/v1/projects/91/studio']);assert.deepEqual(state.puts,[]);
  const unavailable=setup(context,{getAsset:async()=>{throw Error('not available');}});await wait(()=>unavailable.ready.value);await settle();
  assert.equal(unavailable.document.value.assets[0].assetId,71);assert.equal(unavailable.document.value.assets[0].imageUrl,expired(801));
  assert.equal(unavailable.dirty.value,false);assert.deepEqual(unavailable.puts,[]);
});

test('刷新链接时用户已替换封面，迟到的原素材响应不能覆盖新选择',async context=>{
  const pending=deferred(),state=setup(context,{getAsset:()=>pending.promise});await wait(()=>state.gets.some(path=>path.startsWith('/api/v1/assets/')));
  state.document.value.assets[0].assetId=99;state.document.value.assets[0].imageUrl='new-user-selection';
  pending.resolve({asset:{id:71,assetType:'IMAGE',url:fresh(71)}});await settle();await settle();
  assert.equal(state.document.value.assets[0].assetId,99);assert.equal(state.document.value.assets[0].imageUrl,'new-user-selection');
});

test('账号切换后原账号封面响应不能更新新项目或新账号草稿',async context=>{
  const pending=deferred(),state=setup(context,{getAsset:()=>pending.promise});await wait(()=>state.gets.some(path=>path.startsWith('/api/v1/assets/')));
  state.storage.set('vimix.token','owner-b');state.owner.value=5;state.project.value=null;await settle();
  assert.equal(state.document.value.assets.length,0);
  pending.resolve({asset:{id:71,assetType:'IMAGE',url:fresh(71)}});await settle();await settle();
  assert.equal(state.document.value.assets.length,0);assert.equal(state.storage.get('vimix.studio.v1:5:new'),undefined);
});

test('受控首帧重开只换预览链接，原素材、来源与作者签名保持不变',async context=>{
  const script='场景：画室\n小安：你好。',parsed=parseScreenplay(script),body={...emptyStudio(),script,analysedScript:script,storyboardSourceScript:script,
    beats:parsed.beats,assets:parsed.assets,shots:buildStoryboards(parsed.beats)};
  Object.assign(body.shots[0],{firstFrameAssetId:73,firstFrameUrl:expired(803),firstFrameSignature:'a'.repeat(64),firstFrameSignatureVersion:2,firstFrameSource:'MANUAL'});
  const state=setup(context,{body});await wait(()=>state.document.value.shots[0]?.firstFrameUrl===fresh(73));
  const shot=state.document.value.shots[0];assert.equal(shot.firstFrameAssetId,73);assert.equal(shot.firstFrameSignature,'a'.repeat(64));assert.equal(shot.firstFrameSource,'MANUAL');
  assert.equal(state.dirty.value,false);assert.deepEqual(state.puts,[]);
});

test('导入视频素材改变合成来源，刷新预览地址不改变作者输入或伪造生成候选',async context=>{
  const script='场景：展厅\n观众：请看这里。',parsed=parseScreenplay(script),body={...emptyStudio(),script,analysedScript:script,storyboardSourceScript:script,
    beats:parsed.beats,assets:parsed.assets,shots:buildStoryboards(parsed.beats)};
  const baseline=studioFilmSource(body);
  const originalFingerprint=originalEditorFingerprint(body.shots);
  Object.assign(body.shots[0],{videoAssetId:74,videoUrl:expired(804),imageAssetId:75,imageUrl:expired(805)});
  assert.notEqual(studioFilmSource(body),baseline,'选用不同素材视频必须使旧合成失效');
  const boundSource=studioFilmSource(body);
  assert.equal(originalEditorFingerprint(body.shots),originalFingerprint);
  assert.equal(readStudio(body).shots[0].videoAssetId,74);
  for(const field of ['videoAssetId','imageAssetId'])assert.throws(()=>readStudio({...body,shots:[{...body.shots[0],[field]:-1}]}),/无效/);
  const state=setup(context,{body,getAsset:async id=>({asset:{id,assetType:id===74?'VIDEO':'IMAGE',url:fresh(id)}})});
  await wait(()=>state.document.value.shots[0]?.videoUrl===fresh(74)&&state.document.value.shots[0]?.imageUrl===fresh(75));
  const shot=state.document.value.shots[0];assert.equal(shot.videoAssetId,74);assert.equal(shot.imageAssetId,75);
  assert.equal(shot.videoCandidateId,undefined);assert.equal(shot.imageCandidateId,undefined);assert.equal(state.dirty.value,false);
  assert.equal(studioFilmSource(state.document.value),boundSource,'签名地址刷新不能使同一合成来源失效');assert.deepEqual(state.puts,[]);
  const edited=resizeCreationShot(shot,shot.durationSeconds+1);
  assert.equal(edited.videoAssetId,undefined);assert.equal(edited.imageAssetId,undefined);assert.equal(edited.videoUrl,undefined);assert.equal(edited.imageUrl,undefined);
  const framed=structuredClone(body);Object.assign(framed.shots[0],{firstFrameAssetId:76,firstFrameUrl:fresh(76),firstFrameSignature:'b'.repeat(64),firstFrameSignatureVersion:2,firstFrameSource:'MANUAL'});
  assert.notEqual(studioFilmSource(framed),baseline,'实际受控首帧仍必须改变生成作者输入');
});

test('镜头预览素材种类不匹配时不把图片当视频，仍保留原素材证据',async context=>{
  const script='场景：门口\n访客：早。',parsed=parseScreenplay(script),body={...emptyStudio(),script,analysedScript:script,storyboardSourceScript:script,
    beats:parsed.beats,assets:parsed.assets,shots:buildStoryboards(parsed.beats)};
  Object.assign(body.shots[0],{videoAssetId:74,videoUrl:expired(804)});
  const state=setup(context,{body});await wait(()=>state.ready.value);await settle();
  assert.equal(state.document.value.shots[0].videoUrl,expired(804));assert.equal(state.document.value.shots[0].videoAssetId,74);assert.deepEqual(state.puts,[]);
});

test('签名更新不使旧设定队列误判作者改动，真实换图、改设定及未绑定URL仍必须失效',()=>{
  const asset=document().assets[0],current=assetWorkflowSignature(asset);
  const historical=JSON.stringify({...JSON.parse(current),imageUrl:expired(801),mainReferenceImageUrl:'blob:old-session',referenceImages:[expired(801)]});
  const refreshed={...asset,imageUrl:fresh(71),mainReferenceImageUrl:fresh(72),referenceImages:[fresh(71)]};
  assert.equal(assetWorkflowSignature(refreshed),current);assert.equal(assetWorkflowSignatureMatches(refreshed,historical),true);
  assert.equal(assetWorkflowSignatureMatches({...refreshed,assetId:99},historical),false);
  assert.equal(assetWorkflowSignatureMatches({...refreshed,description:'用户新设定'},historical),false);
  const unbound={...asset,assetId:undefined};assert.notEqual(assetWorkflowSignature({...unbound,imageUrl:'different-url'}),assetWorkflowSignature(unbound));
});
