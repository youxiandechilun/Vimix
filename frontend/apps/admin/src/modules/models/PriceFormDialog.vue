<script setup lang="ts">
import { ref } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { points, run, time } from "@/api";
import { askReason } from "@/components/ReasonDialog";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { useSettingsClose } from "../settings/use-settings-close";
import { addModelPrice } from "./api";
import type { ModelView, PriceDraft, PriceInput } from "./types";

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
const { close } = useSettingsClose(() => JSON.stringify(form.value), () => saving.value, () => dialogRef.value?.close());
const rateRule: FormRules<PriceDraft>["rateOutput"] = [{ validator: (_rule, value: number, callback) => callback(Number.isFinite(value) && value >= 0 ? undefined : new Error("请填写非负费率，可为 0")), trigger: "change" }];
const rules: FormRules<PriceDraft> = {
  rateUncachedInput: rateRule, rateOutput: rateRule, rateCacheRead: rateRule, rateCacheWrite: rateRule,
  unitPrice: [{ validator: (_rule, value: number, callback) => callback(Number.isFinite(value) && value > 0 ? undefined : new Error("每成功单位积分必须大于 0")), trigger: "change" }],
  costEvidence: [{ required: true, whitespace: true, message: "请填写供应商价目、实测用量或测试记录等成本依据", trigger: "blur" }],
};

async function save(): Promise<void> {
  if (saving.value || !await formRef.value?.validate().catch(() => false)) return;
  saving.value = true;
  try {
    const reason = await askReason(`发布「${props.model.model.displayName}」价格新版本`, "新价格仅影响之后提交的任务，运行中的任务保留原价格。");
    if (!reason) return;
    const price = form.value;
    const input: PriceInput = props.model.model.kind === "TEXT"
      ? { rateUncachedInput: price.rateUncachedInput, rateOutput: price.rateOutput, rateCacheRead: price.rateCacheRead, rateCacheWrite: price.rateCacheWrite, costEvidence: price.costEvidence.trim(), reason }
      : { unitPricePointsDecimal: price.unitPrice, costEvidence: price.costEvidence.trim(), reason };
    const next = await run(() => addModelPrice(props.model.model.id, input), "价格新版本已发布");
    if (next) await dialogRef.value?.close(() => emit("saved", next));
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`发布价格 · ${model.model.displayName}`" width="min(620px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="saving">
      <section class="form-section">
        <h3>使用价格</h3>
        <div v-if="model.model.kind === 'TEXT'" class="form-grid">
          <el-form-item label="文字输入价格" prop="rateUncachedInput"><el-input-number v-model="form.rateUncachedInput" :min="0" :precision="12" /></el-form-item>
          <el-form-item label="文字输出价格" prop="rateOutput"><el-input-number v-model="form.rateOutput" :min="0" :precision="12" /></el-form-item>
          <el-form-item label="缓存读取价格" prop="rateCacheRead"><el-input-number v-model="form.rateCacheRead" :min="0" :precision="12" /></el-form-item>
          <el-form-item label="缓存写入价格" prop="rateCacheWrite"><el-input-number v-model="form.rateCacheWrite" :min="0" :precision="12" /></el-form-item>
          <p class="form-hint form-field-wide">以上价格单位为“积分 / 百万模型计量单位”。计量单位由服务商统计，不等于汉字字数。</p>
        </div>
        <el-form-item v-else :label="`每成功${model.model.kind === 'IMAGE' ? '张图片' : '条视频'}的积分`" prop="unitPrice"><el-input-number v-model="form.unitPrice" :min="0.000001" :precision="6" /></el-form-item>
      </section>
      <section class="form-section"><h3>发布依据</h3>
        <el-form-item label="成本说明" prop="costEvidence"><el-input v-model="form.costEvidence" type="textarea" :rows="3" placeholder="填写服务商价目、测试用量或其他成本记录" /></el-form-item>
      </section>
    </el-form>
    <h3>历史价格版本</h3>
    <el-table :data="model.prices" border row-key="id" max-height="240" empty-text="暂无历史价格，请发布首个版本">
      <el-table-column type="selection" fixed="left" width="48" />
      <el-table-column prop="versionNo" label="版本" width="75" />
      <el-table-column label="价格（积分）" min-width="250"><template #default="{ row }"><span v-if="row.unitPriceMicro !== null">{{ points(row.unitPriceMicro) }} / {{ model.model.kind === 'IMAGE' ? '张' : '条' }}</span><span v-else>输入 {{ row.rateUncachedInput }} · 输出 {{ row.rateOutput }}<br />缓存读取 {{ row.rateCacheRead }} · 写入 {{ row.rateCacheWrite }}</span></template></el-table-column>
      <el-table-column label="生效时间" width="180"><template #default="{ row }">{{ time(row.effectiveAt) }}</template></el-table-column>
    </el-table>
    <template #footer><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :loading="saving" @click="save">发布价格</el-button></template>
  </AdminDialog>
</template>
