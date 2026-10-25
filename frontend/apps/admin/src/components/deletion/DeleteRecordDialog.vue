<script setup lang="ts">
import { onScopeDispose, ref } from "vue";
import { onBeforeRouteLeave, onBeforeRouteUpdate } from "vue-router";
import { ElMessage } from "element-plus";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useBeforeUnload } from "@/composables/use-before-unload";
import { createDeleteAction } from "./delete-action";

const props = defineProps<{ title: string; objectName: string; impact?: string; variant?: "simple"; remove: (reason: string) => Promise<void> }>();
const emit = defineEmits<{ close: []; deleted: [] }>();
const dialogRef = ref<AdminDialogHandle>();
const { reason, validationError, failure, busy, completed, submit } = createDeleteAction((cause) => props.remove(cause), { requireReason: props.variant !== "simple" });
let isAlive = true;
onScopeDispose(() => { isAlive = false; });
useBeforeUnload(() => busy.value);
onBeforeRouteLeave(() => !busy.value);
onBeforeRouteUpdate(() => !busy.value);

async function close(): Promise<void> {
  if (busy.value || completed.value) return;
  await dialogRef.value?.close();
}
async function confirm(): Promise<void> {
  if (!await submit() || !isAlive) return;
  ElMessage.success("删除成功");
  await dialogRef.value?.close(() => emit("deleted"));
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="title" width="min(560px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" :close-on-press-escape="!busy && !completed" :show-close="!busy && !completed" @closed="emit('close')">
    <el-alert v-if="variant !== 'simple'" type="warning" title="删除后无法恢复" :closable="false" show-icon />
    <p class="delete-object">确认删除 <strong>「{{ objectName }}」</strong>？</p>
    <p v-if="variant !== 'simple' && impact" class="form-note">{{ impact }}</p>
    <el-alert v-if="failure" type="error" title="删除失败" :description="failure" :closable="false" show-icon class="delete-failure" />
    <el-form v-if="variant !== 'simple'" label-position="top" :disabled="busy || completed" @submit.prevent="confirm">
      <el-form-item label="删除原因" required :error="validationError ?? undefined">
        <el-input v-model="reason" type="textarea" :rows="3" maxlength="500" show-word-limit placeholder="请填写删除原因，便于后续核对操作记录" aria-label="删除原因" @input="validationError = null" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="busy || completed" @click="close">取消</el-button>
      <el-button type="danger" :loading="busy" :disabled="completed" @click="confirm">确认删除</el-button>
    </template>
  </AdminDialog>
</template>

<style scoped>
.delete-object { margin: var(--vx-section, 16px) 0 8px; overflow-wrap: anywhere; }
.delete-failure { margin: 16px 0; }
</style>
