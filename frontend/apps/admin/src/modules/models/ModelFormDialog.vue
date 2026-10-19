<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import { askReason } from "@/components/ReasonDialog";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useSettingsClose } from "../settings/use-settings-close";
import { saveModel } from "./api";
import { kindLabels } from "./types";
import type { ModelRow, ModelView } from "./types";
import { applyConnection, connectionLabel, newModelCode, splitOptions } from "./model-form";

const props = defineProps<{ initial: ModelRow; connections: ModelRow[] }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const form = ref<ModelRow>({ ...props.initial, code: props.initial.id ? props.initial.code : newModelCode() });
const available = computed(() => props.connections.filter(row => row.kind === form.value.kind && (!props.initial.id || row.isDev === props.initial.isDev)));
const selectedConnection = ref<number | null>(props.initial.id || available.value[0]?.id || null);
if (!props.initial.id && available.value[0]) applyConnection(form.value, available.value[0]);
const reasoning = computed({ get: () => splitOptions(form.value.reasoningEfforts), set: (value: string[]) => { form.value.reasoningEfforts = value.join(",") || null; } });
const inputTypes = computed({ get: () => splitOptions(form.value.inputTypes), set: (value: string[]) => { form.value.inputTypes = value.join(",") || null; } });
const reasoningOptions = computed(() => [...new Set(["low", "medium", "high", ...reasoning.value])].map(value => ({ value, label: ({ low: "轻度思考", medium: "标准思考", high: "深度思考" } as Record<string, string>)[value] ?? "当前其他思考档位" })));
const inputOptions = computed(() => [...new Set(["text", "image", "video", ...inputTypes.value])].map(value => ({ value, label: ({ text: "文字", image: "图片", video: "视频", audio: "音频" } as Record<string, string>)[value] ?? "当前其他输入类型" })));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const rules: FormRules<ModelRow> = {
  displayName: [{ required: true, whitespace: true, message: "请填写模型名称", trigger: "blur" }, { max: 64, message: "模型名称不能超过 64 个字", trigger: "blur" }],
  modelId: [{ required: true, whitespace: true, message: "请选择可用的服务模型", trigger: "change" }],
};
function selectConnection(id: number): void {
  const source = available.value.find(row => row.id === id);
  if (source) applyConnection(form.value, source);
}
watch(() => form.value.kind, () => {
  if (props.initial.id) return;
  const first = available.value[0];
  selectedConnection.value = first?.id ?? null;
  if (first) applyConnection(form.value, first);
  else Object.assign(form.value, { modelId: "", provider: "", baseUrl: null, apiKeyEnv: null });
});
async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason(form.value.id ? `修改「${form.value.displayName}」` : "新增模型");
    if (!reason) return;
    const next = await run(() => saveModel({ ...form.value, displayName: form.value.displayName.trim() }, reason), "模型已保存");
    if (next) await dialogRef.value?.close(() => emit("saved", next));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="form.id ? '编辑模型' : '新增模型'" width="min(720px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <section class="form-section">
        <h3>基本信息</h3>
        <div class="form-grid">
          <el-form-item label="模型名称" prop="displayName"><el-input v-model="form.displayName" placeholder="填写用户能辨认的中文名称" maxlength="64" /></el-form-item>
          <el-form-item label="内容类型"><el-select v-model="form.kind" :disabled="form.id !== 0"><el-option v-for="(label, value) in kindLabels" :key="value" :value="value" :label="label" /></el-select></el-form-item>
          <el-form-item label="服务模型" prop="modelId" class="form-field-wide">
            <el-select v-model="selectedConnection" filterable placeholder="选择已配置的模型连接" @change="selectConnection"><el-option v-for="row in available" :key="row.id" :value="row.id" :label="connectionLabel(row)" /></el-select>
            <p class="form-hint">连接地址、凭据和内部编号由系统带入。{{ available.length ? '选择后可调整下面的使用能力。' : '当前类型暂无已配置连接，请先由维护人员配置服务连接。' }}</p>
          </el-form-item>
        </div>
      </section>
      <section class="form-section">
        <h3>使用能力</h3>
        <div class="form-grid">
          <template v-if="form.kind === 'TEXT'">
            <el-form-item label="思考深度" class="form-field-wide"><el-select v-model="reasoning" multiple clearable placeholder="选择支持的思考深度"><el-option v-for="option in reasoningOptions" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
            <el-form-item label="可处理文字量"><el-input-number v-model="form.contextWindow" :min="1024" :step="1024" :precision="0" /><span class="form-hint">以模型计量单位计算</span></el-form-item>
            <el-form-item label="单次最长回复"><el-input-number v-model="form.maxOutputTokens" :min="256" :step="256" :precision="0" /><span class="form-hint">以模型计量单位计算</span></el-form-item>
            <el-form-item label="允许识别图片"><el-switch v-model="form.acceptsImages" inline-prompt active-text="允许" inactive-text="关闭" /></el-form-item>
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
