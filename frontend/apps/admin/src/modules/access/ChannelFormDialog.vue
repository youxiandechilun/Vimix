<script setup lang="ts">
import { computed, ref } from "vue";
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
import SmsRequestEditor from "./sms/SmsRequestEditor.vue";
import { readSmsTemplate, replaceSmsGatewayBase, smsGatewayBase } from "./sms/sms-template";

const props = defineProps<{ channel: ChannelRow; draft: ChannelDraft }>();
const emit = defineEmits<{ close: []; saved: [config: AccessConfig] }>();
const form = ref<ChannelDraft>({ ...props.draft });
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const smsEditor = ref<{ validate: () => boolean }>();
const isCustomRequest = ref(!readSmsTemplate(form.value.method, form.value.contentType, form.value.body, form.value.headers, form.value.url).supported);
const gatewayBase = computed({ get: () => smsGatewayBase(form.value.url), set: (value: string) => { form.value.url = replaceSmsGatewayBase(value, form.value.url); } });
const mailServices = [
  { value: "qq", label: "QQ 邮箱", host: "smtp.qq.com", port: 465, security: "SSL" },
  { value: "163", label: "网易邮箱（163）", host: "smtp.163.com", port: 465, security: "SSL" },
  { value: "126", label: "网易邮箱（126）", host: "smtp.126.com", port: 465, security: "SSL" },
  { value: "gmail", label: "谷歌邮箱", host: "smtp.gmail.com", port: 465, security: "SSL" },
  { value: "outlook", label: "微软邮箱", host: "smtp.office365.com", port: 587, security: "STARTTLS" },
];
const mailService = ref(mailServices.find((service) => service.host === form.value.host.toLowerCase() && service.port === form.value.port && service.security === form.value.security)?.value ?? "custom");
function chooseMailService(value: string): void {
  mailService.value = value;
  const service = mailServices.find((item) => item.value === value);
  if (service) Object.assign(form.value, { host: service.host, port: service.port, security: service.security });
}
const credentials = computed(() => {
  const value = props.channel.channel === "EMAIL" ? "SMTP_PASSWORD" : "SMS_API_KEY";
  const choices = [{ value: "", label: "暂不绑定凭据" }, { value, label: props.channel.channel === "EMAIL" ? "邮件服务凭据" : "短信服务凭据" }];
  if (props.channel.secretEnv && props.channel.secretEnv !== value) choices.push({ value: props.channel.secretEnv, label: "当前已绑定凭据" });
  return choices;
});
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const rules: FormRules<ChannelDraft> = {
  host: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "SMTP" && !value.trim() ? new Error("请填写邮箱服务器地址") : undefined), trigger: "blur" }],
  port: [{ validator: (_rule, value: number, callback) => callback(form.value.provider !== "SMTP" || Number.isInteger(value) && value >= 1 && value <= 65535 ? undefined : new Error("请填写 1 至 65535 的连接端口")), trigger: "change" }],
  sender: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "SMTP" && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value.trim()) ? new Error("请填写有效的发件邮箱") : undefined), trigger: "blur" }],
  secretEnv: [{ pattern: /^[A-Za-z_][A-Za-z0-9_]*$/, message: "当前凭据绑定无效，请重新选择服务凭据", trigger: "change" }],
  url: [{ validator: (_rule, value: string, callback) => {
    if (form.value.provider !== "HTTP_SMS") return callback();
    try { const url = new URL(value); callback(["https:", "http:"].includes(url.protocol) ? undefined : new Error("请填写服务商提供的完整访问地址")); }
    catch { callback(new Error("请填写完整网关地址")); }
  }, trigger: "blur" }],
  headers: [{ validator: (_rule, value: string, callback) => {
    if (value === form.value.originalHeadersText) return callback();
    try { parseHeaders(value); callback(); } catch { callback(new Error("请检查访问验证设置中的请求头名称和内容")); }
  }, trigger: "blur" }],
};

async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  if (form.value.provider === "HTTP_SMS" && smsEditor.value?.validate() === false) return;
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
  <AdminDialog ref="dialogRef" :title="`配置${channel.channel === 'EMAIL' ? '邮件' : '短信'}通道`" width="min(760px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <section class="form-section">
        <h3>通道设置</h3>
        <div class="form-grid"><el-form-item label="发送服务" prop="provider"><el-select v-model="form.provider" aria-label="发送服务">
          <el-option value="NONE" label="暂不配置" /><el-option value="DEV_MAILBOX" label="本机开发信箱" />
          <el-option v-if="channel.channel === 'EMAIL'" value="SMTP" label="邮箱发送服务" /><el-option v-else value="HTTP_SMS" label="短信发送服务" />
        </el-select></el-form-item></div>
        <p v-if="form.provider === 'DEV_MAILBOX'" class="form-hint">仅限本机开发环境，消息记录在开发信箱中，不会实际发送。</p>
      </section>
      <template v-if="form.provider === 'SMTP'">
        <section class="form-section">
          <h3>发件信息</h3>
          <div class="form-grid">
            <el-form-item label="邮箱服务"><el-select :model-value="mailService" @update:model-value="chooseMailService(String($event))"><el-option v-for="service in mailServices" :key="service.value" :value="service.value" :label="service.label" /><el-option value="custom" label="其他邮箱服务" /></el-select></el-form-item>
            <el-form-item label="发件人名称"><el-input v-model="form.fromName" placeholder="收件人看到的名称" /></el-form-item>
            <el-form-item label="发件账号"><el-input v-model="form.username" autocomplete="off" placeholder="通常为完整邮箱地址" /></el-form-item>
            <el-form-item label="发件邮箱" prop="sender"><el-input v-model="form.sender" placeholder="例如 noreply@example.com" /></el-form-item>
          </div>
        </section>
        <section v-if="mailService === 'custom'" class="form-section">
          <h3>连接设置</h3>
          <div class="form-grid">
            <el-form-item label="邮箱服务器地址" prop="host" class="form-field-wide"><el-input v-model="form.host" placeholder="填写邮箱服务商提供的服务器地址" /></el-form-item>
            <el-form-item label="连接端口" prop="port"><el-input-number v-model="form.port" :min="1" :max="65535" :precision="0" /></el-form-item>
            <el-form-item label="连接安全"><el-select v-model="form.security"><el-option value="SSL" label="全程加密（推荐）" /><el-option value="STARTTLS" label="连接后加密" /><el-option value="NONE" label="不加密" /><el-option v-if="!['SSL', 'STARTTLS', 'NONE'].includes(form.security)" :value="form.security" label="当前自定义连接方式" /></el-select></el-form-item>
          </div>
        </section>
      </template>
      <template v-else-if="form.provider === 'HTTP_SMS'">
        <section class="form-section">
          <h3>短信信息</h3>
          <div class="form-grid"><el-form-item label="短信签名"><el-input v-model="form.sender" placeholder="填写服务商审核通过的签名" /></el-form-item><el-form-item label="发送成功标识"><el-input v-model="form.successContains" placeholder="留空时按服务商受理状态判断" /></el-form-item></div>
        </section>
        <section class="form-section">
          <h3>连接设置</h3>
          <el-form-item v-if="!isCustomRequest" label="短信服务地址" prop="url"><el-input v-model="gatewayBase" placeholder="填写短信服务商提供的发送地址" /><span class="form-hint">生产环境要求安全连接，地址参数在下方逐项配置。</span></el-form-item>
          <SmsRequestEditor ref="smsEditor" v-model:method="form.method" v-model:content-type="form.contentType" v-model:body="form.body" v-model:headers="form.headers" v-model:url="form.url" :disabled="saving" @replaced="isCustomRequest = false" />
        </section>
      </template>
      <section v-if="form.provider === 'SMTP' || form.provider === 'HTTP_SMS'" class="form-section">
        <h3>服务凭据</h3>
        <div class="form-grid"><el-form-item label="使用的凭据" prop="secretEnv"><el-select v-model="form.secretEnv"><el-option v-for="credential in credentials" :key="credential.value" :value="credential.value" :label="credential.label" /></el-select></el-form-item></div>
        <p class="form-hint">凭据需要管理员预先在服务器配置；此处只绑定已有约定，不会保存或显示邮箱密码、授权码和短信密钥。</p>
      </section>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存配置</el-button></template>
  </AdminDialog>
</template>
