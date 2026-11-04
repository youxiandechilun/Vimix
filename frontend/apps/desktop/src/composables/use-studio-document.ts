import { computed, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { ApiError, errorMessage, getToken, http } from "@/api/http";
import { assetApi } from "@/api/modules";
import { emptyStudio, readStudio, type StudioDocument } from "@/creation/studio-document";
import { getStudioDraftStore } from "@/utils/studio-draft-store";

interface StudioRecord { projectId: number; revision: number; document: unknown; updatedAt: string | null }
interface LocalDraft { baseRevision: number; dirty: boolean; document: StudioDocument }
interface Context {
  owner: number | null; project: number | null; name: string | null; token: string | null;
  edits: number; inFlight: boolean; corrupt: string | null; unreadable: boolean; readRaw: string | null;
  sequence:number; pending:number; failed:boolean; readBaseRevision:number; readDone?:Promise<void>; tail?:Promise<boolean>;
}

function checkedRecord(record: StudioRecord, projectId: number): StudioRecord {
  if (!record || record.projectId !== projectId || !Number.isSafeInteger(record.revision) || record.revision < 0)
    throw Error("创作项目响应与当前项目不一致，请重新读取");
  return { ...record, document: readStudio(record.document) };
}

/** Account/project-scoped journal and one revision-checked save loop per context. */
type DraftStore = ReturnType<typeof getStudioDraftStore>;
type JournalResult = boolean | Promise<boolean>;
const promised = <T>(value:T|Promise<T>):value is Promise<T> => !!value && typeof (value as Promise<T>).then === "function";
// A new component/context also waits for snapshots still queued by the old
// component, before those snapshots have reached the store's own write queue.
const draftWrites=new WeakMap<DraftStore,Map<string,Promise<boolean>>>();
const retiredDraftWaiters=new WeakMap<DraftStore,Map<string,Set<()=>void>>>();

export function useStudioDocument(projectId: Ref<number | null>, ownerId: Ref<number | null>, store:DraftStore = getStudioDraftStore()) {
  const document = ref<StudioDocument>(emptyStudio());
  const revision = ref(0), loading = ref(false), saving = ref(false), error = ref("");
  const updatedAt = ref<string | null>(null);
  const dirty = ref(false), ready = ref(false), conflict = ref<StudioRecord | null>(null), localSaving=ref(false);
  const status = computed(() => !ownerId.value ? "等待账号加载" : loading.value ? "正在读取" : saving.value ? "正在保存"
    : conflict.value ? "存在版本冲突" : error.value ? localError ? "本机草稿需处理" : "等待同步"
      : localSaving.value ? "本机保存中" : dirty.value ? "本机已保存" : projectId.value ? "已同步" : "本机草稿");
  let active: Context | null = null, suppress = false, localError = "";
  let retired=false,unsubscribeQuit:(()=>void)|undefined;
  const retiredListeners=new Map<string,()=>void>();
  let saveTimer: ReturnType<typeof setTimeout> | undefined;
  let activeSave: { context: Context; promise: Promise<boolean> } | null = null;
  const contexts=new Map<string,Context>(), pendingJournals=new Set<Promise<boolean>>();
  const current = (context: Context) => active === context;
  const authenticated = (context: Context) => current(context) && context.token === getToken();
  function releaseRetiredQuit():void {
    if(!retired||pendingJournals.size||[...contexts.values()].some(context=>context.failed||context.pending))return;
    unsubscribeQuit?.();unsubscribeQuit=undefined;
    const waiters=retiredDraftWaiters.get(store);
    for(const [name,listener]of retiredListeners){waiters?.get(name)?.delete(listener);if(!waiters?.get(name)?.size)waiters?.delete(name);}
    retiredListeners.clear();
  }

  function storageMessage(cause:unknown):string {
    const name=cause&&typeof cause==="object"&&"name" in cause?cause.name:"";
    if(name==="QuotaExceededError")return "本机草稿存储配额不足，请导出项目备份后重试";
    if(name==="SecurityError"||name==="NotAllowedError")return "本机草稿存储访问被拒绝，请检查应用存储权限后重试";
    if(name==="StudioDraftConflictError")return "本机草稿在读取后发生变化，原记录已保留，请重新读取后再保存";
    if(cause instanceof Error&&(name==="VersionError"||/^(本机创作草稿|创作草稿数据库|无效的创作草稿|创作草稿必须)/u.test(cause.message)))return cause.message;
    return cause instanceof Error&&/创作项目|素材|分镜|本机草稿无法读取/u.test(cause.message)?cause.message:"本机草稿存储不可用，请导出项目备份后重试";
  }
  function localFailure(context:Context,message:string,sequence=context.sequence):void {
    if(sequence!==context.sequence)return;
    context.failed=true;
    if(authenticated(context)){localError=message;error.value=message;}
  }
  function journal(archiveCorrupt = false): JournalResult {
    const context=active;if(!context?.name)return false;
    // Before the first read, the visible empty document is only a placeholder.
    // Leaving or flushing an untouched context must never persist that placeholder.
    if(context.readDone&&context.edits===0)return context.readDone.then(()=>!context.unreadable&&!context.failed);
    const name=context.name,sequence=++context.sequence,reading=!!context.readDone;
    let raw:string;
    try {raw=JSON.stringify({baseRevision:revision.value,dirty:dirty.value||context.inFlight,document:readStudio(document.value)});}
    catch(cause){localFailure(context,cause instanceof Error?cause.message:"创作项目数据无法序列化，原草稿已保留",sequence);return false;}
    const complete=(success:boolean)=>{
      if(sequence===context.sequence){
        context.failed=!success;
        if(success&&authenticated(context)){if(localError&&error.value===localError)error.value="";localError="";}
        if(success&&archiveCorrupt)for(const listener of [...(retiredDraftWaiters.get(store)?.get(name)??[])])listener();
      }
      return success;
    };
    const write=():void|Promise<void>=>{
      if(context.unreadable&&context.corrupt===null){
        if(!archiveCorrupt)throw Error("本机草稿无法读取，原记录已保留；编辑或保存前会先备份原记录");
        const reread=store.read(name);
        const restore=(previous:string|null)=>{context.corrupt=previous;context.unreadable=false;return write();};
        return promised(reread)?reread.then(restore):restore(reread);
      }
      const previous=context.corrupt;
      if(previous!==null&&!archiveCorrupt)throw Error("本机草稿无法读取，原记录已保留；编辑或保存前会先备份原记录");
      const saved=reading?JSON.stringify({...JSON.parse(raw),baseRevision:context.readBaseRevision}):raw;
      const result=store.write(name,saved,previous===null?undefined:{key:`${name}:unreadable:${Date.now()}:${Math.random().toString(36).slice(2)}`,raw:previous});
      const written=()=>{if(previous!==null&&context.corrupt===previous){context.corrupt=null;context.unreadable=false;}};
      if(promised(result))return result.then(written);written();
    };
    const attempt=():JournalResult=>{
      if(!archiveCorrupt&&(context.unreadable||context.corrupt!==null))return complete(false);
      try {const result=write();return promised(result)?result.then(()=>complete(true),cause=>{localFailure(context,storageMessage(cause),sequence);return complete(false);}):complete(true);}
      catch(cause){localFailure(context,storageMessage(cause),sequence);return complete(false);}
    };
    // Reads finish before the first write. Each captured snapshot then follows
    // its own context's prior write, even after the author switches projects.
    const waiting=context.tail??context.readDone;
    const result=waiting?waiting.then(attempt,attempt):attempt();
    if(!promised(result))return result;
    context.pending++;if(current(context))localSaving.value=true;
    let byName=draftWrites.get(store);if(!byName){byName=new Map();draftWrites.set(store,byName);}
    const pending=result.finally(()=>{context.pending--;pendingJournals.delete(pending);if(context.tail===pending)context.tail=undefined;if(byName.get(name)===pending)byName.delete(name);if(current(context))localSaving.value=context.pending>0;releaseRetiredQuit();});
    byName.set(name,pending);
    context.tail=pending;pendingJournals.add(pending);return pending;
  }

  function readLocal(context: Context): LocalDraft | null | Promise<LocalDraft|null> {
    if(!context.name)return null;
    const parse=(raw:string|null):LocalDraft|null=>{
      context.readRaw=raw;if(raw===null)return null;
      try {
        const parsed=JSON.parse(raw) as LocalDraft;
        if(!Number.isSafeInteger(parsed.baseRevision)||parsed.baseRevision<0||typeof parsed.dirty!=="boolean")throw Error();
        return{baseRevision:parsed.baseRevision,dirty:parsed.dirty,document:readStudio(parsed.document)};
      }catch{context.corrupt=raw;context.unreadable=true;localFailure(context,"本机草稿无法读取，原记录已保留；编辑或保存前会先备份原记录");return null;}
    };
    const failed=(cause:unknown)=>{context.unreadable=true;localFailure(context,storageMessage(cause));return null;};
    try{
      const pending=draftWrites.get(store)?.get(context.name),name=context.name;
      const raw=pending?pending.then(()=>store.read(name)):store.read(name);
      return promised(raw)?raw.then(parse,failed):parse(raw);
    }catch(cause){return failed(cause);}
  }

  function assign(value: StudioDocument): void {
    suppress = true;
    try { document.value = value; } finally { suppress = false; }
  }
  function schedule(delay = 1000): void {
    clearTimeout(saveTimer); const context = active;
    saveTimer = setTimeout(() => { if (active === context) void save(); }, delay);
  }
  function changedAuthentication(context: Context): void {
    if (!current(context)) return;
    context.inFlight = false; dirty.value = true; ready.value = false;
    journal(); error.value = "登录状态已变化，请重新读取项目后再保存";
  }

  /** URLs are expiring display data. Restore them from owned asset IDs without editing authorship or saving a new revision. */
  async function refreshPreviewUrls(context: Context): Promise<void> {
    const stale=(value:string|undefined)=>{
      if(!value||value.startsWith("blob:")||value.startsWith("data:"))return true;
      try { const url=new URL(value,"http://preview.invalid");
        if(!url.pathname.startsWith("/api/v1/public/files/"))return false;
        const expiry=Number(url.searchParams.get("exp"));return !Number.isFinite(expiry)||expiry*1000<=Date.now()+60_000;
      } catch { return true; }
    };
    type Link={assetId:number;kind:"IMAGE"|"VIDEO";before:string|undefined;read:()=>{assetId:number|undefined;url:string|undefined};write:(url:string)=>void};
    const links:Link[]=[];
    const add=(assetId:number|undefined,url:string|undefined,read:Link["read"],write:Link["write"],kind:Link["kind"]="IMAGE")=>{
      if(Number.isSafeInteger(assetId)&&assetId!>0&&stale(url))links.push({assetId:assetId!,kind,before:url,read,write});
    };
    for(const asset of document.value.assets) {
      const currentAsset=()=>document.value.assets.find(item=>item.id===asset.id);
      add(asset.assetId,asset.imageUrl,()=>({assetId:currentAsset()?.assetId,url:currentAsset()?.imageUrl}),url=>{const item=currentAsset();if(item)item.imageUrl=url;});
      add(asset.mainReferenceAssetId,asset.mainReferenceImageUrl,()=>({assetId:currentAsset()?.mainReferenceAssetId,url:currentAsset()?.mainReferenceImageUrl}),url=>{const item=currentAsset();if(item)item.mainReferenceImageUrl=url;});
      for(const [index,id] of (asset.referenceAssetIds??[]).entries())add(id,asset.referenceImages?.[index],
        ()=>({assetId:currentAsset()?.referenceAssetIds?.[index],url:currentAsset()?.referenceImages?.[index]}),
        url=>{const item=currentAsset();if(item?.referenceImages)item.referenceImages[index]=url;});
    }
    for(const shot of document.value.shots) {
      const currentShot=()=>document.value.shots.find(item=>item.id===shot.id);
      add(shot.imageAssetId,shot.imageUrl,()=>({assetId:currentShot()?.imageAssetId,url:currentShot()?.imageUrl}),url=>{const item=currentShot();if(item)item.imageUrl=url;});
      add(shot.videoAssetId,shot.videoUrl,()=>({assetId:currentShot()?.videoAssetId,url:currentShot()?.videoUrl}),url=>{const item=currentShot();if(item)item.videoUrl=url;},"VIDEO");
      add(shot.firstFrameAssetId,shot.firstFrameUrl,()=>({assetId:currentShot()?.firstFrameAssetId,url:currentShot()?.firstFrameUrl}),url=>{const item=currentShot();if(item)item.firstFrameUrl=url;});
    }
    const pending=[...new Set(links.map(link=>link.assetId))];let cursor=0;const urls=new Map<number,{kind:string;url:string}>();
    await Promise.all(Array.from({length:Math.min(6,pending.length)},async()=>{
      while(cursor<pending.length&&authenticated(context)){
        const id=pending[cursor++]!;
        try { const detail=await assetApi.get(id);
          if(authenticated(context)&&detail.asset.id===id&&["IMAGE","VIDEO"].includes(detail.asset.assetType)&&detail.asset.url)urls.set(id,{kind:detail.asset.assetType,url:detail.asset.url});
        } catch { /* An unavailable asset keeps its binding and original evidence; never regenerate it on read. */ }
      }
    }));
    if(!authenticated(context))return;
    let changed=false;suppress=true;
    try { for(const link of links) {const url=urls.get(link.assetId),now=link.read();
      if(url?.kind===link.kind&&now.assetId===link.assetId&&now.url===link.before&&url.url!==now.url){link.write(url.url);changed=true;}
    }} finally {suppress=false;}
    if(changed)journal();
  }

  async function load(): Promise<void> {
    clearTimeout(saveTimer);
    const id = projectId.value, owner = ownerId.value;
    let anonymous: StudioDocument | null = null;
    if (active?.owner === null && active.project === id && dirty.value) {
      try { anonymous = readStudio(document.value); } catch { /* Invalid anonymous input cannot migrate across an account boundary. */ }
    }
    if (active) journal();
    const context: Context = { owner, project: id, name: owner ? `vimix.studio.v1:${owner}:${id ?? "new"}` : null,
      token: getToken(), edits:0,inFlight:false,corrupt:null,unreadable:false,readRaw:null,sequence:0,pending:0,failed:false,readBaseRevision:0 };
    active=context;if(context.name)contexts.set(context.name,context);activeSave=null;saving.value=false;loading.value=false;localSaving.value=false;
    ready.value=false;error.value="";localError="";conflict.value=null;dirty.value=false;revision.value=0;updatedAt.value=null;
    assign(anonymous??emptyStudio());dirty.value=!!anonymous;
    const adopt=(local:LocalDraft|null)=>{
      context.readBaseRevision=local?.baseRevision??0;
      if(context.edits&&context.readRaw!==null)context.corrupt=context.readRaw;
      if(!authenticated(context))return;
      if(!context.edits){assign(local?.document??anonymous??emptyStudio());dirty.value=!!local?.dirty||!!anonymous;}
      revision.value=local?.baseRevision??0;
    };
    const local=readLocal(context);
    if(promised(local)){
      loading.value=true;
      const reading=local.then(adopt);context.readDone=reading;
      try{await reading;}finally{if(context.readDone===reading)context.readDone=undefined;}
      if(!current(context))return;
      if(!authenticated(context)){changedAuthentication(context);loading.value=false;return;}
    }else adopt(local);
    if(!id||!owner){loading.value=false;ready.value=true;if(anonymous&&owner)journal();return;}
    loading.value = true;
    try {
      const server = checkedRecord(await http.get<StudioRecord>(`/api/v1/projects/${id}/studio`), id);
      if (!current(context)) return;
      if (!authenticated(context)) { changedAuthentication(context); return; }
      updatedAt.value = server.updatedAt;
      // The user may have typed while this GET was in flight.
      if (dirty.value) {
        if (revision.value !== server.revision) conflict.value = server;
      } else {
        assign(readStudio(server.document)); revision.value = server.revision; dirty.value = false;
      }
      ready.value = true;
      if (!conflict.value) journal();
      if (dirty.value && !conflict.value) schedule(1200);
      void refreshPreviewUrls(context);
    } catch (cause) { if (current(context)) error.value = errorMessage(cause); }
    finally { if (current(context)) loading.value = false; }
  }

  async function save(): Promise<boolean> {
    const context = active;
    if (!context || !authenticated(context)) { if (context) changedAuthentication(context); return false; }
    const initial=journal(true);if(promised(initial)?!await initial:!initial)return false;
    if(!authenticated(context))return false;
    if (!context.project) return true;
    if (activeSave?.context === context) return activeSave.promise;
    if (!ready.value || conflict.value || !context.owner) return false;
    const id = context.project;
    saving.value = true;
    const operation = { context, promise: Promise.resolve(false) };
    activeSave = operation;
    operation.promise = (async () => {
      while (dirty.value && authenticated(context)) {
        const edits=context.edits,body=JSON.stringify(readStudio(document.value));
        const durable=journal();if(promised(durable)?!await durable:!durable)return false;
        if(!authenticated(context))return false;
        if(edits!==context.edits)continue;
        dirty.value = false; context.inFlight = true;
        try {
          const server = checkedRecord(await http.put<StudioRecord>(`/api/v1/projects/${id}/studio`,
            { expectedRevision: revision.value, document: JSON.parse(body) }), id);
          if (!current(context)) return false;
          if (!authenticated(context)) { changedAuthentication(context); return false; }
          context.inFlight = false;
          revision.value = server.revision; updatedAt.value = server.updatedAt; error.value = "";
          const ack=journal();if(promised(ack)?!await ack:!ack)return false;
        } catch (cause) {
          if (!current(context)) return false;
          if (!authenticated(context)) { changedAuthentication(context); return false; }
          context.inFlight = false; dirty.value = true; error.value = errorMessage(cause);
          const retained=journal();if(promised(retained))await retained;
          if (cause instanceof ApiError && cause.status === 409) {
            try {
              const server = checkedRecord(await http.get<StudioRecord>(`/api/v1/projects/${id}/studio`), id);
              if (authenticated(context)) conflict.value = server;
            } catch { /* Keep the original base revision until an explicit retry. */ }
          }
          return false;
        }
      }
      return authenticated(context);
    })();
    try { return await operation.promise; }
    finally {
      // An old project's completion cannot clear a newer project's active save.
      if (activeSave === operation) { activeSave = null; if (current(context)) saving.value = false; }
    }
  }

  function resolveConflict(useLocal: boolean): void {
    const server = conflict.value; if (!server) return;
    if (!useLocal) assign(readStudio(server.document));
    revision.value = server.revision; updatedAt.value = server.updatedAt; conflict.value = null; dirty.value = useLocal; error.value = ""; journal(true);
    if (useLocal) schedule(0);
  }
  function replace(value: StudioDocument): void { document.value = readStudio(value); }
  watch(document, () => {
    if (suppress) return;
    if (active) active.edits++;
    dirty.value = true; journal(true); clearTimeout(saveTimer);
    if (ready.value && !conflict.value) schedule();
  }, { deep: true, flush: "sync" });
  watch([projectId, ownerId], () => { void load(); }, { immediate: true, flush: "sync" });
  async function flushLocal():Promise<boolean>{
    const context=active;
    if(context?.name){const result=journal();if(promised(result)?!await result:!result)return false;}
    const pending=[...pendingJournals];if((await Promise.all(pending)).some(result=>!result))return false;
    try{await Promise.all([...contexts.keys()].map(name=>store.flush(name)));return ![...contexts.values()].some(item=>item.failed);}
    catch(cause){if(context)localFailure(context,storageMessage(cause));return false;}
  }
  unsubscribeQuit=typeof window!=="undefined"?window.vimixDesktop?.onBeforeLocalProjectQuit?.(async()=>{if(!await flushLocal())throw Error("本机草稿未能保存，请检查应用存储后重试");}):undefined;
  onBeforeUnmount(() => {
    journal();clearTimeout(saveTimer);retired=true;active=null;activeSave=null;
    // Keep the old page's quit guard while its captured writes are outstanding.
    // A later successful write of the same draft can recover a retired failure;
    // the retired page never rewrites its old snapshot over that newer draft.
    if(unsubscribeQuit){
      let waiters=retiredDraftWaiters.get(store);if(!waiters){waiters=new Map();retiredDraftWaiters.set(store,waiters);}
      for(const [name,context]of contexts){
        const recovered=()=>{context.failed=false;releaseRetiredQuit();};retiredListeners.set(name,recovered);
        let listeners=waiters.get(name);if(!listeners){listeners=new Set();waiters.set(name,listeners);}listeners.add(recovered);
      }
    }
    releaseRetiredQuit();
  });
  return { document, revision, updatedAt, loading, saving, dirty, ready, error, conflict, status, localSaving,save,replace,load,resolveConflict,flushLocal };

}
