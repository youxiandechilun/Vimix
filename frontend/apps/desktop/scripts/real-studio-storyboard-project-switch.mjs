/** Bounded real-client acceptance: submit one storyboard, leave its project,
 * wait for that server task, then return and apply through the restored flow.
 * --execute is mandatory. Uses an existing login and the configured text model.
 * No supplier calls, SQL writes, desktop input, images, videos or task retries.
 */
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';
import {ref,nextTick} from 'vue';
import {componentServer} from '../tests/helpers/component-host.mjs';
import {mountComposableHost} from '../tests/helpers/composable-host.mjs';
import {positiveId,existingSessionToken,assertExpectedOwner,requireExecution,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-storyboard-project-switch.mjs <projectId> <otherProjectId> [ownerId] --execute');

requireExecution();
const projectId=positiveId(process.argv[2],'target project ID'),otherProjectId=positiveId(process.argv[3],'other project ID'),ownerId=positiveId(process.argv[4]??process.env.VIMIX_EXPECTED_USER_ID,'owner ID');
assert.ok(Number.isSafeInteger(projectId)&&projectId>0&&Number.isSafeInteger(otherProjectId)&&otherProjectId>0&&otherProjectId!==projectId);
const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..');
const token=existingSessionToken();
assert.ok(token);
const clone=value=>JSON.parse(JSON.stringify(value));
const hash=value=>createHash('sha256').update(JSON.stringify(value)).digest('hex');
const safe=value=>String(value??'').replace(/https?:\/\/\S+/g,'[URL]').slice(0,500);
const storage=new Map(),cleanup=[],requests=[];
const summary={projectId,otherProjectId,ownerId,startedAt:new Date().toISOString(),requests,quoteCount:0,runCount:0,applyCount:0,imageStartCount:0};
const originalFetch=globalThis.fetch,previousStorage=globalThis.localStorage;
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
let authorSnapshot,signature,host,server;
function unchangedAuthors(document){
  assert.equal(document.script,authorSnapshot.script,'The author script must remain unchanged');
  assert.equal(hash(document.settings),hash(authorSnapshot.settings),'The authored project settings must remain unchanged');
  assert.deepEqual(document.assets.map(signature),authorSnapshot.assets.map(signature),'All six authored settings and owned bindings must remain unchanged');
}
globalThis.fetch=async(input,options={})=>{
  const url=new URL(String(input)),method=options.method??'GET',path=url.pathname;
  assert.equal(url.origin,'http://127.0.0.1:18080','Only the normal platform API is allowed');
  if(method==='POST'){
    const body=JSON.parse(options.body);
    if(path===`/api/v1/projects/${projectId}/studio/ai/quote`){
      assert.equal(++summary.quoteCount,1,'Only one real text quote is authorized');assert.equal(body.operation,'STORYBOARD');
      summary.textModelId=body.textModelId;summary.reasoningEffort=body.reasoningEffort;
    }else if(path===`/api/v1/projects/${projectId}/studio/ai`){
      assert.equal(++summary.runCount,1,'Only one real task submission is authorized');assert.equal(body.operation,'STORYBOARD');
      assert.equal(body.textModelId,summary.textModelId);summary.clientRequestId=body.clientRequestId;
    }else assert.fail(`Unexpected write ${method} ${path}`);
  }else if(method==='PUT'){
    assert.equal(path,`/api/v1/projects/${projectId}/studio`,'Only the target project may save its validated result');
    unchangedAuthors(JSON.parse(options.body).document);
  }else assert.equal(method,'GET','No deletes, cancellations or media generation are allowed');
  const start=Date.now(),response=await originalFetch(input,options);
  requests.push({method,path,status:response.status,elapsedMs:Date.now()-start});return response;
};
async function waitFor(predicate,label,timeout=20000){
  const until=Date.now()+timeout;
  while(Date.now()<until){await nextTick();if(predicate())return;await new Promise(resolve=>setTimeout(resolve,20));}
  assert.fail(label);
}
try{
  server=await componentServer(app,{hoistStatic:false});
  const {setToken,http}=await server.ssrLoadModule('/src/api/http.ts');setToken(token);
  assert.equal(assertExpectedOwner(await http.get('/api/v1/me')),ownerId);
  const initial=await http.get(`/api/v1/projects/${projectId}/studio`);
  const otherBefore=await http.get(`/api/v1/projects/${otherProjectId}/studio`);
  const {assetWorkflowSignature,hasFinishedAssetImage}=await server.ssrLoadModule('/src/creation/asset-workflow.ts');signature=assetWorkflowSignature;
  authorSnapshot=clone(initial.document);assert.equal(authorSnapshot.shots.length,0,'Target must have no prior shots');
  assert.equal(authorSnapshot.assets.length,6);assert.ok(authorSnapshot.assets.every(hasFinishedAssetImage));
  summary.before={revision:initial.revision,scriptSha256:hash(authorSnapshot.script),assets:authorSnapshot.assets.length,shots:0,
    otherRevision:otherBefore.revision,otherDocumentSha256:hash(otherBefore.document)};
  const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
  const {useStudioAi}=await server.ssrLoadModule('/src/composables/use-studio-ai.ts');
  const {useStudioSetupFlow}=await server.ssrLoadModule('/src/composables/use-studio-setup-flow.ts');
  const {withStoryboardBackup}=await server.ssrLoadModule('/src/creation/storyboard-workflow.ts');
  host=mountComposableHost({after:fn=>cleanup.push(fn)},()=>{
    const owner=ref(ownerId),id=ref(projectId),studio=useStudioDocument(id,owner);
    const ai=useStudioAi({ownerId:owner,projectId:id,revision:studio.revision,document:studio.document,save:studio.save,
      preferOriginalAssets:true,originalWorkflowOnly:true,pollIntervalMs:0,
      apply:async(application,job)=>{
        assert.equal(id.value,projectId);assert.equal(job.projectId,projectId);assert.equal(application.operation,'STORYBOARD');
        unchangedAuthors(studio.document.value);assert.ok(application.shots?.length,'A validated storyboard is required');
        studio.document.value={...withStoryboardBackup(studio.document.value),assets:application.assets,beats:application.beats,
          analysedScript:application.sourceScript,shots:application.shots,storyboardSourceScript:application.sourceScript,
          originalStoryboard:application.originalStoryboard,storyboardGroups:application.storyboardGroups};
        studio.document.value.calibrationRecords=[...(studio.document.value.calibrationRecords??[]).filter(record=>record.taskId!==job.taskId),
          {taskId:job.taskId,operation:job.operation,createdAt:job.updatedAt,sourceScript:job.sourceScript,warnings:[...application.warnings],
            shots:application.shots.map(shot=>({id:shot.id,title:shot.title,sceneName:shot.sceneName,sourceQuotes:[...new Set(shot.timeline.map(piece=>{
              const beat=application.beats.find(item=>item.id===piece.sourceBeatId);return beat?.text.slice(piece.sourceStart,piece.sourceEnd)||beat?.text||'';
            }).filter(Boolean))]}))}].slice(-3);
        unchangedAuthors(studio.document.value);assert.ok(await studio.save(),studio.error.value);summary.applyCount++;
      }});
    const images={running:ref(false),hasPending:ref(false),error:ref(''),
      start:async()=>{summary.imageStartCount++;assert.fail('Existing six setting images must not be regenerated');},
      resume:async()=>assert.fail('There is no pending image generation'),stop(){}};
    const flow=useStudioSetupFlow({ownerId:owner,projectId:id,document:studio.document,ready:studio.ready,ai,images,onReady(){},onError(){}});
    return{id,studio,ai,flow};
  });
  const {id,studio,ai,flow}=host.state;
  await waitFor(()=>studio.ready.value,'Target project did not load');unchangedAuthors(studio.document.value);
  console.log(JSON.stringify({phase:'SUBMIT_ONE_STORYBOARD',projectId,otherProjectId,revision:studio.revision.value}));
  const submission=flow.startStoryboard({planOnly:true,regenerate:true});
  await waitFor(()=>!!ai.activeJob.value?.taskId||!!flow.error.value||!!ai.error.value,'Text task was not accepted',60000);
  assert.ok(ai.activeJob.value?.taskId,flow.error.value||ai.error.value);const taskId=ai.activeJob.value.taskId;summary.taskId=taskId;
  const receipt=JSON.parse(storage.get(`vimix.studio.setup-flow.v1:${ownerId}:${projectId}`));assert.equal(receipt.taskId,taskId);
  id.value=otherProjectId;await submission;await waitFor(()=>studio.ready.value&&id.value===otherProjectId,'Other project did not load');
  assert.equal(studio.document.value.script,otherBefore.document.script);
  assert.deepEqual(studio.document.value.assets.map(signature),otherBefore.document.assets.map(signature));assert.equal(ai.activeJob.value,null);
  summary.taskAcceptedBeforeSwitch=true;console.log(JSON.stringify({phase:'AWAY_FROM_TARGET_PROJECT',taskId,currentProjectId:id.value}));
  let delivered,lastNotice=0;const until=Date.now()+650000;
  while(Date.now()<until){
    const job=await http.get(`/api/v1/projects/${projectId}/studio/ai/${taskId}`);
    if(['SUCCEEDED','FAILED','CANCELLED'].includes(job.status)){delivered=job;break;}
    if(Date.now()-lastNotice>20000){lastNotice=Date.now();console.log(JSON.stringify({phase:'BACKGROUND_TASK',taskId,status:job.status,currentProjectId:id.value}));}
    await new Promise(resolve=>setTimeout(resolve,2500));
  }
  assert.ok(delivered,'Original task did not reach a terminal state');summary.backendStatus=delivered.status;
  assert.equal(delivered.status,'SUCCEEDED',safe(delivered.errorMessage));assert.equal(summary.runCount,1);
  id.value=projectId;await waitFor(()=>studio.ready.value&&id.value===projectId,'Target did not reload');
  await flow.restorePending();await waitFor(()=>summary.applyCount===1||!!flow.error.value||!!ai.error.value,'Returned flow did not apply the original result',60000);
  assert.equal(summary.applyCount,1,flow.error.value||ai.error.value);assert.equal(flow.pending.value,false);
  assert.equal(ai.activeJob.value?.taskId,taskId);assert.equal(ai.appliedTaskIds.value.has(taskId),true);unchangedAuthors(studio.document.value);
  const final=await http.get(`/api/v1/projects/${projectId}/studio`),otherAfter=await http.get(`/api/v1/projects/${otherProjectId}/studio`);
  unchangedAuthors(final.document);assert.ok(final.document.shots.length>0);assert.equal(otherAfter.revision,otherBefore.revision);
  assert.equal(hash(otherAfter.document),hash(otherBefore.document));assert.equal(summary.quoteCount,1);assert.equal(summary.runCount,1);assert.equal(summary.imageStartCount,0);
  summary.after={revision:final.revision,shots:final.document.shots.length,assets:final.document.assets.length,
    otherRevision:otherAfter.revision,otherDocumentUnchanged:true,originalTaskApplied:true};summary.completed=true;
  console.log(JSON.stringify({phase:'COMPLETED',taskId,...summary.after,quoteCount:summary.quoteCount,runCount:summary.runCount}));
}catch(error){summary.failure=safe(error?.message??error);throw new Error(summary.failure);}
finally{
  for(const fn of cleanup.reverse())await fn();if(server)await server.close();globalThis.fetch=originalFetch;globalThis.localStorage=previousStorage;
  summary.finishedAt=new Date().toISOString();await writeFile(outputPath(root,`logs/real-studio-storyboard-project-switch-${projectId}.json`),JSON.stringify(summary,null,2));
}
