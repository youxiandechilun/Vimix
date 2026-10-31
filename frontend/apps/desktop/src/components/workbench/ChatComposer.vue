<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useTranscriptionPrice } from "@/composables/useTranscriptionPrice";
import VIcon from "@/components/common/VIcon.vue";
import ContextRing from "./ContextRing.vue";
import ModelControl from "./ModelControl.vue";
import SelectedSourceChips from "./SelectedSourceChips.vue";
import type { ContextSource } from "@/composables/use-workbench-context";
import type { ModelOption } from "@/types/api";
import type { Asset, ContextEstimate } from "@/types/content";
import type { ComposerReference } from "@/types/creative";
import { DRAG_MIME, parseDragSource, type DragSource } from "@/components/canvas/elementTypes";
import { points } from "@/utils/format";

/** 底部常驻输入：左下紧凑“+”添加素材，已选素材为可移除标签；Enter 发送、Shift+Enter 换行。 */
const props = withDefaults(defineProps<{ modelValue: string; placeholder: string; sending: boolean; assets: Asset[];
  models: ModelOption[]; modelId: number | null; effort: string | null; estimate: ContextEstimate | null;
  maxTextPoints: number; sources?: ContextSource[]; selectionBusy?: boolean; references?: ComposerReference[]; audioIntent?: "ARRANGE" | "TRANSCRIBE" }>(), { sources: () => [], selectionBusy: false, references: () => [], audioIntent: "ARRANGE" });
const emit = defineEmits<{ "update:modelValue": [value: string]; send: []; removeAsset: [asset: Asset]; pickAssets: [];
  upload: [file: File]; modelChange: [modelId: number | null, effort: string | null]; removeSource: [source: ContextSource]; contextHeight: [height: number]; removeReference: [index: number]; referenceAsset: [asset: Asset]; imageDesign: []; audioIntentChange: [intent: "ARRANGE" | "TRANSCRIBE"]; dropSource: [source: DragSource] }>();
const menu = ref(false);
const dropOver = ref(false);
function dragOver(event: DragEvent): void {
  if (props.sending || props.selectionBusy || !event.dataTransfer?.types.includes(DRAG_MIME)) return;
  event.preventDefault();
  event.dataTransfer.dropEffect = "copy";
  dropOver.value = true;
}
function dragLeave(event: DragEvent): void {
  if (!(event.relatedTarget instanceof Node) || !(event.currentTarget as HTMLElement).contains(event.relatedTarget)) dropOver.value = false;
}
function drop(event: DragEvent): void {
  dropOver.value = false;
  if (!event.dataTransfer?.types.includes(DRAG_MIME)) return;
  event.preventDefault();
  if (props.sending || props.selectionBusy) return;
  const source = parseDragSource(event.dataTransfer.getData(DRAG_MIME));
  if (source) emit("dropSource", source);
}
watch(() => props.sending || props.selectionBusy, busy => { if (busy) dropOver.value = false; });
const fileInput = ref<HTMLInputElement | null>(null);
const hasContext = computed(() => props.sources.length > 0 || props.assets.length > 0 || props.references.length > 0);
const contextTray = ref<HTMLElement | null>(null);
watch(contextTray, (element, _previous, onCleanup) => {
  emit("contextHeight", element?.offsetHeight ?? 0);
  if (!element) return;
  let active = true;
  const observer = new ResizeObserver(() => { if (active) emit("contextHeight", element.offsetHeight); });
  observer.observe(element);
  onCleanup(() => { active = false; observer.disconnect(); });
}, { flush: "post" });
const hasAudioAttachments = computed(() => props.assets.some(asset => asset.assetType === "AUDIO"));
const hasAudioSource = computed(() => hasAudioAttachments.value && props.audioIntent === "TRANSCRIBE");
const { notice: transcriptionPrice, unitPriceMicro } = useTranscriptionPrice(hasAudioSource);
const selectedModel = computed(() => props.models.find(model => model.id === props.modelId));
const canSend = computed(() => !props.sending && !props.selectionBusy && (Boolean(props.modelValue.trim()) || props.assets.length > 0) && Boolean(selectedModel.value?.priceReady)
  && (!hasAudioSource.value || unitPriceMicro.value !== null));
const totalBudget = computed(() => unitPriceMicro.value === null ? null : points(
  (BigInt(props.maxTextPoints) * 1_000_000n
    + unitPriceMicro.value * BigInt(props.assets.filter(asset => asset.assetType === "AUDIO").length)).toString(), 6));

function onKey(event: KeyboardEvent): void {
  if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
    event.preventDefault();
    if (canSend.value) emit("send");
  }
}

function onFile(event: Event): void {
  const file = (event.target as HTMLInputElement).files?.[0];
  if (file) emit("upload", file);
  (event.target as HTMLInputElement).value = "";
  menu.value = false;
}

function paste(event: ClipboardEvent): void {
  if (props.sending || props.selectionBusy) return;
  const file = event.clipboardData?.files?.[0];
  if (!file) return;
  event.preventDefault(); emit("upload", file);
}

function kindLabel(a: Asset): string {
  return a.assetType === "IMAGE" ? "图片素材" : a.assetType === "VIDEO" ? "视频素材" : a.assetType === "AUDIO" ? "音频素材" : "文本素材";
}
</script>

<template>
  <div class="composer card" :class="{ 'has-context': hasContext, 'drop-over': dropOver }" @dragover="dragOver" @dragleave="dragLeave" @drop="drop">
    <span v-if="dropOver" class="drop-hint">松开以加入本轮对话</span>
    <div v-if="hasContext" ref="contextTray" class="context-tray" role="region" aria-label="已选文件与创作资料" tabindex="0">
      <SelectedSourceChips :sources="sources" :busy="sending || selectionBusy" @remove="emit('removeSource', $event)" />
      <div v-if="references.length" class="references" aria-label="本轮明确引用"><span v-for="(reference, index) in references" :key="`${reference.type}:${reference.id}`" class="reference"><img v-if="reference.previewUrl && reference.type !== 'SHOT'" :src="reference.previewUrl" alt="" /><VIcon v-else name="message" :size="14" />{{ reference.label }}<button type="button" :disabled="sending || selectionBusy" :aria-label="`取消引用 ${reference.label}`" @click="emit('removeReference', index)"><VIcon name="close" :size="13" /></button></span></div>
      <div v-if="assets.length" class="chips">
        <div v-for="a in assets" :key="a.id" class="asset-chip">
          <button v-if="a.assetType === 'IMAGE' && a.url" type="button" class="reference-asset" :disabled="sending || selectionBusy" :aria-label="`引用图片 ${a.name}`" title="引用这张图片后输入修改要求" @click="emit('referenceAsset', a)"><img :src="a.url" alt="" /></button>
          <span v-else class="thumb"><VIcon :name="a.assetType === 'VIDEO' ? 'video' : a.assetType === 'AUDIO' ? 'audio' : 'text'" /></span>
          <span class="pill"><span class="asset-name" :title="a.name">{{ kindLabel(a) }} · {{ a.name }}</span>
            <button type="button" :disabled="sending || selectionBusy" :aria-label="`移除 ${a.name}`" @click="emit('removeAsset', a)"><VIcon name="close" :size="14" /></button>
          </span>
        </div>
      </div>
      <div v-if="hasAudioAttachments" class="audio-use" aria-label="音频用途"><button type="button" :aria-pressed="audioIntent === 'ARRANGE'" :disabled="sending || selectionBusy" @click="emit('audioIntentChange', 'ARRANGE')">用于配乐／音轨</button><button type="button" :aria-pressed="audioIntent === 'TRANSCRIBE'" :disabled="sending || selectionBusy" @click="emit('audioIntentChange', 'TRANSCRIBE')">转写人声</button></div>
      <p v-if="hasAudioSource" class="audio-note">{{ transcriptionPrice }}<template v-if="totalBudget !== null">本轮文字与所选音频合计最多 {{ totalBudget }} 积分。</template></p>
    </div>
    <textarea class="text" rows="2" :value="modelValue" :placeholder="placeholder" aria-label="对话输入"
              @input="emit('update:modelValue', ($event.target as HTMLTextAreaElement).value)" @keydown="onKey" @paste="paste" />
    <div class="toolbar">
      <div class="plus-wrap">
        <button type="button" class="plus" :disabled="sending || selectionBusy" aria-label="添加素材" :aria-expanded="menu" @click="menu = !menu"><VIcon name="plus" :size="22" /></button>
        <div v-if="menu" class="plus-menu">
          <button type="button" @click="menu = false; emit('pickAssets')"><VIcon name="folder" />从素材库选择</button>
          <button type="button" @click="fileInput?.click()"><VIcon name="upload" />上传新素材</button>
          <button type="button" @click="menu = false; emit('imageDesign')"><VIcon name="image" />设计海报／宣传图</button>
        </div>
        <input ref="fileInput" type="file" class="sr-only" tabindex="-1" accept="image/jpeg,image/png,image/webp,video/mp4,video/quicktime,audio/mpeg,audio/wav,audio/mp4,text/plain,text/markdown,text/csv,application/json,.txt,.md,.markdown,.json,.csv,.srt,.vtt" @change="onFile" />
      </div>
      <div class="toolbar-actions">
        <ContextRing :estimate="estimate" />
        <ModelControl :options="models" :model-id="modelId" :effort="effort" :disabled="sending"
                      @change="(m, e) => emit('modelChange', m, e)" />
        <button type="button" class="send" :disabled="!canSend" aria-label="发送" @click="emit('send')">
          <VIcon v-if="!sending" name="send" :size="18" :stroke="2.2" />
          <span v-else class="spinner" />
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.composer { position: relative; z-index: 2; padding: 14px 14px 12px; border-radius: 24px; box-shadow: var(--shadow-composer); }
.composer.drop-over { outline: 2px solid var(--primary); outline-offset: 2px; }
.drop-hint { position: absolute; z-index: 3; inset: 0; display: grid; place-items: center; border-radius: inherit; background: var(--surface); color: var(--text); font-size: 14px; pointer-events: none; }
/* 资料向输入框上方展开，不参与底部占位，避免重新挤压对话区。 */
.composer.has-context { border-top-color: transparent; border-start-start-radius: 0; border-start-end-radius: 0; }
.context-tray { position: absolute; inset-inline: -1px; bottom: calc(100% - 1px); max-height: min(30dvh, 240px); overflow: auto; overscroll-behavior: contain; padding: 14px 14px 0; background: var(--surface); border: 1px solid var(--border); border-bottom: 0; border-radius: 24px 24px 0 0; }
.context-tray :deep(.source-chips) { max-height: none; overflow: visible; }
.audio-note { margin: 0 0 8px; color: var(--muted); font-size: 12px; line-height: 1.6; }
.audio-use { display: flex; align-items: center; gap: 6px; margin-bottom: 8px; }.audio-use button { border: 1px solid var(--border); border-radius: 7px; background: var(--surface); color: var(--text-2); padding: 5px 8px; font-size: 12px; }.audio-use button[aria-pressed=true] { color: var(--text); border-color: var(--primary); background: var(--primary-soft); }
.chips { display: flex; gap: 10px; flex-wrap: wrap; margin-bottom: 10px; }
.asset-chip { display: flex; align-items: center; gap: 6px; min-width: 0; max-width: 100%; }
.asset-chip img, .thumb { width: 66px; height: 44px; border-radius: 8px; object-fit: cover; display: grid; place-items: center; background: var(--bg-mint); }
.pill { display: inline-flex; align-items: center; gap: 8px; min-width: 0; height: 36px; padding: 0 12px; border-radius: 8px; background: var(--surface-soft); border: 1px solid var(--border); font-size: 14px; }
.asset-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pill button { flex: none; border: 0; background: none; color: var(--muted); display: grid; place-items: center; }
.reference-asset { padding: 0; border: 0; background: transparent; border-radius: 8px; flex: none; }.references { display: flex; gap: 6px; flex-wrap: wrap; margin-bottom: 10px; }.reference { display: inline-flex; align-items: center; gap: 6px; max-width: 100%; border: 1px solid var(--border-strong); border-radius: 8px; padding: 5px 8px; font-size: 12px; color: var(--text); }.reference img { width: 24px; height: 24px; object-fit: cover; border-radius: 4px; }.reference button { display: grid; place-items: center; border: 0; background: none; color: var(--muted); }
.toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; min-width: 0; }
.toolbar-actions { --model-menu-offset: 44px; position: relative; display: flex; align-items: center; gap: 8px; min-width: 0; }
.plus-wrap { position: relative; flex: none; }
.plus { width: 36px; height: 36px; border-radius: 8px; border: 0; background: transparent; display: grid; place-items: center; color: var(--text-2); }
.plus:hover { background: var(--surface-soft); }
.plus-menu { position: absolute; bottom: calc(100% + 8px); left: 0; background: var(--surface); border: 1px solid var(--border); border-radius: 12px; box-shadow: var(--shadow-lg); padding: 6px; z-index: 30; width: 170px; }
.plus-menu button { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px; border: 0; background: none; border-radius: 8px; font-size: 14px; }
.plus-menu button:hover { background: var(--bg-mint); }
.text { display: block; width: 100%; min-width: 0; min-height: 72px; max-height: 144px; field-sizing: content; border: 0; outline: none; resize: none; font-size: 16px; line-height: 24px; padding: 4px 6px; background: transparent; }
.text::placeholder { color: var(--faint); }
.send { width: 36px; height: 36px; border-radius: 50%; border: 0; background: var(--primary); color: var(--on-primary); display: grid; place-items: center; flex: none; }
.send:disabled { background: var(--primary-disabled); color: var(--on-primary-disabled); box-shadow: inset 0 0 0 1px var(--border); cursor: not-allowed; }
.spinner { width: 16px; height: 16px; border: 2px solid currentColor; border-top-color: transparent; border-radius: 50%; animation: spin 1s linear infinite; }
@container conversation (max-width: 640px) {
  .composer { padding: 12px; border-radius: 20px; }
  .composer.has-context { border-start-start-radius: 0; border-start-end-radius: 0; }
  .context-tray { padding-inline: 12px; border-radius: 20px 20px 0 0; }
  .toolbar { gap: 8px; }
  .toolbar-actions { --model-menu-offset: 40px; gap: 4px; }
  .text { padding-inline: 4px; }
  .asset-chip img, .thumb { width: 48px; height: 36px; flex: none; }
  .pill { padding-inline: 8px; }
}
</style>
