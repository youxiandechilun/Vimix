<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { ElMessage } from 'element-plus';
import { errorMessage, getToken } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { saveModel } from "./api";
import { protocols } from "./types";
import type { ModelRow, ModelView } from "./types";
import { modelCapacityOptions, modelEditInput, splitOptions } from "./model-form";
import type { ReasoningMode } from "./model-form";
import { applyProtocolCapabilities, protocolLabels } from './protocol-capabilities';

const props = defineProps<{ initial: ModelRow }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const form = ref<ModelRow>({ ...props.initial });
const reasoningMode = ref<ReasoningMode>(splitOptions(props.initial.reasoningEfforts).length ? 'manual' : 'provider');
const protocolOptions = computed(() => protocols[form.value.kind].filter(value => form.value.isDev || !value.startsWith('dev-')));
const contextOptions = modelCapacityOptions(props.initial.contextWindow, 'context');
const outputOptions = modelCapacityOptions(props.initial.maxOutputTokens, 'output');
const reasoning = computed({ get: () => splitOptions(form.value.reasoningEfforts), set: (value: string[]) => { form.value.reasoningEfforts = value.join(",") || null; } });
const inputTypes = computed({ get: () => splitOptions(form.value.inputTypes), set: (value: string[]) => { form.value.inputTypes = value.join(",") || null; } });
const reasoningOptions = computed(() => [...new Set(["none", "minimal", "low", "medium", "high", "xhigh", "max", ...reasoning.value])].map(value => ({ value, label: ({ none: '关闭思考', minimal: '最少思考', low: "轻度思考", medium: "标准思考", high: "深度思考", xhigh: '更深思考', max: '最大思考' } as Record<string, string>)[value] ?? value })));
const inputOptions = computed(() => [...new Set(["text", "image", "video", "audio", ...inputTypes.value])].map(value => ({ value, label: ({ text: "文字", image: "图片", video: "视频", audio: "音频" } as Record<string, string>)[value] ?? value })));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const isClosing = ref(false);
const token = getToken();
const isActive = (): boolean => !isClosing.value && token === getToken();
function endForm(): void { isClosing.value = true; }
async function close(): Promise<void> { if (!saving.value && !isClosing.value) { endForm(); await dialogRef.value?.close(); } }
onScopeDispose(endForm);
const rules: FormRules<ModelRow> = {
  displayName: [{ max: 64, message: "显示名称不能超过 64 个字", trigger: "blur" }],
  protocol: [{ required: true, message: '请选择接口协议', trigger: 'change' }],
  contextWindow: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 512 || value > 10000000) ? new Error('请填写 512—10000000 的上下文窗口') : undefined), trigger: 'blur' }],
  maxOutputTokens: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 64 || value > 1000000 || value > (form.value.contextWindow ?? 0)) ? new Error('请填写有效的最大输出，且不能超过上下文窗口') : undefined), trigger: 'blur' }],
  maxDurationSeconds: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TRANSCRIPTION' && (!Number.isInteger(value) || value < 1 || value > 900) ? new Error('请填写 1—900 秒的音频时长上限') : undefined), trigger: 'blur' }],
};
watch(() => form.value.protocol, () => { form.value = applyProtocolCapabilities(form.value); });
async function save(): Promise<void> {
  if (saving.value || !isActive()) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false) || !isActive()) return;
    const next = await saveModel(modelEditInput(form.value, props.initial, reasoningMode.value), '管理后台修改模型');
    if (isActive()) { ElMessage.success('模型已保存'); endForm(); await dialogRef.value?.close(() => emit("saved", next)); }
  } catch (cause: unknown) { if (isActive()) ElMessage.error(errorMessage(cause));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" title="模型能力配置" width="min(580px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" class="model-capability-form" :disabled="saving || isClosing" @submit.prevent="save">
      <el-form-item label="模型"><span class="static-model-id">{{ initial.modelId }}</span></el-form-item>
      <el-form-item label="显示名称" prop="displayName"><el-input v-model="form.displayName" maxlength="64" placeholder="可选，方便识别；留空使用模型 ID" /></el-form-item>
      <el-form-item label="调用协议" prop="protocol"><el-select v-model="form.protocol" :disabled="form.isDev"><el-option v-for="value in protocolOptions" :key="value" :value="value" :label="protocolLabels[value] ?? value" /></el-select></el-form-item>
      <template v-if="form.kind === 'TEXT'">
        <el-form-item label="支持看图"><el-switch v-model="form.acceptsImages" /><span class="inline-note">视频分析需要此能力</span></el-form-item>
        <el-form-item label="上下文长度" prop="contextWindow"><el-select v-model="form.contextWindow" class="capacity-select" placeholder="选择实际上下文长度"><el-option v-for="option in contextOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        <el-form-item label="最大输出" prop="maxOutputTokens"><el-select v-model="form.maxOutputTokens" class="capacity-select" placeholder="选择实际最大输出"><el-option v-for="option in outputOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        <el-collapse class="advanced-options"><el-collapse-item title="更多参数" name="reasoning">
          <el-form-item label="思考设置"><el-select v-model="reasoningMode"><el-option value="provider" label="使用服务商默认" /><el-option value="manual" label="手动配置思考参数" /></el-select></el-form-item>
          <el-form-item v-if="reasoningMode === 'manual'" label="思考参数"><el-select v-model="reasoning" multiple clearable placeholder="选择服务商明确支持的值"><el-option v-for="option in reasoningOptions" :key="option.value" :value="option.value" :label="`${option.label}（${option.value}）`" /></el-select></el-form-item>
        </el-collapse-item></el-collapse>
      </template>
      <template v-else-if="form.kind === 'TRANSCRIPTION'">
        <el-form-item label="最长音频" prop="maxDurationSeconds"><el-input-number v-model="form.maxDurationSeconds" :min="1" :max="900" :precision="0" /><span class="inline-note">秒</span></el-form-item>
      </template>
      <template v-else>
        <el-form-item label="接收内容"><el-select v-model="inputTypes" multiple placeholder="选择实际支持的内容" :disabled="form.protocol === 'yuanai-video'"><el-option v-for="option in inputOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        <el-form-item v-if="form.kind === 'VIDEO'" label="最长视频"><el-input-number v-model="form.maxDurationSeconds" :min="1" :precision="0" :disabled="form.protocol === 'yuanai-video'" /><span class="inline-note">秒</span></el-form-item>
        <el-collapse class="advanced-options"><el-collapse-item title="更多参数" name="generation"><el-form-item label="取消生成"><el-switch v-model="form.supportsCancel" :disabled="form.protocol === 'yuanai-video'" /></el-form-item></el-collapse-item></el-collapse>
        <p v-if="form.protocol === 'yuanai-video'" class="form-hint">YuanAI：文字／图片输入，最长 6 秒，480p；不支持取消。</p>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving || isClosing" @click="close">取消</el-button><el-button type="primary" :disabled="isClosing" :loading="saving" @click="save">保存</el-button></template>
  </AdminDialog>
</template>

<style scoped>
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
