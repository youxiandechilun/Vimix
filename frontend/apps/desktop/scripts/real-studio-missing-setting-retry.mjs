/** Bounded acceptance of the normal single-missing-setting client flow.
 * No prompt/model fallback, direct supplier request, SQL write or desktop input.
 * Execution requires an existing session in memory and an explicit --execute.
 */
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';
import {ref,nextTick} from 'vue';
import {componentServer} from '../tests/helpers/component-host.mjs';
import {mountComposableHost} from '../tests/helpers/composable-host.mjs';
import {existingSessionToken,assertExpectedOwner,requireExecution,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-missing-setting-retry.mjs <projectId> --execute');

const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..');
const projectId=Number(process.argv[2]);
assert.ok(Number.isSafeInteger(projectId)&&projectId>0,'Pass the existing Studio project ID');
requireExecution();
assert.ok(process.env.VIMIX_EXISTING_SESSION_TOKEN,'An existing user session is required');
const storage=new Map(),requests=[],cleanup=[];
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
const sha=value=>createHash('sha256').update(value,'utf8').digest('hex');
const safe=value=>String(value??'').replace(/https?:\/\/\S+/g,'[URL]').slice(0,300);
const summary={projectId,startedAt:new Date().toISOString(),requests,prepareCount:0,confirmCount:0};
const originalFetch=globalThis.fetch,createdPlans=new Set(),savedWorks=new Set();
let targetId,expectedPromptHash,imageModelId,generation,originalAssets,sourceScript,visualStyle,missingPlanId;

function unchanged(document){
  assert.equal(document.script,sourceScript,'The author script changed during acceptance');
  assert.equal(document.settings.visualStyle,visualStyle,'The author style changed during acceptance');
  for(const before of originalAssets){
    const after=document.assets.find(asset=>asset.id===before.id);assert.ok(after);
    for(const key of ['kind','name','description'])assert.equal(after[key],before[key],`The ${key} of an existing setting changed`);
    if(before.id!==targetId){
      assert.equal(after.assetId,before.assetId,'An already delivered setting was replaced');
      assert.equal(after.imageSource,before.imageSource);assert.equal(after.identityLocked,before.identityLocked);
    }
  }
}
globalThis.fetch=async(input,options={})=>{
  const url=new URL(String(input)),method=options.method??'GET',path=url.pathname;
  assert.equal(url.origin,'http://127.0.0.1:18080','Only the normal loopback platform API may be used');
  const body=options.body?JSON.parse(options.body):undefined;
  if(method==='PUT'){
    assert.equal(path,`/api/v1/projects/${projectId}/studio`);unchanged(body.document);
  }else if(method==='POST'){
    if(path===`/api/v1/projects/${projectId}/studio/asset-plans`){
      assert.equal(++summary.prepareCount,1,'At most one fresh asset plan is authorized');
      assert.equal(body.items.length,1);assert.equal(body.items[0].assetKey,targetId);
      assert.equal(sha(body.items[0].prompt),expectedPromptHash,'The original compiled prompt must not be changed');
    }else if(/^\/api\/v1\/plans\/\d+\/confirm$/.test(path)){
      assert.ok(createdPlans.has(Number(path.split('/')[4])),'Only this run\'s single-setting plan may be confirmed');
      assert.equal(++summary.confirmCount,1,'At most one paid confirmation is authorized');
      assert.equal(body.stage,'IMAGES');assert.equal(body.imageModelId,imageModelId,'The configured image model must remain unchanged');
    }else if(/^\/api\/v1\/candidates\/\d+\/save$/.test(path)){
      assert.equal(Number(path.split('/')[4]),generation?.verifiedResults.value[targetId]?.candidateId,'Only the new missing-setting candidate may be saved');
    }else if(/^\/api\/v1\/works\/\d+\/move-to-assets$/.test(path)){
      assert.ok(savedWorks.has(Number(path.split('/')[4])),'Only a work saved during this run may enter assets');
    }else assert.fail(`Unauthorized write route ${path}`);
  }else assert.equal(method,'GET','Only reads and the listed normal client writes are authorized');
  if(method==='GET'&&/^\/api\/v1\/plans\/\d+\/quote$/.test(path))assert.ok(createdPlans.has(Number(path.split('/')[4])),'Only this run\'s plan may request a quote');
  const started=Date.now(),response=await originalFetch(input,options);
  requests.push({method,path,status:response.status,elapsedMs:Date.now()-started});
  if(response.ok&&method==='POST'&&path===`/api/v1/projects/${projectId}/studio/asset-plans`){
    const result=await response.clone().json();if(result.code==='OK'){createdPlans.add(result.data.plan.id);missingPlanId=result.data.plan.id;summary.planId=missingPlanId;}
  }
  if(response.ok&&method==='POST'&&/^\/api\/v1\/candidates\/\d+\/save$/.test(path)){
    const result=await response.clone().json();if(result.code==='OK')savedWorks.add(result.data.id);
  }
  return response;
};
const server=await componentServer(app,{hoistStatic:false});let host;
try{
  const {setToken,http}=await server.ssrLoadModule('/src/api/http.ts');setToken(existingSessionToken());
  const {accountApi,modelApi}=await server.ssrLoadModule('/src/api/modules.ts');
  const profile=await accountApi.profile();assertExpectedOwner(profile);
  const {hasFinishedAssetImage}=await server.ssrLoadModule('/src/creation/asset-workflow.ts');
  const {compileAssetDesignPrompt}=await server.ssrLoadModule('/src/creation/asset-design.ts');
  const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
  const {useStudioGeneration}=await server.ssrLoadModule('/src/composables/use-studio-generation.ts');
  const {useStudioAssetPipeline}=await server.ssrLoadModule('/src/composables/use-studio-asset-pipeline.ts');
  host=mountComposableHost({after:fn=>cleanup.push(fn)},()=>{
    const ownerId=ref(profile.id),id=ref(projectId),studio=useStudioDocument(id,ownerId);
    generation=useStudioGeneration({ownerId,projectId:id,revision:studio.revision,document:studio.document,save:studio.save,onError:()=>{}});
    const pipeline=useStudioAssetPipeline({ownerId,projectId:id,document:studio.document,generation,save:studio.save,autoFill:true,autoLock:true});
    return {studio,pipeline};
  });
  const {studio,pipeline}=host.state;
  for(const until=Date.now()+15000;!studio.ready.value&&Date.now()<until;){await nextTick();await new Promise(resolve=>setTimeout(resolve,20));}
  assert.ok(studio.ready.value,studio.error.value);
  const document=studio.document.value,missing=document.assets.filter(asset=>!hasFinishedAssetImage(asset));
  assert.equal(document.assets.length,6);assert.equal(missing.length,1,'The run must start with exactly one missing setting');
  targetId=missing[0].id;originalAssets=JSON.parse(JSON.stringify(document.assets));sourceScript=document.script;visualStyle=document.settings.visualStyle;
  assert.equal(originalAssets.filter(asset=>asset.id!==targetId&&asset.imageSource==='GENERATED'&&asset.assetId).length,5);
  const prompt=compileAssetDesignPrompt(missing[0],document.assets,visualStyle);expectedPromptHash=sha(prompt);
  const oldPlans=await http.get(`/api/v1/projects/${projectId}/studio/asset-plans`);
  const same=oldPlans.flatMap(plan=>plan.shots.filter(shot=>plan.studioAssetItems?.[String(shot.id)]?.assetKey===targetId&&shot.prompt===prompt).map(shot=>({planId:plan.plan.id,shotId:shot.id}))).sort((a,b)=>b.planId-a.planId);
  assert.ok(same.length,'The missing setting must retain an exact prior frozen prompt');summary.sourcePlanId=same[0].planId;summary.promptSha256=expectedPromptHash;
  const preference=(await modelApi.preferences()).find(item=>item.kind==='IMAGE');imageModelId=preference?.selectedModelId??preference?.effective?.id;assert.ok(imageModelId);
  summary.imageModelId=imageModelId;summary.before={delivered:5,total:6,revision:studio.revision.value};
  console.log(JSON.stringify({phase:'READY_SINGLE_MISSING_RETRY',projectId,sourcePlanId:summary.sourcePlanId,imageModelId,delivered:5,total:6}));
  const started=Date.now();await pipeline.start();let last=0;
  for(const until=started+330000;Date.now()<until;){
    await nextTick();const complete=studio.document.value.assets.every(hasFinishedAssetImage);
    if(complete||!pipeline.running.value)break;
    if(Date.now()-last>=20000){last=Date.now();console.log(JSON.stringify({phase:'WAITING',delivered:studio.document.value.assets.filter(hasFinishedAssetImage).length,total:6,verifying:generation.verifyingIds.value.length,status:safe(generation.resultStatus.value)}));}
    await new Promise(resolve=>setTimeout(resolve,1000));
  }
  if(pipeline.running.value)pipeline.stop();
  await generation.refreshResults();await pipeline.fillCompleted();await studio.save();unchanged(studio.document.value);
  const actual=await http.get(`/api/v1/projects/${projectId}/studio`);unchanged(actual.document);
  summary.after={delivered:actual.document.assets.filter(hasFinishedAssetImage).length,total:6,revision:actual.revision,assetId:actual.document.assets.find(asset=>asset.id===targetId)?.assetId??null,
    pipelineStatus:safe(pipeline.status.value),pipelineError:safe(pipeline.error.value),generationError:safe(generation.error.value),elapsedMs:Date.now()-started};
  summary.completed=summary.after.delivered===6;summary.originalFiveAssetsUnchanged=true;
  assert.ok(summary.prepareCount<=1&&summary.confirmCount<=1);console.log(JSON.stringify({phase:summary.completed?'COMPLETED':'PAUSED',...summary.after,confirmCount:summary.confirmCount}));
}catch(error){summary.failure=safe(error?.message);throw new Error(summary.failure);}
finally{
  await writeFile(outputPath(root,`logs/real-studio-missing-setting-retry-${projectId}.json`),JSON.stringify(summary,null,2));
  for(const fn of cleanup.reverse())await fn();await server.close();globalThis.fetch=originalFetch;
}
