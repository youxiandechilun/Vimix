<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { workApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useWorkActions } from "@/composables/useWorkActions";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { Work, WorkEvent } from "@/types/content";
import { dateTime } from "@/utils/format";

/** UI-19：最终作品详情。移入素材库后永久保留；移动前先检查容量，失败时作品保留原期限。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const actions = useWorkActions();
const { deletionTarget, deleting, deletionError } = actions;
const work = ref<Work | null>(null);
const events = ref<WorkEvent[]>([]);
const loading = ref(false), loadError = ref("");
let loadSequence = 0;
const scriptOpen = ref(false);
const TYPE_LABEL = { IMAGE: "图片", VIDEO: "视频", AUDIO: "音频", TEXT: "文案" } as const;
const EVENT_LABEL: Record<string, string> = { SAVE: "保存到作品库", EXTEND: "延长保留", RECOVER: "从恢复区恢复", RECOVERABLE: "到期进入恢复区",
  EXPIRE: "到期进入恢复区", MOVE: "添加到素材库", PURGE: "已清理", DELETE: "用户删除" };

async function load(): Promise<void> {
  const id = Number(route.params.workId), version = ++loadSequence, token = getToken();
  const current = () => version === loadSequence && token === getToken() && Number(route.params.workId) === id;
  loading.value = true; loadError.value = "";
  try {
    if (!Number.isSafeInteger(id) || id <= 0) throw new Error("作品不存在或已删除");
    const detail = await workApi.get(id);
    if (!current()) return;
    work.value = detail.work;
    events.value = detail.events;
  } catch (e) { if (current()) { work.value = null; events.value = []; loadError.value = errorMessage(e); } }
  finally { if (current()) loading.value = false; }
}
watch(() => route.params.workId, () => {
  work.value = null; events.value = []; scriptOpen.value = false;
  if (route.params.workId) void load(); else loadSequence++;
}, { immediate: true });
onBeforeUnmount(() => loadSequence++);

const retentionText = computed(() => {
  const w = work.value;
  if (!w) return "";
  if (w.permanent) return "永久保存";
  if (w.status === "RECOVERABLE") return `已到期，恢复区保留至 ${dateTime(w.purgeAt)}`;
  const days = w.expiresAt ? Math.max(0, Math.round((new Date(w.expiresAt).getTime() - new Date(w.savedAt).getTime()) / 86_400_000)) : 0;
  return `当前保留期限 ${days} 天`;
});
const scriptLines = computed(() => (work.value?.textContent ?? "").split(/\n+/).map((l) => l.trim()).filter(Boolean));
const backTo = computed(() => ({ path: "/works", query: { group: work.value?.sourceGroupKey, type: work.value?.workType } }));

async function extend(): Promise<void> {
  if (!work.value) return;
  const next = await actions.extend(work.value);
  if (next) await load();
}
async function move(): Promise<void> {
  if (work.value && await actions.move(work.value)) {
    await library.refreshWorkGroups().catch(() => undefined);
    await load().catch(() => router.replace(backTo.value));
  }
}
async function remove(): Promise<void> {
  const removed = await actions.confirmDeletion();
  if (!removed) return;
  loadSequence++;
  const back = { path: "/works", query: { group: removed.sourceGroupKey, type: removed.workType } };
  work.value = null; events.value = []; scriptOpen.value = false;
  void library.refreshWorkGroups().catch(() => undefined);
  await router.replace(back);
}
</script>

<template>
  <div class="page">
    <PageHeader title="作品详情" description="预览创作成果，查看保存状态与关联项目。"><button type="button" class="btn" @click="router.push(backTo)"><VIcon name="arrow-left" :size="16" />返回该博主作品</button></PageHeader>
    <nav class="crumbs drag" aria-label="位置"><RouterLink to="/works" class="no-drag">作品库</RouterLink><VIcon name="chevron-right" :size="14" />
      <RouterLink v-if="work" :to="{ path: '/works', query: { group: work.sourceGroupKey } }" class="no-drag">{{ work.sourceGroupName }}</RouterLink><VIcon name="chevron-right" :size="14" />
      <RouterLink v-if="work" :to="backTo" class="no-drag">{{ TYPE_LABEL[work.workType] }}</RouterLink><VIcon name="chevron-right" :size="14" />
      <span>{{ work?.title }}</span></nav>
    <ContentTransition :view-key="work?.id ?? 'loading'">
      <div v-if="work" class="work-heading"><h2>{{ work.title }}</h2>
      <span v-if="work?.status === 'MOVED'" class="state gray">已移入素材库</span>
      <span v-else-if="work?.status === 'RECOVERABLE'" class="state warn"><VIcon name="clock" />恢复区</span>
      <span v-else-if="work" class="state"><VIcon name="check-circle" />已保存</span>
      <span v-if="work?.isDev" class="state warn">开发模拟</span></div>
    <div v-if="loadError" class="card unavailable" role="alert"><p>{{ loadError }}</p><button type="button" class="btn" @click="load">重新加载</button><RouterLink to="/works" class="btn">返回作品库</RouterLink></div>
    <div v-else-if="!work || loading" class="skeleton" style="height: 680px" />
    <div v-else class="cols">
      <div class="media" :class="{ 'audio-media': work.workType === 'AUDIO' }">
        <video v-if="work.workType === 'VIDEO' && work.previewUrl" :src="work.previewUrl" controls />
        <img v-else-if="work.workType === 'IMAGE' && work.previewUrl" :src="work.previewUrl" :alt="work.title" />
        <div v-else-if="work.workType === 'AUDIO' && work.previewUrl" class="audio-player"><VIcon name="volume" :size="56" /><strong>{{ work.title }}</strong><audio :src="work.previewUrl" :aria-label="`试听 ${work.title}`" controls preload="metadata" /></div>
        <pre v-else-if="work.workType === 'TEXT'" class="txt">{{ work.textContent }}</pre>
        <div v-else class="gone muted">作品文件已不可用</div>
      </div>
      <div class="side">
        <section class="card box">
          <h2><VIcon name="file" />作品信息</h2>
          <dl>
            <div><dt><VIcon name="user" />所属博主</dt><dd>{{ work.sourceGroupName }}</dd></div>
            <div><dt><VIcon name="text" />来源项目</dt><dd><RouterLink v-if="work.projectId" :to="`/workbench/${work.projectId}`">{{ work.projectTitle ?? "查看项目" }}</RouterLink><span v-else>—</span></dd></div>
            <div><dt><VIcon name="clock" />首次保存</dt><dd>{{ dateTime(work.savedAt) }}</dd></div>
            <div><dt><VIcon name="calendar" />到期时间</dt><dd>{{ work.permanent ? "永久" : dateTime(work.expiresAt) }}</dd></div>
            <div><dt><VIcon name="gem" />当前保留期限</dt><dd>{{ retentionText }}</dd></div>
          </dl>
          <div class="acts">
            <button type="button" class="btn primary lg" :disabled="!work.previewUrl && work.workType !== 'TEXT'" @click="actions.download(work)"><VIcon name="upload" />导出作品</button>
            <button v-if="work.workType !== 'TEXT'" type="button" class="btn lg" :disabled="work.status === 'MOVED'" @click="move"><VIcon name="folder" />添加到素材库</button>
            <button v-if="!work.permanent" type="button" class="btn lg" :disabled="work.status === 'MOVED'" @click="extend"><VIcon name="clock" />{{ work.status === "RECOVERABLE" ? "恢复" : "延长保留" }}</button>
          </div>
          <div class="acts2">
            <button type="button" class="btn lg" @click="router.push(backTo)"><VIcon name="arrow-left" />返回该博主作品</button>
            <button type="button" class="btn danger lg" :disabled="deleting" @click="actions.requestDeletion(work)"><VIcon name="trash" />删除作品</button>
          </div>
          <div class="tip"><VIcon name="info" />添加到素材库后素材永久保留，作品仍按原期限保存；添加前检查容量。</div>
        </section>
        <section v-if="work.workType === 'TEXT' || events.length" class="card box">
          <template v-if="work.workType === 'TEXT'">
            <div class="sh"><h2><VIcon name="file" />已保存文案</h2><button type="button" class="link-btn" @click="scriptOpen = true">查看完整文案 <VIcon name="arrow-right" :size="14" /></button></div>
            <ol class="lines"><li v-for="(l, i) in scriptLines.slice(0, 4)" :key="i">{{ l }}</li></ol>
          </template>
          <template v-else>
            <h2><VIcon name="history" />保留记录</h2>
            <ul class="ev"><li v-for="e in events" :key="e.id"><span>{{ EVENT_LABEL[e.eventType] ?? e.eventType }}</span>
              <small class="muted">{{ dateTime(e.createdAt) }}<template v-if="e.newExpiresAt"> · 新到期 {{ dateTime(e.newExpiresAt) }}</template></small></li></ul>
          </template>
        </section>
      </div>
    </div>
    </ContentTransition>
    <ModalDialog :open="!!deletionTarget" title="删除作品" @close="actions.closeDeletion">
      <p>确定删除“{{ deletionTarget?.title }}”？删除后不再显示在作品库，也无法在恢复区找回。原始素材和进行中任务正在使用的文件不受影响。</p>
      <p v-if="deletionError" class="delete-error" role="alert">{{ deletionError }}</p>
      <template #footer><button type="button" class="btn" :disabled="deleting" @click="actions.closeDeletion">取消</button><button type="button" class="btn danger" :disabled="deleting" @click="remove">{{ deleting ? '删除中…' : '确认删除' }}</button></template>
    </ModalDialog>
    <ModalDialog :open="scriptOpen" :title="work?.title ?? ''" :width="680" @close="scriptOpen = false"><pre class="full">{{ work?.textContent }}</pre></ModalDialog>
  </div>
</template>

<style scoped>
.crumbs { display: flex; align-items: center; gap: 14px; margin-bottom: 14px; font-size: 13px; color: var(--text-2); }
.crumbs a { color: var(--text-2); text-decoration: none; }
.crumbs span { color: var(--text); }
.work-heading { display: flex; align-items: center; gap: 14px; padding: 12px 0 16px; border-bottom: 1px solid var(--border); margin-bottom: 22px; }
.work-heading h2 { margin: 0; font-size: 20px; line-height: 1.6; overflow-wrap: anywhere; }
.state { display: inline-flex; gap: 6px; align-items: center; padding: 4px 14px; border-radius: 99px; background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.state.warn { background: var(--warning-soft); color: var(--warning); }
.state.gray { background: var(--surface-muted); color: var(--text-2); }
.cols { display: grid; grid-template-columns: 472px 1fr; gap: 64px; padding-left: 28px; }
.media { height: 738px; border-radius: 14px; overflow: hidden; background: #111; display: grid; place-items: center; }
.media video, .media img { width: 100%; height: 100%; object-fit: cover; }
.media img { object-fit: contain; }
.media.audio-media { background: var(--surface-soft); }
.audio-player { display: flex; flex-direction: column; align-items: center; gap: 24px; width: 100%; padding: 28px; color: var(--text); text-align: center; overflow-wrap: anywhere; }
.audio-player audio { width: 100%; }
.txt { margin: 0; width: 100%; height: 100%; overflow: auto; background: var(--surface); padding: 20px; white-space: pre-wrap; font-family: inherit; line-height: 1.7; }
.gone { background: var(--surface-muted); width: 100%; height: 100%; display: grid; place-items: center; }
.side { display: flex; flex-direction: column; gap: 14px; }
.box { padding: 18px 20px; box-shadow: none; }
h2 { display: flex; gap: 10px; align-items: center; margin: 0 0 12px; font-size: 20px; padding-bottom: 14px; border-bottom: 1px solid var(--border); }
dl { margin: 0; display: flex; flex-direction: column; gap: 22px; padding: 6px 0 18px; border-bottom: 1px solid var(--border); }
dl div { display: grid; grid-template-columns: 180px 1fr; }
dt { display: flex; gap: 14px; align-items: center; color: var(--text-2); }
dd { margin: 0; color: var(--text-2); }
.acts { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 14px; margin-top: 18px; }
.acts2 { display: flex; justify-content: space-between; margin-top: 14px; }
.tip { display: flex; gap: 10px; align-items: center; margin-top: 14px; padding: 12px 16px; border-radius: 10px; background: var(--bg-mint); color: var(--text-2); }
.sh { display: flex; justify-content: space-between; align-items: center; border-bottom: 1px solid var(--border); margin-bottom: 12px; }
.sh h2 { border: 0; margin: 0; }
.lines { margin: 0; padding: 14px 14px 14px 34px; background: var(--surface-soft); border-radius: 10px; line-height: 2; color: var(--text-2); }
.ev { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 10px; }
.ev li { display: flex; justify-content: space-between; }
.full { white-space: pre-wrap; font-family: inherit; line-height: 1.7; margin: 0; }
.delete-error { color: var(--danger); }.unavailable { padding: 32px; }.unavailable .btn { margin-right: 8px; }
.media video { object-fit: contain; }
@media (max-width: 1300px) { .cols { grid-template-columns: minmax(280px, 1fr) minmax(360px, 1.2fr); gap: 24px; padding-left: 0; }.media { height: min(70vh, 738px); }dl div { grid-template-columns: 140px 1fr; }.acts { grid-template-columns: 1fr; } }
@media (max-width: 850px) { .cols { grid-template-columns: 1fr; }.crumbs { flex-wrap: wrap; }.media { height: auto; min-height: 280px; max-height: 70vh; }.media img, .media video { max-height: 70vh; } }
</style>
