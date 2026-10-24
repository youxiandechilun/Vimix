<script setup lang="ts">
import { computed, ref, watch } from "vue";

/** 头像：有受控图片地址时显示图片，否则显示名称首字。 */
const props = withDefaults(defineProps<{ src?: string | null; name: string; size?: number; square?: boolean }>(), { size: 32, square: false });
const initial = computed(() => (props.name || "V").slice(0, 1));
const failed = ref(false);
watch(() => props.src, () => { failed.value = false; });
</script>

<template>
  <span class="avatar" :class="{ square, placeholder: !src || failed }" :style="{ width: size + 'px', height: size + 'px', fontSize: size * 0.42 + 'px' }">
    <img v-if="src && !failed" :src="src" :alt="name + ' 的头像'" referrerpolicy="no-referrer" @error="failed = true" />
    <span v-else aria-hidden="true">{{ initial }}</span>
  </span>
</template>

<style scoped>
.avatar { display: inline-grid; place-items: center; flex: none; border-radius: 50%; overflow: hidden; background: var(--surface);
  color: var(--text); font-weight: 700; }
.avatar.placeholder { border: 1px solid var(--text); }
.avatar.square { border-radius: 12px; }
img { width: 100%; height: 100%; object-fit: cover; }
</style>
