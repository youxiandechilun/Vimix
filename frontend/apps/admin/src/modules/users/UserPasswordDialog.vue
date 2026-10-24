<script setup lang="ts">
import { onScopeDispose, ref, useId } from "vue";
import { onBeforeRouteLeave, onBeforeRouteUpdate } from "vue-router";
import { ElMessage, type InputInstance } from "element-plus";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useBeforeUnload } from "@/composables/use-before-unload";
import { useAdmin } from "@/session";
import { listingApi } from "@/pages/listing/api";
import type { UserSummary } from "@/pages/listing/types";
import { createPasswordResetAction } from "./password-reset-action";

const props = defineProps<{ user: UserSummary }>();
const emit = defineEmits<{ close: [] }>();
const admin = useAdmin();
const dialogRef = ref<AdminDialogHandle>();
const passwordInput = ref<InputInstance>();
const confirmInput = ref<InputInstance>();
const reasonInput = ref<InputInstance>();
const fieldId = useId();
const action = createPasswordResetAction((password, reason) => listingApi.resetUserPassword(props.user.id, password, reason));
const { newPassword, confirmPassword, reason, errors, failure, busy, completed, submit } = action;
const isClosing = ref(false);
let isAlive = true;
onScopeDispose(() => { isAlive = false; action.dispose(); });
useBeforeUnload(() => busy.value);
onBeforeRouteLeave(() => !busy.value);
onBeforeRouteUpdate(() => !busy.value);

async function close(): Promise<void> {
  if (busy.value || completed.value || isClosing.value) return;
  isClosing.value = true;
  action.clearDraft();
  await dialogRef.value?.close();
}
async function confirm(): Promise<void> {
  if (!admin.can("users") || isClosing.value) return;
  if (!await submit()) {
    if (errors.value.newPassword) passwordInput.value?.focus();
    else if (errors.value.confirmPassword) confirmInput.value?.focus();
    else if (errors.value.reason) reasonInput.value?.focus();
    return;
  }
  if (!isAlive) return;
  ElMessage.success("密码已重置，该用户需重新登录");
  await dialogRef.value?.close();
}
</script>

<template>
  <AdminDialog ref="dialogRef" title="重置密码" width="min(560px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" :close-on-press-escape="!busy && !completed && !isClosing" :show-close="!busy && !completed && !isClosing" @closed="emit('close')">
    <p class="password-user">目标用户：<strong>{{ user.nickname }}</strong><span>账号：{{ user.accountName || user.email || user.phone || "未设置账号名" }}</span></p>
    <el-alert type="warning" title="重置后该用户需重新登录" :closable="false" show-icon />
    <el-alert v-if="failure" type="error" title="重置失败" :description="failure" :closable="false" show-icon class="password-failure" />
    <el-form :id="`${fieldId}-form`" label-position="top" :disabled="busy || completed || isClosing || !admin.can('users')" class="password-form" @submit.prevent="confirm">
      <el-form-item label="新密码" :for="`${fieldId}-new`" required :error="errors.newPassword ?? undefined">
        <el-input :id="`${fieldId}-new`" ref="passwordInput" v-model="newPassword" type="password" show-password autocomplete="new-password" :maxlength="64" placeholder="请输入新密码" :aria-invalid="Boolean(errors.newPassword)" :aria-describedby="`${fieldId}-help`" @input="errors.newPassword = null" />
        <p :id="`${fieldId}-help`" class="form-note password-help">8—64 位字符，同时包含字母和数字。</p>
      </el-form-item>
      <el-form-item label="确认新密码" :for="`${fieldId}-confirm`" required :error="errors.confirmPassword ?? undefined">
        <el-input :id="`${fieldId}-confirm`" ref="confirmInput" v-model="confirmPassword" type="password" show-password autocomplete="new-password" :maxlength="64" placeholder="请再次输入新密码" :aria-invalid="Boolean(errors.confirmPassword)" @input="errors.confirmPassword = null" />
      </el-form-item>
      <el-form-item label="操作原因" :for="`${fieldId}-reason`" required :error="errors.reason ?? undefined">
        <el-input :id="`${fieldId}-reason`" ref="reasonInput" v-model="reason" type="textarea" :rows="3" maxlength="500" show-word-limit placeholder="请填写操作原因，便于后续核对操作记录" :aria-invalid="Boolean(errors.reason)" @input="errors.reason = null" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="busy || completed || isClosing" @click="close">取消</el-button>
      <el-button type="primary" native-type="submit" :form="`${fieldId}-form`" :loading="busy" :disabled="completed || isClosing || !admin.can('users')">确认重置</el-button>
    </template>
  </AdminDialog>
</template>

<style scoped>
.password-user { margin: 0 0 16px; overflow-wrap: anywhere; }
.password-user span { display: block; margin-top: 6px; color: var(--el-text-color-regular); }
.password-form, .password-failure { margin-top: 20px; }
.password-help { margin: 6px 0 0; line-height: 1.5; }
</style>
