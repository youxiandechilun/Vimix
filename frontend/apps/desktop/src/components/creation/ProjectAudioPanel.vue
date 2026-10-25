<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { assetApi } from "@/api/modules";
import { projectAudioApi } from "@/api/project-audio";
import { errorMessage, getToken, newKey } from "@/api/http";
import AudioTrackEditor from "./AudioTrackEditor.vue";
import SpeechDialog from "./SpeechDialog.vue";
import type { Asset, CandidateView } from "@/types/content";
import type { AudioSuggestion, AudioTrackInput, AudioTrackKind } from "@/types/project-audio";

const props = withDefaults(defineProps<{ projectId: number; candidates?: CandidateView[]; initialCandidate?: CandidateView | null; initialText?: string }>(), { candidates: () => [], initialCandidate: null, initialText: "" });
const emit = defineEmits<{ submitted: []; saved: []; dirty: [value: boolean] }>();
const tracks = ref<AudioTrackInput[]>([]); const originalVolume = ref(1); const revision = ref(0);
const assets = ref<Asset[]>([]); const loading = ref(true); const busy = ref(false); const error = ref(""); const dirty = ref(false);
const loaded = ref(false); const reload = ref(0);
const selected = ref(""); const kind = ref<AudioTrackKind>("MUSIC"); const suggestion = ref<AudioSuggestion | null>(null); const speechOpen = ref(false);
const savedMessage = ref(""); let version = 0;
let loadedToken: string | null = null;
const measuredDuration = ref<number | null>(null);
const unavailableIds = ref<string[]>([]);
const sources = computed(() => [...assets.value.map(asset => ({ key: `asset:${asset.id}`, label: asset.name, assetId: asset.id, candidateId: null, durationMs: asset.durationMs, url: asset.url })),
  ...props.candidates.filter(candidate => candidate.kind === "AUDIO" && candidate.url && ["AVAILABLE", "SAVED"].includes(candidate.status)).map(candidate => ({ key: `candidate:${candidate.id}`, label: candidate.title, assetId: null, candidateId: candidate.id, durationMs: null, url: candidate.url }))]);
const source = computed(() => sources.value.find(item => item.key === selected.value));
const sourceDuration = computed(() => source.value?.durationMs ?? measuredDuration.value);
const duration = computed(() => Math.max(1000, ...tracks.value.map(track => track.projectEndMs)));
watch(dirty, value => emit("dirty", value));
watch(() => props.initialCandidate, candidate => { if (candidate?.kind === "AUDIO") { selected.value = `candidate:${candidate.id}`; kind.value = "VOICE"; } }, { immediate: true });
watch([() => props.projectId, reload], async () => {
  const expected = ++version; loading.value = true; loaded.value = false; error.value = ""; dirty.value = false; suggestion.value = null;
  const token = getToken(); loadedToken = token;
  try { const [audio, library] = await Promise.all([projectAudioApi.get(props.projectId), assetApi.list("AUDIO", "", 1, 100)]); if (expected !== version || token !== getToken()) return; revision.value = audio.revision; originalVolume.value = audio.originalVolume; tracks.value = audio.tracks.map(track => ({ ...track })); unavailableIds.value = audio.tracks.filter(track => track.unavailable).map(track => track.id); assets.value = library.list; loaded.value = true; }
  catch (cause) { if (expected === version && token === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === version) loading.value = false; }
}, { immediate: true });
onBeforeUnmount(() => { version++; });
watch([selected, kind], () => { suggestion.value = null; });
watch(selected, () => { measuredDuration.value = null; });
function sourceMetadata(event: Event): void { const audio = event.target as HTMLAudioElement; if (Number.isFinite(audio.duration) && audio.duration > 0) measuredDuration.value = Math.round(audio.duration * 1000); }
function canWrite(): boolean { if (loadedToken !== getToken()) { error.value = "登录身份已变化，请重新打开声音编排"; return false; } return loaded.value && !busy.value; }
function update(index: number, track: AudioTrackInput): void { if (!canWrite()) return; tracks.value[index] = track; dirty.value = true; savedMessage.value = ""; }
function remove(index: number): void { if (!canWrite()) return; tracks.value.splice(index, 1); dirty.value = true; }
function add(track?: AudioTrackInput): void {
  const item = source.value; if (!canWrite() || !item || (!track && !sourceDuration.value)) return;
  const fade = kind.value === "MUSIC" ? Math.min(500, Math.floor((sourceDuration.value ?? 0) / 3)) : 0;
  tracks.value.push(track ? { ...track, id: newKey() } : { id: newKey(), kind: kind.value, assetId: item.assetId, candidateId: item.candidateId, label: item.label,
    sourceStartMs: 0, sourceEndMs: sourceDuration.value ?? 0, projectStartMs: 0, projectEndMs: sourceDuration.value ?? 0, volume: kind.value === "MUSIC" ? .2 : 1,
    loop: false, fadeInMs: fade, fadeOutMs: fade, muted: false, subtitles: kind.value === "VOICE" });
  dirty.value = true; suggestion.value = null; savedMessage.value = "";
}
async function analyze(): Promise<void> {
  const item = source.value; if (!item || !canWrite()) return;
  const expected = version; const key = selected.value; const requestedKind = kind.value; busy.value = true; error.value = "";
  try { const result = await projectAudioApi.analyze(props.projectId, { ...(item.assetId ? { assetId: item.assetId } : { candidateId: item.candidateId ?? undefined }), kind: requestedKind }); if (expected === version && loadedToken === getToken() && key === selected.value && kind.value === requestedKind) suggestion.value = result; }
  catch (cause) { if (expected === version && loadedToken === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === version) busy.value = false; }
}
async function save(): Promise<void> {
  if (!dirty.value || !canWrite()) return; const expected = version; busy.value = true; error.value = "";
  try { const audio = await projectAudioApi.save(props.projectId, { revision: revision.value, originalVolume: originalVolume.value, tracks: tracks.value }); if (expected !== version || loadedToken !== getToken()) return; revision.value = audio.revision; tracks.value = audio.tracks; dirty.value = false; savedMessage.value = "声音编排已保存，下一次合成使用这些音轨。"; emit("saved"); }
  catch (cause) { if (expected === version && loadedToken === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === version) busy.value = false; }
}
</script>

<template>
  <div class="audio-panel">
    <p v-if="loading" role="status">正在读取声音编排…</p>
    <div v-else-if="!loaded" class="error" role="alert">{{ error }}<button type="button" class="btn ghost sm" @click="reload++">重新加载声音</button></div>
    <template v-else>
      <div class="heading"><strong>声音编排</strong><button type="button" class="btn soft sm" @click="speechOpen = true">生成口播配音</button></div>
      <div class="timeline" aria-label="成片音轨时间示意"><div v-for="track in tracks" :key="track.id" class="track-line"><span>{{ track.kind === 'VOICE' ? '口播' : track.kind === 'MUSIC' ? '音乐' : '音效' }}</span><div class="track-range"><span :class="{ muted: track.muted }" :style="{ marginLeft: `${track.projectStartMs / duration * 100}%`, width: `${Math.max(1, (track.projectEndMs - track.projectStartMs) / duration * 100)}%` }" :title="track.label">{{ track.label }}</span></div></div><p v-if="!tracks.length" class="muted">添加音乐、口播或音效，安排它们在成片中的位置。</p></div>
      <label class="original">原视频音量<input v-model.number="originalVolume" type="number" min="0" max="2" step="0.05" :disabled="busy" @input="dirty = true" /></label>
      <div class="source-fields"><label>声音素材<select v-model="selected" :disabled="busy"><option value="">选择音频素材或生成的配音</option><option v-for="item in sources" :key="item.key" :value="item.key">{{ item.label }}</option></select></label><label>用途<select v-model="kind" :disabled="busy"><option value="VOICE">口播</option><option value="MUSIC">背景音乐</option><option value="SFX">音效</option></select></label></div>
      <audio v-if="source?.url" :key="selected" :src="source.url" controls preload="metadata" @loadedmetadata="sourceMetadata" />
      <div class="source-actions"><button type="button" class="btn sm" :disabled="!source || !sourceDuration || busy" @click="add()">添加音轨</button><button type="button" class="btn ghost sm" :disabled="!source || busy" @click="analyze">{{ busy ? '处理中…' : '分析并建议位置' }}</button></div>
      <div v-if="suggestion" class="suggestion"><p>{{ suggestion.note }}</p><p v-if="suggestion.bpm" class="muted">估计节拍 {{ suggestion.bpm }} BPM</p><button type="button" class="btn soft sm" :disabled="busy" @click="add(suggestion.suggestedTrack)">应用建议为新音轨</button></div>
      <AudioTrackEditor v-for="(track, index) in tracks" :key="track.id" :track="track" :disabled="busy" @update="update(index, $event)" @remove="remove(index)" />
      <p v-if="tracks.some(track => unavailableIds.includes(track.id))" class="error" role="alert">部分音轨的来源已过期或不可用，请移除后选择可用素材。未保存配音仍遵循临时候选的保留时间。</p>
      <p v-if="savedMessage" role="status">{{ savedMessage }}</p><p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="save"><span v-if="dirty" class="muted">有未保存的声音调整</span><button type="button" class="btn primary" :disabled="!dirty || busy" @click="save">{{ busy ? '保存中…' : '保存声音编排' }}</button></div>
    </template>
    <SpeechDialog :open="speechOpen" :project-id="projectId" :initial-text="initialText" @close="speechOpen = false" @submitted="emit('submitted')" />
  </div>
</template>

<style scoped>
.audio-panel { display: flex; flex-direction: column; gap: 14px; min-width: 0; }.heading, .source-actions, .save { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }.timeline { padding: 14px; background: var(--surface-soft); border: 1px solid var(--border); border-radius: 10px; }.track-line { display: flex; align-items: center; gap: 10px; font-size: 12px; margin-block: 6px; }.track-line > span { flex: 0 0 30px; color: var(--muted); }.track-range { flex: 1; min-width: 0; height: 28px; overflow: hidden; background: var(--surface); }.track-range span { display: block; min-width: 1px; height: 28px; padding: 5px; background: var(--primary); color: var(--on-primary); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; border-radius: 4px; }.track-range .muted { opacity: .35; }.source-fields { display: grid; grid-template-columns: minmax(0, 1fr) 120px; gap: 10px; }label { display: flex; flex-direction: column; gap: 6px; font-size: 13px; min-width: 0; }select, input { width: 100%; padding: 8px; border: 1px solid var(--border); border-radius: 7px; background: var(--surface); color: var(--text); }.original { flex-direction: row; align-items: center; justify-content: space-between; }.original input { width: 100px; }audio { max-width: 100%; width: 100%; height: 36px; }.suggestion { padding: 12px; border: 1px solid var(--border); border-radius: 10px; font-size: 13px; line-height: 1.6; }.suggestion p { margin: 0 0 8px; }.save { justify-content: flex-end; padding-top: 12px; border-top: 1px solid var(--border); }.error { color: var(--danger); overflow-wrap: anywhere; }
</style>
