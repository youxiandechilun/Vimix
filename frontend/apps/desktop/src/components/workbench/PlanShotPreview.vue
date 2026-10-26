<script setup lang="ts">
import { ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import type { PlanShotMedia } from "@/composables/use-plan-editor-media";
const props = withDefaults(defineProps<{ media: PlanShotMedia; compact?: boolean }>(), { compact: false });
const broken = ref(false);
watch(() => props.media.url, () => { broken.value = false; });
</script>

<template>
  <figure class="shot-preview" :class="{ compact, reference: media.origin === 'REFERENCE' }">
    <div class="preview-surface">
      <img v-if="media.kind === 'IMAGE' && media.url && !broken" :src="media.url" :alt="media.origin === 'REFERENCE' ? `参考素材：${media.name}` : media.label" loading="lazy" @error="broken = true" />
      <video v-else-if="media.kind === 'VIDEO' && media.url && !broken" :src="media.url" :controls="!compact" :muted="compact" preload="metadata" playsinline :aria-label="media.label" @error="broken = true" />
      <div v-else class="preview-placeholder"><VIcon :name="media.kind === 'VIDEO' ? 'film' : 'image'" :size="compact ? 20 : 28" /><span v-if="!compact">{{ broken ? '预览暂不可用' : media.label }}</span></div>
    </div>
    <figcaption v-if="!compact"><span>{{ media.label }}</span><span class="preview-note">{{ media.origin === 'REFERENCE' ? '仅用于人物、商品或风格参考，不是本镜生成结果' : media.origin === 'NONE' ? '确认模型与费用后生成；浏览和编辑不会开始生成' : media.name }}</span></figcaption>
  </figure>
</template>

<style scoped>
.shot-preview { margin: 0; min-width: 0; }
.preview-surface { display: grid; place-items: center; height: 168px; overflow: hidden; border-radius: 10px; background: var(--surface-soft); border: 1px solid var(--border); }
.preview-surface img, .preview-surface video { display: block; width: 100%; height: 100%; min-height: 0; object-fit: contain; }
.preview-placeholder { display: flex; flex-direction: column; align-items: center; gap: 9px; color: var(--muted); font-size: 12px; padding: 10px; text-align: center; }
figcaption { display: flex; gap: 8px; flex-wrap: wrap; margin-top: 7px; font-size: 12px; color: var(--text-2); }
.preview-note { color: var(--muted); overflow-wrap: anywhere; }
.compact { width: 72px; flex: none; }.compact .preview-surface { height: 60px; border-radius: 6px; }
.reference .preview-surface { border-style: dashed; }
</style>
