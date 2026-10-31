/** Read-only live TaskCard acceptance. All writes are rejected before transport. */
import {writeFileSync,mkdirSync}from'node:fs';
import {resolve,dirname}from'node:path';
import {createPinia,setActivePinia}from'pinia';
import {defineComponent,h,ref}from'vue';
import {componentServer,mountComponent,click,textOf,settle}from'../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,printHelp,outputPath}from'./real-acceptance.mjs';
printHelp('node scripts/real-repair-card-read.mjs <sourceTaskId>');
const appRoot=resolve(import.meta.dirname,'..'),root=resolve(appRoot,'../../..'),sourceTaskId=Number(process.argv[2]);
const sessionToken=existingSessionToken();
if(!Number.isSafeInteger(sourceTaskId)||sourceTaskId<1)throw Error('A valid original task ID is required');
const out=outputPath(root,'logs/real-automatic-repair-card-read.json');mkdirSync(dirname(out),{recursive:true});
const summary={startedAt:new Date().toISOString(),sourceTaskId,requests:[],unexpectedWrites:[],clickedTaskId:null,originalViewTaskEvents:0};
const save=()=>writeFileSync(out,JSON.stringify(summary,null,2));
const storage=new Map();globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
globalThis.ResizeObserver=class{observe(){}disconnect(){}};
const fetchReal=globalThis.fetch;
globalThis.fetch=async(input,options={})=>{
  const url=new URL(typeof input==='string'?input:input.url),method=options.method??'GET',path=url.pathname;
  if(url.origin!=='http://127.0.0.1:18080'||method!=='GET'){summary.unexpectedWrites.push({method,path});save();throw Error('Read-only acceptance rejected a write or external request before transport');}
  const response=await fetchReal(input,options);
  if(!path.startsWith('/api/v1/auth/login/')){summary.requests.push({method,path,status:response.status,at:new Date().toISOString()});save();}
  return response;
};
const cleanups=[];let server;
try{
  server=await componentServer(appRoot,{hoistStatic:false});const {http,setToken}=await server.ssrLoadModule('/src/api/http.ts');setToken(sessionToken);
  const {workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
  const {useSession}=await server.ssrLoadModule('/src/stores/session.ts');
  const pinia=createPinia();setActivePinia(pinia);await useSession(pinia).signIn(sessionToken);assertExpectedOwner(useSession(pinia).profile);
  const source=await http.get(`/api/v1/tasks/${sourceTaskId}`),messages=await workbenchApi.messages(source.projectId);
  const task=messages.flatMap(message=>[message.task,message.chatTask]).find(task=>task?.id===sourceTaskId);
  if(!task?.canAutoRepair)throw Error('The backend has not projected this task as eligible for automatic repair');
  summary.projectId=source.projectId;summary.serverTaskStatus=task.status;summary.serverCanAutoRepair=task.canAutoRepair;
  const TaskCard=(await server.ssrLoadModule('/src/components/workbench/TaskCard.vue')).default;
  const TaskActivity=(await server.ssrLoadModule('/src/pages/tasks/components/TaskActivityDialog.vue')).default;
  const activityId=ref(null),Wrapper=defineComponent({setup(){return()=>h('div',[h(TaskCard,{task,onViewTask:id=>{summary.originalViewTaskEvents++;summary.clickedTaskId=id;activityId.value=id;save();}}),h(TaskActivity,{taskId:activityId.value,onClose:()=>activityId.value=null})]);}});
  const view=await mountComponent({after:callback=>cleanups.push(callback)},Wrapper,{}, {plugins:[pinia]});
  Object.assign(Object.getPrototypeOf(view.host),{pause(){},load(){},removeAttribute(name){delete this.props[name];}});
  const until=async(predicate,label)=>{const end=Date.now()+15000;while(Date.now()<end){await settle();if(predicate())return;await new Promise(resolve=>setTimeout(resolve,50));}throw Error('Timed out: '+label+' '+textOf(view.host).slice(-1800));};
  await until(()=>summary.requests.some(request=>request.path.endsWith('/automatic-repair')&&request.status===200),'real repair GET');
  if(summary.originalViewTaskEvents)throw Error('Progress reads must not automatically open a task window');
  const detail=view.nodes().find(node=>node.tag==='button'&&['查看修复任务','查看成片任务'].includes(textOf(node).trim()));
  if(!detail)throw Error('No current repair child task is available for read-only navigation');
  await click(detail);
  await until(()=>summary.requests.some(request=>request.path===`/api/v1/tasks/${summary.clickedTaskId}/activity`&&request.status===200),'real child task activity GET');
  summary.displayText=textOf(view.host).slice(-9000);summary.taskActivityText=textOf(view.body).slice(-9000);
  summary.repairPosts=summary.requests.filter(request=>request.method==='POST'&&request.path.endsWith('/automatic-repair')).length;
  summary.completedAt=new Date().toISOString();summary.outcome=summary.unexpectedWrites.length?'FAILED':'READ_ONLY_UI_PASSED';save();
  if(summary.unexpectedWrites.length)throw Error('The client attempted a write during read-only acceptance');
  console.log(JSON.stringify({outcome:summary.outcome,sourceTaskId,clickedTaskId:summary.clickedTaskId,repairPosts:summary.repairPosts,requests:summary.requests.length}));
}catch(error){summary.error={name:error.name,message:error.message};save();console.error(error.stack);process.exitCode=1;}
finally{for(const cleanup of cleanups.reverse())await cleanup();await server?.close();save();}
