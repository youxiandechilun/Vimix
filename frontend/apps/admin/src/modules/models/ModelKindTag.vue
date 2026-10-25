<script setup lang="ts">
import { kindLabels } from "./types";
import type { ModelKind } from "./types";

defineProps<{ kind: ModelKind }>();
</script>

<template>
  <el-tag :class="['model-kind', `model-kind--${kind.toLowerCase()}`]">{{ kindLabels[kind] }}</el-tag>
</template>

<style scoped>
.model-kind--text { --el-tag-text-color: #1d4ed8; --el-tag-bg-color: #eff6ff; --el-tag-border-color: #bfdbfe; }
.model-kind--image { --el-tag-text-color: #6d28d9; --el-tag-bg-color: #f5f3ff; --el-tag-border-color: #ddd6fe; }
.model-kind--video { --el-tag-text-color: #9a3412; --el-tag-bg-color: #fff7ed; --el-tag-border-color: #fed7aa; }
.model-kind--transcription { --el-tag-text-color: #0e7490; --el-tag-bg-color: #ecfeff; --el-tag-border-color: #a5f3fc; }
</style>
