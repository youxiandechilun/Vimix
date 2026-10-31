/** Actual authenticated read-only history viewer acceptance; no desktop control or writes. */
import assert from 'node:assert/strict';
import {writeFile} from 'node:fs/promises';
import {resolve} from 'node:path';
import {componentServer,mountComponent,click,textOf,settle} from '../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-import-history-read.mjs <projectId> [projectId ...]');
const root=resolve(import.meta.dirname,'../../../..'),appRoot=resolve(import.meta.dirname,'..');
const ids=process.argv.slice(2).map(Number);assert.ok(ids.length&&ids.every(id=>Number.isSafeInteger(id)&&id>0));
assert.ok(process.env.VIMIX_EXISTING_SESSION_TOKEN,'Use an existing authenticated Vimix session');
const values=new Map();globalThis.localStorage={getItem:key=>values.get(key)??null,setItem:(key,value)=>values.set(key,value),removeItem:key=>values.delete(key)};
const original=globalThis.fetch,requests=[],results=[];
globalThis.fetch=async(input,options={})=>{
  assert.equal(options.method??'GET','GET','Only reads are permitted');
  const url=new URL(String(input));assert.equal(url.origin,'http://127.0.0.1:18080');
  const response=await original(input,options);requests.push({method:'GET',path:url.pathname,status:response.status});return response;
};
let server;
try{
  server=await componentServer(appRoot,{hoistStatic:false});
   const {setToken}=await server.ssrLoadModule('/src/api/http.ts');setToken(existingSessionToken());
  const {accountApi,workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts');
   const profile=await accountApi.profile();assertExpectedOwner(profile);
  const History=(await server.ssrLoadModule('/src/components/workbench/ImportedProjectHistory.vue')).default;
  for(const projectId of ids){
    const cleanup=[],context={after:fn=>cleanup.push(fn)},expected=await workbenchApi.importHistory(projectId);assert.ok(expected);
    const view=await mountComponent(context,History,{projectId,ownerId:profile.id});
    const toggle=()=>view.nodes().find(n=>n.tag==='button'&&n.props.class==='history-toggle');
    const until=Date.now()+12000;while(!toggle()&&Date.now()<until){await settle();await new Promise(r=>setTimeout(r,15));}
    assert.ok(toggle(),'Imported source history was not available');await click(toggle());
    const text=textOf(view.host);for(const task of expected.tasks)assert.ok(text.includes(`来源任务 #${task.id}`));
    assert.equal(view.nodes().filter(n=>n.props.class==='source-task').length,expected.tasks.length);
    assert.equal(view.nodes().some(n=>n.props.role==='dialog'),false);
    assert.equal(view.nodes().filter(n=>n.tag==='button').length,1,'Source history must not expose execution controls');
    assert.equal(view.nodes().filter(n=>n.tag==='video').every(n=>Object.hasOwn(n.props,'controls')&&n.props.controls!==false&&n.props.preload==='none'),true);
    results.push({projectId,ownerId:profile.id,sourceProjectId:expected.sourceProjectId,tasks:expected.tasks.length,
      sourceStatuses:[...new Set(expected.tasks.map(t=>t.status))],videos:view.nodes().filter(n=>n.tag==='video').length,
      images:view.nodes().filter(n=>n.tag==='img').length,readOnly:true});
    for(const finish of cleanup.reverse())await finish();
  }
  await writeFile(outputPath(root,'logs/real-imported-project-history-read.json'),JSON.stringify({results,requests,businessWrites:0},null,2));
  process.stdout.write(JSON.stringify(results)+'\n');
}finally{if(server)await server.close();globalThis.fetch=original;values.clear();}
