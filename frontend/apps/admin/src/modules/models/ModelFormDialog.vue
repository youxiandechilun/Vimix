<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue';
import type { FormInstance, FormRules } from 'element-plus';
import { ElMessage } from 'element-plus';
import { ApiError, errorMessage, getToken } from '@/api';
import AdminDialog from '@/components/AdminDialog.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import { getModels, saveModel } from './api';
import { importModels } from './catalog/api';
import { createCatalogSubmissionGuard, importUnconfirmedMessage } from './catalog/use-catalog-import';
import { changeDraftKind, editableModelDraft, modelDraftImportRow, parseModelCapacity } from './model-draft';
import type { NewModelDraft } from './model-draft';
import { modelCapacityOptions, modelEditInput, splitOptions } from './model-form';
import type { ReasoningMode } from './model-form';
import { applyProtocolCapabilities, protocolLabels } from './protocol-capabilities';
import { blankModel, kindLabels, protocols } from './types';
import type { ModelConnection, ModelRow, ModelView } from './types';

type FormProps = { mode?: 'edit'; initial: ModelRow } | { mode: 'create'; provider: ModelConnection; draft: NewModelDraft };
const props = defineProps<FormProps>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const initial = props.mode === 'create' ? props.draft : props.initial;
const form = ref<NewModelDraft>(editableModelDraft(initial));
const isDev = props.mode !== 'create' && props.initial.isDev;
const reasoningMode = ref<ReasoningMode>(splitOptions(initial.reasoningEfforts).length ? 'manual' : 'provider');
const protocolOptions = computed(() => protocols[form.value.kind].filter(value => isDev || !value.startsWith('dev-')));
const contextOptions = computed(() => modelCapacityOptions(form.value.contextWindow, 'context'));
const outputOptions = computed(() => modelCapacityOptions(form.value.maxOutputTokens, 'output'));
const reasoning = computed({ get: () => splitOptions(form.value.reasoningEfforts), set: (value: string[]) => { form.value.reasoningEfforts = value.join(',') || null; } });
const inputTypes = computed({ get: () => splitOptions(form.value.inputTypes), set: (value: string[]) => { form.value.inputTypes = value.join(',') || null; } });
const reasoningOptions = computed(() => [...new Set(['none', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max', ...reasoning.value])].map(value => ({ value, label: ({ none: '关闭思考', minimal: '最少思考', low: '轻度思考', medium: '标准思考', high: '深度思考', xhigh: '更深思考', max: '最大思考' } as Record<string, string>)[value] ?? value })));
const inputOptions = computed(() => [...new Set(['text', 'image', 'video', 'audio', ...inputTypes.value])].map(value => ({ value, label: ({ text: '文字', image: '图片', video: '视频', audio: '音频' } as Record<string, string>)[value] ?? value })));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const isClosing = ref(false);
const token = getToken();
const isActive = (): boolean => !isClosing.value && token === getToken();
const submission = createCatalogSubmissionGuard();
const unconfirmed = submission.unconfirmed;
function endForm(): void { isClosing.value = true; }
async function close(): Promise<void> { if (!saving.value && !isClosing.value) { endForm(); await dialogRef.value?.close(); } }
onScopeDispose(endForm);
const rules: FormRules<NewModelDraft> = {
  displayName: [{ max: 64, message: '显示名称不能超过 64 个字', trigger: 'blur' }],
  kind: [{ required: true, message: '请选择模型类型', trigger: 'change' }],
  protocol: [{ required: true, message: '请选择接口协议', trigger: 'change' }],
  contextWindow: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 512 || value > 10000000) ? new Error('请填写 512—10000000 的上下文窗口') : undefined), trigger: 'change' }],
  maxOutputTokens: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 64 || value > 1000000 || value > (form.value.contextWindow ?? 0)) ? new Error('请填写有效的最大输出，且不能超过上下文窗口') : undefined), trigger: 'change' }],
  maxDurationSeconds: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TRANSCRIPTION' && (!Number.isInteger(value) || value < 1 || value > 900) || form.value.kind === 'VIDEO' && (!Number.isInteger(value) || value < 1) ? new Error('请填写有效的时长上限；音频最长 900 秒') : undefined), trigger: 'blur' }],
  inputTypes: [{ validator: (_rule, _value, callback) => callback(['IMAGE', 'VIDEO'].includes(form.value.kind) && !inputTypes.value.length ? new Error('请选择模型可接收的内容') : undefined), trigger: 'change' }],
};
watch(() => form.value.kind, kind => {
  if (props.mode === 'create') { form.value = changeDraftKind(form.value, kind); reasoningMode.value = 'provider'; formRef.value?.clearValidate(); }
});
watch(() => form.value.protocol, () => { form.value = editableModelDraft(applyProtocolCapabilities({ ...blankModel(form.value.kind), ...form.value })); });
function capacity(field: 'contextWindow' | 'maxOutputTokens', value: number | string | null): void { form.value[field] = parseModelCapacity(value); }

async function save(): Promise<void> {
  if (saving.value || unconfirmed.value || !isActive()) return;
  saving.value = true;
  let submitted = false;
  try {
    if (!await formRef.value?.validate().catch(() => false) || !isActive()) return;
    let next: ModelView;
    if (props.mode === 'create') {
      let model: ModelRow;
      try { model = modelDraftImportRow(form.value, reasoningMode.value); }
      catch (cause: unknown) { throw new ApiError('BAD_REQUEST', cause instanceof Error ? cause.message : '请检查模型能力配置'); }
      const current = await getModels();
      if (!isActive()) return;
      if (current.some(row => row.model.connectionId === props.provider.id && row.model.modelId === model.modelId)) throw new ApiError('CONFLICT', '该供应商已保存此模型，请关闭后刷新模型列表，直接编辑已有配置');
      submitted = true;
      const result = await importModels({ connection: { id: props.provider.id }, models: [model], prices: [], createOnly: true, reason: '管理后台配置并添加模型' });
      const saved = result.models.find(row => row.model.connectionId === props.provider.id && row.model.modelId === model.modelId && row.model.kind === model.kind && row.model.protocol === model.protocol);
      if (!saved) throw new ApiError('BAD_RESPONSE', '模型保存结果未确认');
      next = saved;
    } else {
      const input = modelEditInput({ ...props.initial, ...form.value }, props.initial, reasoningMode.value);
      submitted = true;
      next = await saveModel(input, '管理后台修改模型');
    }
    if (isActive()) { ElMessage.success(props.mode === 'create' ? '模型已保存，配置价格后可启用' : '模型已保存'); endForm(); await dialogRef.value?.close(() => emit('saved', next)); }
  } catch (cause: unknown) {
    if (!isActive()) return;
    if (submitted) submission.recordFailure(cause);
    ElMessage[unconfirmed.value ? 'warning' : 'error'](unconfirmed.value ? importUnconfirmedMessage : errorMessage(cause));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" title="模型能力配置" width="min(580px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-alert v-if="unconfirmed" :title="importUnconfirmedMessage" type="warning" :closable="false" show-icon class="model-save-notice" />
    <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" class="model-capability-form" :disabled="saving || unconfirmed || isClosing" @submit.prevent="save">
      <el-form-item label="模型"><span class="static-model-id">{{ initial.modelId }}</span></el-form-item>
      <el-form-item label="显示名称" prop="displayName"><el-input v-model="form.displayName" maxlength="64" placeholder="可选，方便识别；留空使用模型 ID" /></el-form-item>
      <el-form-item v-if="mode === 'create'" label="模型类型" prop="kind"><el-select v-model="form.kind"><el-option v-for="(label, kind) in kindLabels" :key="kind" :value="kind" :label="label" /></el-select></el-form-item>
      <el-form-item label="调用协议" prop="protocol"><el-select v-model="form.protocol" :disabled="isDev"><el-option v-for="value in protocolOptions" :key="value" :value="value" :label="protocolLabels[value] ?? value" /></el-select></el-form-item>
      <template v-if="form.kind === 'TEXT'">
        <el-form-item label="支持看图"><el-switch v-model="form.acceptsImages" /><span class="inline-note">视频分析需要此能力</span></el-form-item>
        <el-form-item label="上下文长度" prop="contextWindow"><el-select :model-value="form.contextWindow" filterable allow-create default-first-option class="capacity-select" placeholder="选择或输入真实长度" @update:model-value="capacity('contextWindow', $event)"><el-option v-for="option in contextOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        <el-form-item label="最大输出" prop="maxOutputTokens"><el-select :model-value="form.maxOutputTokens" filterable allow-create default-first-option class="capacity-select" placeholder="选择或输入真实长度" @update:model-value="capacity('maxOutputTokens', $event)"><el-option v-for="option in outputOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        <el-collapse class="advanced-options"><el-collapse-item title="更多参数" name="reasoning">
          <el-form-item label="思考设置"><el-select v-model="reasoningMode"><el-option value="provider" label="使用服务商默认" /><el-option value="manual" label="手动配置思考参数" /></el-select></el-form-item>
          <el-form-item v-if="reasoningMode === 'manual'" label="思考参数"><el-select v-model="reasoning" multiple clearable placeholder="选择服务商明确支持的值"><el-option v-for="option in reasoningOptions" :key="option.value" :value="option.value" :label="`${option.label}（${option.value}）`" /></el-select></el-form-item>
        </el-collapse-item></el-collapse>
      </template>
      <el-form-item v-else-if="form.kind === 'TRANSCRIPTION'" label="最长音频" prop="maxDurationSeconds"><el-input-number v-model="form.maxDurationSeconds" :min="1" :max="900" :precision="0" /><span class="inline-note">秒</span></el-form-item>
      <el-form-item v-else-if="form.kind === 'SPEECH'" label="接收内容"><span>文字，单段最多 4096 字；音色与语速由用户生成时选择</span></el-form-item>
      <template v-else>
        <el-form-item label="接收内容" prop="inputTypes"><el-select v-model="inputTypes" multiple placeholder="选择实际支持的内容" :disabled="form.protocol === 'yuanai-video'"><el-option v-for="option in inputOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        <el-form-item v-if="form.kind === 'VIDEO'" label="最长视频" prop="maxDurationSeconds"><el-input-number v-model="form.maxDurationSeconds" :min="1" :precision="0" :disabled="form.protocol === 'yuanai-video'" /><span class="inline-note">秒</span></el-form-item>
        <el-collapse class="advanced-options"><el-collapse-item title="更多参数" name="generation"><el-form-item label="取消生成"><el-switch v-model="form.supportsCancel" :disabled="form.protocol === 'yuanai-video'" /></el-form-item></el-collapse-item></el-collapse>
        <p v-if="form.protocol === 'yuanai-video'" class="form-hint">按供应商配置的 URL 和 API Key 请求；文字／图片输入，每次最长 6 秒，固定请求 720p，不支持取消。</p>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving || isClosing" @click="close">{{ unconfirmed ? '关闭并核对列表' : '取消' }}</el-button><el-button type="primary" :disabled="unconfirmed || isClosing" :loading="saving" @click="save">保存</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.model-save-notice { margin-bottom: 20px; }
.model-capability-form :deep(.el-form-item) { margin-bottom: 20px; }
.model-capability-form :deep(.el-form-item__label) { margin-bottom: 0; font-weight: 400; }
.static-model-id { overflow-wrap: anywhere; color: var(--el-text-color-regular); }
.inline-note { margin-left: 10px; color: var(--el-text-color-secondary); font-size: 12px; }
.model-capability-form :deep(.capacity-select) { max-width: 230px; }
.model-capability-form :deep(.el-input-number) { max-width: 190px; }
.advanced-options { margin-top: 4px; border-top: 0; }
.advanced-options :deep(.el-collapse-item__header) { font-size: 13px; color: var(--el-text-color-secondary); font-weight: 400; }
.advanced-options :deep(.el-collapse-item__content) { padding-top: 12px; padding-bottom: 0; }
@media (max-width: 560px) { .model-capability-form :deep(.el-form-item__label) { width: 82px !important; } .inline-note { margin-left: 6px; } }
</style>
