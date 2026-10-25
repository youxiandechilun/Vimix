<script setup lang="ts">
import { computed, onScopeDispose, ref } from 'vue';
import type { FormInstance, FormRules } from 'element-plus';
import { ElMessage } from 'element-plus';
import { errorMessage } from '@/api';
import AdminDialog from '@/components/AdminDialog.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import { createCatalogSubmissionGuard } from '../catalog/use-catalog-import';
import { serviceUrlError } from '../model-form';
import type { ModelConnection } from '../types';
import { saveProvider } from './api';
import { providerDraft, providerIssue, providerRequiresKey, providerSaveInput, providerUnconfirmedMessage } from './provider-form';

const props = defineProps<{ initial: ModelConnection | null }>();
const emit = defineEmits<{ close: []; saved: [provider: ModelConnection, discover: boolean] }>();
const form = ref(providerDraft(props.initial));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const closing = ref(false);
const submission = createCatalogSubmissionGuard();
const unconfirmed = submission.unconfirmed;
const keyRequired = computed(() => providerRequiresKey(form.value, props.initial));
const request = new AbortController();
let active = true;
onScopeDispose(() => { active = false; request.abort(); form.value.apiKey = ''; });
const rules: FormRules = {
  displayName: [{ required: true, whitespace: true, message: '请填写供应商名称', trigger: 'blur' }, { max: 64, message: '供应商名称不能超过 64 个字', trigger: 'blur' }],
  baseUrl: [{ validator: (_rule, value: string, callback) => { const issue = serviceUrlError(value); callback(issue ? new Error(issue) : undefined); }, trigger: 'blur' }],
  apiKey: [{ validator: (_rule, value: string, callback) => callback(keyRequired.value && !value.trim() ? new Error('请填写该地址的 API Key') : undefined), trigger: 'blur' }],
};
async function close(): Promise<void> {
  if (saving.value || !active) return;
  active = false;
  closing.value = true;
  form.value.apiKey = '';
  await dialogRef.value?.close();
}
async function save(discover: boolean): Promise<void> {
  if (saving.value || unconfirmed.value || !active) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false) || !active) return;
    const issue = providerIssue(form.value, props.initial);
    if (issue) { ElMessage.warning(issue); return; }
    const next = await saveProvider(providerSaveInput(form.value), props.initial ? '管理后台修改供应商' : '管理后台新增供应商', request.signal);
    if (!active) return;
    form.value.apiKey = '';
    ElMessage.success('供应商已保存');
    closing.value = true;
    active = false;
    await dialogRef.value?.close(() => emit('saved', next, discover));
  } catch (cause: unknown) {
    if (!active) return;
    submission.recordFailure(cause);
    ElMessage[unconfirmed.value ? 'warning' : 'error'](unconfirmed.value ? providerUnconfirmedMessage : errorMessage(cause));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="initial ? '编辑供应商' : '新增供应商'" width="min(620px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-alert v-if="unconfirmed" :title="providerUnconfirmedMessage" type="warning" :closable="false" show-icon class="provider-notice" />
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving || unconfirmed || closing" @submit.prevent="save(false)">
      <el-form-item label="供应商名称" prop="displayName"><el-input v-model="form.displayName" maxlength="64" placeholder="填写便于识别的供应商名称" /></el-form-item>
      <el-form-item label="服务 URL" prop="baseUrl"><el-input v-model="form.baseUrl" maxlength="500" placeholder="https://api.example.com/v1" /></el-form-item>
      <el-form-item label="API Key" prop="apiKey"><el-input v-model="form.apiKey" type="password" show-password maxlength="4096" autocomplete="new-password" :placeholder="keyRequired ? '填写 API Key' : '留空保留当前 API Key'" /></el-form-item>
      <p v-if="initial?.modelCount" class="form-hint">保存后，该供应商的 {{ initial.modelCount }} 个模型共用更新后的地址与密钥，模型各自的协议、能力、价格和启停状态继续保留。</p>
    </el-form>
    <template #footer>
      <el-button :disabled="saving || closing" @click="close">{{ unconfirmed ? '关闭并核对供应商' : '取消' }}</el-button>
      <el-button :disabled="unconfirmed || closing" :loading="saving" @click="save(false)">保存供应商</el-button>
      <el-button type="primary" :disabled="unconfirmed || closing" :loading="saving" @click="save(true)">保存并获取模型</el-button>
    </template>
  </AdminDialog>
</template>

<style scoped>
.provider-notice { margin-bottom: 16px; }
</style>
