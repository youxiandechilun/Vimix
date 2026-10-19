<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { onBeforeRouteLeave } from "vue-router";
import { ElMessageBox } from "element-plus";
import type { FormInstance, FormRules } from "element-plus";
import { run } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { useBeforeUnload } from "@/composables/use-before-unload";
import { getAccess, updatePolicy } from "@/modules/access/api";
import type { PolicyRow } from "@/modules/access/types";

const { data, loading, error, reload } = useResource(getAccess);
const form = ref<PolicyRow>({ codeLength: 6, ttlSeconds: 300, resendSeconds: 60, maxAttempts: 5 });
const original = ref("");
const formRef = ref<FormInstance>();
const saving = ref(false);
const dirty = computed(() => original.value !== "" && JSON.stringify(form.value) !== original.value);
useBeforeUnload(() => dirty.value || saving.value);
const integerRule = (min: number, max?: number): FormRules<PolicyRow>["codeLength"] => [{
  validator: (_rule, value: number, callback) => callback(Number.isInteger(value) && value >= min && (max === undefined || value <= max) ? undefined : new Error(max === undefined ? `请填写不小于 ${min} 的整数` : `请填写 ${min} 至 ${max} 的整数`)), trigger: "change",
}];
const rules: FormRules<PolicyRow> = { codeLength: integerRule(4, 8), ttlSeconds: integerRule(60), resendSeconds: integerRule(10), maxAttempts: integerRule(1, 10) };

async function allowDiscard(): Promise<boolean> {
  if (saving.value) return false;
  if (!dirty.value) return true;
  try { await ElMessageBox.confirm("验证码策略尚未保存，继续将丢弃本次修改。", "放弃修改", { confirmButtonText: "放弃修改", cancelButtonText: "继续编辑", type: "warning" }); return true; }
  catch { return false; }
}
async function load(): Promise<void> {
  if (!await allowDiscard()) return;
  await reload();
  if (!error.value && data.value) { form.value = { ...data.value.policy }; original.value = JSON.stringify(form.value); }
}
onMounted(load);
onBeforeRouteLeave(allowDiscard);

async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason("修改验证码策略");
    if (!reason) return;
    const next = await run(() => updatePolicy({ ...form.value }, reason), "验证码策略已保存");
    if (next) { data.value = next; form.value = { ...next.policy }; original.value = JSON.stringify(form.value); }
  } finally { saving.value = false; }
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>验证码策略</h2><el-button :loading="loading" :disabled="saving" @click="load">刷新</el-button></div>
    <PageState :loading="loading" :error="error" @retry="load">
      <el-form v-if="data" ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving" style="max-width: 520px">
        <el-form-item label="验证码位数" prop="codeLength"><el-input-number v-model="form.codeLength" :min="4" :max="8" :precision="0" /></el-form-item>
        <el-form-item label="有效期（秒）" prop="ttlSeconds"><el-input-number v-model="form.ttlSeconds" :min="60" :precision="0" /></el-form-item>
        <el-form-item label="重发间隔（秒）" prop="resendSeconds"><el-input-number v-model="form.resendSeconds" :min="10" :precision="0" /></el-form-item>
        <el-form-item label="最大尝试次数" prop="maxAttempts"><el-input-number v-model="form.maxAttempts" :min="1" :max="10" :precision="0" /></el-form-item>
        <el-button type="primary" :loading="saving" :disabled="!dirty" @click="save">保存策略</el-button>
      </el-form>
    </PageState>
  </div>
</template>
