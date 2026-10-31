/** Actual native draft + API reopen check. No disk draft writes or business writes permitted. */
import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import {resolve,join} from 'node:path';
import {createHash} from 'node:crypto';
import {ref,nextTick} from 'vue';
import {componentServer} from '../tests/helpers/component-host.mjs';
import {mountComposableHost} from '../tests/helpers/composable-host.mjs';
import {existingSessionToken,assertExpectedOwner,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-draft-recovery-read.mjs <projectId> <absoluteDraftDirectory>');
const app=resolve(import.meta.dirname,'..'),root=resolve(app,'../../..'),id=Number(process.argv[2]),directory=process.argv[3];
assert.ok(Number.isSafeInteger(id)&&id>0&&directory&&process.env.VIMIX_EXISTING_SESSION_TOKEN);
const storage=new Map();globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
const original=globalThis.fetch,requests=[];let writes=0;
globalThis.fetch=async(input,options={})=>{assert.equal(options.method??'GET','GET');const url=new URL(String(input));assert.equal(url.origin,'http://127.0.0.1:18080');const response=await original(input,options);requests.push({path:url.pathname,status:response.status});return response;};
const server=await componentServer(app,{hoistStatic:false});const cleanup=[];
try{
 const {setToken}=await server.ssrLoadModule('/src/api/http.ts');setToken(existingSessionToken());
 const {accountApi,workbenchApi}=await server.ssrLoadModule('/src/api/modules.ts'),profile=await accountApi.profile();assertExpectedOwner(profile);
 const project=await workbenchApi.get(id),{createLocalProjectStore}=await server.ssrLoadModule('/electron/localProjects.ts');
 const native=createLocalProjectStore({apiBase:'http://127.0.0.1:18080',defaultDirectory:directory});
 globalThis.window={vimixDesktop:{localProjects:{...native,settings:async()=>({directory,concurrency:3,retryCount:2}),saveDraft:async()=>{writes++;throw Error('Read-only draft acceptance forbids writes');}}}};
 const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts'),{useStudioLocalProjects}=await server.ssrLoadModule('/src/composables/use-studio-local-projects.ts');
 const ownerFolder=createHash('sha256').update(String(profile.id)).digest('hex').slice(0,32),file=join(directory,ownerFolder,String(id),'autosave','draft.json');
 const before=await readFile(file),passes=[];
 for(let pass=0;pass<2;pass++){
  const localCleanup=[],host=mountComposableHost({after:fn=>localCleanup.push(fn)},()=>{
   const projectId=ref(id),ownerId=ref(profile.id),studio=useStudioDocument(projectId,ownerId);
   const local=useStudioLocalProjects({projectId,ownerId,title:ref(project.project.title),document:studio.document,revision:studio.revision,updatedAt:studio.updatedAt,ready:studio.ready,save:studio.save});
   return {studio,local};
  });cleanup.push(()=>host.unmount());
  const {studio,local}=host.state;
  for(let until=Date.now()+15000;!studio.ready.value&&Date.now()<until;){await nextTick();await new Promise(resolve=>setTimeout(resolve,20));}
  assert.ok(studio.ready.value,studio.error.value);await new Promise(resolve=>setTimeout(resolve,900));
  assert.equal(studio.error.value,'');assert.equal(local.error.value,'');assert.equal(local.draftRecovery.value,null);assert.equal(writes,0);
  passes.push({pass:pass+1,ready:true,recoveryPrompt:false,draftWrites:writes});host.unmount();await new Promise(resolve=>setImmediate(resolve));
 }
 assert.deepEqual(await readFile(file),before);
 const summary={projectId:id,ownerId:profile.id,passes,fileUnchanged:true,draftWrites:writes,requests};
 await writeFile(outputPath(root,'logs/real-draft-recovery-read.json'),JSON.stringify(summary,null,2));console.log(JSON.stringify({projectId:id,passes,fileUnchanged:true,draftWrites:writes}));
}finally{for(const fn of cleanup.reverse())fn();await server.close();globalThis.fetch=original;}
