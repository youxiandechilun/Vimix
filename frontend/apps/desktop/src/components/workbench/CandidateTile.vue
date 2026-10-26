<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import CandidateImagePreview from "./CandidateImagePreview.vue";
import type { CandidateView } from "@/types/content";
import { remaining } from "@/utils/format";

/** 聊天内有限尺寸的候选：图片缩略图、视频封面＋播放控件；选定、保存、丢弃都是明确操作。 */
const props = withDefaults(defineProps<{ candidate: CandidateView; busy?: boolean; allowVideoSelect?: boolean; managed?: boolean }>(), { busy: false, allowVideoSelect: true, managed: false });
const emit = defineEmits<{ save: []; discard: []; select: [selected: boolean]; modify: []; optimize: []; chooseImage: []; reference: []; addAudio: [] }>();
const menu = ref(false);
const preview = ref(false);
const imageFailed = ref(false);
const root = ref<HTMLElement | null>(null);
watch(() => props.candidate.url, () => { imageFailed.value = false; });

function onDoc(e: MouseEvent): void {
  if (root.value && !root.value.contains(e.target as Node)) menu.value = false;
}
onMounted(() => document.addEventListener("mousedown", onDoc));
onBeforeUnmount(() => document.removeEventListener("mousedown", onDoc));

const live = () => props.candidate.status === "AVAILABLE";
const usableImage = computed(() => props.candidate.kind === "IMAGE" && !!props.candidate.url &&
  (props.candidate.status === "SAVED" || (live() && new Date(props.candidate.expiresAt).getTime() > Date.now())));
const video = ref<HTMLVideoElement | null>(null);
const playing = ref(false);
function play(): void {
  playing.value = true;
  void video.value?.play().catch(() => { playing.value = false; });
}
</script>

<template>
  <figure ref="root" class="tile" :class="{ selected: candidate.selectedForCompose || candidate.selectedForVideo, gone: !live() && candidate.status !== 'SAVED' }" @keydown.esc="menu = false">
    <div class="media">
      <button v-if="candidate.kind === 'IMAGE' && candidate.url" type="button" class="image-preview" :aria-label="`查看大图：${candidate.title}`" @click="preview = true">
        <img v-if="!imageFailed" :src="candidate.url" :alt="candidate.title" @error="imageFailed = true" />
        <span v-else class="placeholder"><VIcon name="image" :size="22" />点击重新查看图片</span>
        <span class="preview-hint"><VIcon name="fullscreen" :size="15" />查看大图</span>
      </button>
      <template v-else-if="candidate.kind === 'VIDEO' && candidate.url">
        <video ref="video" :src="candidate.url + '#t=0.5'" preload="metadata" playsinline :controls="playing" @ended="playing = false" />
        <button v-if="!playing" type="button" class="play" :aria-label="`播放 ${candidate.title}`" @click="play"><VIcon name="play-fill" :size="18" /></button>
      </template>
      <div v-else-if="candidate.kind === 'AUDIO' && candidate.url" class="audio-preview"><VIcon name="audio" :size="26" /><audio :src="candidate.url" controls preload="metadata" /></div>
      <div v-else class="placeholder">{{ candidate.status === "EXPIRED" ? "已过期" : candidate.status === "DISCARDED" ? "已丢弃" : "不可预览" }}</div>
      <span v-if="candidate.status === 'SAVED'" class="badge saved"><VIcon name="check-circle" :size="14" />已保存</span>
      <span v-else-if="live()" class="badge temp" :title="`临时候选，${remaining(candidate.expiresAt)}过期`">临时</span>
      <span v-if="candidate.isDev" class="badge dev">模拟结果</span>
      <span v-if="candidate.selectedForCompose" class="badge pick"><VIcon name="check" :size="13" />已选入合成</span>
      <span v-if="candidate.selectedForVideo" class="badge pick"><VIcon name="check" :size="13" />已选作视频首帧</span>
    </div>
    <figcaption>
      <span class="ellipsis">{{ candidate.title }}</span>
      <button v-if="live()" type="button" class="more" :disabled="busy" :aria-label="`${candidate.title} 的操作`" :aria-expanded="menu" @click="menu = !menu" @keydown.esc="menu = false">
        <VIcon name="more" :size="18" :stroke="3" />
      </button>
      <div v-if="menu" class="menu">
        <button type="button" :disabled="busy" @click="menu = false; emit('save')"><VIcon name="download" />保存到作品库</button>
        <button type="button" :disabled="busy" @click="menu = false; emit('reference')"><VIcon name="message" />引用到对话</button>
        <button v-if="!managed && candidate.kind === 'VIDEO' && candidate.shotNo !== null" type="button" :disabled="busy" @click="menu = false; emit('select', !candidate.selectedForCompose)">
          <VIcon name="film" />{{ candidate.selectedForCompose ? "取消选入合成" : "选入合成" }}
        </button>
        <button v-if="!managed" type="button" class="danger" :disabled="busy" @click="menu = false; emit('discard')"><VIcon name="trash" />{{ candidate.kind === 'IMAGE' ? '丢弃这张图片' : '丢弃这个结果' }}</button>
      </div>
    </figcaption>
    <div v-if="usableImage && !managed" class="image-actions">
      <button type="button" :disabled="busy" @click="emit('modify')"><VIcon name="edit" :size="15" />修改</button>
      <button type="button" :disabled="busy" @click="emit('optimize')"><VIcon name="sparkle" :size="15" />优化</button>
    </div>
    <button v-if="candidate.kind === 'AUDIO' && live()" type="button" class="choose-image" :disabled="busy" @click="emit('addAudio')"><VIcon name="audio" :size="15" />加入声音编排</button>
    <button v-if="!managed && allowVideoSelect && usableImage && candidate.shotId !== null" type="button" class="choose-image" :class="{ chosen: candidate.selectedForVideo }" :disabled="busy"
            :aria-pressed="candidate.selectedForVideo" @click="emit('chooseImage')">
      <VIcon :name="candidate.selectedForVideo ? 'check-circle' : 'image'" :size="15" />{{ candidate.selectedForVideo ? '已选作视频首帧' : '选作视频首帧' }}
    </button>
    <CandidateImagePreview :open="preview" :candidate="candidate" @close="preview = false" />
  </figure>
</template>

<style scoped>
.tile { margin: 0; width: 224px; max-width: 100%; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); overflow: visible; position: relative; }
.tile.selected { border-color: var(--accent); box-shadow: 0 0 0 2px var(--focus-ring); }
.tile.gone { opacity: .55; }
.media { position: relative; height: 112px; border-radius: 10px 10px 0 0; overflow: hidden; background: var(--surface-muted); }
.media img, .media video { width: 100%; height: 100%; object-fit: cover; display: block; }
.image-preview { display: block; position: relative; width: 100%; height: 100%; padding: 0; border: 0; background: transparent; color: var(--text-2); cursor: zoom-in; }
.preview-hint { position: absolute; inset-inline-start: 8px; bottom: 8px; display: inline-flex; align-items: center; gap: 4px; padding: 4px 7px; border-radius: 6px; background: var(--surface-overlay); color: var(--text); font-size: 12px; opacity: 0; transition: opacity .15s; }
.image-preview:hover .preview-hint, .image-preview:focus-visible .preview-hint { opacity: 1; }
.image-preview:focus-visible { outline: 2px solid var(--accent); outline-offset: -3px; }
.play { position: absolute; left: 50%; top: 50%; transform: translate(-50%, -50%); width: 40px; height: 40px; border-radius: 50%; border: 0;
  background: rgba(0, 0, 0, .45); color: #fff; display: grid; place-items: center; }
.play:hover { background: rgba(0, 0, 0, .6); }
.placeholder { height: 100%; display: flex; flex-direction: column; justify-content: center; align-items: center; gap: 6px; color: var(--muted); font-size: 13px; }
.audio-preview { display: flex; flex-direction: column; align-items: center; justify-content: center; height: 100%; gap: 10px; padding: 12px; color: var(--text-2); }.audio-preview audio { width: 100%; height: 32px; }
.badge { pointer-events: none; position: absolute; top: 8px; display: inline-flex; align-items: center; gap: 3px; height: 24px; padding: 0 8px; border-radius: 999px; font-size: 12px; font-weight: 600; }
.saved { right: 8px; background: var(--primary); color: var(--on-primary); }
.temp { right: 8px; background: var(--surface-overlay); color: var(--text-2); }
.dev { left: 8px; background: rgba(75, 85, 181, .9); color: #fff; }
.pick { left: 8px; top: 36px; background: rgba(23, 23, 23, .9); color: #fff; }
figcaption { display: flex; align-items: center; justify-content: space-between; gap: 6px; padding: 7px 10px; font-size: 14px; color: var(--text-2); position: relative; }
figcaption .ellipsis { min-width: 0; }
.more { border: 0; background: none; color: var(--text-2); display: grid; place-items: center; padding: 2px; border-radius: 6px; }
.more:hover { background: var(--bg-mint); }
.menu { position: absolute; right: 4px; top: 36px; z-index: 20; background: var(--surface); border: 1px solid var(--border); border-radius: 10px; box-shadow: var(--shadow-lg); padding: 6px; width: 160px; }
.menu button { width: 100%; display: flex; align-items: center; gap: 8px; padding: 8px 10px; border: 0; background: none; border-radius: 8px; font-size: 14px; }
.menu button:hover { background: var(--bg-mint); }
.menu .danger { color: var(--danger); }
.image-actions { display: flex; align-items: center; gap: 4px; padding: 0 6px 6px; }
.image-actions button { flex: 1; display: inline-flex; align-items: center; justify-content: center; gap: 5px; min-height: 32px; border: 0; border-radius: 6px; background: transparent; color: var(--text-2); font-size: 13px; }
.image-actions button:hover { background: var(--surface-muted); color: var(--text); }
.choose-image { display: flex; align-items: center; justify-content: center; gap: 5px; width: calc(100% - 12px); min-height: 32px; margin: 0 6px 6px; border: 1px solid var(--border); border-radius: 6px; background: var(--surface); color: var(--text-2); font-size: 13px; }
.choose-image:hover, .choose-image.chosen { background: var(--primary-soft); color: var(--text); }
.image-actions button:disabled, .menu button:disabled, .more:disabled, .choose-image:disabled { opacity: .5; cursor: default; }
@media (hover: none) { .preview-hint { opacity: 1; } }
@media (prefers-reduced-motion: reduce) { .preview-hint { transition: none; } }
</style>
