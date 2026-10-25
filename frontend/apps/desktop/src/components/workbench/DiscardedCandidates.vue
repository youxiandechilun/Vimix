<script setup lang="ts">
import { computed, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import type { CandidateView } from "@/types/content";

const props = withDefaults(defineProps<{ candidates: CandidateView[]; busyIds?: number[] }>(), { busyIds: () => [] });
const emit = defineEmits<{ restore: [candidate: CandidateView]; restoreAll: [candidates: CandidateView[]] }>();
const expanded = ref(false);
const recoverable = computed(() => props.candidates.filter((candidate) => candidate.canRestore));
const restoring = computed(() => props.candidates.some((candidate) => props.busyIds.includes(candidate.id)));
</script>

<template>
  <section v-if="candidates.length" class="recovery" aria-label="找回已丢弃结果">
    <div class="recovery-bar">
      <span class="muted">已丢弃 {{ candidates.length }} 个结果</span>
      <button type="button" class="link-btn" :aria-expanded="expanded" @click="expanded = !expanded">
        <VIcon name="history" :size="16" />{{ expanded ? '收起已丢弃结果' : '找回结果' }}
        <VIcon :name="expanded ? 'chevron-up' : 'chevron-down'" :size="15" />
      </button>
    </div>
    <template v-if="expanded">
      <div class="recovery-note">
        <span class="muted">找回后继续使用原来的保留时间。</span>
        <button type="button" class="btn" :disabled="!recoverable.length || restoring" @click="emit('restoreAll', recoverable)">找回全部<span v-if="recoverable.length">（{{ recoverable.length }}）</span></button>
      </div>
      <ul class="recovery-list">
        <li v-for="candidate in candidates" :key="candidate.id">
          <VIcon :name="candidate.kind === 'IMAGE' ? 'image' : candidate.kind === 'VIDEO' ? 'video' : 'text'" :size="20" />
          <div class="details">
            <span class="result-title">{{ candidate.title }}</span>
            <span v-if="!candidate.canRestore" class="unavailable">{{ candidate.restoreUnavailableReason || '该结果已无法找回' }}</span>
          </div>
          <button type="button" class="btn" :disabled="!candidate.canRestore || busyIds.includes(candidate.id)" @click="emit('restore', candidate)">
            {{ busyIds.includes(candidate.id) ? '正在找回…' : '找回' }}
          </button>
        </li>
      </ul>
    </template>
  </section>
</template>

<style scoped>
.recovery { padding-block: 8px; border-top: 1px solid var(--border); font-size: 13px; }
.recovery-bar, .recovery-note { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.recovery-bar .link-btn { gap: 5px; }
.recovery-note { margin-top: 12px; }
.recovery-list { list-style: none; margin: 8px 0 0; padding: 0; }
.recovery-list li { display: flex; align-items: center; gap: 10px; padding-block: 10px; }
.recovery-list li + li { border-top: 1px solid var(--border); }
.recovery-list li > :deep(svg) { color: var(--muted); }
.details { display: flex; flex-direction: column; gap: 3px; flex: 1; min-width: 0; }
.result-title { color: var(--text-2); overflow-wrap: anywhere; }
.unavailable { color: var(--muted); font-size: 12px; }
.btn { flex: none; font-size: 13px; padding: 6px 10px; }
</style>
