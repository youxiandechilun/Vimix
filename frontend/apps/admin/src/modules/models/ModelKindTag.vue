<script setup lang="ts">
import { Document, Headset, Microphone, Picture, VideoCamera } from "@element-plus/icons-vue";
import { kindLabels } from "./types";
import type { ModelKind } from "./types";

withDefaults(defineProps<{ kind: ModelKind; withIcon?: boolean; label?: string }>(), { withIcon: false });

const kindIcons = { TEXT: Document, IMAGE: Picture, VIDEO: VideoCamera, TRANSCRIPTION: Microphone, SPEECH: Headset };
</script>

<template>
  <el-tag :class="['model-kind', `model-kind--${kind.toLowerCase()}`]">
    <span class="model-kind__content">
      <el-icon v-if="withIcon" :size="14" aria-hidden="true"><component :is="kindIcons[kind]" /></el-icon>
      <span>{{ label ?? kindLabels[kind] }}</span>
    </span>
  </el-tag>
</template>

<style scoped>
.model-kind__content { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; }
.model-kind__content .el-icon { flex-shrink: 0; }
.model-kind--text { --el-tag-text-color: #1d4ed8; --el-tag-bg-color: #eff6ff; --el-tag-border-color: #bfdbfe; }
.model-kind--image { --el-tag-text-color: #6d28d9; --el-tag-bg-color: #f5f3ff; --el-tag-border-color: #ddd6fe; }
.model-kind--video { --el-tag-text-color: #9a3412; --el-tag-bg-color: #fff7ed; --el-tag-border-color: #fed7aa; }
.model-kind--transcription { --el-tag-text-color: #0e7490; --el-tag-bg-color: #ecfeff; --el-tag-border-color: #a5f3fc; }
.model-kind--speech { --el-tag-text-color: #9d174d; --el-tag-bg-color: #fdf2f8; --el-tag-border-color: #fbcfe8; }
</style>
