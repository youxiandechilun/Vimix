<script setup lang="ts">
import { computed, ref } from "vue";
import { useTranscriptionPrice } from "@/composables/useTranscriptionPrice";
import VIcon from "@/components/common/VIcon.vue";
import ContextRing from "./ContextRing.vue";
import ModelControl from "./ModelControl.vue";
import type { ModelOption } from "@/types/api";
import type { Asset, ContextEstimate } from "@/types/content";
import { points } from "@/utils/format";

/** 底部常驻输入：左下紧凑“+”添加素材，已选素材为可移除标签；Enter 发送、Shift+Enter 换行。 */
const props = defineProps<{ modelValue: string; placeholder: string; sending: boolean; assets: Asset[];
  models: ModelOption[]; modelId: number | null; effort: string | null; estimate: ContextEstimate | null;
  maxTextPoints: number }>();
const emit = defineEmits<{ "update:modelValue": [value: string]; send: []; removeAsset: [asset: Asset]; pickAssets: [];
  upload: [file: File]; modelChange: [modelId: number | null, effort: string | null] }>();
const menu = ref(false);
const fileInput = ref<HTMLInputElement | null>(null);
const hasAudioSource = computed(() => props.assets.some(asset => asset.assetType === "AUDIO"));
const { notice: transcriptionPrice, unitPriceMicro } = useTranscriptionPrice(hasAudioSource);
const selectedModel = computed(() => props.models.find(model => model.id === props.modelId));
const canSend = computed(() => !props.sending && Boolean(props.modelValue.trim()) && Boolean(selectedModel.value?.priceReady)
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

function kindLabel(a: Asset): string {
  return a.assetType === "IMAGE" ? "图片素材" : a.assetType === "VIDEO" ? "视频素材" : a.assetType === "AUDIO" ? "音频素材" : "文本素材";
}
</script>

<template>
  <div class="composer card">
    <div v-if="assets.length" class="chips">
      <div v-for="a in assets" :key="a.id" class="asset-chip">
        <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" />
        <span v-else class="thumb"><VIcon :name="a.assetType === 'VIDEO' ? 'video' : a.assetType === 'AUDIO' ? 'audio' : 'text'" /></span>
        <span class="pill">{{ kindLabel(a) }} · {{ a.name }}
          <button type="button" :aria-label="`移除 ${a.name}`" @click="emit('removeAsset', a)"><VIcon name="close" :size="14" /></button>
        </span>
      </div>
    </div>
    <div class="line">
      <div class="plus-wrap">
        <button type="button" class="plus" aria-label="添加素材" :aria-expanded="menu" @click="menu = !menu"><VIcon name="plus" :size="22" /></button>
        <div v-if="menu" class="plus-menu">
          <button type="button" @click="menu = false; emit('pickAssets')"><VIcon name="folder" />从素材库选择</button>
          <button type="button" @click="fileInput?.click()"><VIcon name="upload" />上传新素材</button>
        </div>
        <input ref="fileInput" type="file" class="sr-only" accept="image/jpeg,image/png,image/webp,video/mp4,video/quicktime,audio/mpeg,audio/wav,audio/mp4" @change="onFile" />
      </div>
      <textarea class="text" rows="1" :value="modelValue" :placeholder="placeholder" aria-label="对话输入"
                @input="emit('update:modelValue', ($event.target as HTMLTextAreaElement).value)" @keydown="onKey" />
      <ContextRing :estimate="estimate" />
      <ModelControl :options="models" :model-id="modelId" :effort="effort" :disabled="sending"
                    @change="(m, e) => emit('modelChange', m, e)" />
      <button type="button" class="send" :disabled="!canSend" aria-label="发送" @click="emit('send')">
        <VIcon v-if="!sending" name="send" :size="22" :stroke="2.2" />
        <span v-else class="spinner" />
      </button>
    </div>
    <p class="billing-note">文字模型每轮授权上限 {{ maxTextPoints }} 积分，按实际用量结算。<template v-if="hasAudioSource">{{ transcriptionPrice }}<template v-if="totalBudget !== null">本轮文字与所选音频合计最多 {{ totalBudget }} 积分。</template></template></p>
  </div>
</template>

<style scoped>
.composer { padding: 12px 14px; border-radius: 16px; }
.billing-note { margin: 8px 0 0; color: var(--muted); font-size: 12px; line-height: 1.6; }
.chips { display: flex; gap: 10px; flex-wrap: wrap; margin-bottom: 10px; }
.asset-chip { display: flex; align-items: center; gap: 6px; }
.asset-chip img, .thumb { width: 66px; height: 44px; border-radius: 8px; object-fit: cover; display: grid; place-items: center; background: var(--bg-mint); }
.pill { display: inline-flex; align-items: center; gap: 8px; height: 36px; padding: 0 12px; border-radius: 8px; background: var(--surface-soft); border: 1px solid var(--border); font-size: 14px; }
.pill button { border: 0; background: none; color: var(--muted); display: grid; place-items: center; }
.line { display: flex; align-items: center; gap: 12px; }
.plus-wrap { position: relative; }
.plus { width: 48px; height: 48px; border-radius: 10px; border: 1px solid var(--border); background: var(--surface); display: grid; place-items: center; color: var(--text-2); }
.plus:hover { border-color: var(--accent); }
.plus-menu { position: absolute; bottom: 56px; left: 0; background: var(--surface); border: 1px solid var(--border); border-radius: 12px; box-shadow: var(--shadow-lg); padding: 6px; z-index: 30; width: 170px; }
.plus-menu button { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px; border: 0; background: none; border-radius: 8px; font-size: 14px; }
.plus-menu button:hover { background: var(--bg-mint); }
.text { flex: 1; min-width: 0; border: 0; outline: none; resize: none; font-size: 16px; line-height: 24px; max-height: 120px; padding: 10px 4px; background: transparent; }
.text::placeholder { color: var(--faint); }
.send { width: 52px; height: 52px; border-radius: 50%; border: 0; background: var(--primary); color: var(--on-primary, #fff); display: grid; place-items: center; flex: none; }
.send:disabled { background: var(--primary-disabled); cursor: not-allowed; }
.spinner { width: 20px; height: 20px; border: 2.5px solid rgba(255, 255, 255, .5); border-top-color: var(--on-primary, #fff); border-radius: 50%; animation: spin 1s linear infinite; }
</style>
