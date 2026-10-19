<script setup lang="ts">
import VIcon from "./VIcon.vue";
import { COLLECTION_LAYOUTS, type CollectionLayout } from "@/composables/useCollectionLayout";

withDefaults(defineProps<{ modelValue: CollectionLayout; label?: string }>(), { label: "排列方式" });
const emit = defineEmits<{ "update:modelValue": [value: CollectionLayout] }>();
</script>

<template>
  <div class="layout-switch" role="group" :aria-label="label">
    <button v-for="[value, name, icon] in COLLECTION_LAYOUTS" :key="value" type="button" :aria-pressed="modelValue === value"
            :class="{ on: modelValue === value }" @click="emit('update:modelValue', value)"><VIcon :name="icon" :size="16" />{{ name }}</button>
  </div>
</template>

<style scoped>
.layout-switch { display: inline-flex; flex: none; gap: 4px; padding: 4px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); }
.layout-switch button { display: inline-flex; align-items: center; justify-content: center; gap: 6px; min-height: 30px; padding: 5px 10px;
  border: 0; border-radius: 7px; background: transparent; color: var(--muted); font-size: 13px; white-space: nowrap; }
.layout-switch button:hover { background: var(--bg-mint); color: var(--text-2); }
.layout-switch button.on { background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
</style>
