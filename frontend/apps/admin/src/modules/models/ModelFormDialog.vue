<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { saveModel } from "./api";
import { blankModel, kindLabels, protocols } from "./types";
import type { ModelConnection, ModelRow, ModelView } from "./types";
import { applyConnection, configuredReasoning, connectionLabel, newModelCode, splitOptions } from "./model-form";
import type { ReasoningMode } from "./model-form";

const props = defineProps<{ initial: ModelRow; connections: ModelConnection[] }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
interface ModelDraft extends ModelRow { accessMode: 'direct' | 'existing'; directBaseUrl: string; directApiKey: string }
const form = ref<ModelDraft>({ ...props.initial, code: props.initial.id ? props.initial.code : newModelCode(),
  accessMode: props.initial.connectionId ? 'existing' : 'direct', directBaseUrl: props.initial.baseUrl ?? '', directApiKey: '' });
const available = computed(() => props.connections);
const reasoningMode = ref<ReasoningMode>(splitOptions(props.initial.reasoningEfforts).length ? 'manual' : 'provider');
const protocolLabels: Record<string, string> = { 'openai-completions': 'OpenAI 兼容 · Chat Completions', 'openai-responses': 'OpenAI 兼容 · Responses', 'anthropic-messages': 'Anthropic · Messages', 'openai-image': 'OpenAI 兼容 · 图片', 'ark-image': '火山方舟 · 图片', 'openai-video': 'OpenAI 兼容 · 视频', 'ark-video': '火山方舟 · 视频', 'openai-transcription': 'OpenAI 兼容 · 语音转写', 'dev-image': '本机图片模拟', 'dev-video': '本机视频模拟' };
const protocolOptions = computed(() => protocols[form.value.kind].filter(value => form.value.isDev || !value.startsWith('dev-')));
const reasoning = computed({ get: () => splitOptions(form.value.reasoningEfforts), set: (value: string[]) => { form.value.reasoningEfforts = value.join(",") || null; } });
const inputTypes = computed({ get: () => splitOptions(form.value.inputTypes), set: (value: string[]) => { form.value.inputTypes = value.join(",") || null; } });
const reasoningOptions = computed(() => [...new Set(["none", "minimal", "low", "medium", "high", "xhigh", "max", ...reasoning.value])].map(value => ({ value, label: ({ none: '关闭思考', minimal: '最少思考', low: "轻度思考", medium: "标准思考", high: "深度思考", xhigh: '更深思考', max: '最大思考' } as Record<string, string>)[value] ?? value })));
const inputOptions = computed(() => [...new Set(["text", "image", "video", "audio", ...inputTypes.value])].map(value => ({ value, label: ({ text: "文字", image: "图片", video: "视频", audio: "音频" } as Record<string, string>)[value] ?? value })));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
async function close(): Promise<void> { if (!saving.value) await dialogRef.value?.close(); }
const rules: FormRules<ModelDraft> = {
  displayName: [{ required: true, whitespace: true, message: "请填写模型名称", trigger: "blur" }, { max: 64, message: "模型名称不能超过 64 个字", trigger: "blur" }],
  connectionId: [{ validator: (_rule, value, callback) => callback(!form.value.isDev && form.value.accessMode === 'existing' && !value ? new Error('请选择已保存的接口') : undefined), trigger: 'change' }],
  directBaseUrl: [{ validator: (_rule, value, callback) => callback(!form.value.isDev && form.value.accessMode === 'direct' && !/^https?:\/\/\S+$/.test(String(value).trim()) ? new Error('请填写完整的服务 URL') : undefined), trigger: 'blur' }],
  directApiKey: [{ validator: (_rule, value, callback) => callback(!form.value.isDev && form.value.accessMode === 'direct' && !String(value).trim() ? new Error('请填写 API Key') : undefined), trigger: 'blur' }],
  modelId: [{ required: true, whitespace: true, message: "请填写服务商提供的模型 ID", trigger: "blur" }, { max: 200, message: '模型 ID 不能超过 200 个字符', trigger: 'blur' }],
  protocol: [{ required: true, message: '请选择接口协议', trigger: 'change' }],
  contextWindow: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 512 || value > 10000000) ? new Error('请填写 512—10000000 的上下文窗口') : undefined), trigger: 'blur' }],
  maxOutputTokens: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TEXT' && (!Number.isInteger(value) || value < 64 || value > 1000000 || value > (form.value.contextWindow ?? 0)) ? new Error('请填写有效的最大输出，且不能超过上下文窗口') : undefined), trigger: 'blur' }],
  maxDurationSeconds: [{ validator: (_rule, value, callback) => callback(form.value.kind === 'TRANSCRIPTION' && (!Number.isInteger(value) || value < 1 || value > 900) ? new Error('请填写 1—900 秒的音频时长上限') : undefined), trigger: 'blur' }],
};
function selectConnection(id: number): void {
  const source = available.value.find(row => row.id === id);
  if (source) applyConnection(form.value, source);
}
function changeAccessMode(): void {
  if (form.value.accessMode === 'existing' && !form.value.connectionId && available.value[0]) selectConnection(available.value[0].id);
  formRef.value?.clearValidate(['connectionId', 'directBaseUrl', 'directApiKey']);
}
watch(() => form.value.kind, (kind) => {
  if (props.initial.id) return;
  const current = form.value;
  form.value = { ...blankModel(kind), code: current.code, displayName: current.displayName, connectionId: current.connectionId,
    provider: current.provider, baseUrl: current.baseUrl, apiKeyEnv: current.apiKeyEnv,
    accessMode: current.accessMode, directBaseUrl: current.directBaseUrl, directApiKey: current.directApiKey };
  reasoningMode.value = 'provider';
});
async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = form.value.id ? '管理后台修改模型' : '管理后台新增模型';
    const { accessMode, directBaseUrl, directApiKey, ...model } = form.value;
    model.displayName = model.displayName.trim();
    model.modelId = model.modelId.trim();
    model.reasoningEfforts = model.kind === 'TEXT' ? configuredReasoning(reasoningMode.value, model.reasoningEfforts) : null;
    const connection = !model.isDev && accessMode === 'direct'
      ? { id: 0, displayName: model.displayName, baseUrl: directBaseUrl.trim(), apiKey: directApiKey.trim() } : undefined;
    if (connection) model.connectionId = null;
    const next = await run(() => saveModel(model, reason, connection), "模型已保存");
    if (next) { form.value.directApiKey = ''; await dialogRef.value?.close(() => emit("saved", next)); }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="form.id ? '编辑模型' : '新增模型'" width="min(720px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <section class="form-section">
        <h3>基本信息</h3>
        <div class="form-grid">
          <el-form-item label="模型名称" prop="displayName"><el-input v-model="form.displayName" placeholder="模型名称" maxlength="64" /></el-form-item>
          <el-form-item label="内容类型"><el-select v-model="form.kind" :disabled="form.id !== 0"><el-option v-for="(label, value) in kindLabels" :key="value" :value="value" :label="label" /></el-select></el-form-item>
          <template v-if="!form.isDev">
            <el-form-item v-if="available.length" label="接口配置" class="form-field-wide"><el-radio-group v-model="form.accessMode" @change="changeAccessMode"><el-radio value="direct">填写 URL 和 Key</el-radio><el-radio value="existing">复用已保存的接口</el-radio></el-radio-group></el-form-item>
            <template v-if="form.accessMode === 'direct'">
              <el-form-item label="服务 URL" prop="directBaseUrl"><el-input v-model="form.directBaseUrl" placeholder="https://api.example.com/v1" maxlength="500" /></el-form-item>
              <el-form-item label="API Key" prop="directApiKey"><el-input v-model="form.directApiKey" type="password" show-password autocomplete="new-password" maxlength="4096" placeholder="API Key" /></el-form-item>
            </template>
            <el-form-item v-else label="已保存的接口" prop="connectionId" class="form-field-wide"><el-select v-model="form.connectionId" filterable placeholder="选择已保存的接口" @change="selectConnection"><el-option v-for="row in available" :key="row.id" :value="row.id" :label="connectionLabel(row)" /></el-select></el-form-item>
          </template>
          <el-form-item label="模型 ID" prop="modelId"><el-input v-model="form.modelId" placeholder="模型 ID" maxlength="200" :disabled="form.isDev" /></el-form-item>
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
            <el-form-item label="可接收的内容" class="form-field-wide"><el-select v-model="inputTypes" multiple placeholder="选择内容类型"><el-option v-for="option in inputOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
            <el-form-item v-if="form.kind === 'VIDEO'" label="单条最长时长（秒）"><el-input-number v-model="form.maxDurationSeconds" :min="1" :precision="0" /></el-form-item>
            <el-form-item label="允许取消生成"><el-switch v-model="form.supportsCancel" inline-prompt active-text="允许" inactive-text="关闭" /></el-form-item>
          </template>
        </div>
      </section>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存模型</el-button></template>
  </AdminDialog>
</template>
