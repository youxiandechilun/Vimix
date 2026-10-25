<script setup lang="ts">
import { ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { CandidateView } from "@/types/content";

const props = defineProps<{ open: boolean; candidate: CandidateView }>();
const emit = defineEmits<{ close: [] }>();
const loading = ref(true);
const failed = ref(false);
const attempt = ref(0);

function retry(): void {
  loading.value = true;
  failed.value = false;
  attempt.value++;
}
watch(() => [props.open, props.candidate.url], retry);
</script>

<template>
  <ModalDialog :open="open" :title="candidate.title || '图片预览'" :width="1200" @close="emit('close')">
    <div class="preview" :aria-busy="loading && !failed">
      <div v-if="failed || !candidate.url" class="load-state" role="alert">
        <VIcon name="image" :size="32" />
        <p>图片暂时无法加载，请检查网络后重试。</p>
        <button v-if="candidate.url" type="button" class="btn" @click="retry"><VIcon name="refresh" :size="16" />重新加载</button>
      </div>
      <template v-else>
        <span v-if="loading" class="loading muted" role="status">正在加载图片…</span>
        <img :key="attempt" :src="candidate.url" :alt="candidate.title" @load="loading = false" @error="failed = true; loading = false" />
      </template>
    </div>
  </ModalDialog>
</template>

<style scoped>
.preview { display: grid; place-items: center; min-height: 180px; position: relative; }
img { display: block; width: auto; height: auto; max-width: 100%; max-height: calc(100vh - 180px); object-fit: contain; }
.loading { position: absolute; inset: 0; display: grid; place-items: center; pointer-events: none; }
.load-state { display: flex; flex-direction: column; align-items: center; gap: 12px; padding: 24px 8px; text-align: center; color: var(--text-2); }
.load-state p { margin: 0; }
</style>
