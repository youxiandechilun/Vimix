/** One explicitly authorized real submission through compiled client SFCs and their real HTTP module.
 * No mocked responses, provider calls, plan writes, review acceptance, or external composition.
 */
import assert from 'node:assert/strict';
import {readFile,writeFile,open} from 'node:fs/promises';
import {resolve} from 'node:path';
import {h,ref} from '../frontend/apps/desktop/node_modules/vue/index.mjs';
import {componentServer,mountComponent,click,textOf,settle} from '../frontend/apps/desktop/tests/helpers/component-host.mjs';

if (process.argv.includes('--help') || process.argv.includes('-h')) {
  console.log('Historical paid acceptance: node scripts/real_reference_plan_client_generate.mjs --run-submit --plan=57|59\nFrozen project/plan/duration/budget guards are evidence from one acceptance. The .once latch and JSON journal must be retained; never delete them to retry an unknown request. This script is excluded from offline check.');
  process.exit(0);
}
assert.ok(process.argv.includes('--run-submit'),'Requires --run-submit; this is a real paid client submission.');
const planId=Number(process.argv.find(value=>value.startsWith('--plan='))?.slice(7)??57);
assert.ok([57,59].includes(planId),'Only the explicitly authorized acceptance plan IDs are allowed.');
const expectedDurations=planId===59?[4400,3630,3570]:[4010,4020,3570];
const root=resolve(import.meta.dirname,'..'),output=resolve(root,`logs/real-reference-plan${planId}-client-generate.json`);
const latch=await open(output+'.once','wx');await latch.writeFile(`Only one authorized plan ${planId} confirmation attempt. Read JSON journal before any further action.`);await latch.close();
const journal={startedAt:new Date().toISOString(),projectId:39,planId,maximumMicro:12000000,phase:'STARTED',confirmAttempted:false,requests:[],ui:[]};
let queue=Promise.resolve();const persist=()=>queue=queue.then(()=>writeFile(output,JSON.stringify(journal,null,2),'utf8'));
await persist();
const cleanup=[],context={after:callback=>cleanup.push(callback)};
const storage=new Map();Object.defineProperty(globalThis,'localStorage',{configurable:true,value:{getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)}});
Object.defineProperty(globalThis,'ResizeObserver',{configurable:true,value:class{
  constructor(){globalThis.HTMLElement.prototype.scrollTo=()=>{};globalThis.HTMLElement.prototype.scrollIntoView=()=>{};}observe(){}disconnect(){}
}});
const nativeFetch=globalThis.fetch;
let displayedQuote=null,confirmationPosts=0;
function validateQuote(quote){
  assert.equal(quote.planVersionId,planId);assert.equal(quote.stage,'SMART');assert.deepEqual(quote.blockers,[]);assert.equal(Number(quote.shortfallMicro),0);
  assert.ok(Number(quote.totalMicro)>0&&Number(quote.totalMicro)<=12000000,'Quote exceeds the explicitly authorized maximum');
  assert.ok(quote.lines.length>0&&quote.lines.every(line=>line.isDev===false));assert.ok(quote.review&&quote.review.isDev===false);
  for(const line of quote.lines)assert.equal(line.modelId,{IMAGE:10,VIDEO:11,SPEECH:12}[line.kind],`Unexpected ${line.kind} model`);
  assert.ok(quote.lines.some(line=>line.kind==='VIDEO'&&line.modelId===11));
  assert.equal(quote.units.filter(unit=>unit.stepType==='VIDEO').length,3);
}
function summary(path,body){
  if(path.startsWith('/api/v1/auth/login/'))return{code:body?.code,userId:body?.data?.userId};
  if(path.includes('/quote?')||path===`/api/v1/plans/${planId}/confirm`)return body;
  if(path==='/api/v1/projects/39/messages')return{code:body?.code,messages:body?.data?.map(m=>({id:m.id,kind:m.kind,status:m.status,planId:m.plan?.id,
    task:m.task&&{id:m.task.id,status:m.task.status,planId:m.task.planVersionId,canAutoRepair:m.task.canAutoRepair,errorCode:m.task.errorCode},
    chatTask:m.chatTask&&{id:m.chatTask.id,status:m.chatTask.status,errorCode:m.chatTask.errorCode}}))};
  if(path==='/api/v1/models/preferences')return{code:body?.code,selected:body?.data?.map(p=>({kind:p.kind,modelId:p.selectedModelId}))};
  if(path==='/api/v1/projects/39')return{code:body?.code,projectId:body?.data?.project?.id,userId:body?.data?.project?.userId,latestPlanId:body?.data?.latestPlan?.id};
  if(path===`/api/v1/plans/${planId}`)return{code:body?.code,plan:body?.data?.plan,shots:body?.data?.shots?.map(s=>({id:s.id,shotNo:s.shotNo,durationMs:s.durationMs,generationMethod:s.generationMethod})),shotAssets:body?.data?.shotAssets};
  if(path.endsWith('/automatic-repair'))return body;
  return{code:body?.code};
}
globalThis.fetch=async(input,init={})=>{
  const url=new URL(String(input));assert.equal(url.origin,'http://127.0.0.1:18080');
  const path=url.pathname+url.search,method=init.method??'GET',login=path==='/api/v1/auth/login/password';
  assert.ok(method==='GET'||login||method==='POST'&&path===`/api/v1/plans/${planId}/confirm`,'Unapproved write '+method+' '+path);
  const payload=init.body?JSON.parse(init.body):null;
  if(method==='POST'&&!login){
    assert.equal(++confirmationPosts,1,'Only one confirmation POST is authorized');validateQuote(displayedQuote);
    assert.equal(payload.stage,'SMART');assert.equal(payload.imageModelId,10);assert.equal(payload.videoModelId,11);
    if(payload.speechModelId!==undefined)assert.equal(payload.speechModelId,12);
    assert.equal(Number(payload.expectedTotalMicro),Number(displayedQuote.totalMicro));assert.deepEqual(payload.expectedReview,displayedQuote.review);
    journal.confirmAttempted=true;journal.phase='CONFIRM_REQUEST_SAVED';journal.confirmationRequest={method,path,body:payload};await persist();
  }
  const entry={method,path,startedAt:new Date().toISOString(),request:login?{redacted:true}:payload};journal.requests.push(entry);await persist();
  try{
    const response=await nativeFetch(input,init);const body=await response.clone().json();entry.status=response.status;entry.result=summary(path,body);entry.finishedAt=new Date().toISOString();
    if(path.includes(`/plans/${planId}/quote?`)&&body.code==='OK'){validateQuote(body.data);if(!url.searchParams.has('imageModelId'))displayedQuote=body.data;}
    if(path===`/api/v1/plans/${planId}/confirm`&&body.code==='OK'){
      assert.equal(body.data.planVersionId,planId);assert.equal(body.data.projectId,39);assert.equal(body.data.isDev,false);
      journal.generationTaskId=body.data.id;journal.phase='GENERATION_ACCEPTED';
    }
    await persist();return response;
  }catch(error){entry.failure={name:error.name,message:error.message};journal.phase=journal.confirmAttempted?'CONFIRM_RESULT_NEEDS_CHECKING':'READ_FAILED';await persist();throw error;}
};
let server;
try{
  server=await componentServer(resolve(root,'frontend/apps/desktop'),{hoistStatic:false});
  const {authApi,accountApi,workbenchApi,modelApi}=await server.ssrLoadModule('/src/api/modules.ts');
  const {setToken,request}=await server.ssrLoadModule('/src/api/http.ts');
  let identifier=process.env.VIMIX_STUDIO_TEST_USERNAME,password=process.env.VIMIX_STUDIO_TEST_PASSWORD;
  if(!identifier&&!password){const seed=await readFile(resolve(root,'database/seed/002_development_seed.sql'),'utf8');const match=/用户\s+([^\s/]+)\s*\/\s*([^\s。]+)/u.exec(seed);assert.ok(match);[identifier,password]=match.slice(1);}
  assert.ok(identifier&&password);const login=await authApi.loginPassword(identifier,password);password=null;assert.equal(login.userId,1,'Only the documented demo owner may run this acceptance');setToken(login.token);
  const profile=await accountApi.profile();assert.equal(profile.id,1);
  const project=await workbenchApi.get(39);assert.equal(project.project.id,39);assert.equal(project.latestPlan.id,planId);assert.equal(project.latestPlan.status,'DRAFT');
  const detail=await workbenchApi.plan(planId);assert.equal(detail.plan.projectId,39);assert.equal(detail.plan.status,'DRAFT');assert.equal(detail.plan.isDev,false);assert.deepEqual(detail.shots.map(s=>s.durationMs),expectedDurations);
  for(const shot of detail.shots)assert.deepEqual(new Set(detail.shotAssets[String(shot.id)]),new Set([41,42]));
  const preferences=await modelApi.preferences();for(const[kind,id]of[['IMAGE',10],['VIDEO',11],['SPEECH',12]])assert.equal(preferences.find(p=>p.kind===kind)?.selectedModelId,id);
  const explicitQuote=await request(`/api/v1/plans/${planId}/quote?stage=SMART&imageModelId=10&videoModelId=11&speechModelId=12`);validateQuote(explicitQuote);journal.preflightQuote=explicitQuote;await persist();
  const messages=await workbenchApi.messages(39);const {mediaBlockingTask}=await server.ssrLoadModule('/src/utils/generation-guard.ts');assert.equal(mediaBlockingTask(messages,planId),null,'The actual client still finds an unfinished blocking task');
  const MessageList=(await server.ssrLoadModule('/src/components/workbench/MessageList.vue')).default;
  const Confirm=(await server.ssrLoadModule('/src/components/workbench/ConfirmGenerateDialog.vue')).default;
  const selected=ref(null),finished=ref(false);
  const Root={setup:()=>()=>[h(MessageList,{messages,userName:profile.nickname??'验收用户',userAvatar:null,latestPlanId:planId,focusMessageId:null,
    onConfirmPlan:id=>{assert.equal(id,planId);selected.value=id;journal.ui.push({action:'plan-card-generate',planId:id,at:new Date().toISOString()});}}),
    h(Confirm,{open:selected.value!==null,planId:selected.value,stage:'SMART',onConfirmed:()=>{finished.value=true;selected.value=null;journal.ui.push({action:'normal-confirmation-completed',at:new Date().toISOString()});}})]};
  const view=await mountComponent(context,Root,{});
  const button=label=>view.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
  const wait=async(predicate,message)=>{const deadline=Date.now()+15000;while(!predicate()&&Date.now()<deadline){await settle();await new Promise(yes=>setTimeout(yes,20));}assert.ok(predicate(),message);};
  await wait(()=>button('生成完整视频'),'New saved plan generation button is unavailable');
  assert.equal(confirmationPosts,0);await click(button('生成完整视频'));
  await wait(()=>button('确认费用并自动成片')&&!button('确认费用并自动成片').props.disabled,'Normal quote confirmation is unavailable');
  validateQuote(displayedQuote);assert.equal(Number(displayedQuote.totalMicro),Number(explicitQuote.totalMicro));assert.deepEqual(displayedQuote.review,explicitQuote.review);
  journal.phase='NORMAL_QUOTE_DISPLAYED';journal.displayedQuote=displayedQuote;journal.ui.push({action:'quote-visible-before-confirm',text:textOf(view.body),at:new Date().toISOString()});await persist();
  assert.equal(confirmationPosts,0);await click(button('确认费用并自动成片'));
  await wait(()=>finished.value||journal.confirmAttempted&&journal.phase==='CONFIRM_RESULT_NEEDS_CHECKING','The sole confirmation has not completed');
  assert.equal(confirmationPosts,1);assert.ok(finished.value&&journal.generationTaskId,'Do not retry: inspect the persisted sole confirmation request.');
  journal.completedAt=new Date().toISOString();await persist();process.stdout.write(JSON.stringify({projectId:39,planId,generationTaskId:journal.generationTaskId,phase:journal.phase,log:output})+'\n');
}catch(error){journal.failure={name:error.name,message:error.message};if(!journal.confirmAttempted)journal.phase='BLOCKED_BEFORE_CONFIRM';await persist();process.stderr.write(JSON.stringify({phase:journal.phase,confirmAttempted:journal.confirmAttempted,error:error.message,log:output})+'\n');process.exitCode=1;
}finally{for(const callback of cleanup.reverse())await callback();if(server)await server.close();globalThis.fetch=nativeFetch;storage.clear();await queue;}
