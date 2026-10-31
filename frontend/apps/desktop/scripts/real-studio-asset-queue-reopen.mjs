/** Read-only acceptance of a saved Studio document against an older 5/6 local
 * queue. Uses the real authenticated platform GETs and real Vue controllers/UI.
 * Pass --journal <absolute-path> to replay an exact read-only export of the
 * desktop journal in isolated memory. Otherwise an older journal is constructed.
 * Desktop storage and business data are never modified. Every non-GET is blocked.
 */
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFile,writeFile} from 'node:fs/promises';
import {resolve,isAbsolute} from 'node:path';
import {ref,computed,markRaw,nextTick} from 'vue';
import {componentServer,mountComponent,textOf,click,settle} from '../tests/helpers/component-host.mjs';
import {mountComposableHost} from '../tests/helpers/composable-host.mjs';
import {positiveId,existingSessionToken,assertExpectedOwner,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-asset-queue-reopen.mjs <projectId> [ownerId] [--journal <absolutePath>] [--flow-journal <absolutePath>]');

const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..');
const projectId=positiveId(process.argv[2],'project ID'),ownerId=positiveId(process.argv[3]??process.env.VIMIX_EXPECTED_USER_ID,'owner ID');
const originalPlanId=positiveId(process.env.VIMIX_ORIGINAL_ASSET_PLAN_ID,'VIMIX_ORIGINAL_ASSET_PLAN_ID');
const retryPlanId=positiveId(process.env.VIMIX_RETRY_ASSET_PLAN_ID,'VIMIX_RETRY_ASSET_PLAN_ID');
const pendingAssetKey=process.env.VIMIX_PENDING_ASSET_KEY;assert.ok(pendingAssetKey,'Set VIMIX_PENDING_ASSET_KEY to the existing pending journal target');
const journalFlag=process.argv.indexOf('--journal'),journalPath=journalFlag<0?process.env.VIMIX_ASSET_QUEUE_JOURNAL:process.argv[journalFlag+1];
const flowFlag=process.argv.indexOf('--flow-journal'),flowPath=flowFlag<0?process.env.VIMIX_SETUP_FLOW_JOURNAL:process.argv[flowFlag+1];
assert.ok(!journalPath||isAbsolute(journalPath),'The exported journal path must be absolute');
assert.ok(!flowPath||isAbsolute(flowPath),'The exported setup-flow path must be absolute');
if(journalFlag>=0)assert.ok(journalPath,'--journal requires an absolute path');
if(flowFlag>=0)assert.ok(flowPath,'--flow-journal requires an absolute path');
const journalRaw=journalPath?await readFile(journalPath,'utf8'):undefined;
const flowRaw=flowPath?await readFile(flowPath,'utf8'):undefined;
assert.ok(Number.isSafeInteger(projectId)&&projectId>0);
assert.ok(Number.isSafeInteger(ownerId)&&ownerId>0);
const token=existingSessionToken();
assert.ok(token);
const storage=new Map(),requests=[],cleanup=[];
const originalFetch=globalThis.fetch,previousStorage=globalThis.localStorage;
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
const summary={projectId,ownerId,startedAt:new Date().toISOString(),requests,blockedWrites:0,cases:[]};
globalThis.fetch=async(input,options={})=>{
  const url=new URL(String(input)),method=options.method??'GET';
  assert.equal(url.origin,'http://127.0.0.1:18080');
  if(method!=='GET'){summary.blockedWrites++;assert.fail(`Read-only acceptance blocked ${method} ${url.pathname}`);}
  const start=Date.now(),response=await originalFetch(input,options);
  requests.push({method,path:url.pathname,status:response.status,elapsedMs:Date.now()-start});return response;
};
const clone=value=>JSON.parse(JSON.stringify(value));
const fingerprint=value=>createHash('sha256').update(JSON.stringify(value)).digest('hex');
const byteFingerprint=value=>createHash('sha256').update(value,'utf8').digest('hex');
const server=await componentServer(app,{hoistStatic:false});
try{
  const {setToken,http}=await server.ssrLoadModule('/src/api/http.ts');setToken(token);
  const profile=await http.get('/api/v1/me');assert.equal(assertExpectedOwner(profile),ownerId);
  const record=await http.get(`/api/v1/projects/${projectId}/studio`);
  const plans=await http.get(`/api/v1/projects/${projectId}/studio/asset-plans`);
  const {hasFinishedAssetImage,assetWorkflowSignature,assetWorkflowSignatureMatches,assetWorkflowGeneratedResultMatches}=await server.ssrLoadModule('/src/creation/asset-workflow.ts');
  const {compileAssetDesignPrompt}=await server.ssrLoadModule('/src/creation/asset-design.ts');
  const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
  const {useStudioGeneration}=await server.ssrLoadModule('/src/composables/use-studio-generation.ts');
  const {useStudioAssetPipeline}=await server.ssrLoadModule('/src/composables/use-studio-asset-pipeline.ts');
  const {useStudioSetupFlow}=await server.ssrLoadModule('/src/composables/use-studio-setup-flow.ts');
  const Progress=(await server.ssrLoadModule('/src/components/studio/StudioTaskProgress.vue')).default;
  const assets=record.document.assets;
  assert.equal(assets.length,6);assert.ok(assets.every(asset=>hasFinishedAssetImage(asset)&&asset.imageSource==='GENERATED'&&asset.identityLocked));
  const target=assets.find(asset=>asset.id===pendingAssetKey);assert.ok(target,'The explicitly selected setting must be present');
  const unbound=asset=>({...asset,assetId:undefined,imageUrl:undefined,imageCandidateId:undefined,imageSource:undefined,identityLocked:false});
  const initial=plans.find(plan=>plan.plan.id===originalPlanId);assert.ok(initial,'The explicitly selected original six-setting plan must remain readable');
  const prior=plans.find(plan=>plan.plan.id===retryPlanId);assert.ok(prior,'The explicitly selected prior one-setting retry plan must remain readable');
  const priorShot=prior.shots.find(shot=>prior.studioAssetItems?.[String(shot.id)]?.assetKey===target.id);assert.ok(priorShot);
  assert.equal(compileAssetDesignPrompt(unbound(target),assets,record.document.settings.visualStyle),priorShot.prompt,'The pending station fixture retains the exact prior frozen prompt');
  const batchFixture=plan=>{
    const shotToAsset={},assetSignatures={},shotNos={};
    for(const shot of plan.shots){
      const id=plan.studioAssetItems?.[String(shot.id)]?.assetKey,asset=assets.find(asset=>asset.id===id);if(!asset)continue;
      shotToAsset[String(shot.id)]=id;assetSignatures[id]=assetWorkflowSignature(unbound(asset));shotNos[String(shot.id)]=shot.shotNo;
    }
    return{planId:plan.plan.id,kind:'character',signature:'0'.repeat(64),shotToAsset,assetSignatures,shotNos,phase:'FINISHED',createdAt:plan.plan.createdAt};
  };
  const pipelineKey=`vimix.studio.asset-pipeline.v1:${ownerId}:${projectId}`;
  const batchKey=`vimix.studio.asset-plans.v1:${ownerId}:${projectId}`;
  const flowKey=`vimix.studio.setup-flow.v1:${ownerId}:${projectId}`;
  if(flowRaw){
    const saved=JSON.parse(flowRaw);assert.equal(saved.sourceScript,record.document.script);assert.equal(saved.flow,'STORYBOARD');
    assert.equal(saved.stage,'IMAGES');assert.equal(saved.state,'PAUSED');assert.equal(saved.imagesThen,'BOARD');assert.equal(saved.taskId,null);
    assert.equal(record.document.shots.length,0,'This acceptance expects settings complete before the first storyboard');storage.set(flowKey,flowRaw);
  }
  const oldJournal=journalRaw?JSON.parse(journalRaw):{version:1,ownerId,projectId,id:'acceptance-old-local-six-setting-queue',sourceScript:record.document.script,
    visualStyle:record.document.settings.visualStyle,state:'PAUSED',autoLock:true,
    items:assets.map(asset=>({id:asset.id,state:asset.id===target.id?'REQUESTED':'DONE',signature:assetWorkflowSignature(asset.id===target.id?unbound(asset):asset)})),
    waves:[assets.map(asset=>asset.id)],currentWave:[target.id],message:'队列中的设定已变化，原生成结果已保留，请先核实。'};
  assert.equal(oldJournal.ownerId,ownerId);assert.equal(oldJournal.projectId,projectId);
  assert.equal(oldJournal.sourceScript,record.document.script);assert.equal(oldJournal.visualStyle,record.document.settings.visualStyle);
  assert.equal(oldJournal.state,'PAUSED');assert.equal(oldJournal.items.length,6);assert.equal(oldJournal.items.filter(item=>item.state==='DONE').length,5);
  for(const item of oldJournal.items){
    const asset=assets.find(asset=>asset.id===item.id);assert.ok(asset,'An original journal target is missing from the actual project');
    if(item.state==='DONE')assert.ok(assetWorkflowSignatureMatches(asset,item.signature),`Actual completed journal input changed: ${item.id}`);
    else{
      assert.equal(item.id,target.id);assert.equal(item.state,'REQUESTED');
      assert.ok(assetWorkflowGeneratedResultMatches(asset,item.signature),'Actual pending journal authored input changed; do not bypass');
      assert.equal(compileAssetDesignPrompt(JSON.parse(item.signature),assets,record.document.settings.visualStyle),priorShot.prompt,'The actual pending journal input must reproduce the prior frozen station prompt');
    }
  }
  storage.set(pipelineKey,JSON.stringify(oldJournal));storage.set(batchKey,JSON.stringify({batches:[batchFixture(initial),batchFixture(prior)]}));
  summary.source={revision:record.revision,total:assets.length,delivered:assets.filter(hasFinishedAssetImage).length,targetAssetId:target.assetId,
    targetCandidateId:target.imageCandidateId,originalPlanId:initial.plan.id,priorRetryPlanId:prior.plan.id,promptSha256:byteFingerprint(priorShot.prompt),documentSha256:fingerprint(record.document),
    journalId:oldJournal.id,journalSource:journalPath?'exact exported actual desktop queue':'constructed regression fixture',
    ...(journalRaw?{journalPath,journalSha256:byteFingerprint(journalRaw)}:{}),
    ...(flowRaw?{flowPath,flowSha256:byteFingerprint(flowRaw),flowSource:'exact exported actual desktop paused STORYBOARD/IMAGES flow'}:{}),
    fixture:'old 5 DONE + 1 REQUESTED queue replayed in isolated memory; no desktop storage writes'};
  function mountSaved(){
    return mountComposableHost({after:fn=>cleanup.push(fn)},()=>{
      const owner=ref(ownerId),id=ref(projectId),studio=useStudioDocument(id,owner);
      const generation=useStudioGeneration({ownerId:owner,projectId:id,revision:studio.revision,document:studio.document,save:studio.save,onError:()=>{},pollIntervalMs:0});
      const pipeline=useStudioAssetPipeline({ownerId:owner,projectId:id,document:studio.document,generation,save:studio.save,autoFill:true,autoLock:true,pollIntervalMs:0,
        ready:computed(()=>studio.ready.value&&!studio.dirty.value&&!studio.saving.value&&!studio.conflict.value)});
      const calls={show:[],start:0,imageStart:0,imageResume:0,ready:0};
      const ai={activeJob:ref(null),applying:ref(false),preparingResult:ref(false),canApply:ref(false),uncertain:ref(false),
        error:ref(''),resultError:ref(''),canStart:ref(false),loading:ref(false),appliedTaskIds:ref(new Set()),
        async show(operation){calls.show.push(operation);},async start(){calls.start++;assert.fail('AI generation is forbidden in read-only acceptance');},
        async resume(){assert.fail('AI task execution is forbidden in read-only acceptance');},async recover(){assert.fail('AI recovery is not needed for this fixture');},
        async applyResult(){assert.fail('No generated AI result exists in this fixture');},newRequest(){},close(){}};
      const flow=flowRaw?useStudioSetupFlow({ownerId:owner,projectId:id,document:studio.document,ready:studio.ready,ai,
        images:{running:pipeline.running,hasPending:pipeline.hasPending,error:pipeline.error,stop:pipeline.stop,
          async start(){calls.imageStart++;assert.fail('Completed image queue must not be replaced by an empty queue');},
          async resume(){calls.imageResume++;assert.fail('Completed image queue must not be resumed');}},onReady(){calls.ready++;}}):undefined;
      return{studio,generation,pipeline,flow,calls};
    });
  }
  async function waitReady(host){
    for(const until=Date.now()+20000;Date.now()<until;){
      await settle();if(host.state.studio.ready.value&&host.state.pipeline.completed.value===6)break;await new Promise(resolve=>setTimeout(resolve,20));
    }
    assert.ok(host.state.studio.ready.value,host.state.studio.error.value);await host.state.generation.refreshResults();await settle();
  }
  let host=mountSaved();await waitReady(host);
  const {studio,generation,pipeline}=host.state;
  assert.equal(pipeline.completed.value,6);assert.equal(pipeline.total.value,6);assert.equal(pipeline.hasPending.value,false);
  assert.equal(pipeline.error.value,'');assert.equal(pipeline.inputsCurrent.value,true);
  assert.deepEqual(generation.finishedWithoutResultIds.value,[]);assert.equal(generation.resultStatus.value,'');
  assert.equal(fingerprint(studio.document.value),fingerprint(record.document));
  assert.equal(JSON.parse(storage.get(pipelineKey)).state,'COMPLETED');
  assert.equal(JSON.parse(storage.get(pipelineKey)).id,oldJournal.id,'Reconciliation must retain the original queue identity');
  const ai=markRaw({activeJob:ref(null),operation:ref('ASSETS'),descriptionTarget:ref(null),loading:ref(false),starting:ref(false),preparingResult:ref(false),
    descriptionPreviewAvailable:ref(false),appliedTaskIds:ref(new Set()),canApply:ref(false),applying:ref(false),error:ref(''),resultError:ref(''),reveal(){}});
  const ui=await mountComponent({after:fn=>cleanup.push(fn)},Progress,{ai,activity:pipeline.activity.value,pipelineRunning:pipeline.running.value,
    pipelinePending:pipeline.hasPending.value,pipelineStatus:pipeline.status.value,pipelineStatusDetails:generation.resultStatus.value,flowStatus:''});
  assert.match(textOf(ui.host),/已完成 6 \/ 6/);assert.doesNotMatch(textOf(ui.host),/未完成|未交付|设定已变化|重试未完成/);
  const detail=ui.nodes().find(node=>node.tag==='button'&&textOf(node)==='查看明细');assert.ok(detail);await click(detail);
  assert.equal(ui.nodes().filter(node=>node.props?.['data-state']==='DONE').length,6);
  summary.cases.push({case:'open saved six with old paused 5/6 queue',completed:pipeline.completed.value,total:pipeline.total.value,pending:pipeline.hasPending.value,
    missing:generation.finishedWithoutResultIds.value.length,progressText:textOf(ui.host).replace(/\s+/g,' ').slice(0,300),allSixDetailRowsDone:true,documentUnchanged:true});
  if(flowRaw){
    assert.equal(host.state.flow.status.value,'设定已完成，待生成分镜');assert.equal(host.state.flow.resumeLabel.value,'继续生成分镜');
    assert.equal(host.state.flow.running.value,false);assert.equal(host.state.flow.pending.value,true);assert.deepEqual(host.state.calls.show,[]);
    assert.equal(host.state.calls.start,0);assert.equal(host.state.calls.imageStart,0);assert.equal(host.state.calls.imageResume,0);
    assert.equal(storage.get(flowKey),flowRaw,'Cold load must not mutate or resume the paused setup flow');
    summary.cases.push({case:'actual paused STORYBOARD/IMAGES cold reopen',status:host.state.flow.status.value,resumeLabel:host.state.flow.resumeLabel.value,
      noAiActions:true,noImageStartOrResume:true,sourceJournalUnchangedInMemory:true});
  }
  host.unmount();host=mountSaved();await waitReady(host);
  assert.equal(host.state.pipeline.completed.value,6);assert.equal(host.state.pipeline.hasPending.value,false);assert.deepEqual(host.state.generation.finishedWithoutResultIds.value,[]);
  assert.equal(fingerprint(host.state.studio.document.value),fingerprint(record.document));
  summary.cases.push({case:'second reopen retains reconciled durable queue',completed:6,pending:false,documentUnchanged:true});
  if(flowRaw){
    const completedQueueRaw=storage.get(pipelineKey);
    await host.state.flow.resume();for(let index=0;index<8;index++)await settle();
    const savedFlow=JSON.parse(storage.get(flowKey));assert.equal(savedFlow.stage,'BOARD');assert.equal(savedFlow.state,'RUNNING');assert.equal(savedFlow.waitingForStart,true);
    assert.equal(host.state.flow.status.value,'等待选择文字模型');assert.deepEqual(host.state.calls.show,['STORYBOARD']);assert.equal(host.state.calls.start,0);
    assert.equal(host.state.calls.imageStart,0);assert.equal(host.state.calls.imageResume,0);assert.equal(storage.get(pipelineKey),completedQueueRaw);
    assert.equal(host.state.pipeline.completed.value,6);assert.equal(JSON.parse(completedQueueRaw).id,oldJournal.id);
    summary.cases.push({case:'explicit continue moves completed image stage directly to storyboard',stage:savedFlow.stage,
      status:host.state.flow.status.value,aiModelSelectionStub:true,aiStarts:0,imageStarts:0,imageResumes:0,originalCompletedQueueBytesUnchanged:true});
  }
  host.unmount();
  // Actual author edits remain a protected mismatch; the edit exists only in memory.
  storage.set(pipelineKey,JSON.stringify(oldJournal));
  const protectedHost=mountComposableHost({after:fn=>cleanup.push(fn)},()=>{
    const document=ref(clone(record.document)),owner=ref(ownerId),id=ref(projectId);
    document.value.assets.find(asset=>asset.id===target.id).description+='（验收中改变作者设定）';
    const generation=useStudioGeneration({ownerId:owner,projectId:id,revision:ref(record.revision),document,save:async()=>assert.fail('An edited fixture must not be saved'),onError:()=>{},pollIntervalMs:0});
    const pipeline=useStudioAssetPipeline({ownerId:owner,projectId:id,document,generation,save:async()=>assert.fail('An edited fixture must not be saved'),autoFill:true,autoLock:true,pollIntervalMs:0});
    return{document,generation,pipeline};
  });
  await settle();assert.equal(protectedHost.state.pipeline.completed.value,5);assert.equal(protectedHost.state.pipeline.hasPending.value,true);
  assert.equal(await protectedHost.state.pipeline.resume(),false);assert.match(protectedHost.state.pipeline.error.value,/设定已变化/);
  summary.cases.push({case:'real authored description edit keeps protection',completed:5,pending:true,resume:false,error:protectedHost.state.pipeline.error.value});
  protectedHost.unmount();
  const after=await http.get(`/api/v1/projects/${projectId}/studio`);assert.equal(after.revision,record.revision);assert.equal(fingerprint(after.document),fingerprint(record.document));
  if(journalRaw)assert.equal(await readFile(journalPath,'utf8'),journalRaw,'Read-only exported desktop queue must remain unchanged');
  if(flowRaw)assert.equal(await readFile(flowPath,'utf8'),flowRaw,'Read-only exported desktop setup flow must remain unchanged');
  summary.completed=true;summary.noBusinessWrites=true;summary.documentAndRevisionUnchanged=true;assert.equal(summary.blockedWrites,0);
  console.log(JSON.stringify({completed:true,projectId,cases:summary.cases,readRequests:requests.length,noBusinessWrites:true,revision:after.revision}));
}catch(error){summary.failure=String(error?.message??error).slice(0,600);throw error;}
finally{
  for(const fn of cleanup.reverse())await fn();await server.close();globalThis.fetch=originalFetch;globalThis.localStorage=previousStorage;
  summary.finishedAt=new Date().toISOString();await writeFile(outputPath(root,`logs/real-studio-asset-queue-reopen-${projectId}${journalRaw?'-actual':''}.json`),JSON.stringify(summary,null,2));
}
