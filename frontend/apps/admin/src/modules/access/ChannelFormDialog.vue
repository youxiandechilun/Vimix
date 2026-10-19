<script setup lang="ts">
import { ref } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import { askReason } from "@/components/ReasonDialog";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useSettingsClose } from "../settings/use-settings-close";
import { updateChannel } from "./api";
import { channelInput, parseHeaders } from "./channel-config";
import type { ChannelDraft } from "./channel-config";
import type { AccessConfig, ChannelRow } from "./types";

const props = defineProps<{ channel: ChannelRow; draft: ChannelDraft }>();
const emit = defineEmits<{ close: []; saved: [config: AccessConfig] }>();
const form = ref<ChannelDraft>({ ...props.draft });
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const rules: FormRules<ChannelDraft> = {
  host: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "SMTP" && !value.trim() ? new Error("请填写 SMTP 服务器") : undefined), trigger: "blur" }],
  sender: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "SMTP" && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value.trim()) ? new Error("请填写有效的发件邮箱") : undefined), trigger: "blur" }],
  secretEnv: [{ pattern: /^[A-Za-z_][A-Za-z0-9_]*$/, message: "只填写环境变量名，如 SMTP_PASSWORD", trigger: "blur" }],
  url: [{ validator: (_rule, value: string, callback) => {
    if (form.value.provider !== "HTTP_SMS") return callback();
    try { const url = new URL(value); callback(["https:", "http:"].includes(url.protocol) ? undefined : new Error("请填写 HTTP 或 HTTPS 地址")); }
    catch { callback(new Error("请填写完整网关地址")); }
  }, trigger: "blur" }],
  headers: [{ validator: (_rule, value: string, callback) => {
    try { parseHeaders(value); callback(); } catch { callback(new Error("每行请求头需使用“名称: 值”格式")); }
  }, trigger: "blur" }],
};

async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason(`配置${props.channel.channel === "EMAIL" ? "邮件" : "短信"}通道`, "保存后需重新测试，测试通过后才可开放对应登录注册方式。");
    if (!reason) return;
    const next = await run(() => updateChannel(props.channel.channel, channelInput(form.value, reason)), "通道配置已保存");
    if (next) await dialogRef.value?.close(() => emit("saved", next));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`配置${channel.channel === 'EMAIL' ? '邮件' : '短信'}通道`" width="min(640px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <el-form-item label="服务商" prop="provider"><el-select v-model="form.provider" aria-label="服务商">
        <el-option value="NONE" label="未配置" /><el-option value="DEV_MAILBOX" label="本机开发信箱（仅本机环境）" />
        <el-option v-if="channel.channel === 'EMAIL'" value="SMTP" label="SMTP 邮件" /><el-option v-else value="HTTP_SMS" label="HTTP 短信网关" />
      </el-select></el-form-item>
      <template v-if="form.provider === 'SMTP'">
        <el-form-item label="SMTP 服务器" prop="host"><el-input v-model="form.host" placeholder="smtp.example.com" /></el-form-item>
        <el-form-item label="端口"><el-input-number v-model="form.port" :min="1" :max="65535" :precision="0" /></el-form-item>
        <el-form-item label="加密方式"><el-select v-model="form.security"><el-option value="SSL" label="SSL/TLS" /><el-option value="STARTTLS" label="STARTTLS" /><el-option value="NONE" label="不加密" /></el-select></el-form-item>
        <el-form-item label="登录账号"><el-input v-model="form.username" autocomplete="off" /></el-form-item>
        <el-form-item label="发件邮箱" prop="sender"><el-input v-model="form.sender" placeholder="noreply@example.com" /></el-form-item>
        <el-form-item label="发件人名称"><el-input v-model="form.fromName" /></el-form-item>
        <el-form-item label="密码／授权码环境变量" prop="secretEnv"><el-input v-model="form.secretEnv" placeholder="SMTP_PASSWORD" /><span class="muted">仅填写变量名，密钥值由后端环境提供。</span></el-form-item>
      </template>
      <template v-else-if="form.provider === 'HTTP_SMS'">
        <p class="muted">模板可用占位符：{phone} 手机号、{code} 验证码、{content} 短信正文、{sender} 签名、{secret} 密钥。</p>
        <el-form-item label="网关地址" prop="url"><el-input v-model="form.url" placeholder="https://sms.example.com/send" /><span class="muted">生产环境要求 HTTPS；HTTP 仅可用于本机环境。</span></el-form-item>
        <el-form-item label="请求方式"><el-select v-model="form.method"><el-option value="POST" label="POST" /><el-option value="GET" label="GET" /></el-select></el-form-item>
        <el-form-item label="请求体类型"><el-select v-model="form.contentType"><el-option value="JSON" label="JSON" /><el-option value="FORM" label="表单" /><el-option value="NONE" label="无请求体" /></el-select></el-form-item>
        <el-form-item label="请求头" prop="headers"><el-input v-model="form.headers" type="textarea" :rows="2" placeholder="每行一个，例如 Authorization: Bearer {secret}" /></el-form-item>
        <el-form-item label="请求体模板"><el-input v-model="form.body" type="textarea" :rows="3" placeholder='{"mobile":"{phone}","code":"{code}"}' /></el-form-item>
        <el-form-item label="成功标识"><el-input v-model="form.successContains" placeholder="留空时按 HTTP 2xx 判断服务商受理" /></el-form-item>
        <el-form-item label="短信签名"><el-input v-model="form.sender" /></el-form-item>
        <el-form-item label="密钥环境变量" prop="secretEnv"><el-input v-model="form.secretEnv" placeholder="SMS_API_KEY" /></el-form-item>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存配置</el-button></template>
  </AdminDialog>
</template>
