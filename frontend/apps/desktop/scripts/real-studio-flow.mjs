/** Real client SFC acceptance against loopback APIs. No OS input or mocked transport.
 * Invocation: node scripts/real-studio-flow.mjs --execute [--resume] [--through setup|storyboard|video]
 * Explicitly authorized real writes/model costs; uses the supplied session and current model preferences.
 */
import {readFileSync,writeFileSync,existsSync,mkdirSync} from 'node:fs';
import {resolve,dirname} from 'node:path';
import {createPinia,setActivePinia} from 'pinia';
import {createMemoryHistory,createRouter} from 'vue-router';
import {createHash} from 'node:crypto';
import {componentServer,mountComponent,click,textOf,settle} from '../tests/helpers/component-host.mjs';
import {existingSessionToken,assertExpectedOwner,requireExecution,flowOptions,validateFlowPhase,matchingFilmCandidate,matchingFirstFrameCandidate,matchingFirstFrameAsset,configureStudioFlowDocument,hasStudioSetupReceipt,printHelp,outputPath} from './real-acceptance.mjs';
printHelp('node scripts/real-studio-flow.mjs --execute [--resume] [--through setup|storyboard|video] [--script-file <path>] [--journal <path>] [--segment-seconds <1..30>] [--expected-shots <count>] [--max-assets <count>] [--first-frame] [--save-final]');

const appRoot=resolve(import.meta.dirname,'..'),root=resolve(appRoot,'../../..');
requireExecution();
const sessionToken=existingSessionToken(),options=flowOptions(),through=options.through;
const out=outputPath(root,options.journal??'logs/real-script-client-flow.json'),storagePath=options.journal?out.replace(/\.json$/i,'')+'.storage.json':resolve(root,'data/temporary/real-script-client-storage.json');
mkdirSync(dirname(storagePath),{recursive:true});
const resume=process.argv.includes('--resume');
if(options.journal&&!resume&&(existsSync(out)||existsSync(storagePath)))throw Error('The explicit journal already exists; use --resume or select a new journal');
const state=resume&&existsSync(out)?JSON.parse(readFileSync(out,'utf8')):{startedAt:new Date().toISOString(),phase:'NEW',timeline:[],api:[]};
if(resume&&!existsSync(out))throw Error('The original flow journal is missing; refusing to create a replacement project');
validateFlowPhase(state.phase,through);
const customScript=options.scriptFile?readFileSync(resolve(options.scriptFile),'utf8').replace(/^\uFEFF/,''):undefined;
if(options.scriptFile)state.scriptFile=resolve(options.scriptFile);
if(customScript!==undefined&&(!customScript.trim()||customScript.length>50000))throw Error('--script-file must contain 1 to 50000 characters');
if(resume&&customScript!==undefined&&state.script!==undefined&&customScript!==state.script)throw Error('The supplied script differs from the original journal');
if(resume&&options.segmentSeconds!==undefined&&state.segmentSeconds!==undefined&&options.segmentSeconds!==state.segmentSeconds)throw Error('The requested segment length differs from the original journal');
state.segmentSeconds??=options.segmentSeconds;state.expectedShots??=options.expectedShots;state.maxAssets??=options.maxAssets;
if(resume&&options.firstFrame&&state.firstFrame===false)throw Error('Do not change the original video reference mode while resuming');
state.firstFrame??=options.firstFrame;
if(state.error){state.previousErrors=[...(state.previousErrors??[]),state.error];delete state.error;}
const storage=new Map(resume&&existsSync(storagePath)?JSON.parse(readFileSync(storagePath,'utf8')):[]);
const persist=()=>writeFileSync(out,JSON.stringify(state,null,2));
globalThis.localStorage={getItem:key=>storage.get(key)??null,setItem(key,value){storage.set(key,value);writeFileSync(storagePath,JSON.stringify([...storage].filter(([key])=>key!=='vimix.token')));},removeItem(key){storage.delete(key);writeFileSync(storagePath,JSON.stringify([...storage].filter(([key])=>key!=='vimix.token')));}};
globalThis.ResizeObserver=class{observe(){}disconnect(){}};
let apiSequence=state.api.reduce((highest,row)=>Math.max(highest,row.sequence??0),0);
const realFetch=globalThis.fetch;
globalThis.fetch=async(input,requestOptions)=>{
  const url=new URL(typeof input==='string'?input:input instanceof URL?input.href:input.url),path=url.pathname;
  if(url.origin!=='http://127.0.0.1:18080')throw Error('Real flow only permits the local business API');
  const body=typeof requestOptions?.body==='string'?JSON.parse(requestOptions.body):undefined;
  if(state.maxAssets&&path.endsWith('/studio/asset-plans')&&body?.items?.length>state.maxAssets)throw Error('The setting-image batch exceeds --max-assets');
  if(state.maxAssets&&path.endsWith('/studio')&&body?.document?.assets?.length>state.maxAssets)throw Error('The detected setting count exceeds --max-assets; no image batch was authorized');
  const row={sequence:++apiSequence,method:requestOptions?.method??'GET',path,startedAt:new Date().toISOString(),
    ...(body?{requestKey:body.clientRequestId??body.idempotencyKey??body.clientMessageId??body.clientRequestKey??null,expectedRevision:body.expectedRevision??null,stage:body.stage??null}: {})};
  if(/\/studio\/media-plans?$/.test(path))row.mediaInputs=(body?.items??(body?.kind?[body]:[])).map(({kind,prompt,firstFrameAssetId,referenceAssetIds,durationSeconds})=>({kind,prompt,promptSha256:typeof prompt==='string'?createHash('sha256').update(prompt,'utf8').digest('hex'):null,firstFrameAssetId,referenceAssetIds,durationSeconds}));
  const started=Date.now();
  try{const response=await realFetch(input,requestOptions);row.status=response.status;row.elapsedMs=Date.now()-started;
    if(row.method!=='GET'&&response.headers.get('content-type')?.includes('application/json')){
      const envelope=await response.clone().json().catch(()=>null),data=envelope?.data;
      row.traceId=envelope?.traceId??null;row.resultCode=envelope?.code??null;
      row.result={id:data?.id??null,taskId:data?.taskId??data?.task?.id??null,authorizationId:data?.authorizationId??data?.task?.authorizationId??null,
        planId:data?.plan?.id??null,projectId:data?.projectId??data?.project?.id??null,movedAssetId:data?.movedAssetId??null};
    }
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
  if((state.segmentSeconds||state.firstFrame)&&!state.segmentConfigured){
    const record=await http.get(`/api/v1/projects/${state.projectId}/studio`);
    const {readStudio}=await server.ssrLoadModule('/src/creation/studio-document.ts');
    const document=configureStudioFlowDocument(record.document,state,readStudio);
    await http.put(`/api/v1/projects/${state.projectId}/studio`,{expectedRevision:record.revision,document});
    state.segmentConfigured=true;log('GENERATION_SETTINGS_CONFIGURED',{seconds:state.segmentSeconds,firstFrame:state.firstFrame});
  }
  const {studioFilmSource}=await server.ssrLoadModule('/src/composables/use-studio-film.ts');
  const StudioPage=(await server.ssrLoadModule('/src/pages/studio/StudioPage.vue')).default;
  const router=createRouter({history:createMemoryHistory(),routes:[{path:'/studio/:projectId?',component:StudioPage}]});
  await router.push(`/studio/${state.projectId}?section=creative&tab=${['NEW','SCRIPT'].includes(state.phase)?'script':state.phase==='SETUP'?'cast':'storyboard'}`);
  host=await mountComponent(context,StudioPage,{}, {plugins:[pinia,router]});
  Object.assign(Object.getPrototypeOf(host.host),{pause(){},load(){},removeAttribute(name){delete this.props[name];}});
  const button=label=>host.nodes().find(node=>node.tag==='button'&&textOf(node).trim()===label);
  const filmAction=()=>button('一键生成视频')??host.nodes().find(node=>node.tag==='button'&&/^继续生成剩余 \d+ 镜$/.test(textOf(node).trim()))??button('合成全部视频');
  const field=label=>host.nodes().find(node=>node.props['aria-label']===label);
  const pageText=()=>textOf(host.host);
  const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
  async function until(predicate,label,minutes=15){const end=Date.now()+minutes*60_000;let lastLog=0;while(Date.now()<end){await settle();if(await predicate())return;if(Date.now()-lastLog>15000){lastLog=Date.now();state.pageText=pageText().slice(-6500);persist();console.log('waiting',label);}await delay(500);}throw Error('Timed out: '+label);}
  async function startSetupAction(label,event){
    await until(()=>!!button(label)&&!button(label).props.disabled,'enabled '+label,1);
    const sequence=apiSequence;await click(button(label));log(event);
    await until(async()=>{
      if(hasStudioSetupReceipt(storage,owner,state.projectId,state.script)
        ||state.api.some(row=>row.sequence>sequence&&row.method==='POST'&&row.path===`/api/v1/projects/${state.projectId}/studio/ai`))return true;
      const record=await http.get(`/api/v1/projects/${state.projectId}/studio`);
      return !!record.document.assets?.length&&record.document.assets.every(asset=>asset.assetId&&asset.imageSource==='GENERATED'&&asset.description?.trim());
    },
      'setup did not establish a flow, AI request or setting-image receipt; inspect the saved page state',0.5);
  }
  await until(()=>field('剧本文本')||button('一键生成制作')||button('继续原制作')||button('生成视频'),'project loaded',1);
  if(state.phase==='NEW'||state.phase==='SCRIPT'){
    const script=customScript??state.script??'【场景：黄昏的修表店】\n沈知：还赶得上吗？\n周岚：表走了，就来得及。\n沈知把一只旧怀表轻放在柜台上，周岚接过怀表按下表冠。';
    state.script=script;state.scriptSha256=createHash('sha256').update(script,'utf8').digest('hex');persist();
    field('剧本文本').props.onInput({target:{value:script}});await settle();
    await click(button('下一步'));await until(()=>!!button('一键生成制作'),'script next',1);
    state.phase='SETUP';state.script=script;log('SCRIPT_ENTERED');
    await startSetupAction('一键生成制作','ONE_CLICK_SETUP_STARTED');
  }else if(state.phase==='SETUP'&&button('继续原制作')){await startSetupAction('继续原制作','RESUMED_ORIGINAL_SETUP');}
  else if(state.phase==='SETUP'&&button('一键生成制作')){await startSetupAction('一键生成制作','ONE_CLICK_SETUP_CONTINUED');}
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
    if(state.expectedShots&&state.document.shots.length!==state.expectedShots)throw Error('The actual storyboard does not match --expected-shots; video generation was not authorized');
    if(state.segmentSeconds&&state.document.shots.some(shot=>shot.durationSeconds!==state.segmentSeconds))throw Error('The actual shot duration differs from --segment-seconds; video generation was not authorized');
    if(through==='storyboard'){state.outcome='STORYBOARD_READY';persist();}
    else{
      if(state.firstFrame){
        const queueKey=`vimix.studio.shot-runs.v1:${owner}:${state.projectId}`;
        const receipt=()=>JSON.parse(storage.get(queueKey)??'null');
        if(button('高级编辑'))await click(button('高级编辑'));
        if(state.firstFrameStarted&&!receipt()?.runs?.length&&!receipt()?.queue)throw Error('The original first-frame receipt is missing; refusing to resubmit paid image generation');
        if(!state.firstFrameStarted){
          await until(()=>!!button('补齐缺少的镜头图片')&&!button('补齐缺少的镜头图片').props.disabled,'normal first-frame action ready',1);
          const action=button('补齐缺少的镜头图片');if(!action||action.props.disabled)throw Error('The normal client first-frame action is unavailable');
          state.firstFrameStarted=true;persist();await click(action);log('FIRST_FRAME_QUEUE_STARTED');
        }else if(receipt()?.queue){
          if(receipt().queue.stage!=='image')throw Error('The original queue is not a first-frame queue');
          await until(()=>!!button('继续原队列'),'first-frame queue recovery control',1);
          const action=button('继续原队列');if(action.props.disabled)throw Error('The original first-frame queue cannot currently resume');
          await click(action);log('RESUMED_ORIGINAL_FIRST_FRAME_QUEUE');
        }
        await until(async()=>{
          const current=await http.get(`/api/v1/projects/${state.projectId}/studio`),messages=await workbenchApi.studioMessages(state.projectId),runs=receipt()?.runs??[];
          const proofs=current.document.shots.map(shot=>{
            const run=[...runs].reverse().find(run=>run.shotId===shot.id&&run.stage==='image'&&run.signature===shot.firstFrameSignature),candidate=matchingFirstFrameCandidate(messages,run,shot);
            if(!candidate)return null;
            const asset=matchingFirstFrameAsset(state.api,candidate.id,shot.firstFrameAssetId);
            return asset?{shotId:shot.id,planId:run.planId,backendShotId:run.backendShotId,candidateId:candidate.id,...asset,signature:shot.firstFrameSignature,requestKey:state.api.find(row=>row.path===`/api/v1/plans/${run.planId}/confirm`)?.requestKey??null,prompt:shot.firstFramePrompt??null}:null;
          });
          if(proofs.length&&proofs.every(Boolean)){state.firstFrameProof=proofs;state.document=current.document;log('EXACT_SHOT_FIRST_FRAMES_VERIFIED',{frames:proofs});return true;}
          if(receipt()?.queue&&/队列已暂停/.test(pageText()))throw Error('The first-frame queue paused; resume this exact journal to verify the original requests');
          return false;
        },'controlled first frames for these exact shots');
      }
      await until(()=>!!filmAction()&&!filmAction().props.disabled,'normal video action ready',1);
      state.phase='VIDEO';persist();const action=filmAction();
      await click(action);videoStartedThisRun=true;log('VIDEO_STARTED');
    }
  }
  if(state.phase==='VIDEO'){
    if(resume&&!videoStartedThisRun){
      const filmKey=`vimix.studio.film.v1:${owner}:${state.projectId}`,film=JSON.parse(storage.get(filmKey)??'null');
      const queue=JSON.parse(storage.get(`vimix.studio.shot-runs.v1:${owner}:${state.projectId}`)??'null');
      if(!film&&!queue?.queue||film?.stage==='GENERATING'&&!queue?.queue&&!queue?.runs?.length)throw Error('The original film/shot queue receipt is missing; refusing to restart paid video generation');
      if(!film||film.stage==='GENERATING'){
        if(queue?.runs?.some(run=>run.stage==='video'&&run.phase==='FAILED'))throw Error('An original video request has failed; inspect the receipt and explicitly retry it in the client rather than silently creating a new paid request');
        await until(()=>!!filmAction()&&!filmAction().props.disabled,'original full-film continuation ready',1);
        await click(filmAction());log('RESUMED_ORIGINAL_VIDEO_RECEIPT',{hasComposeReceipt:!!film,hasShotQueue:!!queue?.queue});
      }
    }
    await until(async()=>{const messages=await workbenchApi.studioMessages(state.projectId);state.taskProof=messages.flatMap(message=>[message.task,message.chatTask]).filter(Boolean).map(({id,status,taskType,planVersionId,authorizationId,clientRequestId,generationStage,candidates,errorCode,errorMessage})=>({id,status,taskType,planVersionId,authorizationId:authorizationId??null,clientRequestId:clientRequestId??null,generationStage,errorCode,errorMessage,candidates}));
      const current=await http.get(`/api/v1/projects/${state.projectId}/studio`);
      const film=JSON.parse(storage.get(`vimix.studio.film.v1:${owner}:${state.projectId}`)??'null');
      const composed=matchingFilmCandidate(messages,film,studioFilmSource(current.document));
      state.receipts=[...storage].filter(([key])=>/vimix\.studio\.(film|shot-runs|ai|setup-flow|asset-plans)\./.test(key)).map(([key,raw])=>({key,value:JSON.parse(raw)}));
      if(composed){state.finalCandidate=composed;return true;}
      state.pageText=pageText().slice(-6500);
      const queue=storage.get(`vimix.studio.shot-runs.v1:${session.profile.id}:${state.projectId}`);
      if(queue&&JSON.parse(queue).queue&&!!button('继续原队列')&&/队列已暂停/.test(pageText()))throw Error('Platform video queue paused: '+pageText().slice(0,1400));
      return false;
    },'platform composition',20);
    state.outcome='COMPOSED';log('FINAL_VIDEO_READY',{candidateId:state.finalCandidate.id,url:state.finalCandidate.url});
    if(options.saveFinal){const work=await workbenchApi.saveCandidate(state.finalCandidate.id);state.savedWork={id:work.id,title:work.title,url:work.url};state.outcome='SAVED';log('FINAL_WORK_SAVED',{candidateId:state.finalCandidate.id,workId:work.id});}
  }
}catch(error){state.error={name:error.name,message:error.message,at:new Date().toISOString()};if(host)state.pageText=textOf(host.host).slice(-10000);persist();console.error(error.stack);process.exitCode=1;}
finally{for(const cleanup of cleanups.reverse())await cleanup();await server?.close();persist();}
