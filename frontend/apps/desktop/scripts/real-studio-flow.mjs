/** Real client SFC acceptance against loopback APIs. No OS input or mocked transport.
 * Invocation: node scripts/real-studio-flow.mjs --execute [--resume] [--through setup|storyboard|video]
 * Explicitly authorized real writes/model costs; uses the supplied session and current model preferences.
 */
import {readFileSync,writeFileSync,existsSync,mkdirSync} from 'node:fs';
import {resolve,dirname} from 'node:path';
import {createPinia,setActivePinia} from 'pinia';
import {createMemoryHistory,createRouter} from 'vue-router';
import {componentServer,mountComponent,click,textOf,settle} from '../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,requireExecution,flowStage,validateFlowPhase,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-flow.mjs --execute [--resume] [--through setup|storyboard|video]');

const appRoot=resolve(import.meta.dirname,'..'),root=resolve(appRoot,'../../..');
requireExecution();
const sessionToken=existingSessionToken(),through=flowStage();
const out=outputPath(root,'logs/real-script-client-flow.json'),storagePath=resolve(root,'data/temporary/real-script-client-storage.json');
mkdirSync(dirname(storagePath),{recursive:true});
const resume=process.argv.includes('--resume');
const state=resume&&existsSync(out)?JSON.parse(readFileSync(out,'utf8')):{startedAt:new Date().toISOString(),phase:'NEW',timeline:[],api:[]};
validateFlowPhase(state.phase,through);
if(state.error){state.previousErrors=[...(state.previousErrors??[]),state.error];delete state.error;}
const storage=new Map(resume&&existsSync(storagePath)?JSON.parse(readFileSync(storagePath,'utf8')):[]);
const persist=()=>writeFileSync(out,JSON.stringify(state,null,2));
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem(key,value){storage.set(key,value);writeFileSync(storagePath,JSON.stringify([...storage].filter(([key])=>key!=='vimix.token')));},removeItem(key){storage.delete(key);writeFileSync(storagePath,JSON.stringify([...storage].filter(([key])=>key!=='vimix.token')));}};
globalThis.ResizeObserver=class{observe(){}disconnect(){}};
let apiSequence=0;
const realFetch=globalThis.fetch;
globalThis.fetch=async(input,options)=>{
  const path=new URL(typeof input==='string'?input:input.url).pathname;
  const row={sequence:++apiSequence,method:options?.method??'GET',path,startedAt:new Date().toISOString()};
  const started=Date.now();
  try{const response=await realFetch(input,options);row.status=response.status;row.elapsedMs=Date.now()-started;
    if(!path.startsWith('/api/v1/auth/')){state.api.push(row);persist();}return response;
  }catch(error){row.error=error.name;row.elapsedMs=Date.now()-started;state.api.push(row);persist();throw error;}
};
const cleanups=[];const context={after:fn=>cleanups.push(fn)};
let server,host,videoStartedThisRun=false;
const log=(event,detail={})=>{state.timeline.push({at:new Date().toISOString(),event,...detail});persist();console.log(event,JSON.stringify(detail));};
try{
  server=await componentServer(appRoot,{hoistStatic:false});
  const {http,setToken}=await server.ssrLoadModule('/src/api/http.ts');setToken(sessionToken);
  const {workbenchApi,modelApi}=await server.ssrLoadModule('/src/api/modules.ts');
  const {useSession}=await server.ssrLoadModule('/src/stores/session.ts');
  const {useLibrary}=await server.ssrLoadModule('/src/stores/library.ts');
  const pinia=createPinia();setActivePinia(pinia);const session=useSession(pinia);await session.signIn(sessionToken);
  const owner=assertExpectedOwner(session.profile);
  if(state.ownerId!==undefined&&state.ownerId!==owner)throw Error('The saved acceptance state belongs to a different account');
  state.ownerId=owner;
  const preferences=await modelApi.preferences();
  for(const kind of ['TEXT','IMAGE',...(through==='video'?['VIDEO']:[])]){
    const preference=preferences.find(item=>item.kind===kind);
    if(!preference?.options?.some(option=>option.id===preference.selectedModelId&&!option.isDev&&option.priceReady))throw Error('Configure an available real '+kind+' model in the client before this run');
  }
  log('CURRENT_USER_MODEL_PREFERENCES',{models:preferences.map(({kind,selectedModelId,reasoningEffort})=>({kind,selectedModelId,reasoningEffort}))});
  const library=useLibrary(pinia);await library.refresh();
  if(!state.projectId){const created=await workbenchApi.create({creatorId:null,mode:'SAME_STYLE',replaceMode:'NONE',workspace:'STUDIO',title:'真实用户验收·剧本成片 '+new Date().toLocaleString('zh-CN')});state.projectId=created.project.id;await library.refresh();log('PROJECT_CREATED',{projectId:state.projectId});}
  const StudioPage=(await server.ssrLoadModule('/src/pages/studio/StudioPage.vue')).default;
  const router=createRouter({history:createMemoryHistory(),routes:[{path:'/studio/:projectId?',component:StudioPage}]});
  await router.push(`/studio/${state.projectId}?section=creative&tab=${['NEW','SCRIPT'].includes(state.phase)?'script':state.phase==='SETUP'?'cast':'storyboard'}`);
  host=await mountComponent(context,StudioPage,{}, {plugins:[pinia,router]});
  Object.assign(Object.getPrototypeOf(host.host),{pause(){},load(){},removeAttribute(name){delete this.props[name];}});
  const button=label=>host.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
  const field=label=>host.nodes().find(node=>node.props['aria-label']===label);
  const pageText=()=>textOf(host.host);
  const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
  async function until(predicate,label,minutes=15){const end=Date.now()+minutes*60_000;let lastLog=0;while(Date.now()<end){await settle();if(await predicate())return;if(Date.now()-lastLog>15000){lastLog=Date.now();state.pageText=pageText().slice(-6500);persist();console.log('waiting',label);}await delay(500);}throw Error('Timed out: '+label);}
  await until(()=>field('剧本文本')||button('一键生成制作')||button('继续原制作')||button('生成视频'),'project loaded',1);
  if(state.phase==='NEW'||state.phase==='SCRIPT'){
    const script='【场景：黄昏的修表店】\n沈知：还赶得上吗？\n周岚：表走了，就来得及。\n沈知把一只旧怀表轻放在柜台上，周岚接过怀表按下表冠。';
    field('剧本文本').props.onInput({target:{value:script}});await settle();
    await click(button('下一步'));await until(()=>!!button('一键生成制作'),'script next',1);
    state.phase='SETUP';state.script=script;log('SCRIPT_ENTERED');
    await click(button('一键生成制作'));log('ONE_CLICK_SETUP_STARTED');
  }else if(state.phase==='SETUP'&&button('继续原制作')){await click(button('继续原制作'));log('RESUMED_ORIGINAL_SETUP');}
  else if(state.phase==='SETUP'&&button('一键生成制作')){await click(button('一键生成制作'));log('ONE_CLICK_SETUP_CONTINUED');}
  if(state.phase==='SETUP'){
    await until(async()=>{const record=await http.get(`/api/v1/projects/${state.projectId}/studio`);state.document=record.document;state.revision=record.revision;
      const done=record.document.assets?.length&&record.document.assets.every(asset=>asset.assetId&&asset.imageSource==='GENERATED'&&asset.description?.trim());
      if(done){state.assetProof=record.document.assets.map(({id,kind,name,description,assetId,imageSource})=>({id,kind,name,description,assetId,imageSource}));return true;}
      const journal=storage.get(`vimix.studio.setup-flow.v1:${session.profile.id}:${state.projectId}`);if(journal&&JSON.parse(journal)?.state==='PAUSED'){state.pageText=pageText();throw Error('Platform setup paused: '+pageText().slice(-2500));}return false;
    },'all platform-designed setting images');
    log('ALL_SETTING_IMAGES_READY',{assets:state.assetProof.map(({kind,name,assetId})=>({kind,name,assetId}))});
    if(through==='setup'){state.outcome='SETUP_READY';persist();}
    else{state.phase='STORYBOARD';persist();const next=host.nodes().find(node=>node.tag==='button'&&/下一步：生成分镜|下一步：进入分镜/.test(textOf(node)));await click(next);log('STORYBOARD_STARTED');}
  }
  if(state.phase==='STORYBOARD'){
    await until(async()=>{const record=await http.get(`/api/v1/projects/${state.projectId}/studio`);state.document=record.document;state.revision=record.revision;
      if(record.document.shots?.length)return true;
      const journal=storage.get(`vimix.studio.setup-flow.v1:${session.profile.id}:${state.projectId}`);if(journal&&JSON.parse(journal)?.state==='PAUSED'){state.pageText=pageText();throw Error('Platform storyboard paused: '+pageText().slice(-2500));}return false;
    },'all storyboard shots');
    log('STORYBOARD_READY',{shots:state.document.shots.length,duration:state.document.shots.reduce((sum,shot)=>sum+shot.durationSeconds,0)});
    if(through==='storyboard'){state.outcome='STORYBOARD_READY';persist();}
    else{state.phase='VIDEO';persist();await click(button('生成视频'));videoStartedThisRun=true;log('VIDEO_STARTED');}
  }
  if(state.phase==='VIDEO'){
    if(resume&&!videoStartedThisRun&&button('生成视频')){await click(button('生成视频'));log('RESUMED_VIDEO_THROUGH_CLIENT');}
    await until(async()=>{const messages=await workbenchApi.studioMessages(state.projectId);state.taskProof=messages.flatMap(message=>[message.task,message.chatTask]).filter(Boolean).map(({id,status,generationStage,candidates,errorCode,errorMessage})=>({id,status,generationStage,errorCode,errorMessage,candidates}));
      const composed=state.taskProof.flatMap(task=>task.candidates??[]).find(candidate=>candidate.kind==='VIDEO'&&!candidate.shotNo&&!candidate.shotId&&!candidate.isDev&&candidate.url);
      if(composed){state.finalCandidate=composed;return true;}
      state.pageText=pageText().slice(-6500);
      const queue=storage.get(`vimix.studio.shot-runs.v1:${session.profile.id}:${state.projectId}`);
      if(queue&&JSON.parse(queue).queue&&!!button('继续原队列')&&/队列已暂停/.test(pageText()))throw Error('Platform video queue paused: '+pageText().slice(0,1400));
      return false;
    },'platform composition',20);
    state.outcome='COMPOSED';log('FINAL_VIDEO_READY',{candidateId:state.finalCandidate.id,url:state.finalCandidate.url});
  }
}catch(error){state.error={name:error.name,message:error.message,at:new Date().toISOString()};if(host)state.pageText=textOf(host.host).slice(-10000);persist();console.error(error.stack);process.exitCode=1;}
finally{for(const cleanup of cleanups.reverse())await cleanup();await server?.close();persist();}
