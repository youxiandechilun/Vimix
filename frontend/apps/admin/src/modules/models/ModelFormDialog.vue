<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { errorMessage, isCancelled, run } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { saveModel } from "./api";
import { discoverModels } from "./catalog/api";
import { blankModel, kindLabels, protocols } from "./types";
import type { ModelRow, ModelView } from "./types";
import { createModelDraft, modelDiscoveryInput, modelSaveInput, requiresApiKey, serviceUrlError, splitOptions } from "./model-form";
import type { ModelCredentials, ModelDraft, ReasoningMode } from "./model-form";
import { createModelIdDiscovery } from "./model-id-discovery";
import type { ModelDiscoveryState } from "./model-id-discovery";
import { applyProtocolCapabilities, protocolLabels } from './protocol-capabilities';

const props = defineProps<{ initial: ModelRow; credentials?: ModelCredentials }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const form = ref<ModelDraft>(createModelDraft(props.initial, props.credentials));
const catalogProtocol = ref(['anthropic-messages', 'yuanai-video'].includes(props.initial.protocol) ? props.initial.protocol : 'openai-completions');
const discoveryState = ref<ModelDiscoveryState>({ fetching: false, result: null, error: '' });
const discovery = createModelIdDiscovery(discoverModels, state => { discoveryState.value = state; },
  cause => isCancelled(cause) ? null : errorMessage(cause));
const keyPlaceholder = computed(() => props.initial.id && !requiresApiKey(form.value, props.initial) ? '留空保留当前 API Key' : '填写 API Key');
const reasoningMode = ref<ReasoningMode>(splitOptions(props.initial.reasoningEfforts).length ? 'manual' : 'provider');
const protocolOptions = computed(() => protocols[form.value.kind].filter(value => form.value.isDev || !value.startsWith('dev-')));
const reasoning = computed({ get: () => splitOptions(form.value.reasoningEfforts), set: (value: string[]) => { form.value.reasoningEfforts = value.join(",") || null; } });
const inputTypes = computed({ get: () => splitOptions(form.value.inputTypes), set: (value: string[]) => { form.value.inputTypes = value.join(",") || null; } });
const reasoningOptions = computed(() => [...new Set(["none", "minimal", "low", "medium", "high", "xhigh", "max", ...reasoning.value])].map(value => ({ value, label: ({ none: '关闭思考', minimal: '最少思考', low: "轻度思考", medium: "标准思考", high: "深度思考", xhigh: '更深思考', max: '最大思考' } as Record<string, string>)[value] ?? value })));
const inputOptions = computed(() => [...new Set(["text", "image", "video", "audio", ...inputTypes.value])].map(value => ({ value, label: ({ text: "文字", image: "图片", video: "视频", audio: "音频" } as Record<string, string>)[value] ?? value })));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const isClosing = ref(false);
function endForm(): void { isClosing.value = true; discovery.dispose(); form.value.directApiKey = ''; }
async function close(): Promise<void> { if (!saving.value && !isClosing.value) { endForm(); await dialogRef.value?.close(); } }
onScopeDispose(endForm);
const rules: FormRules<ModelDraft> = {
  displayName: [{ required: true, whitespace: true, message: "请填写模型名称", trigger: "blur" }, { max: 64, message: "模型名称不能超过 64 个字", trigger: "blur" }],
  directBaseUrl: [{ validator: (_rule, value: string, callback) => { const error = form.value.isDev ? null : serviceUrlError(value); callback(error ? new Error(error) : undefined); }, trigger: 'blur' }],
  directApiKey: [{ validator: (_rule, value: string, callback) => callback(!form.value.isDev && requiresApiKey(form.value, props.initial) && !value.trim() ? new Error(props.initial.id ? '修改 URL 后请重新填写 API Key' : '请填写 API Key') : undefined), trigger: 'blur' }],
  modelId: [{ required: true, whitespace: true, message: "请填写服务商提供的模型 ID", trigger: "blur" }, { max: 200, message: '模型 ID 不能超过 200 个字符', trigger: 'blur' }],
  protocol: [{ required: true, message: '请选择接口协议', trigger: 'change' }],
  contextWindow: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 512 || value > 10000000) ? new Error('请填写 512—10000000 的上下文窗口') : undefined), trigger: 'blur' }],
  maxOutputTokens: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 64 || value > 1000000 || value > (form.value.contextWindow ?? 0)) ? new Error('请填写有效的最大输出，且不能超过上下文窗口') : undefined), trigger: 'blur' }],
  maxDurationSeconds: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TRANSCRIPTION' && (!Number.isInteger(value) || value < 1 || value > 900) ? new Error('请填写 1—900 秒的音频时长上限') : undefined), trigger: 'blur' }],
};
watch(() => [form.value.directBaseUrl, form.value.directApiKey, catalogProtocol.value], () => discovery.invalidate(), { flush: 'sync' });
watch(() => form.value.protocol, () => { form.value = applyProtocolCapabilities(form.value); });
watch(() => form.value.kind, (kind) => {
  if (props.initial.id) return;
  const current = form.value;
  form.value = { ...blankModel(kind), code: current.code, displayName: current.displayName, connectionId: current.connectionId,
    provider: current.provider, baseUrl: current.baseUrl, apiKeyEnv: current.apiKeyEnv,
    directBaseUrl: current.directBaseUrl, directApiKey: current.directApiKey };
  reasoningMode.value = 'provider';
});
async function fetchModelIds(): Promise<void> {
  if (saving.value || isClosing.value || discoveryState.value.fetching) return;
  try {
    await discovery.fetchAfterValidation(async () => {
      const valid = await formRef.value?.validateField(['directBaseUrl', 'directApiKey']).catch(() => false);
      return Boolean(valid) && !saving.value && !isClosing.value;
    }, () => modelDiscoveryInput(form.value, props.initial, catalogProtocol.value));
  } catch (cause: unknown) {
    if (!isClosing.value) discoveryState.value = { fetching: false, result: null, error: cause instanceof Error ? cause.message : '请检查 URL 和 API Key' };
  }
}
async function save(): Promise<void> {
  if (saving.value || isClosing.value) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false) || isClosing.value) return;
    const reason = form.value.id ? '管理后台修改模型' : '管理后台新增模型';
    discovery.invalidate();
    const { model, connection } = modelSaveInput(form.value, props.initial, reasoningMode.value);
    const next = await run(() => saveModel(model, reason, connection), "模型已保存");
    if (next && !isClosing.value) { endForm(); await dialogRef.value?.close(() => emit("saved", next)); }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="form.id ? '编辑模型' : '新增模型'" width="min(720px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving || isClosing">
      <section class="form-section">
        <h3>基本信息</h3>
        <div class="form-grid">
          <el-form-item label="模型名称" prop="displayName"><el-input v-model="form.displayName" placeholder="模型名称" maxlength="64" /></el-form-item>
          <el-form-item label="内容类型"><el-select v-model="form.kind" :disabled="form.id !== 0"><el-option v-for="(label, value) in kindLabels" :key="value" :value="value" :label="label" /></el-select></el-form-item>
          <template v-if="!form.isDev">
            <el-form-item label="服务 URL" prop="directBaseUrl"><el-input v-model="form.directBaseUrl" placeholder="https://api.example.com/v1" maxlength="500" /></el-form-item>
            <el-form-item label="API Key" prop="directApiKey"><el-input v-model="form.directApiKey" type="password" show-password autocomplete="new-password" maxlength="4096" :placeholder="keyPlaceholder" /></el-form-item>
            <el-form-item label="模型列表接口"><el-select v-model="catalogProtocol"><el-option value="openai-completions" label="OpenAI 兼容" /><el-option value="anthropic-messages" label="Anthropic" /><el-option value="yuanai-video" label="YuanAI 中转" /></el-select></el-form-item>
            <el-form-item label="获取模型"><el-button :loading="discoveryState.fetching" @click="fetchModelIds">获取模型 ID</el-button></el-form-item>
            <el-alert v-if="discoveryState.error" :title="discoveryState.error" type="error" :closable="false" show-icon class="form-field-wide" />
            <p v-if="discoveryState.result" class="form-field-wide model-id-status" role="status">{{ discoveryState.result.models.length ? `已获取 ${discoveryState.result.models.length} 个模型 ID，请选择要配置的模型。` : '服务未返回模型 ID，可手动填写。' }}{{ discoveryState.result.truncated ? ' 目录未全部读取，也可手动填写其他模型 ID。' : '' }}</p>
          </template>
          <el-form-item label="模型 ID" prop="modelId"><el-select v-model="form.modelId" filterable allow-create default-first-option placeholder="选择或输入模型 ID" :disabled="form.isDev"><el-option v-for="model in discoveryState.result?.models ?? []" :key="model.modelId" :value="model.modelId" :label="model.modelId" /></el-select></el-form-item>
          <el-form-item label="接口协议" prop="protocol"><el-select v-model="form.protocol" :disabled="form.isDev"><el-option v-for="value in protocolOptions" :key="value" :value="value" :label="protocolLabels[value] ?? value" /></el-select></el-form-item>
        </div>
      </section>
      <section class="form-section">
        <h3>使用能力</h3>
        <div class="form-grid">
          <template v-if="form.kind === 'TEXT'">
            <el-form-item label="思考设置" class="form-field-wide"><el-select v-model="reasoningMode"><el-option value="provider" label="使用服务商默认" /><el-option value="manual" label="手动配置思考参数" /></el-select></el-form-item>
            <el-form-item v-if="reasoningMode === 'manual'" label="支持的思考参数" class="form-field-wide"><el-select v-model="reasoning" multiple clearable placeholder="选择服务商明确支持的值"><el-option v-for="option in reasoningOptions" :key="option.value" :value="option.value" :label="`${option.label}（${option.value}）`" /></el-select></el-form-item>
            <el-form-item label="上下文窗口（Token）" prop="contextWindow"><el-input-number v-model="form.contextWindow" :min="512" :max="10000000" :step="1024" :precision="0" placeholder="按模型实际能力填写" /></el-form-item>
            <el-form-item label="最大输出（Token）" prop="maxOutputTokens"><el-input-number v-model="form.maxOutputTokens" :min="64" :max="1000000" :step="256" :precision="0" placeholder="按模型实际能力填写" /></el-form-item>
            <el-form-item label="允许识别图片"><el-switch v-model="form.acceptsImages" inline-prompt active-text="允许" inactive-text="关闭" /></el-form-item>
          </template>
          <template v-else-if="form.kind === 'TRANSCRIPTION'">
            <p class="form-field-wide">接收音频并转写为文字，交给文本模型继续理解和分析。视频会先提取音轨；音乐风格、音效与语气不属于语音转写结果。</p>
            <el-form-item label="单次音频最长时长（秒）" prop="maxDurationSeconds"><el-input-number v-model="form.maxDurationSeconds" :min="1" :max="900" :precision="0" /></el-form-item>
            <p class="form-field-wide">填写服务商实际提供的语音转写模型 ID，并确认该接口支持 OpenAI 兼容的音频转写请求。保存后还需配置价格并启用模型。</p>
          </template>
          <template v-else>
            <el-form-item label="可接收的内容" class="form-field-wide"><el-select v-model="inputTypes" multiple placeholder="选择内容类型" :disabled="form.protocol === 'yuanai-video'"><el-option v-for="option in inputOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
            <el-form-item v-if="form.kind === 'VIDEO'" label="单条最长时长（秒）"><el-input-number v-model="form.maxDurationSeconds" :min="1" :precision="0" :disabled="form.protocol === 'yuanai-video'" /></el-form-item>
            <el-form-item label="允许取消生成"><el-switch v-model="form.supportsCancel" inline-prompt active-text="允许" inactive-text="关闭" :disabled="form.protocol === 'yuanai-video'" /></el-form-item>
            <p v-if="form.protocol === 'yuanai-video'" class="form-hint form-field-wide">按 YuanAI 上游接口生成，图片用作首帧，时长 1—6 秒，分辨率固定为 480p；未接入视频输入或取消任务。</p>
          </template>
        </div>
      </section>
    </el-form>
    <template #footer><el-button :disabled="saving || isClosing" @click="close">取消</el-button><el-button type="primary" :disabled="isClosing" :loading="saving" @click="save">保存模型</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.model-id-status { margin: 0; color: var(--el-text-color-secondary); font-size: 14px; }
</style>
