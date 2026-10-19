<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { computed, onMounted, onScopeDispose, ref, watch } from "vue";
import { ElMessage, type FormInstance, type FormRules } from "element-plus";
import { money, points, run } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { listingApi } from "./listing/api";
import { useEditorClose } from "./listing/use-editor-close";
import { createProductCode, productCurrencyName } from "./listing/product-form";
import type { PackageDraft, PackageRow } from "./listing/types";
import DeleteRecordDialog from "@/components/deletion/DeleteRecordDialog.vue";

const { data, loading, error, reload } = useResource(listingApi.packages);
const keyword = ref("");
const appliedKeyword = ref("");
const page = ref(1);
const pageSize = ref(20);
const filtered = computed(() => (data.value ?? []).filter((p) => !appliedKeyword.value || p.name.includes(appliedKeyword.value)));
const rows = computed(() => filtered.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value));
watch(() => [filtered.value.length, pageSize.value] as const, ([count, size]) => { page.value = Math.min(page.value, Math.max(1, Math.ceil(count / size))); });
const open = ref(false);
const busy = ref(false);
const editingId = ref<number | null>(null);
const deleting = ref<PackageRow | null>(null);
let isAlive = true;
onScopeDispose(() => { isAlive = false; });
const formRef = ref<FormInstance>();
function defaults(): PackageDraft { return { packageId: null, code: createProductCode("package"), name: "", priceYuan: 10, currency: "CNY", points: 500 }; }
const form = ref<PackageDraft>(defaults());
const snapshot = ref("");
const { closeEditor, afterClosed } = useEditorClose(() => open.value, () => busy.value, () => JSON.stringify(form.value) !== snapshot.value, () => { open.value = false; });
const rules: FormRules<PackageDraft> = {
  name: [{ required: true, whitespace: true, message: "请输入积分包名称", trigger: "blur" }, { max: 64, message: "积分包名称最多 64 个字符", trigger: "blur" }],
  priceYuan: [{ type: "number", required: true, min: 0.01, max: Number.MAX_SAFE_INTEGER / 100, message: "价格需为大于 0 的有效金额", trigger: "blur" }],
  points: [{ validator: (_rule: unknown, value: unknown, done: (error?: Error) => void) => done(typeof value === "number" && Number.isSafeInteger(value) && value > 0 && value <= Math.floor(Number.MAX_SAFE_INTEGER / 1_000_000) ? undefined : new Error("请输入大于 0 的有效整数积分")), trigger: "blur" }],
};
function search(): void { appliedKeyword.value = keyword.value.trim(); page.value = 1; }
function reset(): void { keyword.value = ""; search(); }
async function edit(selected: PackageRow | null): Promise<void> {
  if (busy.value) return;
  let p = selected;
  if (selected) {
    busy.value = true;
    editingId.value = selected.id;
    try {
      await reload();
      if (!isAlive || error.value) return;
      p = data.value?.find((version) => version.id === selected.id) ?? null;
      if (!p) { ElMessage.warning("该积分包版本已不存在，请刷新列表后重试"); return; }
    } finally { busy.value = false; editingId.value = null; }
  }
  if (!isAlive) return;
  form.value = p ? { packageId: p.packageId, code: p.code, name: p.name, priceYuan: p.priceMinor / 100, currency: p.currency, points: Number(p.creditMicro) / 1_000_000 } : defaults();
  snapshot.value = JSON.stringify(form.value);
  formRef.value?.clearValidate();
  open.value = true;
}
onMounted(reload);

async function save(): Promise<void> {
  if (busy.value || !await formRef.value?.validate().catch(() => false)) return;
  busy.value = true;
  try {
    const draft = { ...form.value };
    const reason = await askReason(draft.packageId ? "发布积分包新版本" : "新建积分包", "已下单订单沿用下单时的版本，请填写变更原因");
    if (!reason) return;
    const result = await run(() => listingApi.savePackage(draft, reason), "积分包版本已发布");
    if (result) { data.value = result; open.value = false; }
  } finally { busy.value = false; }
}
async function toggle(p: PackageRow): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  try {
    const reason = await askReason(p.enabled ? `停售「${p.name}」第 ${p.versionNo} 版` : `启用「${p.name}」第 ${p.versionNo} 版`);
    if (!reason) return;
    if (await run(() => listingApi.packageEnabled(p.id, !p.enabled, reason), "积分包状态已更新")) await reload();
  } finally { busy.value = false; }
}
function removeVersion(reason: string): Promise<void> {
  if (!deleting.value) return Promise.reject(new Error("未选择积分包版本"));
  return listingApi.deletePackageVersion(deleting.value.id, reason);
}
async function deleted(): Promise<void> {
  deleting.value = null;
  clearSelection();
  await reload();
}
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => rows.value);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>积分包</h2><div class="toolbar"><el-button :loading="loading" :disabled="busy" @click="reload">刷新</el-button><el-button type="primary" :disabled="busy" @click="edit(null)">新建积分包</el-button></div></div>
    <el-form inline class="filter-bar" @submit.prevent="search">
      <el-form-item label="积分包名称"><el-input v-model="keyword" placeholder="请输入积分包名称" clearable /></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="rows" border row-key="id" empty-text="暂无符合条件的积分包" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="积分包" min-width="180"><template #default="{ row }">{{ row.name }} <span class="muted">第 {{ row.versionNo }} 版</span></template></el-table-column>
        <el-table-column label="价格" min-width="130" align="right"><template #default="{ row }">{{ money(row.priceMinor, row.currency) }}</template></el-table-column>
        <el-table-column label="积分" min-width="120" align="right"><template #default="{ row }">{{ points(row.creditMicro, 0) }}</template></el-table-column>
        <el-table-column label="销售状态" width="120"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? "在售" : "停售" }}</el-tag></template></el-table-column>
        <el-table-column label="操作" fixed="right" width="250"><template #default="{ row }">
          <el-button link type="primary" :disabled="busy || deleting !== null" :loading="editingId === row.id" @click="edit(row)">发布新版本</el-button>
          <el-button link :type="row.enabled ? 'danger' : 'success'" :disabled="busy || deleting !== null" @click="toggle(row)">{{ row.enabled ? "停售" : "启用" }}</el-button>
          <el-button link type="danger" aria-haspopup="dialog" :aria-label="`删除积分包${row.name}第${row.versionNo}版`" :disabled="busy || deleting !== null || loading" @click="deleting = row">删除</el-button>
        </template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="filtered.length" :disabled="loading || busy" /></div>
    </PageState>
    <DeleteRecordDialog v-if="deleting" title="删除积分包版本" :object-name="`${deleting.name} · 第 ${deleting.versionNo} 版`" impact="仅删除当前积分包版本。已被订单使用的版本无法删除，系统会说明具体原因。" :remove="removeVersion" @close="deleting = null" @deleted="deleted" />
    <el-dialog v-model="open" :title="form.packageId ? '发布积分包新版本' : '新建积分包'" align-center :transition="{ name: 'admin-fade', duration: { enter: 180, leave: 120 } }" width="min(640px, calc(100vw - 32px))" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" :before-close="closeEditor" @closed="afterClosed">
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" :disabled="busy" status-icon>
        <section class="form-section">
          <h3>基本信息</h3>
          <div class="form-grid">
            <el-form-item label="积分包名称" prop="name" class="form-field-wide"><el-input v-model="form.name" :disabled="form.packageId !== null" maxlength="64" show-word-limit placeholder="例如：轻量补充包、创作畅享包" /></el-form-item>
          </div>
          <p v-if="form.packageId !== null" class="form-note">积分包名称沿用原商品；新版本可调整售价和到账积分。</p>
        </section>
        <section class="form-section">
          <h3>售价与积分</h3>
          <div class="form-grid">
            <el-form-item label="结算币种"><el-input :model-value="productCurrencyName(form.currency)" readonly /></el-form-item>
            <el-form-item :label="'销售价格（' + (form.currency === 'CNY' ? '元' : productCurrencyName(form.currency)) + '）'" prop="priceYuan"><el-input-number v-model="form.priceYuan" :min="0.01" :precision="2" /></el-form-item>
            <el-form-item label="到账积分" prop="points" class="form-field-wide"><el-input-number v-model="form.points" :min="1" :precision="0" /></el-form-item>
          </div>
        </section>
      </el-form>
      <template #footer><el-button :disabled="busy" @click="closeEditor">取消</el-button><el-button type="primary" :loading="busy" @click="save">{{ form.packageId ? "发布新版本" : "创建并发布" }}</el-button></template>
    </el-dialog>
  </div>
</template>
