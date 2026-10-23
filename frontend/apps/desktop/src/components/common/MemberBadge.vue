<script setup lang="ts">
import type { MembershipBadge } from "@/types/api";
import VIcon from "./VIcon.vue";

/** 昵称旁会员等级标志：读取服务端当前生效权益；免费状态显示“免费”。 */
defineProps<{ badge: MembershipBadge | null | undefined }>();
</script>

<template>
  <span v-if="badge" class="badge" :class="{ member: badge.isMember }" :title="badge.isMember ? '当前生效会员' : '基础账号'">
    <VIcon v-if="badge.isMember" name="crown" :size="12" :stroke="2" />
    {{ badge.planName }}
  </span>
</template>

<style scoped>
.badge { display: inline-flex; align-items: center; gap: 3px; height: 20px; padding: 0 7px; border-radius: 999px; font-size: 11px;
  background: var(--surface-muted); color: var(--muted); font-weight: 600; white-space: nowrap; }
.badge.member { background: var(--gold-soft); color: var(--gold); }
</style>
