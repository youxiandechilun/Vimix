/** Submit one user-directed retry through the actual StudioPage and its normal retry button. */
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { dirname, isAbsolute, resolve } from 'node:path';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from '../tests/helpers/component-host.mjs';
import { printHelp, positiveId, existingSessionToken, assertExpectedOwner, requireExecution } from './real-acceptance.mjs';

printHelp('node scripts/real-studio-task-retry.mjs <projectId> <taskId> --journal <absolutePath> (--execute | --verify-only)');
const verifyOnly=process.argv.includes('--verify-only');
if(!verifyOnly)requireExecution();
assert.ok(!(verifyOnly&&process.argv.includes('--execute')),'Choose either a read-only verification or one explicit retry');
const projectId=positiveId(process.argv[2],'project ID'),taskId=positiveId(process.argv[3],'failed task ID');
const journalIndex=process.argv.indexOf('--journal');
assert.ok(journalIndex>=0&&process.argv[journalIndex+1]&&!process.argv[journalIndex+1].startsWith('--'),'Pass a fresh --journal path');
assert.ok(isAbsolute(process.argv[journalIndex+1]),'The acceptance journal must use an absolute path');
const journal=resolve(process.argv[journalIndex+1]);
assert.ok(!existsSync(journal),'Acceptance journal already exists; inspect and reconcile the saved request instead of clicking retry again');
mkdirSync(dirname(journal),{recursive:true});
const appRoot=resolve(import.meta.dirname,'..'),sessionToken=existingSessionToken();
const state={startedAt:new Date().toISOString(),projectId,originalTaskId:taskId,verifyOnly,clicked:false,api:[]};
const persist=()=>writeFileSync(journal,JSON.stringify(state,null,2));
persist();
const storage=new Map(),realFetch=globalThis.fetch,cleanups=[];
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem(key,value){storage.set(key,value);state.storage=[...storage].filter(([key])=>key!=='vimix.token');persist();},removeItem(key){storage.delete(key);}};
globalThis.ResizeObserver=class{observe(){}disconnect(){}};
globalThis.fetch=async(input,options)=>{
  const path=new URL(typeof input==='string'?input:input.url).pathname,method=options?.method??'GET';
  assert.ok(!verifyOnly||['GET','HEAD'].includes(method),'Read-only verification refuses all business writes');
  const submission=path===`/api/v1/projects/${projectId}/studio/ai`&&method==='POST';
  if(submission){
    const body=JSON.parse(options.body);
    assert.ok(Number.isSafeInteger(body.maxPoints)&&body.maxPoints<=50,'The retry exceeds this acceptance script budget');
    assert.ok(!state.submittedRequest||state.submittedRequest.clientRequestId===body.clientRequestId,'Refusing a second distinct retry request');
    state.submittedRequest=body;persist();
  }
  const response=await realFetch(input,options);
  if(!path.startsWith('/api/v1/auth/'))state.api.push({path,method,status:response.status});
  if(submission&&response.ok){const envelope=await response.clone().json();if(envelope.code==='OK'){state.newTaskId=envelope.data.taskId;state.acceptedStatus=envelope.data.status;}}
  persist();return response;
};
let server,host;
try{
  server=await componentServer(appRoot,{hoistStatic:false});
  const {setToken,http}=await server.ssrLoadModule('/src/api/http.ts');setToken(sessionToken);
  const {useSession}=await server.ssrLoadModule('/src/stores/session.ts');
  const {useLibrary}=await server.ssrLoadModule('/src/stores/library.ts');
  const pinia=createPinia();setActivePinia(pinia);const session=useSession(pinia);await session.signIn(sessionToken);
  state.ownerId=assertExpectedOwner(session.profile);
  const original=await http.get(`/api/v1/projects/${projectId}/studio/ai/${taskId}`);
  assert.equal(original.projectId,projectId);
  if(verifyOnly){assert.equal(original.status,'SUCCEEDED');assert.ok(original.result,'The original saved result must exist');}
  else assert.ok(['FAILED','CANCELLED'].includes(original.status),'Only a confirmed terminal task may be retried');
  state.originalStatus=original.status;state.originalRequestId=original.clientRequestId;persist();
  await useLibrary(pinia).refresh();
  const StudioPage=(await server.ssrLoadModule('/src/pages/studio/StudioPage.vue')).default;
  const router=createRouter({history:createMemoryHistory(),routes:[{path:'/studio/:projectId?',component:StudioPage}]});
  await router.push(`/studio/${projectId}?section=creative&tab=cast&aiTask=${taskId}`);
  host=await mountComponent({after:fn=>cleanups.push(fn)},StudioPage,{}, {plugins:[pinia,router]});
  Object.assign(Object.getPrototypeOf(host.host),{pause(){},load(){},removeAttribute(name){delete this.props[name];}});
  const until=async(predicate,label)=>{const end=Date.now()+90_000;while(Date.now()<end){await settle();if(predicate())return;await new Promise(done=>setTimeout(done,200));}throw Error('Timed out: '+label);};
  const retry=()=>host.nodes().find(node=>node.tag==='button'&&textOf(node).trim()==='按当前草稿重试');
  if(verifyOnly){
    await until(()=>textOf(host.host).includes(`任务 #${taskId}`)&&/结果已就绪|已应用/.test(textOf(host.host)),'saved result reopened through StudioPage');
    state.outcome='SAVED_RESULT_VISIBLE';state.resultKeys=Object.keys(original.result);
    assert.ok(!state.submittedRequest&&!state.newTaskId);
  }else{
    await until(()=>retry()&&!retry().props.disabled,'normal retry button');
    state.clicked=true;persist();await click(retry());
    await until(()=>state.newTaskId,'one accepted retry');
    assert.notEqual(state.newTaskId,taskId);assert.notEqual(state.submittedRequest.clientRequestId,original.clientRequestId);
    state.outcome='ONE_RETRY_ACCEPTED';
  }
  state.finishedAt=new Date().toISOString();persist();
  console.log(JSON.stringify({projectId,originalTaskId:taskId,newTaskId:state.newTaskId,ownerId:state.ownerId,outcome:state.outcome}));
}catch(error){state.error={name:error.name,message:error.message};if(host)state.pageText=textOf(host.host);persist();console.error(error.message);process.exitCode=1;}
finally{for(const cleanup of cleanups.reverse())await cleanup();await server?.close();globalThis.fetch=realFetch;persist();}
