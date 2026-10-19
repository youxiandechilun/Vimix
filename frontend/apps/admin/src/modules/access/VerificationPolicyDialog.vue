<script setup lang="ts">
import { computed, ref } from "vue";
import type { FormInstance, FormItemRule, FormRules } from "element-plus";
import { run } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { askReason } from "@/components/ReasonDialog";
import { useSettingsClose } from "../settings/use-settings-close";
import { updatePolicy } from "./api";
import type { AccessConfig, PolicyRow } from "./types";
import { policyDraft, policyDuration, policyFieldError, policyFromDraft } from "./verification-policy";
import type { VerificationPolicyDraft } from "./verification-policy";

const props = defineProps<{ policy: PolicyRow; method: "EMAIL" | "PHONE" }>();
const emit = defineEmits<{ close: []; saved: [config: AccessConfig] }>();
const form = ref(policyDraft(props.policy));
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const showExtraSeconds = ref(form.value.ttlExtraSeconds !== 0);
const title = computed(() => `${props.method === "EMAIL" ? "邮箱" : "手机号"}验证码规则`);
const sample = computed(() => "83692517".slice(0, form.value.codeLength).split(""));
const duration = computed(() => {
  if (policyFieldError("ttlMinutes", form.value) || policyFieldError("ttlExtraSeconds", form.value)) return "请填写有效期";
  const minutes = form.value.ttlMinutes;
  const extra = form.value.ttlExtraSeconds;
  return minutes === undefined || extra === undefined ? "请填写有效期" : policyDuration(minutes * 60 + extra);
});
const original = JSON.stringify(form.value);
const dirty = computed(() => JSON.stringify(form.value) !== original);
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const fieldRule = (field: keyof VerificationPolicyDraft): FormItemRule => ({
  validator: (_rule, _value, callback) => {
    const error = policyFieldError(field, form.value);
    callback(error ? new Error(error) : undefined);
  }, trigger: ["change", "blur"],
});
const rules: FormRules<VerificationPolicyDraft> = {
  codeLength: fieldRule("codeLength"), ttlMinutes: fieldRule("ttlMinutes"), ttlExtraSeconds: fieldRule("ttlExtraSeconds"),
  resendSeconds: fieldRule("resendSeconds"), maxAttempts: fieldRule("maxAttempts"),
};

async function save(): Promise<void> {
  if (saving.value) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false)) return;
    const reason = await askReason("修改验证码规则", "邮箱与手机号共用这些规则，保存后将同时影响两种验证码的发送与校验。");
    if (!reason) return;
    const next = await run(() => updatePolicy(policyFromDraft(form.value), reason), "验证码规则已保存");
    if (next) await dialogRef.value?.close(() => emit("saved", next));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="title" width="min(700px, calc(100vw - 32px))" :before-close="close"
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving" @closed="emit('close')">
    <el-alert title="邮箱与手机号共用同一组规则" description="从任一入口保存，都会同时应用到邮箱和手机号验证码。" type="info" :closable="false" show-icon />
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving" class="verification-form">
      <section class="form-section">
        <h3>验证码样式</h3>
        <div class="form-grid">
          <el-form-item label="验证码位数" prop="codeLength">
            <el-select v-model="form.codeLength" aria-label="验证码位数">
              <el-option v-for="length in [4, 5, 6, 7, 8]" :key="length" :label="`${length} 位数字`" :value="length" />
            </el-select>
          </el-form-item>
          <el-form-item label="验证码预览">
            <div class="preview-group">
              <div class="code-preview" role="img" :aria-label="`${form.codeLength} 位数字验证码样式示例`">
                <span v-for="(digit, index) in sample" :key="index" class="code-digit" aria-hidden="true">{{ digit }}</span>
              </div>
              <span class="field-hint">仅为样式示例，不能用于验证。</span>
            </div>
          </el-form-item>
        </div>
      </section>
      <section class="form-section">
        <h3>发送与校验</h3>
        <div class="form-grid">
          <el-form-item label="有效期（分钟）" prop="ttlMinutes">
            <el-input-number v-model="form.ttlMinutes" :controls="false" aria-label="验证码有效期分钟数" placeholder="例如：5" />
            <span class="field-hint">当前为 {{ duration }}。<el-button v-if="!showExtraSeconds" link type="primary" @click="showExtraSeconds = true">补充秒数</el-button></span>
          </el-form-item>
          <el-form-item v-if="showExtraSeconds" label="有效期补充秒数" prop="ttlExtraSeconds">
            <el-input-number v-model="form.ttlExtraSeconds" :controls="false" aria-label="有效期补充秒数" placeholder="0 至 59" />
            <span class="field-hint">不足 1 分钟的部分单独保留，填写 0 表示整分钟。</span>
          </el-form-item>
          <el-form-item label="再次发送间隔（秒）" prop="resendSeconds">
            <el-input-number v-model="form.resendSeconds" :controls="false" aria-label="再次发送间隔秒数" placeholder="例如：60" />
            <span class="field-hint">至少 10 秒，间隔内不能再次发送。</span>
          </el-form-item>
          <el-form-item label="最多输入错误次数" prop="maxAttempts">
            <el-input-number v-model="form.maxAttempts" :controls="false" aria-label="最多输入错误次数" placeholder="1 至 10" />
            <span class="field-hint">允许 1 至 10 次，达到后本次验证码失效。</span>
          </el-form-item>
        </div>
      </section>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" :disabled="!dirty" @click="save">保存规则</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.verification-form { margin-top: 20px; }
.verification-form :deep(.el-select), .verification-form :deep(.el-input-number) { width: 100%; }
.field-hint { display: block; width: 100%; margin-top: 6px; color: var(--vx-text-secondary); font-size: 13px; line-height: 1.6; }
.preview-group { min-width: 0; width: 100%; }
.code-preview { display: flex; flex-wrap: wrap; gap: 6px; }
.code-digit { display: grid; place-items: center; width: 28px; height: 32px; border: 1px solid var(--el-color-primary-light-7); border-radius: 4px; background: var(--el-color-primary-light-9); color: var(--vx-primary); font-size: 18px; line-height: 1; font-variant-numeric: tabular-nums; }
@media (max-width: 560px) { .field-hint { font-size: 14px; } }
</style>
