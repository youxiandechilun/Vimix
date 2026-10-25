<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { creatorApi } from "@/api/modules";
import type { Creator, RuleView } from "@/types/content";

/** UI-03：新建创作的空状态；切换博主与规则只改变来源，不分析、不生成、不扣积分。 */
const props = defineProps<{ creators: Creator[]; creatorId: number | null; ruleVersionId: number | null; mode: "SAME_STYLE" | "REFERENCE"; disabled?: boolean }>();
const emit = defineEmits<{ creator: [id: number | null]; rule: [versionId: number | null]; suggest: []; viewCreator: []; imageDesign: [] }>();
const router = useRouter();
const rules = ref<RuleView[]>([]);
const rulesLoading = ref(false);
const open = ref<"creator" | "rule" | null>(null);
const creator = computed(() => props.creators.find((c) => c.id === props.creatorId) ?? null);
const rule = computed(() => rules.value.find((r) => r.current?.id === props.ruleVersionId) ?? null);

watch(() => props.creatorId, async (id, _previous, onCleanup) => {
  let current = true;
  onCleanup(() => { current = false; });
  rules.value = [];
  open.value = null;
  rulesLoading.value = Boolean(id);
  if (!id) return;
  const loaded = await creatorApi.rules(id).catch(() => []);
  if (current) {
    rules.value = loaded;
    rulesLoading.value = false;
  }
}, { immediate: true });

watch(() => props.mode, () => { open.value = null; });
</script>

<template>
  <div class="hero">
    <svg class="art" viewBox="0 0 200 130" aria-hidden="true">
      <path class="bubble" d="M71 32h58a16 16 0 0 1 16 16v30a16 16 0 0 1-16 16H96l-22 18 6-18h-9a16 16 0 0 1-16-16V48a16 16 0 0 1 16-16z" />
      <g class="dots"><circle cx="82" cy="63" r="6" /><circle cx="100" cy="63" r="6" /><circle cx="118" cy="63" r="6" /></g>
      <path d="M165 12l3 9 9 3-9 3-3 9-3-9-9-3 9-3z" /><path d="M178 40l2 5 5 2-5 2-2 5-2-5-5-2 5-2z" />
      <path d="M30 82l2 6 6 2-6 2-2 6-2-6-6-2 6-2z" /><path d="M40 98l1.5 4 4 1.5-4 1.5-1.5 4-1.5-4-4-1.5 4-1.5z" />
    </svg>
    <h1>今天想创作什么？</h1>
    <div class="intro mode-layers" aria-live="polite">
      <p class="muted mode-layer" :class="{ 'is-active': mode === 'SAME_STYLE' }" :aria-hidden="mode !== 'SAME_STYLE'">
        描述短视频想法，或上传商品图片设计海报与宣传图<br />也可以从已分析的视频和素材中寻找灵感。
      </p>
      <p class="muted mode-layer" :class="{ 'is-active': mode === 'REFERENCE' }" :aria-hidden="mode !== 'REFERENCE'">
        在右侧选择参考视频，或粘贴视频链接<br />告诉我想保留什么、调整什么，也可以替换人物或商品。
      </p>
    </div>
    <div class="options mode-layers">
    <div class="pickers mode-layer" :class="{ 'is-active': mode === 'SAME_STYLE' }" :aria-hidden="mode !== 'SAME_STYLE'" :inert="mode !== 'SAME_STYLE'">
      <div class="picker card">
        <button type="button" class="pick" :disabled="disabled" :aria-expanded="open === 'creator'" @click="open = open === 'creator' ? null : 'creator'">
          <UserAvatar v-if="creator" :src="creator.avatarUrl" :name="creator.nickname" :size="36" />
          <span v-else class="ph"><VIcon name="creator" /></span>
          <span class="grow"><small>当前博主</small><strong>{{ creator?.nickname ?? "未选择博主" }}</strong></span>
          <VIcon name="chevron-down" />
        </button>
        <div v-if="open === 'creator'" class="drop">
          <button type="button" @click="emit('creator', null); open = null">不选择博主</button>
          <button v-for="c in creators" :key="c.id" type="button" @click="emit('creator', c.id); open = null">{{ c.nickname }}</button>
          <button type="button" class="link-btn" @click="router.push('/creators?add=1')">＋ 添加博主</button>
        </div>
      </div>
      <div class="picker card">
        <button type="button" class="pick" :disabled="disabled || !creator || rulesLoading" :aria-expanded="open === 'rule'" @click="open = open === 'rule' ? null : 'rule'">
          <span class="ph"><VIcon name="text" /></span>
          <span class="grow"><small>系列与规则</small><strong>{{ rule?.rule.seriesName ?? (creator ? (rulesLoading ? "正在加载规则…" : rules.some(r => r.current) ? "未选用规则" : "暂无已采用规则") : "先选择博主") }}</strong></span>
          <VIcon name="chevron-down" />
        </button>
        <div v-if="open === 'rule'" class="drop">
          <button type="button" @click="emit('rule', null); open = null">不选用规则</button>
          <button v-for="r in rules.filter((x) => x.current)" :key="r.rule.id" type="button" @click="emit('rule', r.current!.id); open = null">
            {{ r.rule.seriesName }} v{{ r.current!.versionNo }}</button>
        </div>
      </div>
    </div>
    <div class="reference-options mode-layer" :class="{ 'is-active': mode === 'REFERENCE' }" :aria-hidden="mode !== 'REFERENCE'" :inert="mode !== 'REFERENCE'">
      <slot name="reference-options" />
    </div>
    </div>
    <div class="links">
      <button type="button" class="link-btn" :disabled="!creator" @click="creator && emit('viewCreator')">查看博主资料 <VIcon name="arrow-right" :size="16" /></button>
      <span class="bar" />
      <button type="button" class="link-btn" @click="emit('suggest')">推荐选题 <VIcon name="arrow-right" :size="16" /></button>
      <span class="bar" /><button type="button" class="link-btn" :disabled="disabled" @click="emit('imageDesign')">做海报／商品图 <VIcon name="arrow-right" :size="16" /></button>
    </div>
  </div>
</template>

<style scoped>
.hero { display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; width: 100%; max-width: 760px; flex: none; padding: 32px 12px; margin: auto; }
.art { width: 152px; height: 98px; fill: var(--brand); }
.bubble { fill: var(--brand); }
.dots { fill: var(--on-brand); }
h1 { font-size: 28px; font-weight: 600; margin: 18px 0 12px; text-wrap: balance; }
.intro { width: 100%; }
p { font-size: 15px; line-height: 1.8; margin: 0; text-wrap: pretty; }
.options { width: min(100%, 536px); min-height: 76px; margin-top: 32px; align-items: center; }
.pickers { display: flex; gap: 12px; }
.picker { position: relative; flex: 1; min-width: 0; border-radius: 12px; box-shadow: none; }
.reference-options { display: flex; align-items: center; justify-content: center; min-height: 76px; }
.pick { width: 100%; display: flex; align-items: center; gap: 10px; padding: 14px; border: 0; border-radius: inherit; background: none; text-align: left; }
.pick:hover:not(:disabled) { background: var(--bg-mint); }
.pick:disabled { cursor: not-allowed; color: var(--muted); }
.pick small { display: block; color: var(--muted); font-size: 12px; margin-bottom: 3px; }
.pick strong { display: block; font-size: 15px; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ph { width: 36px; height: 36px; flex: none; display: grid; place-items: center; color: var(--muted); }
.drop { position: absolute; top: calc(100% + 8px); left: 0; right: 0; z-index: 20; background: var(--surface); border: 1px solid var(--border); border-radius: 12px; box-shadow: var(--shadow-lg); padding: 6px; max-height: 260px; overflow: auto; }
.drop button { width: 100%; text-align: left; padding: 10px 12px; border: 0; background: none; border-radius: 8px; font-size: 14px; }
.drop button:hover { background: var(--bg-mint); }
.links { display: flex; align-items: center; gap: 24px; margin-top: 24px; font-size: 14px; }
.links .link-btn { font-weight: 400; color: var(--text-2); }
.links .link-btn:disabled { color: var(--muted); cursor: not-allowed; }
.bar { width: 1px; height: 16px; background: var(--border); }
@container conversation (max-width: 640px) {
  .hero { padding: 24px 0; }
  .art { width: 112px; height: 72px; }
  h1 { font-size: 24px; margin-block: 12px 8px; }
  p { font-size: 14px; }
  .options { margin-top: 24px; }
  .pickers { flex-direction: column; gap: 8px; }
  .pick { padding: 12px; }
  .drop { max-height: min(260px, 30dvh); }
  .drop button { overflow-wrap: anywhere; }
  .links { flex-wrap: wrap; justify-content: center; gap: 12px; margin-top: 20px; }
}
</style>
