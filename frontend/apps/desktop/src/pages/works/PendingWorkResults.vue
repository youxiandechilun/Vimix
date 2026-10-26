<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { workApi, workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useToast } from "@/stores/toast";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import type { PendingWorkCandidate, Work } from "@/types/content";
import { dateTime } from "@/utils/format";

const props = defineProps<{ group: string | null; keyword: string }>();
const emit = defineEmits<{ saved: [work: Work] }>();
const router = useRouter(), toast = useToast();
const rows = ref<PendingWorkCandidate[]>([]), total = ref(0), page = ref(1), kind = ref("");
const loading = ref(false), error = ref(""), saving = ref<number[]>([]), preview = ref<PendingWorkCandidate | null>(null);
const discardTarget = ref<PendingWorkCandidate | null>(null), discarding = ref(false), discardError = ref("");
const labels = { IMAGE: "图片", VIDEO: "视频", AUDIO: "音频", TEXT: "文案" };
let request = 0, active = true, scope = 0, discardToken: string | null = null;
async function load(): Promise<void> {
  const version = ++request, token = getToken();
  const current = () => active && version === request && token === getToken();
  loading.value = true; error.value = "";
  try {
    const result = await workApi.candidates({ group: props.group, keyword: props.keyword, type: kind.value, page: page.value, pageSize: 6 });
    if (!current()) return;
    total.value = result.total;
    const last = Math.max(1, Math.ceil(result.total / 6));
    if (page.value > last) { page.value = last; return; }
    rows.value = result.list;
  } catch (e) { if (current()) error.value = errorMessage(e); }
  finally { if (current()) loading.value = false; }
}
watch([() => props.group, () => props.keyword, kind], () => {
  scope++; discardTarget.value = null; discardError.value = "";
  preview.value = null;
  if (page.value !== 1) page.value = 1; else void load();
}, { immediate: true });
watch(page, () => void load());
useReturnRefresh(load);
onBeforeUnmount(() => { active = false; request++; });
async function save(row: PendingWorkCandidate): Promise<void> {
  if (saving.value.includes(row.id) || !row.canSave || discarding.value) return;
  const token = getToken();
  saving.value = [...saving.value, row.id];
  try {
    const work = await workbenchApi.saveCandidate(row.id);
    if (!active || token !== getToken()) return;
    request++;
    rows.value = rows.value.filter(c => c.id !== row.id);
    if (preview.value?.id === row.id) preview.value = null;
    toast.success("已保存到作品库");
    emit("saved", work);
    await load();
  } catch (e) { if (active && token === getToken()) toast.error(errorMessage(e)); }
  finally { saving.value = saving.value.filter(id => id !== row.id); }
}
function requestDiscard(row: PendingWorkCandidate): void {
  if (!row.canDiscard || discarding.value || saving.value.includes(row.id)) return;
  discardToken = getToken(); discardError.value = ""; discardTarget.value = row;
}
function closeDiscard(): void { if (!discarding.value) { discardTarget.value = null; discardError.value = ""; } }
async function discard(): Promise<void> {
  const row = discardTarget.value, version = scope, token = discardToken;
  if (!row || discarding.value) return;
  if (token !== getToken()) { closeDiscard(); return; }
  const current = () => active && scope === version && token === getToken();
  discarding.value = true; discardError.value = "";
  try {
    await workbenchApi.discard(row.id);
    if (!current()) return;
    request++;
    rows.value = rows.value.filter(c => c.id !== row.id);
    if (preview.value?.id === row.id) preview.value = null;
    discardTarget.value = null;
    toast.success("临时结果已丢弃，可在原会话的保留期内找回");
    await load();
  } catch (e) { if (current()) discardError.value = errorMessage(e); }
  finally { discarding.value = false; }
}
</script>

<template>
  <section class="pending-results card" aria-label="待保存结果">
    <div class="pending-heading"><div><h2>待保存结果 <span v-if="total">{{ total }}</span></h2><p>生成的图片、分段视频和成片先保留在这里。主动保存后才进入下方作品库，浏览不会延长临时保留期。</p></div>
      <div class="pending-filters"><select v-model="kind" aria-label="待保存结果类型"><option value="">全部类型</option><option v-for="(label, value) in labels" :key="value" :value="value">{{ label }}</option></select><button type="button" class="btn" :disabled="loading" aria-label="刷新待保存结果" @click="load"><VIcon name="refresh" :size="16" />刷新</button></div></div>
    <p v-if="error" class="pending-error" role="alert">{{ error }} <button type="button" class="link-btn" @click="load">重试</button></p>
    <p v-else-if="loading && !rows.length" class="muted">正在读取临时结果…</p>
    <p v-else-if="!rows.length" class="muted">暂无待保存结果。已保存的作品在下方；已过期或丢弃的结果不会出现在这里。</p>
    <div v-else class="pending-grid">
      <article v-for="row in rows" :key="row.id" class="pending-item">
        <button type="button" class="pending-preview" :disabled="!row.previewUrl && row.kind !== 'TEXT'" :aria-label="`预览临时${labels[row.kind]}：${row.title}`" @click="preview = row">
          <img v-if="row.kind === 'IMAGE' && row.previewUrl" :src="row.previewUrl" :alt="row.title" />
          <video v-else-if="row.kind === 'VIDEO' && row.previewUrl" :src="row.previewUrl + '#t=0.5'" preload="metadata" muted />
          <VIcon v-else :name="row.kind === 'AUDIO' ? 'volume' : 'file'" :size="30" />
          <span class="temporary">临时{{ labels[row.kind] }}</span>
        </button>
        <strong class="ellipsis" :title="row.title">{{ row.title }}</strong>
        <span class="muted ellipsis">{{ row.projectTitle }}<template v-if="row.shotNo"> · 镜头 {{ row.shotNo }}</template></span>
        <small class="muted">保留至 {{ dateTime(row.expiresAt) }}</small>
        <small v-if="!row.canSave" class="pending-error">{{ row.unavailableReason }}</small>
        <small v-if="!row.canDiscard" class="muted">{{ row.discardUnavailableReason }}</small>
        <div class="pending-actions"><button type="button" class="btn primary" :disabled="saving.includes(row.id) || !row.canSave || discarding" @click="save(row)">{{ saving.includes(row.id) ? '保存中…' : '保存到作品库' }}</button>
          <button type="button" class="btn" @click="router.push(`/workbench/${row.projectId}`)">原会话</button>
          <button type="button" class="btn danger" :aria-label="`丢弃临时结果：${row.title}`" :disabled="!row.canDiscard || discarding || saving.includes(row.id)" :title="row.discardUnavailableReason ?? undefined" @click="requestDiscard(row)">丢弃</button></div>
      </article>
    </div>
    <div v-if="total > 6" class="pending-pagination"><button type="button" class="btn" :disabled="loading || page <= 1" @click="page--">上一页</button><span>{{ page }} / {{ Math.ceil(total / 6) }}</span><button type="button" class="btn" :disabled="loading || page * 6 >= total" @click="page++">下一页</button></div>
    <ModalDialog :open="!!preview" :title="preview?.title ?? '预览临时结果'" :width="840" @close="preview = null">
      <div v-if="preview" class="pending-full"><img v-if="preview.kind === 'IMAGE' && preview.previewUrl" :src="preview.previewUrl" :alt="preview.title" /><video v-else-if="preview.kind === 'VIDEO' && preview.previewUrl" :src="preview.previewUrl" controls /><audio v-else-if="preview.kind === 'AUDIO' && preview.previewUrl" :src="preview.previewUrl" controls /><pre v-else>{{ preview.textContent }}</pre></div>
    </ModalDialog>
    <ModalDialog :open="!!discardTarget" title="丢弃临时结果" @close="closeDiscard">
      <p>确定丢弃“{{ discardTarget?.title }}”？它将从待保存结果中移除，仍可在原会话中于 {{ dateTime(discardTarget?.expiresAt) }} 前找回，原保留期限不变。</p>
      <p v-if="discardError" class="pending-error" role="alert">{{ discardError }}</p>
      <template #footer><button type="button" class="btn" :disabled="discarding" @click="closeDiscard">取消</button><button type="button" class="btn danger" :disabled="discarding" @click="discard">{{ discarding ? '丢弃中…' : '确认丢弃' }}</button></template>
    </ModalDialog>
  </section>
</template>

<style scoped>
.pending-results { padding: 18px; margin-bottom: 24px; box-shadow: none; }
.pending-heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
h2 { margin: 0 0 6px; font-size: 17px; } h2 span { color: var(--muted); font-size: 14px; }
.pending-heading p { margin: 0; color: var(--text-2); font-size: 13px; line-height: 1.6; }
select { flex: none; min-height: 36px; border: 1px solid var(--border); border-radius: 8px; background: var(--surface); padding: 0 8px; }
.pending-filters { display: flex; flex: none; gap: 8px; }
.pending-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 16px; }
.pending-item { min-width: 0; display: flex; flex-direction: column; gap: 7px; font-size: 13px; }
.pending-preview { position: relative; height: 150px; border: 0; border-radius: 8px; padding: 0; overflow: hidden; background: var(--surface-muted); color: var(--text-2); }
.pending-preview img, .pending-preview video { width: 100%; height: 100%; object-fit: contain; }
.temporary { position: absolute; top: 7px; right: 7px; padding: 3px 7px; border-radius: 6px; background: var(--surface-overlay); font-size: 12px; }
.pending-actions, .pending-pagination { display: flex; align-items: center; gap: 8px; }.pending-actions { flex-wrap: wrap; }.pending-actions .primary { flex: 1; }.pending-actions .btn { padding-inline: 9px; white-space: nowrap; }
.pending-pagination { justify-content: flex-end; margin-top: 16px; font-size: 13px; }
.pending-error { color: var(--danger); }.pending-full img,.pending-full video { display: block; width: 100%; max-height: 65vh; object-fit: contain; }.pending-full audio { width: 100%; }.pending-full pre { white-space: pre-wrap; }
@media (max-width: 1100px) { .pending-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 700px) { .pending-grid { grid-template-columns: 1fr; }.pending-heading { flex-direction: column; } }
</style>
