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
  try { const url = new URL(value); callback(["https:", "http:"].includes(url.protocol) ? undefined : new Error("请填写服务商提供的完整访问地址")); }
  catch { callback(new Error("请填写完整的访问地址")); }
}, trigger: "blur" }];
const rules: FormRules<PaymentDraft> = {
  gateway: urlRule(true), notifyBaseUrl: urlRule(false), returnUrl: urlRule(false),
  merchantId: [{ validator: (_rule, value: string, callback) => callback(form.value.provider === "EPAY" && !value.trim() ? new Error("请填写易支付商户号") : undefined), trigger: "blur" }],
  secret: [{ validator: (_rule, value: string, callback) => {
    if (form.value.provider !== "EPAY") return callback();
    const canKeep = props.channel.provider === "EPAY" && props.channel.secretConfigured
      && props.channel.merchantId === form.value.merchantId.trim();
    if (!value.trim() && !canKeep) return callback(new Error("首次配置或更换商户时请填写商户密钥"));
    callback(value.trim().length > 512 ? new Error("商户密钥不能超过 512 字") : undefined);
  }, trigger: "blur" }],
  payTypes: [{ validator: (_rule, value: string[], callback) => callback(form.value.provider === "EPAY" && value.length === 0 ? new Error("至少选择一种支付方式") : undefined), trigger: "change" }],
};
async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason(`配置支付通道：${channelName(props.channel.channel)}`);
    if (!reason) return;
    const next = await run(() => savePaymentChannel(props.channel.channel, form.value, reason), "支付通道已保存");
    if (next) {
      form.value.secret = "";
      await dialogRef.value?.close(() => emit("saved", next));
    }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`配置${channelName(channel.channel)}`" width="min(740px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <section class="form-section">
        <h3>通道设置</h3>
        <div class="form-grid">
          <el-form-item label="支付服务"><el-select v-model="form.provider"><el-option v-for="(label, value) in paymentProviders" :key="value" :value="value" :label="label" /></el-select></el-form-item>
          <el-form-item v-if="form.provider !== 'NONE'" label="启用状态"><el-select v-model="form.status"><el-option value="ACTIVE" label="启用" /><el-option value="DISABLED" label="停用" /></el-select></el-form-item>
        </div>
        <p v-if="form.provider === 'DEV_SANDBOX'" class="form-note">开发沙箱仅供本机环境使用，订单会保留开发标记。</p>
        <el-alert v-if="form.provider !== 'EPAY' && channel.secretConfigured" type="warning" :closable="false" show-icon title="保存后会清除原商户密钥，再次启用易支付时需重新填写。" />
      </section>
      <section v-if="form.provider !== 'NONE'" class="form-section">
        <h3>商户信息</h3>
        <div class="form-grid">
          <el-form-item label="商户号" prop="merchantId"><el-input v-model="form.merchantId" placeholder="填写支付服务商提供的商户号" /></el-form-item>
          <el-form-item v-if="form.provider === 'EPAY'" label="商户密钥" prop="secret">
            <el-input v-model="form.secret" type="password" show-password autocomplete="new-password" :maxlength="512" :placeholder="channel.secretConfigured ? '留空保留已配置密钥' : '请输入商户密钥'" />
            <span class="form-hint">密钥在服务端加密保存，不会回显。{{ channel.secretConfigured ? '更换商户号时需要重新填写。' : '首次配置或迁移旧配置时请填写。' }}</span>
          </el-form-item>
          <el-form-item v-if="form.provider === 'EPAY'" label="支持的支付方式" prop="payTypes" class="form-field-wide"><el-checkbox-group v-model="form.payTypes"><el-checkbox v-for="(label, value) in payTypes" :key="value" :value="value">{{ label }}</el-checkbox></el-checkbox-group></el-form-item>
        </div>
      </section>
      <template v-if="form.provider === 'EPAY'">
        <section class="form-section">
          <h3>连接设置</h3>
          <div class="form-grid">
            <el-form-item label="支付网关地址" prop="gateway" class="form-field-wide"><el-input v-model="form.gateway" placeholder="填写支付服务商提供的网关根地址" /><span class="form-hint">生产环境要求安全连接。</span></el-form-item>
            <el-form-item label="到账通知地址" prop="notifyBaseUrl"><el-input v-model="form.notifyBaseUrl" placeholder="支付平台可访问的本服务地址" /><span class="form-hint">留空时通过主动查询确认到账。</span></el-form-item>
            <el-form-item label="支付完成返回页" prop="returnUrl"><el-input v-model="form.returnUrl" placeholder="留空使用内置提示页" /></el-form-item>
          </div>
        </section>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存配置</el-button></template>
  </AdminDialog>
</template>
