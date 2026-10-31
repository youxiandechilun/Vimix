/** Real platform recovery acceptance. Only original-result recovery, reads and
 * local composition are permitted. Credentials remain in process memory. */
import assert from 'node:assert/strict';
import {writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';
import {effectScope,ref} from 'vue';
import {componentServer,settle} from '../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,requireExecution,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-result-recovery.mjs <projectId> <taskId> --execute');
const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..');
const projectId=Number(process.argv[2]),taskId=Number(process.argv[3]);
requireExecution();
assert.ok(Number.isSafeInteger(projectId)&&projectId>0&&Number.isSafeInteger(taskId)&&taskId>0);
assert.ok(process.env.VIMIX_EXISTING_SESSION_TOKEN);
const storage=new Map(),requests=[],summary={projectId,taskId,requests};
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
const original=globalThis.fetch;
globalThis.fetch=async(input,options={})=>{
  const url=new URL(String(input)),method=options.method??'GET';
  const allowedPost=[`/api/v1/tasks/${taskId}/recover-results`,`/api/v1/projects/${projectId}/studio/compose`];
  assert.equal(url.origin,'http://127.0.0.1:18080');
  assert.ok(method==='GET'||method==='POST'&&allowedPost.includes(url.pathname),'Paid generation and project mutations are forbidden');
  const started=Date.now(),response=await original(input,options);
  requests.push({method,path:url.pathname,status:response.status,elapsedMs:Date.now()-started});
  return response;
};
const server=await componentServer(app,{hoistStatic:false}),scope=effectScope();
try{
  const {http,setToken}=await server.ssrLoadModule('/src/api/http.ts');setToken(existingSessionToken());
  const {accountApi,workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
  const profile=await accountApi.profile();assertExpectedOwner(profile);
  const record=await http.get(`/api/v1/projects/${projectId}/studio`);
  const {readStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
  const {studioVideoInput}=await server.ssrLoadModule('/src/creation/studio-video-input.ts');
  const {useStudioResultRecovery}=await server.ssrLoadModule('/src/composables/use-studio-result-recovery.ts');
  const {useStudioFilm}=await server.ssrLoadModule('/src/composables/use-studio-film.ts');
  const document=ref(readStudio(record.document)),owner=ref(profile.id),project=ref(projectId),ready=ref(true),revision=ref(record.revision);
  const tasks=ref([]),videos=ref({});let plan;
  async function refresh(){
    const messages=await workbenchApi.studioMessages(projectId);
    tasks.value=messages.flatMap(message=>[message.task,message.chatTask]).filter(Boolean);
    const task=tasks.value.find(task=>task.id===taskId);assert.ok(task);assert.equal(task.isDev,false);
    if(plan){
      const output={};for(let index=0;index<plan.shots.length;index++){
        const remote=plan.shots[index],local=document.value.shots[index];
        const found=task.candidates.filter(c=>c.shotId===remote.id&&c.kind==='VIDEO'&&!c.isDev&&c.url&&['AVAILABLE','SAVED'].includes(c.status)).sort((a,b)=>b.id-a.id)[0];
        if(found)output[local.id]={candidateId:found.id,planVersionId:plan.plan.id,shotId:remote.id,kind:'VIDEO',status:found.status,previewUrl:found.url,isDev:false,expiresAt:found.expiresAt};
      }videos.value=output;
    }
    return messages;
  }
  await refresh();const task=tasks.value.find(task=>task.id===taskId);assert.ok(task.canRecoverResult||task.recoveryInProgress||task.recoveredResultCount);
  plan=await workbenchApi.plan(task.planVersionId);assert.equal(plan.plan.projectId,projectId);
  assert.equal(plan.shots.length,document.value.shots.length);
  for(let index=0;index<plan.shots.length;index++){
    const input=studioVideoInput(document.value,document.value.shots[index]);
    assert.equal(plan.shots[index].prompt,input.prompt,'Current storyboard must still match the original task');
    assert.equal(plan.shots[index].durationMs,input.durationSeconds*1000);
  }
  await refresh();summary.before={delivered:Object.keys(videos.value).length,total:document.value.shots.length,revision:revision.value};
  const eligible=ref(new Set([taskId]));let recovery,film;
  scope.run(()=>{
    recovery=useStudioResultRecovery({ownerId:owner,projectId:project,ready,tasks,eligibleTaskIds:eligible,refresh});
    film=useStudioFilm({ownerId:owner,projectId:project,ready,document,revision,videos,pollIntervalMs:500,
      save:async()=>{const latest=await http.get(`/api/v1/projects/${projectId}/studio`);assert.equal(latest.revision,revision.value);assert.equal(JSON.stringify(latest.document),JSON.stringify(record.document));return true;},
      generate:async()=>{throw Error('Paid generation forbidden');},refresh});
  });
  console.log(JSON.stringify({phase:'ORIGINAL_RECOVERY_STARTED',...summary.before}));
  // A live client may already be downloading this same task. Observe its lease
  // rather than admitting a second recovery while that operation is running.
  for(let until=Date.now()+120000,last=0;tasks.value.find(task=>task.id===taskId)?.recoveryInProgress&&Date.now()<until;){
    await new Promise(resolve=>setTimeout(resolve,2000));await refresh();
    if(Date.now()-last>15000){last=Date.now();console.log(JSON.stringify({phase:'OBSERVING_ORIGINAL_DOWNLOAD',delivered:Object.keys(videos.value).length,total:document.value.shots.length}));}
  }
  if(Object.keys(videos.value).length<document.value.shots.length&&!tasks.value.find(task=>task.id===taskId)?.recoveryInProgress)summary.recoveryCompleted=await recovery.attemptAutomatic();
  await refresh();
  summary.after={delivered:Object.keys(videos.value).length,total:document.value.shots.length,recoveryBlocked:recovery.blocked.value,status:recovery.status.value,error:recovery.error.value};
  console.log(JSON.stringify({phase:'ORIGINAL_RECOVERY_CHECKED',...summary.after}));
  await writeFile(outputPath(root,'logs/real-studio-result-recovery.json'),JSON.stringify(summary,null,2));
  if(Object.keys(videos.value).length===document.value.shots.length){
    await film.composeOnly();
    for(let until=Date.now()+120000;!film.result.value&&Date.now()<until&&!film.error.value;){await settle();await new Promise(resolve=>setTimeout(resolve,500));}
    assert.ok(film.result.value,film.error.value||film.status.value);
    const receipt=JSON.parse(storage.get(`vimix.studio.film.v1:${profile.id}:${projectId}`));
    summary.composition={taskId:receipt.taskId,clips:receipt.request.items.length,available:!!film.result.value.url};
    const playback=await fetch(new URL(film.result.value.url,'http://127.0.0.1:18080'),{headers:{Range:'bytes=0-4095'}});
    assert.ok(playback.ok);const reader=playback.body.getReader(),first=await reader.read();await reader.cancel();
    assert.ok(first.value?.byteLength);summary.composition.playback={status:playback.status,contentType:playback.headers.get('content-type'),readBytes:first.value.byteLength};
    console.log(JSON.stringify({phase:'COMPOSED',...summary.composition}));
  }
  await writeFile(outputPath(root,'logs/real-studio-result-recovery.json'),JSON.stringify(summary,null,2));
}finally{scope.stop();await server.close();globalThis.fetch=original;}
