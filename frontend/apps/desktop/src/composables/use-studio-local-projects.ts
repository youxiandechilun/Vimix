import { computed, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { errorMessage, getToken } from "@/api/http";
import { readStudio, type StudioDocument } from "@/creation/studio-document";
import { studioDraftFingerprint } from "@/creation/studio-draft-fingerprint";

export interface StudioLocalRevision { projectId:number;title:string;revision:string;shots:number }
export interface StudioLocalPending { projectId:number;title:string;createdAt:string }
export interface StudioLocalSelection { shotId:string;imageCandidateId?:number;videoCandidateId?:number }
interface Options {
  projectId:Ref<number|null>;ownerId:Ref<number|null>;title:Ref<string>;document:Ref<StudioDocument>;
  revision:Ref<number>;updatedAt?:Ref<string|null>;ready:Ref<boolean>;save:()=>Promise<boolean>;
  selectedMedia?:Ref<StudioLocalSelection[]>|(()=>StudioLocalSelection[]|Promise<StudioLocalSelection[]>);
}
interface Context { owner:number;id:number;token:string;directory:string;sequence:number;loaded:boolean;blocked:boolean;signature:string }
interface Recovery { projectId:number;title:string;savedAt:string;document:StudioDocument }

/** Native snapshots are offline versions; draft recovery is explicit and never replaces the active document itself. */
export function useStudioLocalProjects(options:Options){
  const native=window.vimixDesktop?.localProjects,supported=computed(()=>!!native);
  const saving=ref(false),progress=ref<{projectId:number;completed:number;total:number;resumed:boolean}|null>(null),error=ref("");
  const directory=ref(""),concurrency=ref(3),retryCount=ref(2),snapshots=ref<StudioLocalRevision[]>([]),pending=ref<StudioLocalPending[]>([]);
  const draftRecovery=ref<Recovery|null>(null),draftSavedAt=ref<string|null>(null),refreshing=ref(false);
  let active:Context|null=null,sequence=0,listSequence=0,saveSequence=0,disposed=false,timer:ReturnType<typeof setTimeout>|undefined,defaultDirectory="",loadingSettings=false;
  const valid=(context:Context)=>!disposed&&active===context&&options.ownerId.value===context.owner&&options.projectId.value===context.id&&getToken()===context.token&&directory.value===context.directory;
  const settingsKey=(owner:number)=>`vimix.local-project-settings.v1:${owner}`;
  function persistSettings(){if(loadingSettings||!options.ownerId.value)return;try{localStorage.setItem(settingsKey(options.ownerId.value),JSON.stringify({directory:directory.value,concurrency:concurrency.value,retryCount:retryCount.value}));}catch{error.value="本地项目设置未能保存";}}
  function signature(){return studioDraftFingerprint(options.title.value,options.document.value);}
  async function writeDraft(context=active){
    if(!native||!context||!valid(context)||!context.loaded||context.blocked||draftRecovery.value||!options.ready.value)return false;
    try{const next=signature();if(next===context.signature)return true;
      const document=JSON.parse(JSON.stringify(readStudio(options.document.value))) as StudioDocument,title=options.title.value;
      const result=await native.saveDraft(context.id,title,document,context.token,context.directory);
      if(valid(context)){context.signature=next;draftSavedAt.value=result.savedAt;}return true;
    }catch(cause){if(valid(context))error.value=errorMessage(cause);return false;}
  }
  function scheduleDraft(){clearTimeout(timer);const context=active;timer=setTimeout(()=>{if(context&&valid(context))void writeDraft(context);},500);}
  async function activate(){
    clearTimeout(timer);const mine=++sequence;active=null;draftRecovery.value=null;draftSavedAt.value=null;error.value="";
    if(!native||!options.ready.value||!options.ownerId.value||!options.projectId.value||!getToken()||!directory.value)return;
    const context:Context={owner:options.ownerId.value,id:options.projectId.value,token:getToken()!,directory:directory.value,sequence:mine,loaded:false,blocked:false,signature:""};active=context;
    try{const record=await native.readDraft(context.id,context.token,context.directory);if(!valid(context))return;
      if(record){if(record.project.id!==context.id)throw Error("本地草稿不属于当前项目");const recovered=readStudio(record.project.document);
        const prior=studioDraftFingerprint(record.project.title,recovered);
        const cloudSavedAt=options.updatedAt?.value,newer=!cloudSavedAt||Date.parse(record.savedAt)>Date.parse(cloudSavedAt);
        if(newer&&prior!==signature())draftRecovery.value={projectId:context.id,title:record.project.title,savedAt:record.savedAt,document:recovered};
        else{context.signature=prior;draftSavedAt.value=record.savedAt;}}
      context.loaded=true;if(!draftRecovery.value)await writeDraft(context);
    }catch(cause){if(valid(context)){context.blocked=true;error.value=errorMessage(cause);}}
  }
  async function refresh(){
    const token=getToken(),owner=options.ownerId.value,folder=directory.value,mine=++listSequence;
    if(!native||!token||!owner||!folder)return;refreshing.value=true;
    try{const [versions,unfinished]=await Promise.all([native.snapshots(token,folder),native.pending(token,folder)]);
      if(!disposed&&mine===listSequence&&owner===options.ownerId.value&&token===getToken()&&folder===directory.value){snapshots.value=versions;pending.value=unfinished;}}
    catch(cause){if(!disposed&&mine===listSequence&&owner===options.ownerId.value&&token===getToken())error.value=errorMessage(cause);}
    finally{if(mine===listSequence)refreshing.value=false;}
  }
  async function loadSettings(){
    if(!native)return;const owner=options.ownerId.value,mine=++listSequence;loadingSettings=true;
    try{if(!defaultDirectory)defaultDirectory=(await native.settings()).directory;if(disposed||owner!==options.ownerId.value||mine!==listSequence)return;
      let saved:{directory?:string;concurrency?:number;retryCount?:number}|null=null;
      try{const raw=owner?localStorage.getItem(settingsKey(owner)):null;if(raw)saved=JSON.parse(raw);}catch{error.value="本地项目设置无法读取";}
      directory.value=typeof saved?.directory==="string"&&saved.directory.trim()?saved.directory:defaultDirectory;
      concurrency.value=Number.isInteger(saved?.concurrency)&&saved!.concurrency!>=1&&saved!.concurrency!<=6?saved!.concurrency!:3;
      retryCount.value=Number.isInteger(saved?.retryCount)&&saved!.retryCount!>=0&&saved!.retryCount!<=5?saved!.retryCount!:2;
    }catch(cause){if(!disposed&&owner===options.ownerId.value)error.value=errorMessage(cause);}
    finally{loadingSettings=false;if(!disposed&&owner===options.ownerId.value){void activate();void refresh();}}
  }
  async function saveLocal(projectId=options.projectId.value){
    const token=getToken(),owner=options.ownerId.value,folder=directory.value;
    if(!native||!projectId||!owner||!token||!folder||saving.value)return null;
    const local=projectId===options.projectId.value,context=active,activeProject=options.projectId.value,mine=++saveSequence;
    const stillCurrent=()=>!disposed&&mine===saveSequence&&activeProject===options.projectId.value&&owner===options.ownerId.value&&token===getToken()&&folder===directory.value;
    if(local&&draftRecovery.value){error.value="请先处理本地草稿恢复";return null;}
    saving.value=true;error.value="";progress.value={projectId,completed:0,total:0,resumed:false};
    try{
      let expectedRevision:number|undefined,savedSignature:string|undefined;
      const unchanged=()=>stillCurrent()&&(!local||(context===active&&!!context&&valid(context)&&options.ready.value&&!draftRecovery.value&&expectedRevision===options.revision.value&&savedSignature===signature()));
      if(local){
        if(!options.ready.value||!await options.save())throw Error("请先完成项目同步，再保存本地项目");if(!stillCurrent()||options.projectId.value!==projectId)return null;
        expectedRevision=options.revision.value;savedSignature=signature();
        await writeDraft(context);if(!unchanged()){if(stillCurrent())error.value="项目已变化，请重新保存本地项目";return null;}
      }
      const selection=local?await(typeof options.selectedMedia==="function"?options.selectedMedia():options.selectedMedia?.value):undefined;
      if(!unchanged()){if(stillCurrent())error.value="项目已变化，请重新保存本地项目";return null;}
      const selected=selection?JSON.parse(JSON.stringify(selection)) as StudioLocalSelection[]:[];
      const result=await native.save(projectId,token,{directory:folder,concurrency:concurrency.value,retryCount:retryCount.value,...(local?{expectedRevision,selectedMedia:selected}: {})});
      if(!unchanged()){if(stillCurrent())error.value="项目已变化，请重新保存本地项目";return null;}await refresh();return result;
    }catch(cause){if(stillCurrent())error.value=errorMessage(cause);return null;}
    finally{if(!disposed&&mine===saveSequence){saving.value=false;progress.value=null;}}
  }
  async function openSnapshot(revision:StudioLocalRevision|string,projectId=options.projectId.value){
    const token=getToken();if(!native||!token)return null;
    const id=typeof revision==="string"?projectId:revision.projectId,version=typeof revision==="string"?revision:revision.revision;
    if(!id)return null;try{return await native.open(id,version,token,directory.value);}catch(cause){error.value=errorMessage(cause);return null;}
  }
  async function chooseDirectory(){const previous=directory.value,owner=options.ownerId.value,token=getToken();const chosen=await window.vimixDesktop?.chooseDirectory(previous);if(chosen&&!disposed&&directory.value===previous&&owner===options.ownerId.value&&token===getToken())directory.value=chosen;return chosen??null;}
  async function openDirectory(){const token=getToken();if(!native||!token)return null;try{return await native.openDirectory(token,directory.value);}catch(cause){error.value=errorMessage(cause);return null;}}
  async function resolveDraftRecovery(apply:boolean):Promise<StudioDocument|null>{
    const recovery=draftRecovery.value,context=active;if(!recovery||!context||!valid(context)||recovery.projectId!==context.id)return null;
    // The caller obtains confirmation in its centered modal before invoking this method.
    const restored=apply?readStudio(JSON.parse(JSON.stringify(recovery.document))):null;
    if(native){try{const before=signature(),recoveryBefore=JSON.stringify(recovery),title=options.title.value,document=JSON.parse(JSON.stringify(readStudio(options.document.value)));
      // Native saves archive the previous local draft before atomically replacing it.
      // Both choices must finish this write before acknowledging the recovery prompt.
      const saved=await native.saveDraft(context.id,title,document,context.token,context.directory);if(!valid(context))return null;
      if(before!==signature()||draftRecovery.value!==recovery||JSON.stringify(draftRecovery.value)!==recoveryBefore){error.value="备份期间当前稿或恢复记录已变化，原恢复稿未应用";return null;}
      draftSavedAt.value=saved.savedAt;}
      catch(cause){if(valid(context))error.value=errorMessage(cause);return null;}}
    draftRecovery.value=null;
    if(!apply){context.signature=signature();error.value="";}
    return restored;
  }
  async function saveCheckpoint(episodeId:string|null,raw:string|null){const context=active;if(!native||!context||!valid(context))return false;try{await native.saveCheckpoint(context.id,episodeId,raw,context.token,context.directory);return valid(context);}catch(cause){if(valid(context))error.value=errorMessage(cause);return false;}}
  async function readCheckpoint(episodeId:string|null){const context=active;if(!native||!context||!valid(context))return null;try{const raw=await native.readCheckpoint(context.id,episodeId,context.token,context.directory);return valid(context)?raw:null;}catch(cause){if(valid(context))error.value=errorMessage(cause);return null;}}
  const unsubscribe=window.vimixDesktop?.onLocalProjectSaveProgress?.(value=>{if(saving.value&&value.projectId===progress.value?.projectId&&active?.token===getToken())progress.value=value;});
  const unsubscribeQuit=window.vimixDesktop?.onBeforeLocalProjectQuit?.(async()=>{clearTimeout(timer);if(active?.blocked)throw Error("本机草稿未能保存");if(active?.loaded&&!draftRecovery.value&&!await writeDraft())throw Error("本机草稿未能保存");});
  watch([options.ownerId],()=>{active=null;saveSequence++;snapshots.value=[];pending.value=[];progress.value=null;saving.value=false;void loadSettings();},{immediate:true,flush:"sync"});
  watch(options.projectId,()=>{saveSequence++;saving.value=false;progress.value=null;},{flush:"sync"});
  watch([options.projectId,options.ready,directory],()=>{void activate();},{flush:"sync"});
  watch([directory,concurrency,retryCount],()=>{persistSettings();if(!loadingSettings)void refresh();});
  watch([options.document,options.title],scheduleDraft,{deep:true});
  onBeforeUnmount(()=>{clearTimeout(timer);void writeDraft();disposed=true;active=null;listSequence++;unsubscribe?.();unsubscribeQuit?.();});
  return {supported,saving,progress,error,directory,concurrency,retryCount,snapshots,pending,draftRecovery,draftSavedAt,refreshing,
    refresh,saveLocal,openSnapshot,chooseDirectory,openDirectory,resolveDraftRecovery,saveCheckpoint,readCheckpoint,flushDraft:()=>writeDraft()};
}
