import { onScopeDispose, ref, watch, type Ref } from 'vue';
import { creatorApi, referenceApi } from '@/api/modules';
import { errorMessage } from '@/api/http';
import type { CreatorTranscript, ReferenceVideo, RuleView } from '@/types/content';

/** 三类资料独立读取结果；切换博主或退出后，旧请求不能恢复上一位博主的内容。 */
export function useCreatorMaterials(creatorId: Ref<number | null>) {
  const videos = ref<ReferenceVideo[]>([]);
  const transcripts = ref<CreatorTranscript[]>([]);
  const rules = ref<RuleView[]>([]);
  const loading = ref(false);
  const errors = ref({ videos: '', copy: '', rules: '' });
  let generation = 0;
  let disposed = false;
  let request: AbortController | null = null;
  async function load(): Promise<void> {
    if (disposed) return;
    const current = ++generation;
    request?.abort();
    const id = creatorId.value;
    videos.value = []; transcripts.value = []; rules.value = [];
    errors.value = { videos: '', copy: '', rules: '' };
    loading.value = Boolean(id);
    if (!id) return;
    const controller = new AbortController();
    request = controller;
    const [refs, versions, copy] = await Promise.allSettled([
      referenceApi.list({ creatorId: id, pageSize: 30, sort: 'time' }), creatorApi.rules(id), creatorApi.transcripts(id, controller.signal),
    ]);
    if (disposed || current !== generation || controller.signal.aborted) return;
    if (refs.status === 'fulfilled') videos.value = refs.value.list;
    else errors.value.videos = errorMessage(refs.reason);
    if (versions.status === 'fulfilled') rules.value = versions.value;
    else errors.value.rules = errorMessage(versions.reason);
    if (copy.status === 'fulfilled') transcripts.value = copy.value;
    else errors.value.copy = errorMessage(copy.reason);
    loading.value = false;
    request = null;
  }
  watch(creatorId, () => { void load(); }, { immediate: true });
  onScopeDispose(() => { disposed = true; generation++; request?.abort(); });
  return { videos, transcripts, rules, loading, errors, load };
}
