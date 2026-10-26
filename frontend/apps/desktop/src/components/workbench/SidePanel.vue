<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageTransition from "@/components/common/PageTransition.vue";
import { computed, ref, watch } from "vue";
import { useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import ReferenceSection from "./ReferenceSection.vue";
import CreatorProfilePanel from "./CreatorProfilePanel.vue";
import AssetGrid from "./AssetGrid.vue";
import ProfileGrid from "./ProfileGrid.vue";
import TranscriptList from './TranscriptList.vue';
import { useCreatorMaterials } from './use-creator-materials';
import type { Creator, Selection } from "@/types/content";
import { dateOnly, duration } from "@/utils/format";

/**
 * 右侧辅助栏：上区为当前博主已分析视频／文案／规则（复刻模式为参考视频内容），下区为自己的素材。
 * 明确“加入”才进入当前创作，不整库注入；选择不分析、不生成、不扣积分。上下可拖动调整高度。
 */
const props = defineProps<{ creator: Creator | null; mode: "SAME_STYLE" | "REFERENCE"; selections: Selection[];
  referenceVideoId: number | null; ruleVersionId: number | null; selectionBusy?: boolean; pickingReference?: boolean;
  modelId?: number | null; modelSupportsImages?: boolean; creatorProfileOpen?: boolean }>();
const emit = defineEmits<{ toggle: [type: string, id: number, selected: boolean]; pickReference: [id: number]; changeReference: []; cancelReference: []; referenceAnalyzed: [];
  viewCreator: []; closeCreatorProfile: [] }>();
const router = useRouter();
const tab = ref<"videos" | "copy" | "rules">("videos");
const resourceTab = ref<"ASSET" | "PERSON" | "PRODUCT">("ASSET");
const { videos, transcripts, rules, loading, errors, load } = useCreatorMaterials(computed(() => props.creator?.id ?? null));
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
const isRuleSelected = (id: number): boolean => props.ruleVersionId === id || isSelected('RULE', id);
function toggle(type: string, id: number, selected: boolean): void {
  if (!props.selectionBusy) emit('toggle', type, id, selected);
}
function pickReference(id: number): void { if (!props.selectionBusy) emit('pickReference', id); }
watch(() => props.creator?.id, () => { tab.value = 'videos'; });

const analyzed = computed(() => videos.value.filter((v) => v.analysisStatus === "DONE"));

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
      <CreatorProfilePanel v-if="creatorProfileOpen" :creator="creator" @back="emit('closeCreatorProfile')" />
      <div class="materials-view" :hidden="creatorProfileOpen" :inert="creatorProfileOpen" :aria-hidden="creatorProfileOpen || undefined">
      <PageTransition>
      <div :key="`${mode}:${creator?.id ?? 'none'}`" class="top-content">
      <ReferenceSection v-if="mode === 'REFERENCE'" :reference-video-id="referenceVideoId" :creator="creator"
                        :selection-busy="selectionBusy" :picking="pickingReference" :model-id="modelId" :model-supports-images="modelSupportsImages" @pick="pickReference"
                        @change-reference="emit('changeReference')" @cancel="emit('cancelReference')" @analysis-completed="emit('referenceAnalyzed')" />
      <template v-else-if="creator">
        <div class="head"><h2 class="section-title">博主资料</h2><VIcon name="search" class="muted" /></div>
        <div class="creator">
          <UserAvatar :src="creator.avatarUrl" :name="creator.nickname" :size="62" />
          <div class="grow">
            <div class="name ellipsis">{{ creator.nickname }}</div>
            <div class="muted ellipsis">{{ [creator.category, ...creator.tags].filter(Boolean).join(" · ") || "未分类" }}</div>
          </div>
          <button type="button" class="link-btn small" @click="emit('viewCreator')">查看博主资料 <VIcon name="arrow-right" :size="15" /></button>
        </div>
        <div class="tabs" role="tablist">
          <button v-for="t in ([['videos', '已分析视频'], ['copy', '视频文案'], ['rules', '创作规则']] as const)" :key="t[0]" type="button" role="tab"
                  :aria-selected="tab === t[0]" :class="{ on: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
        </div>
        <div class="scroll">
          <ContentTransition :view-key="tab" :pending="loading">
            <div v-if="loading" class="skeleton" style="height: 220px" />
          <div v-else-if="errors[tab]" class="empty small-empty"><p>{{ errors[tab] }}</p><button type="button" class="link-btn" @click="load">重新加载</button></div>
          <template v-else-if="tab === 'videos'">
            <div v-if="!analyzed.length" class="empty small-empty">该博主还没有已分析的视频<br /><button type="button" class="link-btn" @click="router.push(`/creators/${creator.id}`)">去选择作品分析</button></div>
            <div v-for="v in analyzed" :key="v.id" class="item">
              <div class="cover"><img v-if="v.coverUrl" :src="v.coverUrl" :alt="v.title" /><span class="dur">{{ duration(v.durationMs) }}</span></div>
              <div class="grow meta">
                <div class="t ellipsis2">{{ v.title }}</div>
                <div class="muted small">{{ dateOnly(v.publishedAt) }}</div>
                <div class="ok small"><VIcon name="check-circle" :size="13" />已分析</div>
              </div>
              <button type="button" class="add" :class="{ on: isSelected('REFERENCE', v.id) }" :disabled="selectionBusy" :aria-pressed="isSelected('REFERENCE', v.id)" @click="toggle('REFERENCE', v.id, !isSelected('REFERENCE', v.id))">
                <VIcon :name="isSelected('REFERENCE', v.id) ? 'check' : 'plus'" :size="15" />{{ isSelected("REFERENCE", v.id) ? "移除" : "加入" }}
              </button>
            </div>
          </template>
          <template v-else-if="tab === 'copy'">
            <TranscriptList :transcripts="transcripts" :selections="selections" :busy="selectionBusy" @toggle="(id, selected) => toggle('ANALYSIS', id, selected)" />
          </template>
          <template v-else>
            <div v-if="!rules.length" class="empty small-empty">还没有创作规则<br /><button type="button" class="link-btn" @click="router.push(`/creators/${creator.id}?tab=rules`)">去提炼规则</button></div>
            <div v-for="r in rules" :key="r.rule.id" class="item rule">
              <VIcon name="text" :size="20" />
              <div class="grow"><div class="t">{{ r.rule.seriesName }}</div>
                <div class="muted small">{{ r.current ? `已采用 v${r.current.versionNo} · 样本 ${r.current.sampleCount}` : "仅有草案，需在规则页确认采用" }}</div></div>
              <button v-if="r.current" type="button" class="add" :class="{ on: isRuleSelected(r.current.id) }" :disabled="selectionBusy" :aria-pressed="isRuleSelected(r.current.id)"
                      @click="toggle('RULE', r.current.id, !isRuleSelected(r.current.id))">
                {{ isRuleSelected(r.current.id) ? "取消选用" : "选用" }}</button>
            </div>
          </template>
          </ContentTransition>
        </div>
      </template>
      <div v-else class="empty">
        <VIcon name="creator" :size="30" />左上选择博主后，这里展示其已分析视频、视频文案与创作规则
      </div>
      </div>
      </PageTransition>
      </div>
      </div>
    </section>
    <div class="handle" role="separator" aria-orientation="horizontal" aria-label="调整上下分区高度" tabindex="0"
         @pointerdown="startDrag" @keydown="onKeyResize"><span /></div>
    <section class="bottom card" aria-label="我的创作资源">
      <div class="resource-tabs" role="tablist" aria-label="我的资源类型">
        <button v-for="[value, label] in ([['ASSET', '我的素材'], ['PERSON', '人物'], ['PRODUCT', '商品']] as const)" :key="value" type="button" role="tab"
                :aria-selected="resourceTab === value" :class="{ on: resourceTab === value }" @click="resourceTab = value">{{ label }}</button>
      </div>
      <AssetGrid v-show="resourceTab === 'ASSET'" compact :selections="selections" :selection-busy="selectionBusy" @toggle="(id, v) => toggle('ASSET', id, v)" />
      <ProfileGrid v-if="resourceTab !== 'ASSET'" :type="resourceTab" :selections="selections" :selection-busy="selectionBusy" @toggle="(id, v) => toggle('PROFILE', id, v)" />
    </section>
  </aside>
</template>

<style scoped>
.side { width: var(--side-width); min-width: 0; flex: none; height: 100%; display: flex; flex-direction: column; padding: 54px 12px 12px 0; }
.card { border-radius: 14px; box-shadow: none; display: flex; flex-direction: column; min-width: 0; min-height: 0; padding: 14px; }
.top { flex-grow: 0; flex-shrink: 0; }
.top-stack { position: relative; flex: 1; min-height: 0; }
.materials-view { height: 100%; min-height: 0; }
.materials-view[hidden] { display: none; }
.top-content { display: flex; flex-direction: column; height: 100%; min-height: 0; }
.bottom { flex: 1; overflow: hidden; }
.bottom > :deep(.assets), .bottom > :deep(.profiles) { flex: 1; height: auto; min-height: 0; }
.resource-tabs { display: grid; grid-template-columns: minmax(0, 1.3fr) repeat(2, minmax(0, 1fr)); gap: 4px; flex: none; margin-bottom: 10px; border-bottom: 1px solid var(--border); }
.resource-tabs button { min-width: 0; padding: 8px 2px; border: 0; border-bottom: 2px solid transparent; background: none; color: var(--text-2); font-size: 13px; }
.resource-tabs button.on { border-bottom-color: var(--primary); color: var(--primary-text); font-weight: 600; }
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
.rule :deep(svg) { color: var(--primary-text); }
.handle { height: 14px; display: grid; place-items: center; cursor: row-resize; }
.handle span { width: 30px; height: 3px; border-radius: 3px; background: var(--border-strong); }
.small-empty { padding: 24px 8px; font-size: 13.5px; }
@media (prefers-reduced-motion: reduce) {
}
</style>
