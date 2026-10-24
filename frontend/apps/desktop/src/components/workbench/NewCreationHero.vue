<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { creatorApi } from "@/api/modules";
import type { Creator, RuleView } from "@/types/content";

/** UI-03：新建创作的空状态；切换博主与规则只改变来源，不分析、不生成、不扣积分。 */
const props = defineProps<{ creators: Creator[]; creatorId: number | null; ruleVersionId: number | null; mode: "SAME_STYLE" | "REFERENCE" }>();
const emit = defineEmits<{ creator: [id: number | null]; rule: [versionId: number | null]; suggest: [] }>();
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
        告诉我你的想法，一起准备符合博主风格的视频方案<br />也可以从已分析的视频和素材中寻找灵感。
      </p>
      <p class="muted mode-layer" :class="{ 'is-active': mode === 'REFERENCE' }" :aria-hidden="mode !== 'REFERENCE'">
        在右侧选择参考视频，或粘贴视频链接<br />告诉我想保留什么、调整什么，也可以替换人物或商品。
      </p>
    </div>
    <div class="options mode-layers">
    <div class="pickers mode-layer" :class="{ 'is-active': mode === 'SAME_STYLE' }" :aria-hidden="mode !== 'SAME_STYLE'" :inert="mode !== 'SAME_STYLE'">
      <div class="picker card">
        <button type="button" class="pick" :aria-expanded="open === 'creator'" @click="open = open === 'creator' ? null : 'creator'">
          <UserAvatar v-if="creator" :src="creator.avatarUrl" :name="creator.nickname" :size="48" />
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
        <button type="button" class="pick" :disabled="!creator || rulesLoading" :aria-expanded="open === 'rule'" @click="open = open === 'rule' ? null : 'rule'">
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
      <button type="button" class="link-btn" :disabled="!creator" @click="creator && router.push(`/creators/${creator.id}`)">查看博主资料 <VIcon name="arrow-right" :size="16" /></button>
      <span class="bar" />
      <button type="button" class="link-btn" @click="emit('suggest')">推荐选题 <VIcon name="arrow-right" :size="16" /></button>
    </div>
  </div>
</template>

<style scoped>
.hero { display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; width: 100%; max-width: 760px; flex: none; padding: 40px 20px; margin: auto; }
.art { width: 210px; height: 130px; fill: var(--text); }
.bubble { fill: var(--surface); stroke: var(--text); stroke-width: 1.5; stroke-linejoin: round; }
.dots { fill: var(--text); }
h1 { font-size: 30px; margin: 22px 0 12px; }
.intro { width: 100%; }
p { font-size: 16px; line-height: 1.9; margin: 0; text-wrap: pretty; }
.options { width: min(100%, 578px); min-height: 82px; margin-top: 36px; align-items: center; }
.pickers { display: flex; gap: 18px; }
.picker { position: relative; flex: 1; min-width: 0; border-radius: 12px; box-shadow: none; }
.reference-options { display: flex; align-items: center; justify-content: center; min-height: 82px; }
.pick { width: 100%; display: flex; align-items: center; gap: 14px; padding: 16px 18px; border: 0; background: none; text-align: left; }
.pick small { display: block; color: var(--muted); font-size: 13px; }
.pick strong { display: block; font-size: 17px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ph { width: 48px; height: 48px; border-radius: 50%; background: var(--surface-soft); border: 1px solid var(--border); display: grid; place-items: center; }
.drop { position: absolute; top: 86px; left: 0; right: 0; z-index: 20; background: var(--surface); border: 1px solid var(--border); border-radius: 12px; box-shadow: var(--shadow-lg); padding: 6px; max-height: 260px; overflow: auto; }
.drop button { width: 100%; text-align: left; padding: 10px 12px; border: 0; background: none; border-radius: 8px; font-size: 14px; }
.drop button:hover { background: var(--bg-mint); }
.links { display: flex; align-items: center; gap: 28px; margin-top: 28px; font-size: 16px; }
.bar { width: 1px; height: 28px; background: var(--border); }
</style>
