<script setup lang="ts">
import { computed, onScopeDispose, ref } from 'vue';
import type { FormInstance, FormRules } from 'element-plus';
import { ElMessage } from 'element-plus';
import { errorMessage, getToken } from '@/api';
import AdminDialog from '@/components/AdminDialog.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import { createCatalogSubmissionGuard } from '../catalog/use-catalog-import';
import { serviceUrlError } from '../model-form';
import type { ModelConnection } from '../types';
import { saveProvider } from './api';
import { parseProviderModelIds, providerDraft, providerIssue, providerPresets, providerProtocols, providerRequiresKey, providerSaveInput, providerUnconfirmedMessage } from './provider-form';
import type { ProviderCatalogOptions } from './provider-form';

const props = defineProps<{ initial: ModelConnection | null }>();
const emit = defineEmits<{ close: []; saved: [provider: ModelConnection, discover: boolean, options: ProviderCatalogOptions] }>();
const form = ref(providerDraft(props.initial));
const preset = ref('');
const protocol = ref('openai-completions');
const modelIds = ref('');
const modelIdsError = ref('');
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const closing = ref(false);
const submission = createCatalogSubmissionGuard();
const unconfirmed = submission.unconfirmed;
const keyRequired = computed(() => providerRequiresKey(form.value, props.initial));
const request = new AbortController();
let active = true;
const token = getToken();
const isCurrent = (): boolean => active && token === getToken();
onScopeDispose(() => { active = false; request.abort(); form.value.apiKey = ''; });
const rules: FormRules = {
  displayName: [{ required: true, whitespace: true, message: '请填写供应商名称', trigger: 'blur' }, { max: 64, message: '供应商名称不能超过 64 个字', trigger: 'blur' }],
  baseUrl: [{ validator: (_rule, value: string, callback) => { const issue = serviceUrlError(value); callback(issue ? new Error(issue) : undefined); }, trigger: 'blur' }],
  apiKey: [{ validator: (_rule, value: string, callback) => callback(keyRequired.value && !value.trim() ? new Error('请填写该地址的 API Key') : undefined), trigger: 'blur' }],
};
function applyPreset(name: unknown): void {
  const chosen = providerPresets.find(row => row.name === name);
  if (!chosen) return;
  if (!form.value.displayName.trim()) form.value.displayName = chosen.name;
  form.value.baseUrl = chosen.baseUrl;
  protocol.value = chosen.protocol;
}
async function close(): Promise<void> {
  if (saving.value || !isCurrent()) return;
  active = false;
  closing.value = true;
  form.value.apiKey = '';
  await dialogRef.value?.close();
}
async function save(discover: boolean): Promise<void> {
  if (saving.value || unconfirmed.value || !isCurrent()) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false) || !isCurrent()) return;
    const issue = providerIssue(form.value, props.initial);
    if (issue) { ElMessage.warning(issue); return; }
    let explicitIds: string[];
    try { explicitIds = parseProviderModelIds(modelIds.value); }
    catch (cause: unknown) { modelIdsError.value = cause instanceof Error ? cause.message : '指定模型 ID 无效'; return; }
    const kind = providerProtocols.find(row => row.value === protocol.value)?.kind;
    if (!kind) { ElMessage.warning('请选择有效的接口协议'); return; }
    const options = { kind, protocol: protocol.value, modelIds: explicitIds };
    const next = await saveProvider(providerSaveInput(form.value), props.initial ? '管理后台修改供应商' : '管理后台新增供应商', request.signal);
    if (!isCurrent()) return;
    form.value.apiKey = '';
    ElMessage.success('供应商已保存');
    closing.value = true;
    active = false;
    await dialogRef.value?.close(() => emit('saved', next, discover, options));
  } catch (cause: unknown) {
    if (!isCurrent()) return;
    submission.recordFailure(cause);
    ElMessage[unconfirmed.value ? 'warning' : 'error'](unconfirmed.value ? providerUnconfirmedMessage : errorMessage(cause));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="initial ? '编辑供应商' : '新增供应商'" width="min(620px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-alert v-if="unconfirmed" :title="providerUnconfirmedMessage" type="warning" :closable="false" show-icon class="provider-notice" />
    <el-form ref="formRef" :model="form" :rules="rules" class="provider-form" label-width="90px" :disabled="saving || unconfirmed || closing" @submit.prevent="save(!initial)">
      <el-form-item v-if="!initial" label="快速选择"><el-select v-model="preset" clearable placeholder="选择常见供应商，或直接填写下方信息" @change="applyPreset"><el-option v-for="row in providerPresets" :key="row.name" :value="row.name" :label="row.name" /></el-select></el-form-item>
      <el-form-item label="名称" prop="displayName"><el-input v-model="form.displayName" maxlength="64" placeholder="自己起个名字，方便区分" /></el-form-item>
      <el-form-item v-if="!initial" label="接口协议" required><el-radio-group v-model="protocol" class="protocol-options"><el-radio v-for="row in providerProtocols" :key="row.value" :value="row.value">{{ row.label }}</el-radio></el-radio-group></el-form-item>
      <el-form-item label="接口地址" prop="baseUrl"><el-input v-model="form.baseUrl" maxlength="500" placeholder="从供应商控制台复制完整接口地址" /></el-form-item>
      <el-form-item label="密钥" prop="apiKey"><el-input v-model="form.apiKey" type="password" show-password maxlength="4096" autocomplete="new-password" :placeholder="keyRequired ? '从供应商控制台复制 API Key' : '留空保留当前 API Key'" /></el-form-item>
      <el-form-item v-if="!initial" label="指定模型" :error="modelIdsError"><el-input v-model="modelIds" type="textarea" :rows="2" maxlength="40000" placeholder="可选；多个模型 ID 用逗号或换行分隔" @input="modelIdsError = ''" /><span class="field-note">填写后仅配置这些模型；留空则获取供应商目录。</span></el-form-item>
      <p v-if="initial?.modelCount" class="form-hint">保存后，该供应商的 {{ initial.modelCount }} 个模型共用更新后的地址与密钥，模型各自的协议、能力、价格和启停状态继续保留。</p>
    </el-form>
    <template #footer>
      <el-button :disabled="saving || closing" @click="close">{{ unconfirmed ? '关闭并核对供应商' : '取消' }}</el-button>
      <el-button type="primary" :disabled="unconfirmed || closing" :loading="saving" @click="save(!initial)">{{ initial ? '保存' : '保存并获取模型' }}</el-button>
    </template>
  </AdminDialog>
</template>

<style scoped>
.provider-notice { margin-bottom: 16px; }
.provider-form :deep(.el-form-item) { margin-bottom: 20px; }
.provider-form :deep(.el-form-item__label) { margin-bottom: 0; font-weight: 400; }
.protocol-options { display: grid; grid-template-columns: 1fr 1fr; gap: 0 12px; width: 100%; }
.protocol-options :deep(.el-radio) { margin-right: 0; min-width: 0; }
.field-note { color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; margin-top: 5px; }
@media (max-width: 560px) { .protocol-options { grid-template-columns: 1fr; } .provider-form :deep(.el-form-item__label) { width: 76px !important; } }
</style>
