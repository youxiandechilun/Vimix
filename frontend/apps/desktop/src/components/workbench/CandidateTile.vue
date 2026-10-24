<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import type { CandidateView } from "@/types/content";
import { remaining } from "@/utils/format";

/** 聊天内有限尺寸的候选：图片缩略图、视频封面＋播放控件；选定、保存、丢弃都是明确操作。 */
const props = defineProps<{ candidate: CandidateView }>();
const emit = defineEmits<{ save: []; discard: []; select: [selected: boolean] }>();
const menu = ref(false);
const root = ref<HTMLElement | null>(null);

function onDoc(e: MouseEvent): void {
  if (root.value && !root.value.contains(e.target as Node)) menu.value = false;
}
onMounted(() => document.addEventListener("mousedown", onDoc));
onBeforeUnmount(() => document.removeEventListener("mousedown", onDoc));

const live = () => props.candidate.status === "AVAILABLE";
const video = ref<HTMLVideoElement | null>(null);
const playing = ref(false);
function play(): void {
  playing.value = true;
  void video.value?.play().catch(() => { playing.value = false; });
}
</script>

<template>
  <figure ref="root" class="tile" :class="{ selected: candidate.selectedForCompose, gone: !live() && candidate.status !== 'SAVED' }">
    <div class="media">
      <img v-if="candidate.kind === 'IMAGE' && candidate.url" :src="candidate.url" :alt="candidate.title" />
      <template v-else-if="candidate.kind === 'VIDEO' && candidate.url">
        <video ref="video" :src="candidate.url + '#t=0.5'" preload="metadata" playsinline :controls="playing" @ended="playing = false" />
        <button v-if="!playing" type="button" class="play" :aria-label="`播放 ${candidate.title}`" @click="play"><VIcon name="play-fill" :size="18" /></button>
      </template>
      <div v-else class="placeholder">{{ candidate.status === "EXPIRED" ? "已过期" : candidate.status === "DISCARDED" ? "已丢弃" : "不可预览" }}</div>
      <span v-if="candidate.status === 'SAVED'" class="badge saved"><VIcon name="check-circle" :size="14" />已保存</span>
      <span v-else-if="live()" class="badge temp" :title="`临时候选，${remaining(candidate.expiresAt)}过期`">临时</span>
      <span v-if="candidate.isDev" class="badge dev">模拟结果</span>
      <span v-if="candidate.selectedForCompose" class="badge pick"><VIcon name="check" :size="13" />已选入合成</span>
    </div>
    <figcaption>
      <span class="ellipsis">{{ candidate.title }}</span>
      <button v-if="live()" type="button" class="more" :aria-label="`${candidate.title} 的操作`" :aria-expanded="menu" @click="menu = !menu">
        <VIcon name="more" :size="18" :stroke="3" />
      </button>
      <div v-if="menu" class="menu">
        <button type="button" @click="menu = false; emit('save')"><VIcon name="download" />保存到作品库</button>
        <button v-if="candidate.kind === 'VIDEO' && candidate.shotNo !== null" type="button" @click="menu = false; emit('select', !candidate.selectedForCompose)">
          <VIcon name="film" />{{ candidate.selectedForCompose ? "取消选入合成" : "选入合成" }}
        </button>
        <button type="button" class="danger" @click="menu = false; emit('discard')"><VIcon name="trash" />丢弃</button>
      </div>
    </figcaption>
  </figure>
</template>

<style scoped>
.tile { margin: 0; width: 224px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); overflow: visible; position: relative; }
.tile.selected { border-color: var(--accent); box-shadow: 0 0 0 2px var(--focus-ring); }
.tile.gone { opacity: .55; }
.media { position: relative; height: 112px; border-radius: 10px 10px 0 0; overflow: hidden; background: var(--surface-muted); }
.media img, .media video { width: 100%; height: 100%; object-fit: cover; display: block; }
.play { position: absolute; left: 50%; top: 50%; transform: translate(-50%, -50%); width: 40px; height: 40px; border-radius: 50%; border: 0;
  background: rgba(0, 0, 0, .45); color: #fff; display: grid; place-items: center; }
.play:hover { background: rgba(0, 0, 0, .6); }
.placeholder { height: 100%; display: grid; place-items: center; color: var(--muted); font-size: 13px; }
.badge { position: absolute; top: 8px; display: inline-flex; align-items: center; gap: 3px; height: 24px; padding: 0 8px; border-radius: 999px; font-size: 12px; font-weight: 600; }
.saved { right: 8px; background: var(--primary); color: var(--on-primary); }
.temp { right: 8px; background: var(--surface-overlay); color: var(--text-2); }
.dev { left: 8px; background: rgba(75, 85, 181, .9); color: #fff; }
.pick { left: 8px; top: 36px; background: rgba(23, 23, 23, .9); color: #fff; }
figcaption { display: flex; align-items: center; justify-content: space-between; gap: 6px; padding: 7px 10px; font-size: 14px; color: var(--text-2); position: relative; }
.more { border: 0; background: none; color: var(--text-2); display: grid; place-items: center; padding: 2px; border-radius: 6px; }
.more:hover { background: var(--bg-mint); }
.menu { position: absolute; right: 4px; top: 36px; z-index: 20; background: var(--surface); border: 1px solid var(--border); border-radius: 10px; box-shadow: var(--shadow-lg); padding: 6px; width: 160px; }
.menu button { width: 100%; display: flex; align-items: center; gap: 8px; padding: 8px 10px; border: 0; background: none; border-radius: 8px; font-size: 14px; }
.menu button:hover { background: var(--bg-mint); }
.menu .danger { color: var(--danger); }
</style>
