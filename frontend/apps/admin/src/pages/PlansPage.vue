<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { computed, onMounted, onScopeDispose, ref, watch } from "vue";
import { ElMessage, type FormInstance, type FormRules } from "element-plus";
import { bytes, money, points, run } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { listingApi } from "./listing/api";
import { useEditorClose } from "./listing/use-editor-close";
import { createProductCode, planColors, planPeriods, productCurrencyName } from "./listing/product-form";
import type { PlanDraft, PlanVersion } from "./listing/types";
import DeleteRecordDialog from "@/components/deletion/DeleteRecordDialog.vue";

const mb = 1024 * 1024;
const { data, loading, error, reload } = useResource(listingApi.plans);
const keyword = ref("");
const appliedKeyword = ref("");
const page = ref(1);
const pageSize = ref(20);
const filtered = computed(() => (data.value ?? []).filter((p) => !appliedKeyword.value || p.planName.includes(appliedKeyword.value)));
const plans = computed(() => filtered.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value));
watch(() => [filtered.value.length, pageSize.value] as const, ([count, size]) => { page.value = Math.min(page.value, Math.max(1, Math.ceil(count / size))); });
const open = ref(false);
const busy = ref(false);
const editingId = ref<number | null>(null);
const deleting = ref<PlanVersion | null>(null);
let isAlive = true;
onScopeDispose(() => { isAlive = false; });
const formRef = ref<FormInstance>();
function defaults(): PlanDraft {
  return { planId: null, code: createProductCode("plan"), name: "", levelRank: 10, badgeColor: "#c98a12", priceYuan: 0, currency: "CNY", periodDays: 30,
    creatorLimit: 10, assetImageLimit: 200, assetVideoLimit: 50, assetAudioLimit: 50, assetTextLimit: 200, maxImageMb: 20,
    maxVideoMb: 500, maxAudioMb: 50, maxVideoSeconds: 300, maxAudioSeconds: 600, storageGb: 10, workRetentionDays: 30,
    workPermanent: false, recoveryDays: 30, cycleGrantPoints: 1000, purchasable: true };
}
const form = ref<PlanDraft>(defaults());
const selectedColor = computed({ get: () => form.value.badgeColor ?? planColors[0].value, set: (value: string) => { form.value.badgeColor = value; } });
const isCustomPeriod = ref(false);
const periodChoice = computed<number | "custom">({
  get: () => isCustomPeriod.value ? "custom" : form.value.periodDays,
  set: (value) => { isCustomPeriod.value = value === "custom"; if (typeof value === "number") form.value.periodDays = value; },
});
const snapshot = ref("");
const { closeEditor, afterClosed } = useEditorClose(() => open.value, () => busy.value, () => JSON.stringify(form.value) !== snapshot.value, () => { open.value = false; });
const integer = (minimum: number, maximum = 2_147_483_647) => ({ validator: (_rule: unknown, value: unknown, done: (error?: Error) => void) => {
  if (typeof value !== "number" || !Number.isSafeInteger(value)) done(new Error("请输入有效的整数"));
  else if (value < minimum) done(new Error(`请输入不小于 ${minimum} 的整数`));
  else if (value > maximum) done(new Error("数值过大，请调整后重试"));
  else done();
}, trigger: "blur" });
const decimal = (minimum: number, maximum: number) => ({ type: "number" as const, required: true, min: minimum, max: maximum, message: minimum > 0 ? "请输入大于 0 的有效数值" : "请输入大于或等于 0 的有效数值", trigger: "blur" });
const rules: FormRules<PlanDraft> = {
  name: [{ required: true, whitespace: true, message: "请输入套餐名称", trigger: "blur" }, { max: 64, message: "套餐名称最多 64 个字符", trigger: "blur" }],
  levelRank: [integer(0)],
  priceYuan: [decimal(0, Number.MAX_SAFE_INTEGER / 100)], storageGb: [decimal(0, Number.MAX_SAFE_INTEGER / 1024 / mb)], periodDays: [integer(1)], creatorLimit: [integer(0)],
  assetImageLimit: [integer(0)], assetVideoLimit: [integer(0)], assetAudioLimit: [integer(0)], assetTextLimit: [integer(0)],
  maxImageMb: [decimal(1 / mb, Number.MAX_SAFE_INTEGER / mb)], maxVideoMb: [decimal(1 / mb, Number.MAX_SAFE_INTEGER / mb)], maxAudioMb: [decimal(1 / mb, Number.MAX_SAFE_INTEGER / mb)], maxVideoSeconds: [integer(1)], maxAudioSeconds: [integer(1)],
  workRetentionDays: [{ validator: (_rule: unknown, value: unknown, done: (error?: Error) => void) => form.value.workPermanent ? done() : integer(1).validator(_rule, value, done), trigger: "blur" }], recoveryDays: [integer(0)], cycleGrantPoints: [integer(0, Math.floor(Number.MAX_SAFE_INTEGER / 1_000_000))],
};
function search(): void { appliedKeyword.value = keyword.value.trim(); page.value = 1; }
function reset(): void { keyword.value = ""; search(); }
onMounted(reload);
async function edit(selected: PlanVersion | null): Promise<void> {
  if (busy.value) return;
  let p = selected;
  if (selected) {
    busy.value = true;
    editingId.value = selected.id;
    try {
      await reload();
      if (!isAlive || error.value) return;
      p = data.value?.find((version) => version.id === selected.id) ?? null;
      if (!p) { ElMessage.warning("该套餐版本已不存在，请刷新列表后重试"); return; }
    } finally { busy.value = false; editingId.value = null; }
  }
  if (!isAlive) return;
  form.value = p ? { planId: p.planId, code: p.planCode, name: p.planName, levelRank: p.levelRank, badgeColor: p.badgeColor, priceYuan: p.priceMinor / 100,
    currency: p.currency, periodDays: p.periodDays, creatorLimit: p.creatorLimit, assetImageLimit: p.assetImageLimit,
    assetVideoLimit: p.assetVideoLimit, assetAudioLimit: p.assetAudioLimit, assetTextLimit: p.assetTextLimit,
    maxImageMb: p.maxImageBytes / mb, maxVideoMb: p.maxVideoBytes / mb, maxAudioMb: p.maxAudioBytes / mb,
    maxVideoSeconds: p.maxVideoSeconds, maxAudioSeconds: p.maxAudioSeconds, storageGb: p.storageBytes / mb / 1024,
    workRetentionDays: p.workRetentionDays ?? 7, workPermanent: p.workPermanent, recoveryDays: p.recoveryDays,
    cycleGrantPoints: Number(p.cycleGrantMicro) / 1_000_000, purchasable: p.purchasable } : defaults();
  isCustomPeriod.value = !planPeriods.some((period) => period.value === form.value.periodDays);
  snapshot.value = JSON.stringify(form.value);
  formRef.value?.clearValidate();
  open.value = true;
}
async function save(): Promise<void> {
  if (busy.value || !await formRef.value?.validate().catch(() => false)) return;
  busy.value = true;
  try {
    const draft = { ...form.value };
    const reason = await askReason(draft.planId ? `发布「${draft.name}」新版本` : "新建套餐", "发布后用于后续购买，已购买权益保留原版本快照。请填写变更原因");
    if (!reason) return;
    if (await run(() => listingApi.savePlan(draft, reason), "套餐版本已发布")) { open.value = false; await reload(); }
  } finally { busy.value = false; }
}
async function toggle(p: PlanVersion): Promise<void> {
  if (busy.value || p.isBase) return;
  busy.value = true;
  try {
    const reason = await askReason(p.enabled ? `停用「${p.planName}」第 ${p.versionNo} 版` : `启用「${p.planName}」第 ${p.versionNo} 版`);
    if (!reason) return;
    if (await run(() => listingApi.planEnabled(p.id, !p.enabled, reason), "套餐状态已更新")) await reload();
  } finally { busy.value = false; }
}
function removeVersion(reason: string): Promise<void> {
  if (!deleting.value) return Promise.reject(new Error("未选择套餐版本"));
  return listingApi.deletePlanVersion(deleting.value.id, reason);
}
async function deleted(): Promise<void> {
  deleting.value = null;
  clearSelection();
  await reload();
}
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => plans.value);
</script>
<template>
  <div class="page">
    <div class="page-head"><h2>会员套餐</h2><div class="toolbar"><el-button :loading="loading" :disabled="busy" @click="reload">刷新</el-button><el-button type="primary" :disabled="busy" @click="edit(null)">新建套餐</el-button></div></div>
    <el-form inline class="filter-bar" @submit.prevent="search"><el-form-item label="套餐名称"><el-input v-model="keyword" placeholder="请输入套餐名称" clearable /></el-form-item><el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item></el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload"><TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="plans" border row-key="id" empty-text="暂无符合条件的套餐" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
      <el-table-column label="套餐" min-width="140"><template #default="{ row }">{{ row.planName }} <span class="muted">第 {{ row.versionNo }} 版</span>
        <el-tag v-if="row.isBase" size="small" class="dev-tag">基础</el-tag></template></el-table-column>
      <el-table-column label="价格" width="130"><template #default="{ row }">{{ money(row.priceMinor, row.currency) }} / {{ row.periodDays }} 天</template></el-table-column>
      <el-table-column label="博主" width="70" prop="creatorLimit" />
      <el-table-column label="存储" width="90"><template #default="{ row }">{{ bytes(row.storageBytes) }}</template></el-table-column>
      <el-table-column label="作品保留" width="140"><template #default="{ row }">{{ row.workPermanent ? "永久" : `${row.workRetentionDays} 天` }}＋{{ row.recoveryDays }} 天恢复</template></el-table-column>
      <el-table-column label="周期赠送" width="110"><template #default="{ row }">{{ points(row.cycleGrantMicro, 0) }}</template></el-table-column>
      <el-table-column label="可购买" width="80"><template #default="{ row }">{{ row.purchasable ? "是" : "否" }}</template></el-table-column>
      <el-table-column label="状态" width="80"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? "启用" : "停用" }}</el-tag></template></el-table-column>
      <el-table-column label="操作" fixed="right" width="250"><template #default="{ row }">
        <el-button link type="primary" :disabled="busy || deleting !== null" :loading="editingId === row.id" @click="edit(row)">发布新版本</el-button>
        <el-button v-if="!row.isBase" link :type="row.enabled ? 'danger' : 'success'" :disabled="busy || deleting !== null" @click="toggle(row)">{{ row.enabled ? "停用" : "启用" }}</el-button>
        <el-button link type="danger" aria-haspopup="dialog" :aria-label="`删除套餐${row.planName}第${row.versionNo}版`" :disabled="busy || deleting !== null || loading" @click="deleting = row">删除</el-button>
      </template></el-table-column>
    </el-table><div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="filtered.length" :disabled="loading || busy" /></div></PageState>
    <DeleteRecordDialog v-if="deleting" title="删除套餐版本" :object-name="`${deleting.planName} · 第 ${deleting.versionNo} 版`" impact="仅删除当前套餐版本，基础套餐需保留至少一个启用版本。若当前版本与订单、会员或作品权益等记录关联，系统会说明无法删除的具体原因。" :remove="removeVersion" @close="deleting = null" @deleted="deleted" />
    <el-dialog v-model="open" :title="form.planId ? '发布套餐新版本' : '新建套餐'" align-center :transition="{ name: 'admin-fade', duration: { enter: 180, leave: 120 } }" width="min(900px, calc(100vw - 32px))" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" :before-close="closeEditor" @closed="afterClosed">
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="busy" status-icon>
        <section class="form-section">
          <h3>基本信息</h3>
          <div class="form-grid">
            <el-form-item label="套餐名称" prop="name" class="form-field-wide"><el-input v-model="form.name" :disabled="form.planId !== null" maxlength="64" show-word-limit placeholder="例如：标准会员、专业会员" /></el-form-item>
            <el-form-item label="会员等级" prop="levelRank">
              <el-input-number v-model="form.levelRank" :min="0" :max="2147483647" :precision="0" :disabled="form.planId !== null" aria-describedby="plan-rank-help" />
              <p id="plan-rank-help" class="form-note">0 为基础等级，数值越大等级越高。</p>
            </el-form-item>
            <el-form-item label="结算币种"><el-input :model-value="productCurrencyName(form.currency)" readonly /></el-form-item>
            <el-form-item label="会员展示颜色" class="form-field-wide">
              <el-radio-group v-if="form.planId === null" v-model="selectedColor">
                <el-radio-button v-for="color in planColors" :key="color.value" :value="color.value"><span class="color-swatch" :style="{ backgroundColor: color.value }" aria-hidden="true" />{{ color.label }}</el-radio-button>
              </el-radio-group>
              <span v-else><span v-if="form.badgeColor" class="color-swatch" :style="{ backgroundColor: form.badgeColor }" aria-hidden="true" />{{ planColors.find((color) => color.value === form.badgeColor)?.label ?? (form.badgeColor ? "原有展示颜色" : "系统默认") }}</span>
            </el-form-item>
          </div>
          <p v-if="form.planId !== null" class="form-note">套餐名称、会员等级和展示颜色沿用原套餐；发布新版本用于调整价格与权益。</p>
        </section>
        <section class="form-section">
          <h3>价格与购买</h3>
          <div class="form-grid">
            <el-form-item :label="'销售价格（' + (form.currency === 'CNY' ? '元' : productCurrencyName(form.currency)) + '）'" prop="priceYuan"><el-input-number v-model="form.priceYuan" :min="0" :precision="2" /></el-form-item>
            <el-form-item label="计费周期" prop="periodDays">
              <el-select v-model="periodChoice" placeholder="请选择计费周期"><el-option v-for="period in planPeriods" :key="period.value" :value="period.value" :label="period.label" /><el-option value="custom" label="自定义天数" /></el-select>
            </el-form-item>
            <el-form-item v-if="isCustomPeriod" label="自定义周期（天）" prop="periodDays"><el-input-number v-model="form.periodDays" :min="1" :precision="0" /></el-form-item>
            <el-form-item label="每周期赠送积分" prop="cycleGrantPoints"><el-input-number v-model="form.cycleGrantPoints" :min="0" :precision="0" /></el-form-item>
            <el-form-item label="购买入口"><el-switch v-model="form.purchasable" active-text="允许购买" inactive-text="暂不出售" /></el-form-item>
          </div>
        </section>
        <section class="form-section">
          <h3>容量与素材数量</h3>
          <div class="form-grid">
            <el-form-item label="可添加博主数" prop="creatorLimit"><el-input-number v-model="form.creatorLimit" :min="0" :precision="0" /></el-form-item>
            <el-form-item label="存储空间（GB）" prop="storageGb"><el-input-number v-model="form.storageGb" :min="0" /></el-form-item>
            <el-form-item label="图片数量（张）" prop="assetImageLimit"><el-input-number v-model="form.assetImageLimit" :min="0" :precision="0" /></el-form-item>
            <el-form-item label="视频数量（条）" prop="assetVideoLimit"><el-input-number v-model="form.assetVideoLimit" :min="0" :precision="0" /></el-form-item>
            <el-form-item label="音频数量（条）" prop="assetAudioLimit"><el-input-number v-model="form.assetAudioLimit" :min="0" :precision="0" /></el-form-item>
            <el-form-item label="文本数量（份）" prop="assetTextLimit"><el-input-number v-model="form.assetTextLimit" :min="0" :precision="0" /></el-form-item>
          </div>
        </section>
        <section class="form-section">
          <h3>单个素材限制</h3>
          <div class="form-grid">
            <el-form-item label="单张图片大小（MB）" prop="maxImageMb"><el-input-number v-model="form.maxImageMb" :min="1 / mb" /></el-form-item>
            <el-form-item label="单个视频大小（MB）" prop="maxVideoMb"><el-input-number v-model="form.maxVideoMb" :min="1 / mb" /></el-form-item>
            <el-form-item label="单个音频大小（MB）" prop="maxAudioMb"><el-input-number v-model="form.maxAudioMb" :min="1 / mb" /></el-form-item>
            <el-form-item label="视频最长时长（秒）" prop="maxVideoSeconds"><el-input-number v-model="form.maxVideoSeconds" :min="1" :precision="0" /></el-form-item>
            <el-form-item label="音频最长时长（秒）" prop="maxAudioSeconds"><el-input-number v-model="form.maxAudioSeconds" :min="1" :precision="0" /></el-form-item>
          </div>
        </section>
        <section class="form-section">
          <h3>作品保存</h3>
          <div class="form-grid">
            <el-form-item label="保存方式" class="form-field-wide"><el-radio-group v-model="form.workPermanent" @change="formRef?.clearValidate('workRetentionDays')"><el-radio-button :value="false">按天保留</el-radio-button><el-radio-button :value="true">永久保留</el-radio-button></el-radio-group></el-form-item>
            <el-form-item v-if="!form.workPermanent" label="作品保留天数" prop="workRetentionDays"><el-input-number v-model="form.workRetentionDays" :min="1" :precision="0" /></el-form-item>
            <el-form-item label="作品恢复期（天）" prop="recoveryDays"><el-input-number v-model="form.recoveryDays" :min="0" :precision="0" /></el-form-item>
          </div>
        </section>
      </el-form>
      <template #footer><el-button :disabled="busy" @click="closeEditor">取消</el-button><el-button type="primary" :loading="busy" @click="save">{{ form.planId ? "发布新版本" : "创建并发布" }}</el-button></template>
    </el-dialog>
  </div>
</template>
