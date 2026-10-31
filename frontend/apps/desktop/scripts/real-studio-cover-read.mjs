/** Actual client read-only reopen acceptance. No business writes or model submissions are permitted. */
import {writeFileSync} from 'node:fs';
import {resolve} from 'node:path';
import {createHash} from 'node:crypto';
import {defineComponent,h,ref} from 'vue';
import {componentServer,mountComponent,settle} from '../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-cover-read.mjs <projectId>');

const appRoot=resolve(import.meta.dirname,'..'),root=resolve(appRoot,'../../..'),projectId=Number(process.argv[2]);
const sessionToken=existingSessionToken();
if(!Number.isSafeInteger(projectId)||projectId<1)throw Error('A valid project ID is required');
const out=outputPath(root,process.env.VIMIX_COVER_READ_OUTPUT??'logs/real-studio-cover-read.json'),summary={projectId,startedAt:new Date().toISOString(),requests:[],unexpectedWrites:[],passes:[]};
const save=()=>writeFileSync(out,JSON.stringify(summary,null,2));
const storage=new Map();globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem:(key,value)=>storage.set(key,value),removeItem:key=>storage.delete(key)};
const realFetch=globalThis.fetch;
globalThis.fetch=async(input,options={})=>{
  const url=new URL(typeof input==='string'?input:input.url),method=options.method??'GET';
  if(url.origin!=='http://127.0.0.1:18080'||method!=='GET'){
    summary.unexpectedWrites.push({method,path:url.pathname});save();throw Error('Read-only acceptance blocked a write before transport');
  }
  const response=await realFetch(input,options);
  if(!url.pathname.startsWith('/api/v1/auth/login/'))summary.requests.push({method,path:url.pathname,status:response.status});
  save();return response;
};
let server;const cleanup=[];
try{
  server=await componentServer(appRoot,{hoistStatic:false});
  const {http,setToken}=await server.ssrLoadModule('/src/api/http.ts');
  const {accountApi}=await server.ssrLoadModule('/src/api/modules.ts');
  const {useStudioDocument}=await server.ssrLoadModule('/src/composables/use-studio-document.ts');
  const CastStudio=(await server.ssrLoadModule('/src/components/studio/CastStudio.vue')).default;
  setToken(sessionToken);
  const profile=await accountApi.profile();assertExpectedOwner(profile);summary.ownerId=profile.id;
  const before=await http.get(`/api/v1/projects/${projectId}/studio`);summary.serverRevisionBefore=before.revision;
  const originallyStored=before.document.assets.filter(asset=>asset.assetId&&asset.imageUrl);
  summary.storedCovers=[];
  for(const asset of originallyStored){const url=new URL(asset.imageUrl),response=await fetch(asset.imageUrl);
    summary.storedCovers.push({assetId:asset.assetId,expired:Number(url.searchParams.get('exp'))*1000<Date.now(),status:response.status});await response.body?.cancel();}
  for(let pass=1;pass<=2;pass++){
    let controller;
    const Wrapper=defineComponent({setup(){controller=useStudioDocument(ref(projectId),ref(profile.id));
      return()=>h(CastStudio,{modelValue:controller.document.value.assets,visualStyle:controller.document.value.settings.visualStyle});}});
    const localCleanup=[],view=await mountComponent({after:fn=>localCleanup.push(fn)},Wrapper,{});
    const deadline=Date.now()+20000;
    while(Date.now()<deadline){await settle();if(controller.ready.value&&controller.document.value.assets.filter(asset=>asset.assetId).every(asset=>{
      try{return Number(new URL(asset.imageUrl).searchParams.get('exp'))*1000>Date.now();}catch{return false;}
    }))break;await new Promise(done=>setTimeout(done,25));}
    if(!controller.ready.value||controller.dirty.value)throw Error('Client did not restore a clean project');
    const covers=[];
    for(const asset of controller.document.value.assets.filter(asset=>asset.assetId)){
      const url=new URL(asset.imageUrl);if(Number(url.searchParams.get('exp'))*1000<=Date.now())throw Error('Client still uses expired cover');
      const response=await fetch(asset.imageUrl),bytes=Buffer.from(await response.arrayBuffer());
      if(!response.ok||!response.headers.get('content-type')?.startsWith('image/')||bytes.length<100)throw Error('Refreshed cover is not a real image');
      covers.push({assetId:asset.assetId,status:response.status,mimeType:response.headers.get('content-type'),bytes:bytes.length,sha256:createHash('sha256').update(bytes).digest('hex'),
        rendered:view.nodes().some(node=>node.tag==='img'&&node.props.src===asset.imageUrl)});
    }
    summary.passes.push({pass,revision:controller.revision.value,dirty:controller.dirty.value,covers});save();
    for(const fn of localCleanup.reverse())await fn();
  }
  const after=await http.get(`/api/v1/projects/${projectId}/studio`);
  summary.serverRevisionAfter=after.revision;summary.serverDocumentUnchanged=JSON.stringify(before.document)===JSON.stringify(after.document);
  summary.businessWrites=summary.requests.filter(request=>request.method!=='GET').length;
  if(before.revision!==after.revision||!summary.serverDocumentUnchanged||summary.unexpectedWrites.length)throw Error('Read-only acceptance altered server state or attempted a write');
  summary.outcome='REAL_CLIENT_REOPEN_COVERS_PASSED';summary.completedAt=new Date().toISOString();save();
  console.log(JSON.stringify({outcome:summary.outcome,projectId,passes:summary.passes.length,coverCounts:summary.passes.map(pass=>pass.covers.length),serverDocumentUnchanged:true,businessWrites:0}));
}catch(error){summary.error={name:error.name,message:error.message};save();console.error(error.stack);process.exitCode=1;}
finally{for(const fn of cleanup.reverse())await fn();await server?.close();save();}
