import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage, getToken, http, newKey } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import type { StudioDocument } from "@/creation/studio-document";
import type { CanvasCandidate } from "@/types/creative";
import type { CandidateView, MessageView, TaskRow } from "@/types/content";
import { canCarryPreviousTail } from "@/creation/algorithms";
import { canUseOriginalTail, videoSettings } from "@/creation/laoma-video-settings";
import { originalProjectionCurrent, originalShot } from "@/creation/original-storyboard-state";
import { canUseStudioPreviousTail } from "@/creation/studio-first-frame-decision";
import { hasManualStudioFirstFrame } from "@/creation/studio-video-input";
import { studioUsesPreviousTail } from "./use-studio-shot-generation";
import { assertStudioTargetDuration } from "@/creation/studio-target-duration";

interface ComposeRequest { expectedRevision:number; idempotencyKey:string; items:{shotId:string;candidateId?:number;assetId?:number}[] }
interface Journal { version:1; source:string; stage:"GENERATING"|"COMPOSING"|"DONE"|"FAILED"; request?:ComposeRequest; taskId?:number; candidate?:CandidateView }
export interface StudioFilmOptions {
  ownerId:Readonly<Ref<number|null>>; projectId:Readonly<Ref<number|null>>; document:Readonly<Ref<StudioDocument>>;
  revision:Readonly<Ref<number>>; ready:Readonly<Ref<boolean>>;
  videos:Readonly<Ref<Record<string,CanvasCandidate>>>; save():Promise<boolean>;
  generate():Promise<boolean>; refresh():Promise<unknown>; onError?(message:string):void;
  transport?: { compose(id:number,request:ComposeRequest):Promise<TaskRow>; task(id:number):Promise<TaskRow>; messages(id:number):Promise<MessageView[]> };
  pollIntervalMs?:number;
}
const cleanShot=(value:StudioDocument["shots"][number])=>{
  const {title,imageUrl,videoUrl,imageAssetId,videoAssetId,imageCandidateId,videoCandidateId,firstFrameAssetId,firstFrameUrl,firstFrameSignature,
    firstFrameSignatureVersion,firstFrameSource,firstFrameSourceCandidateId,firstFrameDecision,...shot}=value;return shot;
};
const canonical=(value:unknown):string=>JSON.stringify(value,(_key,item:unknown)=>item&&typeof item==="object"&&!Array.isArray(item)
  ?Object.fromEntries(Object.entries(item).sort(([left],[right])=>left.localeCompare(right))):item);
function normalizedSource(source:string):string {
  try{return canonical(JSON.parse(source));}catch{return source;}
}
/** Preserve the source comparison for compose receipts frozen before mandatory first frames. */
function legacyTailBinding(document:StudioDocument,shot:StudioDocument["shots"][number],index:number):boolean{
  const previous=document.shots[index-1];
  if(!previous||hasManualStudioFirstFrame(shot))return false;
  const video=videoSettings(document.settings.video);
  if(shot.firstFrameDecision&&!shot.promptOverride)
    return shot.firstFrameDecision.mode==="PREVIOUS_TAIL"&&canUseStudioPreviousTail(previous,shot);
  if(!video.carryTail)return false;
  if(originalProjectionCurrent(document)){
    const raw=originalShot(document.originalStoryboard,shot.id);
    return !!raw&&canUseOriginalTail(originalShot(document.originalStoryboard,previous.id),raw);
  }
  return canCarryPreviousTail(previous,{...shot,transition:"continue"});
}
function filmSource(document:StudioDocument,legacy:boolean):string {
  const video=videoSettings(document.settings.video);
  return canonical({script:document.script,source:document.storyboardSourceScript,shots:document.shots.map(cleanShot),
    ratio:document.settings.aspectRatio,style:document.settings.visualStyle,video,
    ...(legacy?{}:{firstFramePolicy:2}),
    firstFrames:document.shots.map((shot,index)=>{
      if(legacy)return video.referenceMode==="text"||legacyTailBinding(document,shot,index)?null:shot.firstFrameAssetId??null;
      return hasManualStudioFirstFrame(shot)&&!studioUsesPreviousTail(document,shot.id)?shot.firstFrameAssetId:null;
    }),
    videoAssets:document.shots.map(shot=>shot.videoAssetId??null),
    assets:document.assets.map(({id,kind,name,description,assetId,identityId,voiceDescription})=>({id,kind,name,description,assetId,identityId,voiceDescription}))});
}
/** Automatic first-frame binding and preview updates do not change authorship. */
export const studioFilmSource=(document:StudioDocument)=>filmSource(document,false);
const matchesFilmSource=(source:string|undefined,document:StudioDocument)=>source!==undefined
  &&(source===studioFilmSource(document)||source===filmSource(document,true));
const active=(task:TaskRow)=>["RUNNING","QUEUED","UNKNOWN","CANCEL_REQUESTED"].includes(task.status);
const snapshot=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
/** One full-film action drives media first, then an exact ordered Studio compose.
 * Reload recovers the same free compose request; it never starts paid media itself. */
export function useStudioFilm(options:StudioFilmOptions){
  const api=options.transport??{compose:(id:number,body:ComposeRequest)=>http.post<TaskRow>(`/api/v1/projects/${id}/studio/compose`,body),
    task:(id:number)=>http.get<TaskRow>(`/api/v1/tasks/${id}`),messages:(id:number)=>workbenchApi.studioMessages(id)};
  const journal=ref<Journal|null>(null),running=ref(false),error=ref(""),status=ref(""),storageBlocked=ref(false);
  const verifiedCandidateId=ref<number|null>(null);
  const result=computed(()=>matchesFilmSource(journal.value?.source,options.document.value)&&verifiedCandidateId.value===journal.value?.candidate?.id?journal.value?.candidate:null);
  const key=computed(()=>options.ownerId.value&&options.projectId.value?`vimix.studio.film.v1:${options.ownerId.value}:${options.projectId.value}`:null);
  let scopeVersion=0,disposed=false,timer:ReturnType<typeof setTimeout>|undefined;
  const current=()=>{const version=scopeVersion,owner=options.ownerId.value,id=options.projectId.value,token=getToken();return()=>!disposed&&version===scopeVersion&&owner===options.ownerId.value&&id===options.projectId.value&&token===getToken();};
  function clipSource(shot:StudioDocument["shots"][number]):ComposeRequest["items"][number]|null {
    const candidate=options.videos.value[shot.id];
    if(candidate&&!candidate.isDev&&candidate.previewUrl&&["AVAILABLE","SAVED"].includes(candidate.status)&&Number.isSafeInteger(candidate.candidateId)&&candidate.candidateId>0)
      return {shotId:shot.id,candidateId:candidate.candidateId};
    if(Number.isSafeInteger(shot.videoAssetId)&&(shot.videoAssetId??0)>0)return {shotId:shot.id,assetId:shot.videoAssetId};
    return null;
  }
  function persist(){if(!key.value||storageBlocked.value)return false;try{localStorage.setItem(key.value,JSON.stringify(journal.value));return true;}catch{storageBlocked.value=true;report("完整成片的进度无法保存，请恢复本机存储后继续");return false;}}
  function report(message:string){error.value=message;options.onError?.(message);}
  function schedule(){if(timer)clearTimeout(timer);timer=setTimeout(()=>{void resumeCompose();},options.pollIntervalMs??2000);}
  async function inspect(task:TaskRow,check:()=>boolean){
    if(!check()||!journal.value)return false;
    if(!Number.isSafeInteger(task.id)||task.id<1||task.taskType!=="COMPOSE"||task.isDev)throw Error("合成任务响应与当前项目不一致");
    journal.value.taskId=task.id;if(!persist())return false;
    if(active(task)){status.value="全部分镜已交付，正在合成视频";schedule();return false;}
    if(task.status!=="SUCCEEDED"){journal.value.stage="FAILED";persist();throw Error(task.errorMessage||"合成未完成，原镜头视频已保留，可继续合成");}
    const messages=await api.messages(options.projectId.value!);if(!check()||!journal.value)return false;
    const owner=messages.flatMap(message=>[message.task,message.chatTask]).find(item=>item?.id===task.id);
    const candidate=owner?.candidates.find(item=>item.kind==="VIDEO"&&!item.shotId&&!item.shotNo&&!item.isDev&&!!item.url&&["AVAILABLE","SAVED"].includes(item.status));
    if(!candidate){journal.value.stage="FAILED";delete journal.value.candidate;verifiedCandidateId.value=null;persist();throw Error("成片当前不可用，原镜头视频仍保留，可继续合成");}
    journal.value.stage="DONE";journal.value.candidate=candidate;verifiedCandidateId.value=candidate.id;persist();status.value="完整视频已合成";return true;
  }
  async function refreshDone():Promise<boolean>{
    if(running.value||storageBlocked.value||!options.ready.value||journal.value?.stage!=="DONE"||!journal.value.taskId)return false;
    const check=current(),saved=journal.value;running.value=true;
    try{return await inspect(await api.task(saved.taskId!),check);}catch(cause){if(check())report(errorMessage(cause));return false;}
    finally{if(check())running.value=false;}
  }
  async function resumeCompose():Promise<boolean>{
    if(running.value||storageBlocked.value||!options.ready.value||!journal.value||!options.projectId.value||!["COMPOSING","FAILED"].includes(journal.value.stage)||!journal.value.request)return false;
    const check=current(),saved=journal.value,request=journal.value.request;running.value=true;error.value="";
    try{if(!saved.taskId)assertStudioTargetDuration(options.document.value);const task=saved.taskId?await api.task(saved.taskId):await api.compose(options.projectId.value,snapshot(request));return await inspect(task,check);}
    catch(cause){if(check()){report(errorMessage(cause));status.value="合成结果待核实，原分镜视频保留";}return false;}
    finally{if(check())running.value=false;}
  }
  async function composeCurrent(check:()=>boolean):Promise<boolean>{
    assertStudioTargetDuration(options.document.value);
    const saved=journal.value;if(!saved||saved.source!==studioFilmSource(options.document.value))throw Error("分镜内容已更新，已生成视频保留，请按当前内容继续生成");
    await options.refresh();if(!check()||journal.value!==saved)return false;
    const items=options.document.value.shots.map(clipSource);
    if(!items.length||items.some(item=>!item)){status.value="正在等待全部分镜视频交付";return false;}
    if(!await options.save())throw Error("请先完成当前分镜同步");if(!check()||journal.value!==saved)return false;
    if(saved.source!==studioFilmSource(options.document.value))throw Error("同步期间分镜已更新，已生成视频保留");
    assertStudioTargetDuration(options.document.value);
    saved.stage="COMPOSING";saved.request={expectedRevision:options.revision.value,idempotencyKey:newKey(),items:items as ComposeRequest["items"]};
    if(!persist())return false;status.value="全部分镜已交付，正在合成视频";
    return inspect(await api.compose(options.projectId.value!,snapshot(saved.request)),check);
  }
  async function start(composeOnly=false):Promise<boolean>{
    if(running.value||storageBlocked.value||!options.ready.value||!key.value||!options.document.value.shots.length)return false;
    if(journal.value?.request&&journal.value.stage==="COMPOSING")return resumeCompose();
    if(journal.value?.stage==="DONE"&&matchesFilmSource(journal.value.source,options.document.value))return refreshDone();
    const check=current();running.value=true;error.value="";status.value="正在生成全部分镜";
    try{
      assertStudioTargetDuration(options.document.value);
      const source=studioFilmSource(options.document.value);
      journal.value={version:1,source,stage:"GENERATING"};if(!persist())return false;
      await options.refresh();if(!check())return false;
      const allVideos=options.document.value.shots.every(shot=>!!clipSource(shot));
      if(composeOnly&&!allVideos)throw Error("部分镜头缺少可合成的视频，请先生成缺少的镜头视频");
      if(!allVideos&&!await options.generate()){if(check())status.value="生成进度已保留，可继续生成";return false;}
      if(!check())return false;return await composeCurrent(check);
    }catch(cause){if(check())report(errorMessage(cause));return false;}
    finally{if(check())running.value=false;}
  }
  watch([options.ownerId,options.projectId],()=>{scopeVersion++;if(timer)clearTimeout(timer);journal.value=null;verifiedCandidateId.value=null;running.value=false;error.value="";status.value="";storageBlocked.value=false;
    if(!key.value)return;try{const raw=localStorage.getItem(key.value);if(!raw)return;const saved=JSON.parse(raw) as Journal;
      if(saved===null)return;if(saved.version!==1||typeof saved.source!=="string"||!["GENERATING","COMPOSING","DONE","FAILED"].includes(saved.stage)
        ||saved.request&&(!Number.isSafeInteger(saved.request.expectedRevision)||saved.request.expectedRevision<1||typeof saved.request.idempotencyKey!=="string"||!/^[A-Za-z0-9_-]{8,64}$/.test(saved.request.idempotencyKey)
          ||!Array.isArray(saved.request.items)||!saved.request.items.length||saved.request.items.length>300||new Set(saved.request.items.map(item=>item.shotId)).size!==saved.request.items.length
          ||saved.request.items.some(item=>typeof item.shotId!=="string"||!item.shotId||
            (Number.isSafeInteger(item.candidateId)&&item.candidateId!>0 ? item.assetId!=null : !Number.isSafeInteger(item.assetId)||item.assetId!<1||item.candidateId!=null)))
        ||saved.taskId!==undefined&&(!Number.isSafeInteger(saved.taskId)||saved.taskId<1)
        ||saved.stage==="DONE"&&(!saved.taskId||!saved.candidate||!Number.isSafeInteger(saved.candidate.id)))throw Error("invalid film journal");
      // Backend JSON maps may reorder keys. Keep the original request and task,
      // while comparing old v1 sources by content instead of serialization order.
      saved.source=normalizedSource(saved.source);journal.value=saved;
      status.value=saved.stage==="DONE"?"完整视频已合成":saved.stage==="GENERATING"?"生成进度已保留，可继续生成":"正在核实原合成任务";
    }catch{storageBlocked.value=true;report("完整成片进度无法读取，原记录保留，请先核实任务");}
  },{immediate:true,flush:"sync"});
  watch(options.ready,value=>{if(value&&journal.value?.stage==="COMPOSING")void resumeCompose();else if(value&&journal.value?.stage==="DONE")void refreshDone();},{immediate:true});
  onScopeDispose(()=>{disposed=true;scopeVersion++;if(timer)clearTimeout(timer);});
  return{running,error,status,result,storageBlocked,start,composeOnly:()=>start(true),resumeCompose,refreshDone};
}
