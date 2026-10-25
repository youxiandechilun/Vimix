<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import type { ContextSource } from "@/composables/use-workbench-context";
defineProps<{ sources: ContextSource[]; busy: boolean }>();
const emit = defineEmits<{ remove: [source: ContextSource] }>();
</script>

<template>
  <ul v-if="sources.length" class="source-chips" aria-label="已加入的创作资料" aria-live="polite">
    <li v-for="source in sources" :key="`${source.itemType}:${source.itemId}`" class="source-chip" :class="{ unavailable: source.unavailable }" :aria-busy="source.loading">
      <VIcon :name="source.itemType === 'REFERENCE' ? 'video' : 'text'" :size="15" />
      <span class="source-name" :title="`${source.kind} · ${source.name}`">{{ source.kind }} · {{ source.name }}</span>
      <button type="button" :disabled="busy" :aria-label="`移除${source.kind} ${source.name}`" @click="emit('remove', source)"><VIcon name="close" :size="14" /></button>
    </li>
  </ul>
</template>

<style scoped>
.source-chips { display: flex; flex-wrap: wrap; gap: 8px; list-style: none; margin: 0 0 10px; padding: 0; max-height: 112px; overflow: auto; }
.source-chip { display: inline-flex; align-items: center; gap: 6px; min-width: 0; max-width: 100%; padding: 6px 8px 6px 10px; border: 1px solid var(--border); border-radius: 8px; background: var(--surface-soft); color: var(--text-2); font-size: 13px; }
.source-name { min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.source-chip > :first-child, .source-chip button { flex: none; }
.source-chip button { display: grid; place-items: center; width: 24px; height: 24px; padding: 0; border: 0; border-radius: 4px; background: transparent; color: var(--muted); }
.source-chip button:hover:not(:disabled) { background: var(--surface-muted); color: var(--text); }
.source-chip button:disabled { cursor: wait; }
.unavailable { color: var(--danger); }
</style>
