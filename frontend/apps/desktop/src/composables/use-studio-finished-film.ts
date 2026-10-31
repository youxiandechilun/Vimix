import { onScopeDispose, ref, watch, type Ref } from "vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";

export interface StudioFinishedFilm { url: string; title: string; workId?: number | null }
const safeUrl = (url: string | null | undefined): url is string => !!url && (/^https?:\/\//i.test(url) || /^\/(?!\/)/.test(url));

/** Only read actual completed outputs. Imported execution history stays out of the editing UI. */
export function useStudioFinishedFilm(projectId: Readonly<Ref<number | null>>, ownerId: Readonly<Ref<number | null>>) {
  const result = ref<StudioFinishedFilm | null>(null), error = ref("");
  let revision = 0, disposed = false,resultScope="";
  async function refresh() {
    const currentRevision = ++revision, id = projectId.value, owner = ownerId.value, token = getToken();
    const scope=`${owner}:${id}:${token}`;if(resultScope!==scope)result.value=null;resultScope=scope;
    error.value = "";
    if (!id || !owner) return;
    const current = () => !disposed && revision === currentRevision && id === projectId.value && owner === ownerId.value && token === getToken();
    const [messages, history] = await Promise.allSettled([workbenchApi.studioMessages(id), workbenchApi.importHistory(id)]);
    if (!current()) return;
    if (messages.status === "fulfilled") {
      const completed = messages.value.flatMap(message => [message.task, message.chatTask])
        .filter(task => task?.taskType === "COMPOSE" && task.status === "SUCCEEDED")
        .flatMap(task => task!.candidates).filter(candidate => candidate.kind === "VIDEO" && !candidate.shotId && !candidate.shotNo
          && !candidate.isDev && ["AVAILABLE", "SAVED"].includes(candidate.status) && safeUrl(candidate.url));
      const latest = completed.sort((a,b) => b.id-a.id)[0];
      if (latest && safeUrl(latest.url)) { result.value = { url: latest.url, title: latest.title }; return; }
    }
    if (history.status === "fulfilled") {
      const completed = history.value?.tasks.filter(task => task.taskType === "COMPOSE" && task.status === "SUCCEEDED")
        .flatMap(task => task.candidates).filter(candidate => candidate.kind === "VIDEO" && safeUrl(candidate.url));
      const latest = completed?.sort((a,b) => b.sourceCandidateId-a.sourceCandidateId)[0];
      if (latest && safeUrl(latest.url)) { result.value = { url: latest.url, title: latest.title, workId: latest.workId }; return; }
    }
    if(messages.status==="fulfilled"&&history.status==="fulfilled")result.value=null;
    if (messages.status === "rejected" && history.status === "rejected") error.value = errorMessage(messages.reason);
  }
  watch([projectId, ownerId], () => { result.value=null;void refresh(); }, { immediate: true, flush: "sync" });
  const returned=()=>{if(typeof document==='undefined'||document.visibilityState!=='hidden')void refresh();};
  if(typeof window!=='undefined')window.addEventListener?.('focus',returned);
  if(typeof document!=='undefined')document.addEventListener?.('visibilitychange',returned);
  onScopeDispose(() => { disposed = true; revision++;
    if(typeof window!=='undefined')window.removeEventListener?.('focus',returned);
    if(typeof document!=='undefined')document.removeEventListener?.('visibilitychange',returned);
  });
  return { result, error, refresh };
}
