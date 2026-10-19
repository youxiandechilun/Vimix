<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, useId, watch } from "vue";
import VIcon from "./VIcon.vue";

/** 使用视频实际尺寸适配画幅；只预读元数据，播放与跳转继续使用浏览器的 Range 请求。 */
const props = withDefaults(defineProps<{
  src: string | null;
  poster?: string | null;
  label?: string;
  durationMs?: number | null;
  loading?: boolean;
  error?: string | null;
  downloadable?: boolean;
  downloading?: boolean;
  fitContainer?: boolean;
}>(), { poster: null, label: "视频", durationMs: null, loading: false, error: null, downloadable: false, downloading: false, fitContainer: false });
const emit = defineEmits<{ error: []; retry: []; download: [] }>();
const root = ref<HTMLElement | null>(null);
const media = ref<HTMLVideoElement | null>(null);
const speedControl = ref<HTMLElement | null>(null);
const speedTrigger = ref<HTMLButtonElement | null>(null);
const speedId = useId();
const videoRatio = ref<number | null>(null);
const posterRatio = ref<number | null>(null);
const viewportHeight = ref(window.innerHeight);
const containerHeight = ref(0);
let resizeObserver: ResizeObserver | null = null;
const paused = ref(true);
const ready = ref(false);
const buffering = ref(false);
const position = ref(0);
const duration = ref(0);
const buffered = ref(0);
const volume = ref(1);
const muted = ref(false);
const rate = ref(1);
const speedOpen = ref(false);
const fullscreen = ref(false);
const controlError = ref<string | null>(null);
const rates = [0.5, 0.75, 1, 1.25, 1.5, 2];
const ratio = computed(() => videoRatio.value ?? posterRatio.value ?? 16 / 9);
const total = computed(() => duration.value || (props.durationMs ?? 0) / 1000);
const silent = computed(() => muted.value || volume.value === 0);
const frameStyle = computed(() => {
  const maxHeight = fullscreen.value ? viewportHeight.value - 32
    : props.fitContainer && containerHeight.value > 0 ? containerHeight.value : Math.min(680, Math.max(260, viewportHeight.value * .66));
  return { aspectRatio: String(ratio.value), maxWidth: `${Math.floor(Math.max(1, maxHeight) * ratio.value)}px` };
});
const progressStyle = computed(() => ({
  "--played": `${total.value ? Math.min(100, position.value / total.value * 100) : 0}%`,
  "--buffered": `${total.value ? Math.min(100, buffered.value / total.value * 100) : 0}%`,
}));

function time(seconds: number): string {
  const value = Number.isFinite(seconds) ? Math.max(0, Math.floor(seconds)) : 0;
  const hours = Math.floor(value / 3600);
  const minutes = Math.floor(value / 60) % 60;
  const rest = String(value % 60).padStart(2, "0");
  return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${rest}` : `${String(minutes).padStart(2, "0")}:${rest}`;
}

function readDimensions(): void {
  const video = media.value;
  if (video?.videoWidth && video.videoHeight) videoRatio.value = video.videoWidth / video.videoHeight;
}

function metadata(): void {
  const video = media.value;
  if (!video) return;
  readDimensions();
  ready.value = true;
  duration.value = Number.isFinite(video.duration) ? video.duration : 0;
  video.playbackRate = rate.value;
  video.volume = volume.value;
  video.muted = muted.value;
  updateProgress();
}

function posterLoaded(event: Event): void {
  const image = event.target as HTMLImageElement;
  if (image.naturalWidth && image.naturalHeight) posterRatio.value = image.naturalWidth / image.naturalHeight;
}

function updateProgress(): void {
  const video = media.value;
  if (!video) return;
  position.value = video.currentTime;
  if (Number.isFinite(video.duration)) duration.value = video.duration;
  buffered.value = video.buffered.length ? video.buffered.end(video.buffered.length - 1) : 0;
}

async function togglePlayback(): Promise<void> {
  const video = media.value;
  if (!video || !props.src) return;
  speedOpen.value = false;
  controlError.value = null;
  if (!video.paused) { video.pause(); return; }
  if (video.ended) video.currentTime = 0;
  try { await video.play(); }
  catch (error) {
    if (error instanceof DOMException && error.name === "AbortError") return;
    controlError.value = "暂时无法播放，请重试";
  }
}

function seek(value: number): void {
  if (!ready.value || !media.value) return;
  media.value.currentTime = Math.min(total.value, Math.max(0, value));
  position.value = media.value.currentTime;
}

function setVolume(value: number): void {
  if (!media.value) return;
  media.value.volume = Math.min(1, Math.max(0, value));
  media.value.muted = value === 0;
}

function toggleMute(): void {
  const video = media.value;
  if (!video) return;
  if (silent.value) {
    video.muted = false;
    if (video.volume === 0) video.volume = .6;
  } else video.muted = true;
}

function volumeChanged(): void {
  if (!media.value) return;
  volume.value = media.value.volume;
  muted.value = media.value.muted;
}

function chooseRate(value: number): void {
  rate.value = value;
  if (media.value) media.value.playbackRate = value;
  speedOpen.value = false;
  speedTrigger.value?.focus();
}

async function toggleFullscreen(): Promise<void> {
  speedOpen.value = false;
  try {
    if (document.fullscreenElement === root.value) await document.exitFullscreen();
    else await root.value?.requestFullscreen();
  } catch { controlError.value = "暂时无法进入全屏，请重试"; }
}

function fullscreenChanged(): void {
  fullscreen.value = document.fullscreenElement === root.value;
  viewportHeight.value = window.innerHeight;
}
function resized(): void { viewportHeight.value = window.innerHeight; }
function outsideSpeed(event: PointerEvent): void {
  if (speedOpen.value && !speedControl.value?.contains(event.target as Node)) speedOpen.value = false;
}
function keydown(event: KeyboardEvent): void {
  const target = event.target as HTMLElement;
  if (target.closest("input, textarea, select")) return;
  const key = event.key.toLowerCase();
  if (target.closest("button") && (key === " " || key === "enter")) return;
  if (![" ", "enter", "arrowleft", "arrowright", "arrowup", "arrowdown", "m", "f", "escape"].includes(key)) return;
  event.preventDefault();
  if (event.repeat) return;
  if (key === " " || key === "enter") void togglePlayback();
  else if (key === "arrowleft") seek(position.value - 5);
  else if (key === "arrowright") seek(position.value + 5);
  else if (key === "arrowup") setVolume(volume.value + .1);
  else if (key === "arrowdown") setVolume(volume.value - .1);
  else if (key === "m") toggleMute();
  else if (key === "f") void toggleFullscreen();
  else {
    speedOpen.value = false;
    if (fullscreen.value) void document.exitFullscreen().catch(() => undefined);
  }
}

watch(() => props.src, () => {
  videoRatio.value = null;
  ready.value = false;
  paused.value = true;
  buffering.value = false;
  position.value = 0;
  duration.value = 0;
  buffered.value = 0;
  speedOpen.value = false;
  controlError.value = null;
});
watch(() => props.poster, () => { posterRatio.value = null; });
onMounted(() => {
  resizeObserver = new ResizeObserver(([entry]) => { if (entry) containerHeight.value = entry.contentRect.height; });
  if (root.value) resizeObserver.observe(root.value);
  window.addEventListener("resize", resized);
  document.addEventListener("fullscreenchange", fullscreenChanged);
  document.addEventListener("pointerdown", outsideSpeed);
});
onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  window.removeEventListener("resize", resized);
  document.removeEventListener("fullscreenchange", fullscreenChanged);
  document.removeEventListener("pointerdown", outsideSpeed);
  if (media.value) { media.value.pause(); media.value.removeAttribute("src"); media.value.load(); }
  if (document.fullscreenElement === root.value) void document.exitFullscreen().catch(() => undefined);
});
</script>

<template>
  <div ref="root" class="video-player" :class="{ 'fit-container': fitContainer }" role="group" :aria-label="`${label}播放器`" @keydown="keydown">
    <div class="player-frame" :class="{ playing: !paused, 'speed-open': speedOpen, portrait: ratio < 1 }" :style="frameStyle" tabindex="0">
      <img v-if="poster" class="poster-probe" :src="poster" alt="" @load="posterLoaded" />
      <video v-if="src" ref="media" class="video" :src="src" :poster="poster ?? undefined" preload="metadata" playsinline
             :aria-label="label" @click="togglePlayback" @dblclick="toggleFullscreen" @loadedmetadata="metadata" @resize="readDimensions"
             @timeupdate="updateProgress" @progress="updateProgress" @durationchange="updateProgress"
             @play="paused = false" @pause="paused = true" @ended="paused = true"
             @waiting="buffering = true" @playing="buffering = false" @canplay="buffering = false"
             @volumechange="volumeChanged" @ratechange="rate = media?.playbackRate ?? 1" @error="emit('error')" />
      <img v-else-if="poster" class="poster" :src="poster" alt="" />

      <div v-if="!src" class="unavailable" role="status">
        <span v-if="loading" class="spinner" />
        <p>{{ loading ? "正在加载视频…" : error || "视频暂不可用，可重试加载" }}</p>
        <button v-if="!loading" type="button" class="retry" @click="emit('retry')"><VIcon name="refresh" :size="16" />重试加载</button>
      </div>
      <template v-else>
        <div v-if="buffering && !paused" class="buffering" role="status" aria-label="视频缓冲中"><span class="spinner" /></div>
        <button v-if="paused" type="button" class="center-play" :aria-label="position >= total && total ? '重新播放视频' : '播放视频'" @click="togglePlayback">
          <VIcon name="play-fill" :size="27" />
        </button>
        <div class="top-actions">
          <button v-if="downloadable" type="button" class="control download" :disabled="downloading" :aria-label="downloading ? '正在准备下载' : '下载视频'"
                  :title="downloading ? '正在准备下载…' : '下载视频'" @click="emit('download')">
            <span v-if="downloading" class="spinner small-spinner" /><VIcon v-else name="download" :size="17" />
          </button>
        </div>
        <div class="player-controls">
          <input class="seek" type="range" min="0" :max="total || 1" step="0.1" :value="position" :style="progressStyle" :disabled="!ready"
                 aria-label="播放进度" :aria-valuetext="`${time(position)}，共 ${time(total)}`" @input="seek(Number(($event.target as HTMLInputElement).value))" />
          <div class="control-row">
            <button type="button" class="control" :aria-label="paused ? '播放' : '暂停'" :title="paused ? '播放（空格）' : '暂停（空格）'" @click="togglePlayback">
              <VIcon :name="paused ? 'play-fill' : 'pause'" :size="18" />
            </button>
            <span class="time"><span>{{ time(position) }}</span><span class="time-sep">/</span><span class="total-time">{{ time(total) }}</span></span>
            <span class="control-spacer" />
            <div class="volume-control">
              <button type="button" class="control" :aria-label="silent ? '取消静音' : '静音'" :aria-pressed="silent" :title="silent ? '取消静音（M）' : '静音（M）'" @click="toggleMute">
                <VIcon :name="silent ? 'volume-off' : 'volume'" :size="18" />
              </button>
              <div class="volume-popover"><input class="volume-range" type="range" min="0" max="1" step="0.05" :value="silent ? 0 : volume"
                aria-label="音量" :aria-valuetext="`${Math.round((silent ? 0 : volume) * 100)}%`" @input="setVolume(Number(($event.target as HTMLInputElement).value))" /></div>
            </div>
            <div ref="speedControl" class="speed-control" @keydown.esc.stop="speedOpen = false">
              <button ref="speedTrigger" type="button" class="control speed-trigger" aria-label="播放倍速" :aria-expanded="speedOpen" :aria-controls="speedId"
                      :title="`播放倍速 ${rate}×`" @click="speedOpen = !speedOpen">{{ rate }}<span>×</span></button>
              <div v-if="speedOpen" :id="speedId" class="speed-popover" role="group" aria-label="播放速度">
                <span class="speed-label">播放速度</span>
                <div class="speed-options"><button v-for="value in rates" :key="value" type="button" :class="{ selected: rate === value }" :aria-pressed="rate === value" @click="chooseRate(value)">{{ value }}×</button></div>
              </div>
            </div>
            <button type="button" class="control" :aria-label="fullscreen ? '退出全屏' : '全屏'" :title="fullscreen ? '退出全屏（F）' : '全屏（F）'" @click="toggleFullscreen">
              <VIcon :name="fullscreen ? 'fullscreen-exit' : 'fullscreen'" :size="18" />
            </button>
          </div>
        </div>
        <p v-if="controlError" class="control-error" role="status">{{ controlError }}</p>
      </template>
    </div>
  </div>
</template>

<style scoped>
.video-player { width: 100%; display: flex; justify-content: center; align-items: center; }
.video-player.fit-container { height: 100%; min-height: 0; }
.player-frame { position: relative; width: 100%; overflow: hidden; isolation: isolate; container-type: inline-size; border-radius: 12px; background: #101612; color: #fff; }
.video, .poster { position: absolute; inset: 0; width: 100%; height: 100%; display: block; object-fit: contain; }
.video { cursor: pointer; }
.poster-probe { position: absolute; width: 1px; height: 1px; opacity: 0; pointer-events: none; }
.poster { opacity: .5; }
.unavailable, .buffering { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; flex-direction: column; gap: 12px; }
.unavailable { padding: 24px; background: #10161270; text-align: center; font-size: 14px; line-height: 1.6; }
.unavailable p { margin: 0; }
.retry { display: inline-flex; align-items: center; gap: 8px; padding: 9px 14px; border: 1px solid #ffffff50; border-radius: 8px; background: #ffffff18; color: #fff; }
.center-play { position: absolute; left: 50%; top: 50%; transform: translate(-50%, -50%); display: grid; place-items: center; width: 64px; height: 64px;
  padding: 0 0 0 3px; border: 1px solid #ffffff3d; border-radius: 50%; background: #10161266; color: #fff; backdrop-filter: blur(12px); transition: background .15s; }
.center-play:hover { background: #101612a6; }
.top-actions { position: absolute; top: 10px; right: 10px; }
.control { display: inline-flex; flex: none; align-items: center; justify-content: center; width: 30px; height: 30px; padding: 0; border: 0;
  border-radius: 7px; background: transparent; color: #fff; line-height: 1; transition: background .15s; }
.control:hover, .control[aria-expanded="true"] { background: #ffffff26; }
.control:focus-visible, .seek:focus-visible, .volume-range:focus-visible { outline: 2px solid #82d4a5; outline-offset: 2px; }
.control:disabled { opacity: .6; cursor: wait; }
.download { background: #10161266; backdrop-filter: blur(8px); }
.player-controls { position: absolute; bottom: 0; left: 0; right: 0; padding: 24px 10px 8px; background: linear-gradient(transparent, #07110cca 60%); }
.control-row { display: flex; align-items: center; gap: 4px; margin-top: 4px; }
.control-spacer { flex: 1; min-width: 0; }
.time { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; font-size: 11px; line-height: 30px; font-variant-numeric: tabular-nums; }
.time-sep, .total-time { color: #ffffffa6; }
.seek, .volume-range { display: block; appearance: none; -webkit-appearance: none; width: 100%; height: 4px; margin: 0; padding: 0; border: 0; border-radius: 4px; cursor: pointer; }
.seek { background: linear-gradient(to right, #82d4a5 0 var(--played), #ffffff70 var(--played) var(--buffered), #ffffff38 var(--buffered) 100%); }
.seek::-webkit-slider-thumb, .volume-range::-webkit-slider-thumb { appearance: none; -webkit-appearance: none; width: 9px; height: 9px; border-radius: 50%; background: #fff; box-shadow: 0 1px 4px #0004; }
.seek:disabled { cursor: default; opacity: .5; }
.volume-control, .speed-control { position: relative; flex: none; }
.volume-popover { position: absolute; left: 50%; bottom: 36px; width: 108px; padding: 18px 14px; border: 1px solid #ffffff20; border-radius: 10px;
  background: #17231df2; transform: translateX(-50%); opacity: 0; visibility: hidden; transition: opacity .15s, visibility .15s; }
.volume-control:hover .volume-popover, .volume-control:focus-within .volume-popover { opacity: 1; visibility: visible; }
.volume-range { height: 3px; background: #ffffff70; accent-color: #82d4a5; }
.speed-trigger { width: 36px; font-size: 12px; font-weight: 600; gap: 1px; }
.speed-trigger span { opacity: .75; }
.speed-popover { position: absolute; bottom: 38px; right: -30px; width: 190px; padding: 12px; border: 1px solid #ffffff24; border-radius: 12px;
  background: #17231df5; box-shadow: 0 8px 24px #0003; backdrop-filter: blur(16px); }
.speed-label { display: block; margin-bottom: 10px; color: #ffffff9c; font-size: 12px; }
.speed-options { display: grid; grid-template-columns: repeat(3, 1fr); gap: 5px; }
.speed-options button { height: 30px; border: 0; border-radius: 6px; background: #ffffff0f; color: #fff; font-size: 12px; font-variant-numeric: tabular-nums; }
.speed-options button:hover { background: #ffffff26; }
.speed-options button.selected { background: #d8f2e3; color: #16442a; font-weight: 700; }
.player-controls, .top-actions { transition: opacity .18s ease; }
.playing:not(:hover):not(:focus-within):not(.speed-open) .player-controls, .playing:not(:hover):not(:focus-within) .top-actions { opacity: 0; pointer-events: none; }
.control-error { position: absolute; top: 12px; left: 12px; right: 50px; margin: 0; padding: 8px 10px; border-radius: 8px; background: #17231de6; color: #fff; font-size: 12px; }
.spinner { width: 24px; height: 24px; border: 2px solid #ffffff40; border-top-color: #d8f2e3; border-radius: 50%; animation: video-spin .8s linear infinite; }
.small-spinner { width: 15px; height: 15px; }
.video-player:fullscreen { width: 100%; height: 100%; padding: 16px; background: #070c09; }
.video-player:fullscreen .player-frame { border-radius: 8px; }
@container (max-width: 250px) {
  .control { width: 26px; height: 28px; }
  .control-row { gap: 2px; }
  .time { gap: 3px; font-size: 10px; }
  .speed-trigger { width: 30px; }
  .player-controls { padding: 22px 8px 6px; }
  .speed-popover { width: 164px; right: -26px; padding: 10px; }
}
@container (max-width: 196px) { .volume-control { display: none; } }
@container (max-width: 180px) {
  .control-row > .control:first-child { display: none; }
  .player-controls { padding-inline: 6px; }
  .time { gap: 2px; }
  .speed-popover { width: 132px; right: -24px; padding: 8px; }
  .speed-options { grid-template-columns: repeat(2, 1fr); }
  .center-play { width: 48px; height: 48px; }
}
@keyframes video-spin { to { transform: rotate(360deg); } }
@media (prefers-reduced-motion: reduce) { .player-controls, .top-actions, .volume-popover { transition: none; } }
</style>
