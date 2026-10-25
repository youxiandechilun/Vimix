<script setup lang="ts">
import { onScopeDispose, ref } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { ElMessage } from 'element-plus';
import { errorMessage, getToken, points, time } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { addModelPrice } from "./api";
import { createCatalogSubmissionGuard } from './catalog/use-catalog-import';
import type { ModelView, PriceDraft, PriceInput } from "./types";
import { modelPriceUnits, unitPriceLabels } from "./types";

const props = defineProps<{ model: ModelView }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const last = props.model.prices[0];
const form = ref<PriceDraft>({
  rateUncachedInput: Number(last?.rateUncachedInput ?? 0), rateOutput: Number(last?.rateOutput ?? 0),
  rateCacheRead: Number(last?.rateCacheRead ?? 0), rateCacheWrite: Number(last?.rateCacheWrite ?? 0),
  unitPrice: last?.unitPriceMicro ? Number(last.unitPriceMicro) / 1_000_000 : 1, costEvidence: "",
});
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const saving = ref(false);
const isClosing = ref(false);
const token = getToken();
const isActive = (): boolean => !isClosing.value && token === getToken();
const submission = createCatalogSubmissionGuard();
const unconfirmed = submission.unconfirmed;
const unconfirmedMessage = '价格提交结果未确认，请关闭后重新打开该模型的价格列表核对，避免重复发布';
onScopeDispose(() => { isClosing.value = true; });
async function close(): Promise<void> {
  if (!saving.value && !isClosing.value) { isClosing.value = true; await dialogRef.value?.close(); }
}
const rateRule: FormRules<PriceDraft>["rateOutput"] = [{ validator: (_rule, value: number, callback) => callback(Number.isFinite(value) && value >= 0 ? undefined : new Error("请填写非负费率，可为 0")), trigger: "change" }];
const rules: FormRules<PriceDraft> = {
  rateUncachedInput: rateRule, rateOutput: rateRule, rateCacheRead: rateRule, rateCacheWrite: rateRule,
  unitPrice: [{ validator: (_rule, value: number, callback) => callback(Number.isFinite(value) && value > 0 ? undefined : new Error("每成功单位积分必须大于 0")), trigger: "change" }],
  costEvidence: [{ required: true, whitespace: true, message: "请填写供应商价目、实测用量或测试记录等成本依据", trigger: "blur" }],
};

async function save(): Promise<void> {
  if (saving.value || unconfirmed.value || !isActive()) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false) || !isActive()) return;
    const reason = '管理后台发布模型价格';
    const price = form.value;
    const input: PriceInput = props.model.model.kind === "TEXT"
      ? { rateUncachedInput: price.rateUncachedInput, rateOutput: price.rateOutput, rateCacheRead: price.rateCacheRead, rateCacheWrite: price.rateCacheWrite, costEvidence: price.costEvidence.trim(), reason }
      : { unitPricePointsDecimal: price.unitPrice, costEvidence: price.costEvidence.trim(), reason };
    const next = await addModelPrice(props.model.model.id, input);
    if (!isActive()) return;
    ElMessage.success('价格新版本已发布');
    isClosing.value = true;
    await dialogRef.value?.close(() => emit("saved", next));
  } catch (cause: unknown) {
    if (!isActive()) return;
    submission.recordFailure(cause);
    ElMessage[unconfirmed.value ? 'warning' : 'error'](unconfirmed.value ? unconfirmedMessage : errorMessage(cause));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`发布价格 · ${model.model.displayName}`" width="min(620px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-alert v-if="unconfirmed" :title="unconfirmedMessage" type="warning" :closable="false" show-icon />
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving || unconfirmed || isClosing">
      <section class="form-section">
        <h3>{{ model.model.kind === 'TEXT' ? '使用价格（积分／百万 Token）' : '使用价格' }}</h3>
        <div v-if="model.model.kind === 'TEXT'" class="form-grid">
          <el-form-item label="文字输入价格" prop="rateUncachedInput"><el-input-number v-model="form.rateUncachedInput" :min="0" :precision="12" /></el-form-item>
          <el-form-item label="文字输出价格" prop="rateOutput"><el-input-number v-model="form.rateOutput" :min="0" :precision="12" /></el-form-item>
          <el-form-item label="缓存读取价格" prop="rateCacheRead"><el-input-number v-model="form.rateCacheRead" :min="0" :precision="12" /></el-form-item>
          <el-form-item label="缓存写入价格" prop="rateCacheWrite"><el-input-number v-model="form.rateCacheWrite" :min="0" :precision="12" /></el-form-item>
        </div>
        <el-form-item v-else :label="unitPriceLabels[model.model.kind]" prop="unitPrice"><el-input-number v-model="form.unitPrice" :min="0.000001" :precision="6" /></el-form-item>
        <p v-if="model.model.kind === 'TRANSCRIPTION'">转写按每次成功处理固定计价，音频时长受模型配置限制；转写后的文本分析另按文本模型用量计费。</p>
      </section>
      <section class="form-section"><h3>发布依据</h3>
        <el-form-item label="成本说明" prop="costEvidence"><el-input v-model="form.costEvidence" type="textarea" :rows="3" placeholder="填写服务商价目、测试用量或其他成本记录" /></el-form-item>
      </section>
    </el-form>
    <h3>历史价格版本</h3>
    <el-table :data="model.prices" border row-key="id" max-height="240" empty-text="暂无历史价格，请发布首个版本">
      <el-table-column type="selection" fixed="left" width="48" />
      <el-table-column prop="versionNo" label="版本" width="75" />
      <el-table-column label="价格（积分）" min-width="250"><template #default="{ row }"><span v-if="row.unitPriceMicro !== null">{{ points(row.unitPriceMicro) }} / {{ modelPriceUnits[model.model.kind] }}</span><span v-else>输入 {{ row.rateUncachedInput }} · 输出 {{ row.rateOutput }}<br />缓存读取 {{ row.rateCacheRead }} · 写入 {{ row.rateCacheWrite }}</span></template></el-table-column>
      <el-table-column label="生效时间" width="180"><template #default="{ row }">{{ time(row.effectiveAt) }}</template></el-table-column>
    </el-table>
    <template #footer><el-button :disabled="saving || isClosing" @click="close">{{ unconfirmed ? '关闭并核对价格' : '取消' }}</el-button><el-button type="primary" :disabled="unconfirmed || isClosing" :loading="saving" @click="save">发布价格</el-button></template>
  </AdminDialog>
</template>
