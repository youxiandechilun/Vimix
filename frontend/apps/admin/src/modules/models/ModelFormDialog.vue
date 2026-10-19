<script setup lang="ts">
import { ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import { askReason } from "@/components/ReasonDialog";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useSettingsClose } from "../settings/use-settings-close";
import { saveModel } from "./api";
import { blankModel, kindLabels, protocols } from "./types";
import type { ModelRow, ModelView } from "./types";

const props = defineProps<{ initial: ModelRow }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const form = ref<ModelRow>({ ...props.initial });
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const rules: FormRules<ModelRow> = {
  code: [{ required: true, pattern: /^[a-z0-9][a-z0-9._-]{1,63}$/, message: "填写 2 至 64 位小写字母、数字、点、下划线或连字符", trigger: "blur" }],
  displayName: [{ required: true, whitespace: true, message: "请填写显示名称", trigger: "blur" }],
  provider: [{ required: true, whitespace: true, message: "请填写供应商", trigger: "blur" }],
  protocol: [{ required: true, message: "请选择协议", trigger: "change" }],
  modelId: [{ required: true, whitespace: true, message: "请填写上游模型 ID", trigger: "blur" }],
  apiKeyEnv: [{ pattern: /^[A-Za-z_][A-Za-z0-9_]*$/, message: "只填写环境变量名，如 DEEPSEEK_API_KEY", trigger: "blur" }],
  baseUrl: [{ validator: (_rule, value: string | null, callback) => {
    if (form.value.isDev && !value?.trim()) return callback();
    try { const url = new URL(value ?? ""); callback(url.protocol === "https:" || form.value.isDev && url.protocol === "http:" ? undefined : new Error("非开发模型需使用 HTTPS 地址")); }
    catch { callback(new Error("请填写完整的服务地址")); }
  }, trigger: "blur" }],
};
watch(() => form.value.kind, (kind) => {
  if (form.value.id) return;
  const defaults = blankModel(kind);
  Object.assign(form.value, { protocol: defaults.protocol, reasoningEfforts: defaults.reasoningEfforts, contextWindow: defaults.contextWindow,
    maxOutputTokens: defaults.maxOutputTokens, inputTypes: defaults.inputTypes, maxDurationSeconds: defaults.maxDurationSeconds, acceptsImages: false, supportsCancel: false });
});

async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason(form.value.id ? `修改模型 ${form.value.code}` : "新增模型");
    if (!reason) return;
    const model = { ...form.value, code: form.value.code.trim(), displayName: form.value.displayName.trim(), provider: form.value.provider.trim(),
      modelId: form.value.modelId.trim(), apiKeyEnv: form.value.apiKeyEnv?.trim() || null, baseUrl: form.value.baseUrl?.trim() || null };
    const next = await run(() => saveModel(model, reason), "模型已保存");
    if (next) await dialogRef.value?.close(() => emit("saved", next));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="form.id ? '编辑模型' : '新增模型'" width="min(680px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <el-form-item label="模型类型"><el-select v-model="form.kind" :disabled="form.id !== 0"><el-option v-for="(label, value) in kindLabels" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item label="模型代码" prop="code"><el-input v-model="form.code" :disabled="form.id !== 0" placeholder="例如 deepseek-chat" maxlength="64" /></el-form-item>
      <el-form-item label="显示名称" prop="displayName"><el-input v-model="form.displayName" /></el-form-item>
      <el-form-item label="协议" prop="protocol"><el-select v-model="form.protocol" filterable :allow-create="form.kind !== 'TEXT'"><el-option v-for="protocol in protocols[form.kind]" :key="protocol" :value="protocol" :label="protocol" /></el-select></el-form-item>
      <el-form-item label="供应商" prop="provider"><el-input v-model="form.provider" placeholder="例如 deepseek / volcengine-ark / openai" /></el-form-item>
      <el-form-item label="服务地址" prop="baseUrl"><el-input v-model="form.baseUrl" placeholder="https://api.example.com/v1" /></el-form-item>
      <el-form-item label="密钥环境变量" prop="apiKeyEnv"><el-input v-model="form.apiKeyEnv" placeholder="例如 DEEPSEEK_API_KEY" /><span class="muted">只填写变量名，密钥值由服务环境提供。</span></el-form-item>
      <el-form-item label="上游模型 ID" prop="modelId"><el-input v-model="form.modelId" /></el-form-item>
      <template v-if="form.kind === 'TEXT'">
        <el-form-item label="思考强度"><el-input v-model="form.reasoningEfforts" placeholder="逗号分隔：low,medium,high；不支持则留空" /></el-form-item>
        <el-form-item label="上下文窗口"><el-input-number v-model="form.contextWindow" :min="1024" :step="1024" :precision="0" /></el-form-item>
        <el-form-item label="最大输出 Token"><el-input-number v-model="form.maxOutputTokens" :min="256" :step="256" :precision="0" /></el-form-item>
        <el-form-item label="接受图片"><el-switch v-model="form.acceptsImages" /></el-form-item>
      </template>
      <template v-else>
        <el-form-item label="输入类型"><el-input v-model="form.inputTypes" placeholder="text,image,video" /></el-form-item>
        <el-form-item v-if="form.kind === 'VIDEO'" label="最长时长（秒）"><el-input-number v-model="form.maxDurationSeconds" :min="1" :precision="0" /></el-form-item>
        <el-form-item label="支持取消"><el-switch v-model="form.supportsCancel" /></el-form-item>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存模型</el-button></template>
  </AdminDialog>
</template>
