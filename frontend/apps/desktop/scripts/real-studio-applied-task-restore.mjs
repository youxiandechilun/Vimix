/** Read-only real-data acceptance of an obsolete terminal local flow against a
 * newer task already applied to the synchronized server document. Old local
 * flow/receipt are isolated regression fixtures, never desktop storage writes.
 */
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';
import {ref,computed,nextTick,markRaw} from 'vue';
import {componentServer,mountComponent,textOf} from '../tests/helpers/component-host.mjs';
import {mountComposableHost} from '../tests/helpers/composable-host.mjs';
import {positiveId,existingSessionToken,assertExpectedOwner,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-applied-task-restore.mjs <projectId> <oldTaskId> <appliedTaskId> [ownerId]');

const projectId=positiveId(process.argv[2],'project ID'),oldTaskId=positiveId(process.argv[3],'old task ID'),appliedTaskId=positiveId(process.argv[4],'applied task ID'),ownerId=positiveId(process.argv[5]??process.env.VIMIX_EXPECTED_USER_ID,'owner ID');
for(const id of [projectId,oldTaskId,appliedTaskId])assert.ok(Number.isSafeInteger(id)&&id>0);
assert.ok(appliedTaskId>oldTaskId);
const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..');
const token=existingSessionToken();
const cleanup=[],requests=[],storage=new Map(),hash=value=>createHash('sha256').update(JSON.stringify(value)).digest('hex');
const originalFetch=globalThis.fetch,previousStorage=globalThis.localStorage;
const summary={projectId,oldTaskId,appliedTaskId,startedAt:new Date().toISOString(),requests,applyCount:0,newStageCount:0,completed:false};
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
globalThis.fetch=async(input,options={})=>{
  const url=new URL(String(input)),method=options.method??'GET';assert.equal(url.origin,'http://127.0.0.1:18080');assert.equal(method,'GET','Restoring an already applied task must only read');
  const start=Date.now(),response=await originalFetch(input,options);requests.push({method,path:url.pathname,status:response.status,elapsedMs:Date.now()-start});return response;
};
const server=await componentServer(app,{hoistStatic:false});
try{
  const {setToken,http}=await server.ssrLoadModule('/src/api/http.ts');setToken(token);assert.equal(assertExpectedOwner(await http.get('/api/v1/me')),ownerId);
  const record=await http.get(`/api/v1/projects/${projectId}/studio`),old=await http.get(`/api/v1/projects/${projectId}/studio/ai/${oldTaskId}`),applied=await http.get(`/api/v1/projects/${projectId}/studio/ai/${appliedTaskId}`);
  assert.equal(old.status,'FAILED');assert.equal(applied.status,'SUCCEEDED');assert.equal(old.operation,'STORYBOARD');assert.equal(applied.operation,'STORYBOARD');
  assert.equal(old.sourceScript,record.document.script);assert.equal(applied.sourceScript,record.document.script);assert.ok(record.document.shots.length>0);
  assert.ok(record.document.calibrationRecords.some(item=>item.taskId===appliedTaskId&&item.operation===applied.operation&&item.sourceScript===applied.sourceScript));
  const key=`vimix.studio.setup-flow.v1:${ownerId}:${projectId}`;
  storage.set(key,JSON.stringify({version:1,flow:'STORYBOARD',stage:'BOARD',sourceScript:old.sourceScript,taskId:oldTaskId,state:'PAUSED',waitingForStart:false}));
  // Prices are inert type-valid fixture fields: no quote, authorization or
  // request replay is allowed. Actual task ownership/source/model IDs are read.
  const request={operation:old.operation,textModelId:old.textModelId,priceVersionId:old.priceVersionId,reasoningEffort:'high',maxPoints:50,
    expectedRevision:old.sourceRevision,clientRequestId:old.clientRequestId};
  storage.set(`vimix.studio.ai.v1:${ownerId}:${projectId}`,JSON.stringify({request,taskId:oldTaskId,sourceScript:old.sourceScript,
    quote:{operation:old.operation,textModelId:old.textModelId,priceVersionId:old.priceVersionId,reasoningEffort:'high',maxPoints:50,modelName:'既有任务',isDev:false,
      rateUncachedInput:0,rateOutput:0,rateCacheRead:0,rateCacheWrite:0}}));
  const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
  const {useStudioAi}=await server.ssrLoadModule('/src/composables/use-studio-ai.ts');
  const {useStudioSetupFlow}=await server.ssrLoadModule('/src/composables/use-studio-setup-flow.ts');
  const Progress=(await server.ssrLoadModule('/src/components/studio/StudioTaskProgress.vue')).default;
  const host=mountComposableHost({after:fn=>cleanup.push(fn)},()=>{
    const owner=ref(ownerId),id=ref(projectId),studio=useStudioDocument(id,owner);
    const ai=useStudioAi({ownerId:owner,projectId:id,revision:studio.revision,document:studio.document,save:studio.save,preferOriginalAssets:true,originalWorkflowOnly:true,pollIntervalMs:0,
      apply:async()=>{summary.applyCount++;assert.fail('A saved application must not be applied again');}});
    const images={running:ref(false),hasPending:ref(false),error:ref(''),start:async()=>{summary.newStageCount++;assert.fail('No new image stage');},resume:async()=>assert.fail('No pending image stage'),stop(){}};
    const flow=useStudioSetupFlow({ownerId:owner,projectId:id,document:studio.document,ready:studio.ready,
      restorationReady:computed(()=>studio.ready.value&&!studio.dirty.value&&!studio.saving.value&&!studio.conflict.value),ai,images,onReady(){}});
    return{studio,ai,flow};
  });
  for(const until=Date.now()+20000;!host.state.studio.ready.value&&Date.now()<until;){await nextTick();await new Promise(resolve=>setTimeout(resolve,20));}
  assert.ok(host.state.studio.ready.value,host.state.studio.error.value);await host.state.flow.restorePending();await nextTick();
  const {studio,ai,flow}=host.state;
  assert.equal(ai.activeJob.value?.taskId,appliedTaskId);assert.equal(ai.activeJob.value?.status,'SUCCEEDED');assert.ok(ai.appliedTaskIds.value.has(appliedTaskId));
  assert.equal(flow.pending.value,false);assert.equal(flow.error.value,'');assert.equal(ai.error.value,'');assert.equal(ai.resultError.value,'');
  assert.equal(JSON.parse(storage.get(key)).stage,'READY');assert.ok(ai.recentJobs.value.some(job=>job.taskId===oldTaskId&&job.status==='FAILED'));
  const ui=await mountComponent({after:fn=>cleanup.push(fn)},Progress,{ai:markRaw(ai),activity:[],pipelineRunning:false,pipelinePending:false,pipelineStatus:'',flowStatus:''});
  const progressText=textOf(ui.host);assert.match(progressText,/已完成并应用/);assert.doesNotMatch(progressText,/生成失败|重试生成分镜|结构或原文校验|请先核实已有AI任务/);
  const after=await http.get(`/api/v1/projects/${projectId}/studio`);assert.equal(after.revision,record.revision);assert.equal(hash(after.document),hash(record.document));
  assert.equal(summary.applyCount,0);assert.equal(summary.newStageCount,0);assert.equal(studio.revision.value,record.revision);
  summary.source={revision:record.revision,shots:record.document.shots.length,documentSha256:hash(record.document),oldStatus:old.status,
    appliedStatus:applied.status,fixture:'isolated terminal old flow and inert receipt; no desktop storage changes'};
  summary.after={activeTaskId:ai.activeJob.value.taskId,applied:true,pending:false,flowStage:'READY',progressText,oldFailureRetainedInHistory:true,documentAndRevisionUnchanged:true};
  summary.completed=true;console.log(JSON.stringify({completed:true,projectId,oldTaskId,activeTaskId:appliedTaskId,revision:record.revision,shots:record.document.shots.length,requests:requests.length,allReads:true}));
}catch(error){summary.failure=String(error?.message??error).slice(0,600);throw error;}
finally{
  for(const fn of cleanup.reverse())await fn();await server.close();globalThis.fetch=originalFetch;globalThis.localStorage=previousStorage;
  summary.finishedAt=new Date().toISOString();await writeFile(outputPath(root,`logs/real-studio-applied-task-restore-${projectId}.json`),JSON.stringify(summary,null,2));
}
