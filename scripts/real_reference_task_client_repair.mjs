/** Explicitly authorized, single real TaskCard -> AutomaticRepairAction click for root 132. */
import assert from 'node:assert/strict';
import {readFile,writeFile,open} from 'node:fs/promises';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf,settle} from '../frontend/apps/desktop/tests/helpers/component-host.mjs';

if (process.argv.includes('--help') || process.argv.includes('-h')) {
  console.log('Historical paid acceptance: node scripts/real_reference_task_client_repair.mjs --run-repair\nFrozen root task 132/project 39/budget guards describe one authorized acceptance. Keep the .once latch and JSON journal. Never delete receipts or change IDs to retry an unknown media submission. Excluded from offline check.');
  process.exit(0);
}
assert.ok(process.argv.includes('--run-repair'),'Requires --run-repair: this resumes the real platform within its original cap.');
const root=resolve(import.meta.dirname,'..'),output=resolve(root,'logs/real-reference-task132-client-repair.json');
const latch=await open(output+'.once','wx');await latch.writeFile('One authorized TaskCard132 repair click. Never repeat blindly; inspect this journal.');await latch.close();
const journal={startedAt:new Date().toISOString(),sourceTaskId:132,projectId:39,maximumMicro:10600000,phase:'STARTED',repairAttempted:false,requests:[],ui:[]};
let queue=Promise.resolve();const persist=()=>queue=queue.then(()=>writeFile(output,JSON.stringify(journal,null,2),'utf8'));await persist();
const storage=new Map(),cleanup=[],context={after:callback=>cleanup.push(callback)};
Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)}});
const nativeFetch=globalThis.fetch;let repairPosts=0;
globalThis.fetch=async(input,init={})=>{
  const url=new URL(String(input));assert.equal(url.origin,'http://127.0.0.1:18080');
  const path=url.pathname+url.search,method=init.method??'GET',login=path==='/api/v1/auth/login/password';
  assert.ok(method==='GET'||method==='POST'&&(login||path==='/api/v1/tasks/132/automatic-repair'),'Forbidden write: '+method+' '+path);
  const body=init.body?JSON.parse(init.body):null;
  if(method==='POST'&&!login){assert.equal(++repairPosts,1);assert.equal(Number(body.expectedMaxMicro),10600000);
    assert.ok(journal.latestStatus?.canStart);assert.equal(Number(journal.latestStatus.maxMicro),10600000);
    journal.repairAttempted=true;journal.phase='REPAIR_REQUEST_SAVED';journal.repairRequest={method,path,body};await persist();}
  const entry={method,path,request:login?{redacted:true}:body,startedAt:new Date().toISOString()};journal.requests.push(entry);await persist();
  try{
    const response=await nativeFetch(input,init),data=await response.clone().json();entry.status=response.status;entry.finishedAt=new Date().toISOString();
    if(login)entry.response={code:data.code,userId:data.data?.userId};
    else if(path.endsWith('/automatic-repair')){
      entry.response=data;if(path==='/api/v1/tasks/132/automatic-repair'&&data.code==='OK'){
        assert.equal(data.data.sourceTaskId,132);assert.equal(Number(data.data.maxMicro),10600000);journal.latestStatus=data.data;
        if(method==='POST'){journal.repairAccepted=true;journal.phase='REPAIR_ACCEPTED';process.stdout.write(JSON.stringify({sourceTaskId:132,repairAccepted:true,state:data.data.state,maxMicro:data.data.maxMicro})+'\n');}
        if(data.data.planTaskId)journal.planTaskId=data.data.planTaskId;
      }
    }else if(path==='/api/v1/projects/39/messages')entry.response={code:data.code,tasks:data.data?.flatMap(m=>m.task?[{id:m.task.id,planId:m.task.planVersionId,status:m.task.status,canAutoRepair:m.task.canAutoRepair,errorCode:m.task.errorCode}]:[])};
    else entry.response={code:data.code};
    await persist();return response;
  }catch(error){entry.failure={name:error.name,message:error.message};if(journal.repairAttempted)journal.phase='REPAIR_RESULT_NEEDS_CHECKING';await persist();throw error;}
};
let server;
try{
  server=await componentServer(resolve(root,'frontend/apps/desktop'),{hoistStatic:false});
  const {authApi,accountApi,workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');const {setToken}=await server.ssrLoadModule('/src/api/http.ts');
  let identifier=process.env.VIMIX_STUDIO_TEST_USERNAME,password=process.env.VIMIX_STUDIO_TEST_PASSWORD;
  if(!identifier&&!password){const seed=await readFile(resolve(root,'database/seed/002_development_seed.sql'),'utf8'),match=/用户\s+([^\s/]+)\s*\/\s*([^\s。]+)/u.exec(seed);assert.ok(match);[identifier,password]=match.slice(1);}
  assert.ok(identifier&&password);const login=await authApi.loginPassword(identifier,password);password=null;assert.equal(login.userId,1);setToken(login.token);assert.equal((await accountApi.profile()).id,1);
  const original=await workbenchApi.automaticRepair(132);assert.equal(original.state,'NEEDS_CONFIRMATION');assert.equal(original.canStart,true);assert.equal(Number(original.maxMicro),10600000);assert.equal(Number(original.spentMicro),1636362);assert.equal(original.planTaskId,null);journal.before=original;
  const preserved=await workbenchApi.automaticRepair(127);assert.equal(preserved.canStart,false);journal.otherRootBefore={sourceTaskId:preserved.sourceTaskId,state:preserved.state,canStart:preserved.canStart,maxMicro:preserved.maxMicro};
  const messages=await workbenchApi.messages(39),task=messages.map(m=>m.task).find(t=>t?.id===132);assert.ok(task);assert.equal(task.planVersionId,57);assert.equal(task.canAutoRepair,true);
  const {terminalQualityPause}=await server.ssrLoadModule('/src/utils/generation-guard.ts');assert.equal(terminalQualityPause(task),true);
  const TaskCard=(await server.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
  const view=await mountComponent(context,TaskCard,{task,onRepairChanged:()=>journal.ui.push({action:'repair-state-changed',at:new Date().toISOString()})});
  const button=()=>view.nodes().find(n=>n.tag==='button'&&textOf(n).trim()==='AI修复并继续');
  const wait=async(predicate,label)=>{const deadline=Date.now()+45000;while(!predicate()&&Date.now()<deadline){await settle();await new Promise(yes=>setTimeout(yes,25));}assert.ok(predicate(),label);};
  await wait(()=>button()&&!button().props.disabled,'Actual TaskCard has no eligible repair button');
  assert.equal(repairPosts,0);journal.ui.push({action:'actual-task-card-button-click',taskId:132,text:textOf(view.host),at:new Date().toISOString()});await persist();
  await click(button());
  await wait(()=>journal.planTaskId||journal.repairAccepted&&['FAILED','NEEDS_CONFIRMATION'].includes(journal.latestStatus?.state),'Platform has not created its planning task; do not repeat the original POST');
  assert.equal(repairPosts,1);assert.ok(journal.planTaskId,'The platform paused after the accepted repair; inspect the original journal, never post another request.');
  journal.phase='PLATFORM_PLANNING_STARTED';journal.completedAt=new Date().toISOString();await persist();
  process.stdout.write(JSON.stringify({sourceTaskId:132,planTaskId:journal.planTaskId,state:journal.latestStatus.state,maxMicro:journal.latestStatus.maxMicro,spentMicro:journal.latestStatus.spentMicro,log:output})+'\n');
}catch(error){journal.failure={name:error.name,message:error.message};if(!journal.repairAttempted)journal.phase='BLOCKED_BEFORE_REPAIR';await persist();process.stderr.write(JSON.stringify({phase:journal.phase,repairAttempted:journal.repairAttempted,error:error.message,log:output})+'\n');process.exitCode=1;
}finally{for(const callback of cleanup.reverse())await callback();if(server)await server.close();globalThis.fetch=nativeFetch;storage.clear();await queue;}
