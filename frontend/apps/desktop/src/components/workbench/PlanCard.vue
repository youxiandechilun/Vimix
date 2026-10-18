<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import type { PlanSummary } from "@/types/content";
import { duration } from "@/utils/format";

/** 方案附件卡：查看／编辑由用户主动打开；已确认版本显示“已确认”，防止重复启动。 */
defineProps<{ plan: PlanSummary; latest: boolean }>();
const emit = defineEmits<{ open: []; confirm: [] }>();
</script>

<template>
  <div class="plan card">
    <VIcon name="file" :size="26" />
    <div class="grow">
      <div class="title">文案与分镜 · {{ plan.shotCount }} 个镜头 <span class="muted v">v{{ plan.versionNo }}</span>
        <span v-if="plan.isDev" class="tag dev">开发模拟</span></div>
      <div class="muted sub">包含文案、分镜和拍摄建议 · 总时长 {{ duration(plan.totalDurationMs) }}</div>
    </div>
    <button type="button" class="link-btn" @click="emit('open')">查看方案 <VIcon name="arrow-right" :size="16" /></button>
    <span v-if="plan.status === 'CONFIRMED'" class="confirmed"><VIcon name="check-circle" :size="18" />已确认</span>
    <span v-else-if="plan.status === 'SUPERSEDED' || !latest" class="tag gray">已有新版本</span>
    <button v-else type="button" class="btn primary lg" @click="emit('confirm')"><VIcon name="play-fill" :size="16" />确认并生成</button>
  </div>
</template>

<style scoped>
.plan { display: flex; align-items: center; gap: 16px; padding: 16px 20px; border-radius: 12px; box-shadow: none; max-width: 730px; }
.title { font-weight: 700; font-size: 16px; display: flex; align-items: center; gap: 8px; }
.v { font-weight: 500; font-size: 13px; }
.sub { font-size: 14px; margin-top: 4px; }
.confirmed { display: inline-flex; align-items: center; gap: 6px; height: 44px; padding: 0 16px; border-radius: 10px; background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
</style>
