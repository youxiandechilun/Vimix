<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { computed, onMounted, onScopeDispose, ref } from "vue";
import { ElMessage } from "element-plus";
import { points, run } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { deleteModel, getModels, setModelEnabled } from "@/modules/models/api";
import ModelFormDialog from "@/modules/models/ModelFormDialog.vue";
import ModelKindTag from "@/modules/models/ModelKindTag.vue";
import PriceFormDialog from "@/modules/models/PriceFormDialog.vue";
import CatalogImportDialog from "@/modules/models/catalog/CatalogImportDialog.vue";
import { blankModel, kindLabels, modelPriceUnits } from "@/modules/models/types";
import { providerLabel } from "@/modules/models/model-form";
import type { ModelKind, ModelRow, ModelView } from "@/modules/models/types";

interface Filters { keyword: string; kind: ModelKind | ""; enabled: "" | "enabled" | "disabled" }
const emptyFilters = (): Filters => ({ keyword: "", kind: "", enabled: "" });
const filters = ref<Filters>(emptyFilters());
const applied = ref<Filters>(emptyFilters());
const { data, loading, error, reload } = useResource(getModels);
const editing = ref<ModelRow | null>(null);
const manualCredentials = ref<{ baseUrl: string; apiKey: string } | null>(null);
const importing = ref(false);
const pricing = ref<ModelView | null>(null);
const pending = ref<string | null>(null);
const editController = new AbortController();
onScopeDispose(() => { editController.abort(); clearCredentials(); });
const shown = computed(() => (data.value ?? []).filter(({ model }) => {
  const keyword = applied.value.keyword.toLowerCase();
  return (!applied.value.kind || model.kind === applied.value.kind)
    && (!applied.value.enabled || model.enabled === (applied.value.enabled === "enabled"))
    && (!keyword || `${model.code} ${model.displayName} ${model.provider} ${model.modelId}`.toLowerCase().includes(keyword));
}));
onMounted(reload);
function clearCredentials(): void {
  if (manualCredentials.value) manualCredentials.value.apiKey = '';
  manualCredentials.value = null;
}
function closeEditing(): void {
  clearCredentials();
  editing.value = null;
}
function search(): void { applied.value = { ...filters.value, keyword: filters.value.keyword.trim() }; }
function reset(): void { filters.value = emptyFilters(); search(); }
function create(): void { importing.value = true; }
function manualCreate(credentials: { baseUrl: string; apiKey: string }): void {
  importing.value = false;
  clearCredentials();
  manualCredentials.value = { ...credentials };
  editing.value = blankModel(applied.value.kind || "TEXT");
}
async function imported(): Promise<void> { importing.value = false; await reload(); }

async function edit(row: ModelView, price = false): Promise<void> {
  if (pending.value !== null) return;
  pending.value = `${price ? 'price' : 'edit'}:${row.model.id}`;
  try {
    // 列表接口返回模型全部配置和价格；编辑前重取完整集合以避免覆盖旧数据。
    const latest = await run(() => getModels(editController.signal));
    if (!latest) return;
    data.value = latest;
    const current = latest.find((item) => item.model.id === row.model.id);
    if (!current) { ElMessage.warning("模型已不存在，请刷新后重试"); return; }
    if (price) pricing.value = current;
    else { clearCredentials(); editing.value = { ...current.model }; }
  } finally { pending.value = null; }
}

async function change(row: ModelView): Promise<void> {
  if (pending.value !== null) return;
  pending.value = `status:${row.model.id}`;
  try {
    const reason = `管理后台${row.model.enabled ? '停用' : '启用'}模型`;
    const next = await run(() => setModelEnabled(row.model.id, !row.model.enabled, reason), "模型状态已更新");
    if (next) await reload();
  } finally { pending.value = null; }
}
function saved(next: ModelView): void {
  const rows = data.value ?? [];
  const index = rows.findIndex((item) => item.model.id === next.model.id);
  data.value = index < 0 ? [...rows, next] : rows.map((item) => item.model.id === next.model.id ? next : item);
  editing.value = null; pricing.value = null;
  clearCredentials();
}
async function removeModel(row: ModelView): Promise<void> {
  if (pending.value !== null) return;
  pending.value = `delete:${row.model.id}`;
  try {
    const removed = await run(async () => { await deleteModel(row.model.id, '管理后台删除模型'); return true; }, '模型配置已删除，历史账单保留');
    if (removed) { clearSelection(); await reload(); }
  } finally { pending.value = null; }
}
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => shown.value);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>模型与价格</h2><div class="toolbar"><el-button :loading="loading" :disabled="pending !== null" @click="reload">刷新</el-button><el-button type="primary" :disabled="pending !== null" @click="create">新增模型</el-button></div></div>
    <el-form inline @submit.prevent="search">
      <el-form-item label="模型"><el-input v-model="filters.keyword" clearable placeholder="搜索模型名称" @keyup.enter="search" /></el-form-item>
      <el-form-item label="类型"><el-select v-model="filters.kind" clearable style="width: 130px"><el-option v-for="(label, value) in kindLabels" :key="value" :label="label" :value="value" /></el-select></el-form-item>
      <el-form-item label="状态"><el-select v-model="filters.enabled" clearable style="width: 130px"><el-option value="enabled" label="启用" /><el-option value="disabled" label="停用" /></el-select></el-form-item>
      <el-form-item><el-button type="primary" @click="search">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading" :error="error" :empty="data !== null && shown.length === 0" :empty-text="data?.length ? '没有符合条件的模型' : '暂无模型'" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="shown" border row-key="model.id" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="模型" min-width="230"><template #default="{ row }"><b>{{ row.model.displayName }}</b><el-tag v-if="row.model.isDev" type="warning" size="small" class="dev-tag">开发模拟</el-tag></template></el-table-column>
        <el-table-column label="类型" width="110"><template #default="{ row }"><ModelKindTag :kind="row.model.kind" /></template></el-table-column>
        <el-table-column label="接口" min-width="160"><template #default="{ row }">{{ providerLabel(row.model) }}</template></el-table-column>
        <el-table-column label="当前价格（积分）" min-width="260"><template #default="{ row }"><template v-if="row.prices[0]"><span v-if="row.model.kind === 'TEXT'">输入 {{ row.prices[0].rateUncachedInput }} · 输出 {{ row.prices[0].rateOutput }}<br />缓存读 {{ row.prices[0].rateCacheRead }} · 缓存写 {{ row.prices[0].rateCacheWrite }}／百万 Token</span><span v-else>{{ points(row.prices[0].unitPriceMicro) }}／{{ modelPriceUnits[row.model.kind as ModelKind] }}</span></template><el-tag v-else type="warning">未配置价格</el-tag></template></el-table-column>
        <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.model.enabled ? 'success' : 'info'">{{ row.model.enabled ? "启用" : "停用" }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="270" fixed="right"><template #default="{ row }"><el-button link type="primary" :loading="pending === `edit:${row.model.id}`" :disabled="pending !== null" @click="edit(row)">编辑</el-button><el-button link type="primary" :loading="pending === `price:${row.model.id}`" :disabled="pending !== null" @click="edit(row, true)">价格</el-button><el-button link :type="row.model.enabled ? 'danger' : 'success'" :loading="pending === `status:${row.model.id}`" :disabled="pending !== null" @click="change(row)">{{ row.model.enabled ? "停用" : "启用" }}</el-button><el-button link type="danger" :loading="pending === `delete:${row.model.id}`" :aria-label="`删除模型${row.model.displayName}`" :disabled="pending !== null || loading" @click="removeModel(row)">删除</el-button></template></el-table-column>
      </el-table>
    </PageState>
    <ModelFormDialog v-if="editing" :initial="editing" :credentials="manualCredentials ?? undefined" @close="closeEditing" @saved="saved" />
    <CatalogImportDialog v-if="importing" :kind="applied.kind || 'TEXT'" @close="importing = false" @saved="imported" @manual="manualCreate" />
    <PriceFormDialog v-if="pricing" :model="pricing" @close="pricing = null" @saved="saved" />
  </div>
</template>
