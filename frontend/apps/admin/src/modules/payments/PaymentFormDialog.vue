<script setup lang="ts">
import { ref } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import { askReason } from "@/components/ReasonDialog";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useSettingsClose } from "../settings/use-settings-close";
import { channelName, paymentProviders, payTypes, savePaymentChannel } from "./api";
import type { PaymentChannel, PaymentDraft } from "./api";

const props = defineProps<{ channel: PaymentChannel; draft: PaymentDraft }>();
const emit = defineEmits<{ close: []; saved: [channels: PaymentChannel[]] }>();
const form = ref<PaymentDraft>({ ...props.draft, payTypes: [...props.draft.payTypes] });
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const urlRule = (required: boolean): FormRules<PaymentDraft>["gateway"] => [{ validator: (_rule, value: string, callback) => {
  if (form.value.provider !== "EPAY" || !required && !value.trim()) return callback();
  try { const url = new URL(value); callback(["https:", "http:"].includes(url.protocol) ? undefined : new Error("请填写 HTTP 或 HTTPS 地址")); }
  catch { callback(new Error("请填写完整的访问地址")); }
}, trigger: "blur" }];
const rules: FormRules<PaymentDraft> = {
  gateway: urlRule(true), notifyBaseUrl: urlRule(false), returnUrl: urlRule(false),
  merchantId: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "EPAY" && !value.trim() ? new Error("请填写易支付商户 ID") : undefined), trigger: "blur" }],
  secretEnv: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "EPAY" && !/^[A-Za-z_][A-Za-z0-9_]*$/.test(value.trim()) || value.trim() !== "" && !/^[A-Za-z_][A-Za-z0-9_]*$/.test(value.trim()) ? new Error("请填写有效环境变量名，如 EPAY_KEY") : undefined), trigger: "blur" }],
  payTypes: [{ validator: (_rule, value: string[], callback) => callback(form.value.provider === "EPAY" && value.length === 0 ? new Error("至少选择一种支付方式") : undefined), trigger: "change" }],
};
async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason(`配置支付通道：${channelName(props.channel.channel)}`);
    if (!reason) return;
    const next = await run(() => savePaymentChannel(props.channel.channel, form.value, reason), "支付通道已保存");
    if (next) await dialogRef.value?.close(() => emit("saved", next));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`配置${channelName(channel.channel)}`" width="min(620px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <el-form-item label="服务商"><el-select v-model="form.provider"><el-option v-for="(label, value) in paymentProviders" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <p v-if="form.provider === 'DEV_SANDBOX'" class="muted">开发沙箱仅供本机环境使用，订单会保留开发标记。</p>
      <template v-if="form.provider === 'EPAY'">
        <el-form-item label="网关地址" prop="gateway"><el-input v-model="form.gateway" placeholder="https://pay.example.com/" /><span class="muted">填写 submit.php 与 api.php 所在目录；生产环境要求 HTTPS。</span></el-form-item>
        <el-form-item label="支付方式" prop="payTypes"><el-checkbox-group v-model="form.payTypes"><el-checkbox v-for="(label, value) in payTypes" :key="value" :value="value">{{ label }}</el-checkbox></el-checkbox-group></el-form-item>
        <el-form-item label="通知公网地址" prop="notifyBaseUrl"><el-input v-model="form.notifyBaseUrl" placeholder="本服务可被支付平台访问的地址" /><span class="muted">留空时通过主动查询确认到账。</span></el-form-item>
        <el-form-item label="支付后返回页" prop="returnUrl"><el-input v-model="form.returnUrl" placeholder="留空使用内置提示页" /></el-form-item>
      </template>
      <template v-if="form.provider !== 'NONE'">
        <el-form-item label="状态"><el-select v-model="form.status"><el-option value="ACTIVE" label="启用" /><el-option value="DISABLED" label="停用" /></el-select></el-form-item>
        <el-form-item :label="form.provider === 'EPAY' ? '商户 ID（pid）' : '商户号'" prop="merchantId"><el-input v-model="form.merchantId" /></el-form-item>
        <el-form-item label="商户密钥环境变量" prop="secretEnv"><el-input v-model="form.secretEnv" placeholder="EPAY_KEY" /><span class="muted">只填写变量名，密钥值由后端环境提供。</span></el-form-item>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存配置</el-button></template>
  </AdminDialog>
</template>
