<script setup lang="ts">
import { ref } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { saveConnection } from "./api";
import type { ConnectionDraft, ModelConnection } from "./types";

const props = defineProps<{ initial: ModelConnection }>();
const emit = defineEmits<{ close: []; saved: [connection: ModelConnection] }>();
const form = ref<ConnectionDraft>({ id: props.initial.id, displayName: props.initial.displayName, baseUrl: props.initial.baseUrl, apiKey: "" });
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
async function close(): Promise<void> { if (!saving.value) await dialogRef.value?.close(); }
const rules: FormRules<ConnectionDraft> = {
  displayName: [{ required: true, whitespace: true, message: "请填写接口名称", trigger: "blur" }, { max: 64, message: "最多 64 个字", trigger: "blur" }],
  baseUrl: [{ required: true, whitespace: true, message: "请填写服务 URL", trigger: "blur" }, { pattern: /^https?:\/\/\S+$/, message: "请填写完整的 HTTP 或 HTTPS 接口地址", trigger: "blur" }],
  apiKey: [{ required: !props.initial.id, whitespace: true, message: "请填写 API Key", trigger: "blur" }],
};

async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = form.value.id ? '管理后台修改服务连接' : '管理后台新增服务连接';
    const next = await run(() => saveConnection({ ...form.value, displayName: form.value.displayName.trim(), baseUrl: form.value.baseUrl.trim() }, reason), "接口已保存");
    if (next) { form.value.apiKey = ""; await dialogRef.value?.close(() => emit("saved", next)); }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="form.id ? '编辑接口' : '新增接口'" width="min(640px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <el-form-item label="接口名称" prop="displayName"><el-input v-model="form.displayName" placeholder="接口名称" maxlength="64" /></el-form-item>
      <el-form-item label="服务 URL" prop="baseUrl"><el-input v-model="form.baseUrl" placeholder="https://api.example.com/v1" maxlength="500" /></el-form-item>
      <el-form-item label="API Key" prop="apiKey"><el-input v-model="form.apiKey" type="password" show-password autocomplete="new-password" maxlength="4096" :placeholder="initial.hasApiKey ? '已配置，留空保留原 Key' : 'API Key'" /></el-form-item>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存接口</el-button></template>
  </AdminDialog>
</template>
