<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageTransition from "@/components/common/PageTransition.vue";
import { computed, ref, watch } from "vue";
import { useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import ReferenceSection from "./ReferenceSection.vue";
import AssetGrid from "./AssetGrid.vue";
import { creatorApi, referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import type { Creator, ReferenceVideo, RuleView, Selection } from "@/types/content";
import { dateOnly, duration } from "@/utils/format";

/**
 * 右侧辅助栏：上区为当前博主已分析视频／文案／规则（复刻模式为参考视频内容），下区为自己的素材。
 * 明确“加入”才进入当前创作，不整库注入；选择不分析、不生成、不扣积分。上下可拖动调整高度。
 */
const props = defineProps<{ creator: Creator | null; mode: "SAME_STYLE" | "REFERENCE"; selections: Selection[];
  referenceVideoId: number | null; ruleVersionId: number | null }>();
const emit = defineEmits<{ toggle: [type: string, id: number, selected: boolean]; pickReference: [id: number] }>();
const router = useRouter();
const toast = useToast();
const tab = ref<"videos" | "copy" | "rules">("videos");
const videos = ref<ReferenceVideo[]>([]);
const rules = ref<RuleView[]>([]);
const loading = ref(false);
function readSplit(): number {
  try {
    const value = Number(localStorage.getItem("vimix.split") ?? "0.56");
    return Number.isFinite(value) ? value : 0.56;
  } catch {
    return 0.56;
  }
}
const split = ref(readSplit());
const panel = ref<HTMLElement | null>(null);

const isSelected = (type: string, id: number) => props.selections.some((s) => s.itemType === type && s.itemId === id);
const selectedRule = computed(() => rules.value.find((r) => r.current && (r.current.id === props.ruleVersionId || isSelected("RULE", r.current.id))));

watch(() => props.creator?.id, async (id, _previous, onCleanup) => {
  let current = true;
  onCleanup(() => { current = false; });
  videos.value = [];
  rules.value = [];
  loading.value = Boolean(id);
  if (!id) return;
  try {
    const [refs, rs] = await Promise.all([referenceApi.list({ creatorId: id, pageSize: 30, sort: "time" }), creatorApi.rules(id)]);
    if (!current) return;
    videos.value = refs.list;
    rules.value = rs;
  } catch (error) {
    if (current) toast.error(errorMessage(error));
  } finally {
    if (current) loading.value = false;
  }
}, { immediate: true });

const analyzed = computed(() => videos.value.filter((v) => v.analysisStatus === "DONE"));
const withCopy = computed(() => videos.value.filter((v) => v.description));

function startDrag(event: PointerEvent): void {
  const rect = panel.value?.getBoundingClientRect();
  if (!rect) return;
  const move = (e: PointerEvent) => {
    split.value = Math.min(0.78, Math.max(0.25, (e.clientY - rect.top) / rect.height));
  };
  const up = () => {
    window.removeEventListener("pointermove", move);
    window.removeEventListener("pointerup", up);
    try { localStorage.setItem("vimix.split", String(split.value)); } catch { /* 偏好写入失败不影响使用 */ }
  };
  window.addEventListener("pointermove", move);
  window.addEventListener("pointerup", up);
  event.preventDefault();
}

function onKeyResize(event: KeyboardEvent): void {
  if (event.key === "ArrowUp") split.value = Math.max(0.25, split.value - 0.04);
  if (event.key === "ArrowDown") split.value = Math.min(0.78, split.value + 0.04);
}

</script>

<template>
  <aside ref="panel" class="side" aria-label="创作资料">
    <section class="top card" :style="{ flexBasis: split * 100 + '%' }">
      <div class="top-stack">
      <PageTransition>
      <div :key="`${mode}:${creator?.id ?? 'none'}`" class="top-content">
      <ReferenceSection v-if="mode === 'REFERENCE'" :reference-video-id="referenceVideoId" :creator="creator"
                        @pick="(id) => emit('pickReference', id)" />
      <template v-else-if="creator">
        <div class="head"><h2 class="section-title">博主资料</h2><VIcon name="search" class="muted" /></div>
        <div class="creator">
          <UserAvatar :src="creator.avatarUrl" :name="creator.nickname" :size="62" />
          <div class="grow">
            <div class="name ellipsis">{{ creator.nickname }}</div>
            <div class="muted ellipsis">{{ [creator.category, ...creator.tags].filter(Boolean).join(" · ") || "未分类" }}</div>
          </div>
          <button type="button" class="link-btn small" @click="router.push(`/creators/${creator.id}`)">查看博主资料 <VIcon name="arrow-right" :size="15" /></button>
        </div>
        <div class="tabs" role="tablist">
          <button v-for="t in ([['videos', '已分析视频'], ['copy', '文案'], ['rules', '创作规则']] as const)" :key="t[0]" type="button" role="tab"
                  :aria-selected="tab === t[0]" :class="{ on: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
        </div>
        <div class="scroll">
          <ContentTransition :view-key="tab" :pending="loading">
            <div v-if="loading" class="skeleton" style="height: 220px" />
          <template v-else-if="tab === 'videos'">
            <div v-if="!analyzed.length" class="empty small-empty">该博主还没有已分析的视频<br /><button type="button" class="link-btn" @click="router.push(`/creators/${creator.id}`)">去选择作品分析</button></div>
            <div v-for="v in analyzed" :key="v.id" class="item">
              <div class="cover"><img v-if="v.coverUrl" :src="v.coverUrl" :alt="v.title" /><span class="dur">{{ duration(v.durationMs) }}</span></div>
              <div class="grow meta">
                <div class="t ellipsis2">{{ v.title }}</div>
                <div class="muted small">{{ dateOnly(v.publishedAt) }}</div>
                <div class="ok small"><VIcon name="check-circle" :size="13" />已分析</div>
              </div>
              <button type="button" class="add" :class="{ on: isSelected('REFERENCE', v.id) }" @click="emit('toggle', 'REFERENCE', v.id, !isSelected('REFERENCE', v.id))">
                <VIcon :name="isSelected('REFERENCE', v.id) ? 'check' : 'plus'" :size="15" />{{ isSelected("REFERENCE", v.id) ? "已加入" : "加入" }}
              </button>
            </div>
          </template>
          <template v-else-if="tab === 'copy'">
            <div v-if="!withCopy.length" class="empty small-empty">暂无已获取的发布文案</div>
            <div v-for="v in withCopy" :key="v.id" class="copy">
              <p>{{ v.description }}</p>
              <button type="button" class="add" :class="{ on: isSelected('REFERENCE', v.id) }" @click="emit('toggle', 'REFERENCE', v.id, !isSelected('REFERENCE', v.id))">
                {{ isSelected("REFERENCE", v.id) ? "已加入" : "加入" }}</button>
            </div>
          </template>
          <template v-else>
            <div v-if="!rules.length" class="empty small-empty">还没有创作规则<br /><button type="button" class="link-btn" @click="router.push(`/creators/${creator.id}?tab=rules`)">去提炼规则</button></div>
            <div v-for="r in rules" :key="r.rule.id" class="item rule">
              <VIcon name="text" :size="20" />
              <div class="grow"><div class="t">{{ r.rule.seriesName }}</div>
                <div class="muted small">{{ r.current ? `已采用 v${r.current.versionNo} · 样本 ${r.current.sampleCount}` : "仅有草案，需在规则页确认采用" }}</div></div>
              <button v-if="r.current" type="button" class="add" :class="{ on: isSelected('RULE', r.current.id) }"
                      @click="emit('toggle', 'RULE', r.current.id, !isSelected('RULE', r.current.id))">
                {{ isSelected("RULE", r.current.id) ? "已选用" : "选用" }}</button>
            </div>
          </template>
          </ContentTransition>
        </div>
        <div class="picked"><VIcon name="text" :size="17" />已选规则：{{ selectedRule ? selectedRule.rule.seriesName : "未选择" }}</div>
      </template>
      <div v-else class="empty">
        <VIcon name="creator" :size="30" />左上选择博主后，这里展示其已分析视频、文案与创作规则
      </div>
      </div>
      </PageTransition>
      </div>
    </section>
    <div class="handle" role="separator" aria-orientation="horizontal" aria-label="调整上下分区高度" tabindex="0"
         @pointerdown="startDrag" @keydown="onKeyResize"><span /></div>
    <section class="bottom card">
      <AssetGrid :selections="selections" @toggle="(id, v) => emit('toggle', 'ASSET', id, v)" />
    </section>
  </aside>
</template>

<style scoped>
.side { width: var(--side-width); flex: none; height: 100%; display: flex; flex-direction: column; padding: 54px 12px 12px 0; }
.card { border-radius: 14px; box-shadow: none; display: flex; flex-direction: column; min-height: 0; padding: 16px 18px; }
.top { flex-grow: 0; flex-shrink: 0; }
.top-stack { position: relative; flex: 1; min-height: 0; }
.top-content { display: flex; flex-direction: column; height: 100%; min-height: 0; }
.bottom { flex: 1; }
.head { display: flex; align-items: center; justify-content: space-between; }
.creator { display: flex; align-items: center; gap: 12px; margin: 14px 0 12px; }
.name { font-size: 18px; font-weight: 700; }
.small { font-size: 12.5px; }
.tabs { display: flex; gap: 20px; border-bottom: 1px solid var(--border); }
.tabs button { height: 36px; border: 0; background: none; font-size: 15px; color: var(--text-2); border-bottom: 2px solid transparent; padding: 0 2px; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.scroll { flex: 1; overflow: auto; scrollbar-gutter: stable; margin: 6px -6px 0; padding: 0 6px; min-height: 0; }
.item { display: flex; align-items: center; gap: 12px; padding: 7px 0; }
.cover { position: relative; width: 104px; height: 66px; border-radius: 8px; overflow: hidden; background: var(--surface-muted); flex: none; }
.cover img { width: 100%; height: 100%; object-fit: cover; }
.dur { position: absolute; right: 5px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12px; padding: 0 5px; border-radius: 4px; }
.meta { display: flex; flex-direction: column; gap: 2px; }
.t { font-size: 14.5px; font-weight: 500; }
.ellipsis2 { display: -webkit-box; -webkit-line-clamp: 1; -webkit-box-orient: vertical; overflow: hidden; }
.ok { color: var(--primary-text); display: inline-flex; align-items: center; gap: 3px; }
.add { display: inline-flex; align-items: center; gap: 4px; height: 34px; padding: 0 12px; border-radius: 8px; border: 1px solid var(--border); background: var(--surface); font-size: 13.5px; white-space: nowrap; }
.add.on { background: var(--primary-soft); border-color: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.copy { display: flex; gap: 10px; align-items: flex-start; padding: 8px 0; border-bottom: 1px dashed var(--border); }
.copy p { margin: 0; flex: 1; font-size: 13.5px; line-height: 1.6; color: var(--text-2); display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.rule :deep(svg) { color: var(--primary-text); }
.picked { display: flex; align-items: center; gap: 8px; margin-top: 10px; padding: 10px 14px; border-radius: 10px; background: var(--primary-soft); color: var(--text-2); font-size: 14px; }
.handle { height: 14px; display: grid; place-items: center; cursor: row-resize; }
.handle span { width: 30px; height: 3px; border-radius: 3px; background: var(--border-strong); }
.small-empty { padding: 24px 8px; font-size: 13.5px; }
@media (prefers-reduced-motion: reduce) {
}
</style>
