/** Actual account/API/FFmpeg acceptance. No desktop input and no model generation. */
import assert from 'node:assert/strict';
import {writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';
import {createHash} from 'node:crypto';
import {effectScope,ref} from 'vue';
import {createRouter,createMemoryHistory} from 'vue-router';
import {componentServer,mountComponent,click,textOf,settle} from '../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,requireExecution,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-video-controls.mjs <projectId> [--compose --execute]');
const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..');
const id=Number(process.argv[2]);assert.ok(Number.isSafeInteger(id)&&id>0);
if(process.argv.includes('--compose'))requireExecution();
assert.ok(process.env.VIMIX_EXISTING_SESSION_TOKEN);
const storage=new Map();globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
const original=globalThis.fetch,requests=[],summary={projectId:id,requests};
globalThis.fetch=async(input,options={})=>{
 const url=new URL(String(input)),method=options.method??'GET';assert.equal(url.origin,'http://127.0.0.1:18080');
 assert.ok(method==='GET'||method==='POST'&&url.pathname===`/api/v1/projects/${id}/studio/compose`,'Only real reads and local composition permitted');
 const response=await original(input,options);requests.push({method,path:url.pathname,status:response.status});return response;
};
const server=await componentServer(app,{hoistStatic:false}),scope=effectScope(),cleanup=[];
try{
 const {setToken,http}=await server.ssrLoadModule('/src/api/http.ts');setToken(existingSessionToken());
 const {accountApi,workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts'),profile=await accountApi.profile();assertExpectedOwner(profile);
 const record=await http.get(`/api/v1/projects/${id}/studio`);
 const {readStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
 const document=ref(readStudio(record.document)),project=ref(id),owner=ref(profile.id),revision=ref(record.revision),ready=ref(true),videos=ref({});
 const {useStudioFilm}=await server.ssrLoadModule('/src/composables/use-studio-film.ts');
 const {useStudioFinishedFilm}=await server.ssrLoadModule('/src/composables/use-studio-finished-film.ts');
 let film,saved;scope.run(()=>{
  saved=useStudioFinishedFilm(project,owner);
  film=useStudioFilm({ownerId:owner,projectId:project,document,revision,ready,videos,pollIntervalMs:300,
   save:async()=>{const current=await http.get(`/api/v1/projects/${id}/studio`);assert.equal(current.revision,revision.value);return true;},
   generate:async()=>{throw Error('Paid generation forbidden in composition acceptance');},refresh:async()=>{}});
 });
 for(let until=Date.now()+15000;!saved.result.value&&Date.now()<until;){await settle();await new Promise(resolve=>setTimeout(resolve,20));}
 assert.ok(saved.result.value,'Previously composed film must be discoverable');summary.originalFilmAvailable=true;
 const playback=await original(new URL(saved.result.value.url,'http://127.0.0.1:18080'),{headers:{Range:'bytes=0-4095'}});
 assert.ok(playback.ok);const reader=playback.body.getReader(),first=await reader.read();await reader.cancel();assert.ok(first.value?.byteLength);
 summary.playback={status:playback.status,contentType:playback.headers.get('content-type'),readBytes:first.value.byteLength};
 if(process.argv.includes('--compose')){
  const start=Date.now();await film.composeOnly();
  for(let until=Date.now()+60000;!film.result.value&&Date.now()<until&&!film.error.value;){await settle();await new Promise(resolve=>setTimeout(resolve,100));}
  assert.ok(film.result.value,film.error.value||film.status.value);summary.compositionMs=Date.now()-start;summary.taskId=JSON.parse(storage.get(`vimix.studio.film.v1:${profile.id}:${id}`)).taskId;
  summary.sourceItems=JSON.parse(storage.get(`vimix.studio.film.v1:${profile.id}:${id}`)).request.items;
  const media=await original(film.result.value.url);assert.equal(media.status,200);const bytes=Buffer.from(await media.arrayBuffer());summary.output={bytes:bytes.length,sha256:createHash('sha256').update(bytes).digest('hex')};
 }
 globalThis.ResizeObserver=class{observe(){}disconnect(){}};
 const {studioVideoInput}=await server.ssrLoadModule('/src/creation/studio-video-input.ts');
 const actualVideos={};
 const messages=await workbenchApi.studioMessages(id);
 for(const task of messages.flatMap(message=>[message.task,message.chatTask]).filter(task=>task?.taskType==='GENERATE'&&task.planVersionId&&task.candidates.some(candidate=>candidate.kind==='VIDEO'))){
  const plan=await workbenchApi.plan(task.planVersionId);if(plan.shots.length!==document.value.shots.length)continue;
  if(!plan.shots.every((shot,index)=>shot.prompt===studioVideoInput(document.value,document.value.shots[index]).prompt))continue;
  for(const [index,remote] of plan.shots.entries()){
   const candidate=task.candidates.filter(candidate=>candidate.shotId===remote.id&&candidate.kind==='VIDEO'&&!candidate.isDev&&candidate.url&&['AVAILABLE','SAVED'].includes(candidate.status)).sort((a,b)=>b.id-a.id)[0];
   if(candidate)actualVideos[document.value.shots[index].id]={candidateId:candidate.id,planVersionId:plan.plan.id,shotId:remote.id,kind:'VIDEO',status:candidate.status,previewUrl:candidate.url,expiresAt:candidate.expiresAt,isDev:false};
  }
 }
 const router=createRouter({history:createMemoryHistory(),routes:[{path:'/studio/:projectId',component:{render:()=>null}}]});await router.push(`/studio/${id}`);
 const Studio=(await server.ssrLoadModule('/src/components/studio/StoryboardStudio.vue')).default;
 const view=await mountComponent({after:fn=>cleanup.push(fn)},Studio,{shots:document.value.shots,assets:document.value.assets,script:document.value.script,
  visualStyle:document.value.settings.visualStyle,durationSeconds:document.value.settings.durationSeconds,aspectRatio:document.value.settings.aspectRatio,
  valid:true,validationErrors:[],busy:false,stale:false,perShotGenerationEnabled:true,composeReady:true,generatedVideos:actualVideos,finishedFilm:film.result.value??saved.result.value},{plugins:[router]});
 const patchMedia=()=>view.nodes().filter(n=>n.tag==='video').forEach(n=>{n.pause=()=>{};n.load=()=>{};n.removeAttribute=()=>{};});patchMedia();
 assert.doesNotMatch(textOf(view.host),/导入前的生成记录/);
 const button=label=>view.nodes().find(n=>n.tag==='button'&&textOf(n).trim()===label);
 assert.equal(button('合成全部视频').props.disabled,false);assert.ok(button('生成本镜头视频'));
 await click(button('查看正片'));const output=view.nodes().find(n=>n.props['aria-label']==='完整正片');assert.ok(output);assert.equal(view.nodes().some(n=>n.props.role==='dialog'),false);
 summary.realComponent={composeAllEnabled:true,perShotButton:true,finalInRightPlayer:true,noSourceHistory:true,noOverlay:true,generatedClips:Object.keys(actualVideos).length,total:document.value.shots.length};
 await click(button('返回分镜'));patchMedia();
 await writeFile(outputPath(root,`logs/real-studio-video-controls-${id}.json`),JSON.stringify(summary,null,2));
 console.log(JSON.stringify({projectId:id,taskId:summary.taskId,compositionMs:summary.compositionMs,checks:summary.realComponent,output:summary.output,playback:summary.playback}));
}finally{for(const fn of cleanup.reverse())await fn();scope.stop();await server.close();globalThis.fetch=original;}
