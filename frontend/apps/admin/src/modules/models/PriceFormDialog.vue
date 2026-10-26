<script setup lang="ts">
import { computed, onScopeDispose, ref } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { ElMessage } from 'element-plus';
import { errorMessage, getToken, points, time } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { addModelPrice } from "./api";
import { createCatalogSubmissionGuard } from './catalog/use-catalog-import';
import type { ModelView, PriceDraft, PriceInput } from "./types";
import { modelPriceUnits } from "./types";
import { allowsFreeLocalSpeech, unitPriceIssue } from "./local-speech-price";

const props = defineProps<{ model: ModelView }>();
const emit = defineEmits<{ close: []; saved: [model: ModelView] }>();
const last = props.model.prices[0];
const form = ref<PriceDraft>({
  rateUncachedInput: Number(last?.rateUncachedInput ?? 0), rateOutput: Number(last?.rateOutput ?? 0),
  rateCacheRead: Number(last?.rateCacheRead ?? 0), rateCacheWrite: Number(last?.rateCacheWrite ?? 0),
  unitPrice: last?.unitPriceMicro != null ? Number(last.unitPriceMicro) / 1_000_000 : 1,
});
const allowsZeroPrice = computed(() => allowsFreeLocalSpeech(props.model.model));
const rateFields = [
  { key: 'rateUncachedInput', label: '文字输入' }, { key: 'rateOutput', label: '文字输出' },
  { key: 'rateCacheRead', label: '缓存读取' }, { key: 'rateCacheWrite', label: '缓存写入' },
] as const;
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
  unitPrice: [{ validator: (_rule, value: number, callback) => {
    const issue = unitPriceIssue(props.model.model, value);
    callback(issue ? new Error(issue) : undefined);
  }, trigger: "change" }],
};

async function save(): Promise<void> {
  if (saving.value || unconfirmed.value || !isActive()) return;
  saving.value = true;
  try {
    if (!await formRef.value?.validate().catch(() => false) || !isActive()) return;
    const reason = '管理后台发布模型价格';
    const price = form.value;
    const input: PriceInput = props.model.model.kind === "TEXT"
      ? { rateUncachedInput: price.rateUncachedInput, rateOutput: price.rateOutput, rateCacheRead: price.rateCacheRead, rateCacheWrite: price.rateCacheWrite, reason }
      : { unitPricePointsDecimal: price.unitPrice, reason };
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
  <AdminDialog ref="dialogRef" :title="`配置价格 · ${model.model.displayName}`" :width="model.model.kind === 'TEXT' ? 'min(760px, calc(100vw - 32px))' : 'min(560px, calc(100vw - 32px))'" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <div class="price-editor">
    <el-alert v-if="unconfirmed" :title="unconfirmedMessage" type="warning" :closable="false" show-icon />
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving || unconfirmed || isClosing">
      <section class="price-section" aria-labelledby="price-settings-heading">
        <div class="price-section-head"><h3 id="price-settings-heading">单价设置</h3><span>积分／{{ modelPriceUnits[model.model.kind] }}</span></div>
        <table v-if="model.model.kind === 'TEXT'" class="rate-table">
          <thead><tr><th scope="col">计费项目</th><th scope="col" class="rate-value">单价</th></tr></thead>
          <tbody><tr v-for="field in rateFields" :key="field.key">
            <th scope="row">{{ field.label }}</th>
            <td class="rate-value"><el-form-item :prop="field.key"><el-input-number v-model="form[field.key]" :aria-label="`${field.label}单价，积分／百万 Token`" :min="0" :controls="false" /></el-form-item></td>
          </tr></tbody>
        </table>
        <div v-else class="unit-price-row">
          <label for="model-unit-price">{{ model.model.kind === 'IMAGE' ? '每成功生成一张图片' : model.model.kind === 'VIDEO' ? '每成功生成一条视频' : model.model.kind === 'SPEECH' ? '每成功生成一段配音' : '每成功转写一次' }}</label>
          <el-form-item prop="unitPrice"><el-input-number id="model-unit-price" v-model="form.unitPrice" :min="allowsZeroPrice ? 0 : 0.000001" :controls="false" /></el-form-item>
        </div>
        <p v-if="model.model.kind === 'TRANSCRIPTION'" class="price-note">音频时长受模型配置限制；转写后的文本分析另按文本模型用量计费。</p>
        <p v-else-if="model.model.kind === 'SPEECH'" class="price-note">单段最多 4096 字；成功交付音频后结算，未交付时释放预占积分。<template v-if="allowsZeroPrice">本机配音服务可设置为 0 积分。</template></p>
      </section>
    </el-form>
    <section class="price-section price-history" aria-labelledby="price-history-heading">
      <div class="price-section-head"><h3 id="price-history-heading">历史价格</h3><span>{{ model.prices.length }} 个版本</span></div>
      <el-table :data="model.prices" row-key="id" max-height="240" empty-text="暂无历史价格">
        <el-table-column label="版本" width="65" align="center"><template #default="{ row }">v{{ row.versionNo }}</template></el-table-column>
        <template v-if="model.model.kind === 'TEXT'">
          <el-table-column v-for="field in rateFields" :key="field.key" :prop="field.key" :label="field.label" min-width="105" align="right" />
        </template>
        <el-table-column v-else label="单价（积分）" min-width="120" align="right"><template #default="{ row }">{{ points(row.unitPriceMicro) }}</template></el-table-column>
        <el-table-column label="生效时间" width="180"><template #default="{ row }">{{ time(row.effectiveAt) }}</template></el-table-column>
      </el-table>
    </section>
    </div>
    <template #footer><el-button :disabled="saving || isClosing" @click="close">{{ unconfirmed ? '关闭并核对价格' : '取消' }}</el-button><el-button type="primary" :disabled="unconfirmed || isClosing" :loading="saving" @click="save">发布价格</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.price-editor { display: grid; gap: 24px; }
.price-section { min-width: 0; }
.price-section-head { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.price-section-head h3 { margin: 0; color: var(--el-text-color-primary); font-size: 15px; font-weight: 600; }
.price-section-head span, .price-note { color: var(--vx-text-secondary); font-size: 12px; }
.rate-table { width: 100%; border-collapse: collapse; table-layout: fixed; }
.rate-table th, .rate-table td { padding: 10px 12px; border-bottom: 1px solid var(--el-border-color-lighter); }
.rate-table th { text-align: left; font-weight: 400; }
.rate-table thead th { background: var(--el-fill-color-light); color: var(--el-text-color-regular); font-size: 13px; font-weight: 500; }
.rate-table .rate-value { width: 56%; text-align: right; }
.price-editor :deep(.el-form-item) { margin-bottom: 0; }
.price-editor :deep(.el-form-item__error) { position: static; padding-top: 6px; text-align: left; }
.price-editor :deep(.el-input-number .el-input__inner) { text-align: right; font-variant-numeric: tabular-nums; }
.rate-value :deep(.el-input-number) { max-width: 260px; margin-left: auto; }
.unit-price-row { display: grid; grid-template-columns: 1fr minmax(120px, 200px); align-items: center; gap: 16px; padding: 16px 0; border-block: 1px solid var(--el-border-color-lighter); }
.unit-price-row label { color: var(--el-text-color-regular); }
.price-note { margin: 8px 0 0; line-height: 1.7; }
.price-history :deep(.el-table .cell) { font-variant-numeric: tabular-nums; }
@media (max-width: 560px) {
  .unit-price-row { grid-template-columns: minmax(0, 1fr); gap: 8px; }
  .rate-table th, .rate-table td { padding: 10px 8px; }
  .rate-table .rate-value { width: 60%; }
}
</style>
