<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { computed, onMounted, onScopeDispose, ref } from "vue";
import { ElMessage } from "element-plus";
import { points, run } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { deleteModel, getModels, setModelDefault, setModelEnabled } from "@/modules/models/api";
import ModelFormDialog from "@/modules/models/ModelFormDialog.vue";
import PriceFormDialog from "@/modules/models/PriceFormDialog.vue";
import { blankModel, kindLabels } from "@/modules/models/types";
import { providerLabel } from "@/modules/models/model-form";
import type { ModelKind, ModelRow, ModelView } from "@/modules/models/types";
import DeleteRecordDialog from "@/components/deletion/DeleteRecordDialog.vue";

interface Filters { keyword: string; kind: ModelKind | ""; enabled: "" | "enabled" | "disabled" }
const emptyFilters = (): Filters => ({ keyword: "", kind: "", enabled: "" });
const filters = ref<Filters>(emptyFilters());
const applied = ref<Filters>(emptyFilters());
const { data, loading, error, reload } = useResource(getModels);
const editing = ref<ModelRow | null>(null);
const pricing = ref<ModelView | null>(null);
const pending = ref<number | null>(null);
const deleting = ref<ModelView | null>(null);
const editController = new AbortController();
onScopeDispose(() => editController.abort());
const shown = computed(() => (data.value ?? []).filter(({ model }) => {
  const keyword = applied.value.keyword.toLowerCase();
  return (!applied.value.kind || model.kind === applied.value.kind)
    && (!applied.value.enabled || model.enabled === (applied.value.enabled === "enabled"))
    && (!keyword || `${model.code} ${model.displayName} ${model.provider} ${model.modelId}`.toLowerCase().includes(keyword));
}));
onMounted(reload);
function search(): void { applied.value = { ...filters.value, keyword: filters.value.keyword.trim() }; }
function reset(): void { filters.value = emptyFilters(); search(); }
function create(): void { editing.value = blankModel(applied.value.kind || "TEXT"); }

async function edit(row: ModelView, price = false): Promise<void> {
  if (pending.value !== null) return;
  pending.value = row.model.id;
  try {
    // 列表接口返回模型全部配置和价格；编辑前重取完整集合以避免覆盖旧数据。
    const latest = await run(() => getModels(editController.signal));
    if (!latest) return;
    data.value = latest;
    const current = latest.find((item) => item.model.id === row.model.id);
    if (!current) { ElMessage.warning("模型已不存在，请刷新后重试"); return; }
    if (price) pricing.value = current;
    else editing.value = { ...current.model };
  } finally { pending.value = null; }
}

async function change(row: ModelView, isDefault = false): Promise<void> {
  if (pending.value !== null) return;
  pending.value = row.model.id;
  try {
    const title = isDefault ? `设为默认${kindLabels[row.model.kind]}模型` : `${row.model.enabled ? "停用" : "启用"} ${row.model.displayName}`;
    const reason = await askReason(title, isDefault ? "同类型模型只能有一个默认项。" : row.model.enabled ? "运行中的任务不受影响，用户偏好将回到管理员默认模型。" : "启用前请确认模型和价格配置可用。");
    if (!reason) return;
    const next = await run(() => isDefault ? setModelDefault(row.model.id, reason) : setModelEnabled(row.model.id, !row.model.enabled, reason), "模型状态已更新");
    if (next) await reload();
  } finally { pending.value = null; }
}
function saved(next: ModelView): void {
  const rows = data.value ?? [];
  const index = rows.findIndex((item) => item.model.id === next.model.id);
  data.value = index < 0 ? [...rows, next] : rows.map((item) => item.model.id === next.model.id ? next : item);
  editing.value = null; pricing.value = null;
}
function removeModel(reason: string): Promise<void> {
  if (!deleting.value) return Promise.reject(new Error("未选择模型"));
  return deleteModel(deleting.value.model.id, reason);
}
async function deleted(): Promise<void> {
  deleting.value = null;
  clearSelection();
  await reload();
}
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => shown.value);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>模型与价格</h2><div class="toolbar"><el-button :loading="loading" @click="reload">刷新</el-button><el-button type="primary" :disabled="pending !== null" @click="create">新增模型</el-button></div></div>
    <el-form inline @submit.prevent="search">
      <el-form-item label="模型"><el-input v-model="filters.keyword" clearable placeholder="搜索模型名称" @keyup.enter="search" /></el-form-item>
      <el-form-item label="类型"><el-select v-model="filters.kind" clearable style="width: 130px"><el-option v-for="(label, value) in kindLabels" :key="value" :label="label" :value="value" /></el-select></el-form-item>
      <el-form-item label="状态"><el-select v-model="filters.enabled" clearable style="width: 130px"><el-option value="enabled" label="启用" /><el-option value="disabled" label="停用" /></el-select></el-form-item>
      <el-form-item><el-button type="primary" @click="search">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading" :error="error" :empty="data !== null && shown.length === 0" :empty-text="data?.length ? '没有符合筛选条件的模型，请调整条件' : '暂无模型，请新增模型并配置价格'" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="shown" border row-key="model.id" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="模型" min-width="230"><template #default="{ row }"><b>{{ row.model.displayName }}</b><el-tag v-if="row.model.isDev" type="warning" size="small" class="dev-tag">开发模拟</el-tag><el-tag v-if="row.model.isDefault" size="small" class="dev-tag">默认</el-tag></template></el-table-column>
        <el-table-column label="类型" width="90"><template #default="{ row }">{{ kindLabels[row.model.kind as ModelKind] }}</template></el-table-column>
        <el-table-column label="模型服务" min-width="160"><template #default="{ row }">{{ providerLabel(row.model) }}</template></el-table-column>
        <el-table-column label="当前价格（积分）" min-width="260"><template #default="{ row }"><template v-if="row.prices[0]"><span v-if="row.model.kind === 'TEXT'">输入 {{ row.prices[0].rateUncachedInput }} · 输出 {{ row.prices[0].rateOutput }}<br />缓存读 {{ row.prices[0].rateCacheRead }} · 缓存写 {{ row.prices[0].rateCacheWrite }}<span class="muted">／百万计量单位</span></span><span v-else>{{ points(row.prices[0].unitPriceMicro) }}／{{ row.model.kind === 'IMAGE' ? '张' : '条' }}</span><div class="muted">版本 {{ row.prices[0].versionNo }}</div></template><el-tag v-else type="warning">未配置价格</el-tag></template></el-table-column>
        <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.model.enabled ? 'success' : 'info'">{{ row.model.enabled ? "启用" : "停用" }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="330" fixed="right"><template #default="{ row }"><el-button link type="primary" :disabled="pending !== null || deleting !== null" @click="edit(row)">编辑</el-button><el-button link type="primary" :disabled="pending !== null || deleting !== null" @click="edit(row, true)">价格</el-button><el-button link :type="row.model.enabled ? 'danger' : 'success'" :disabled="pending !== null || deleting !== null" @click="change(row)">{{ row.model.enabled ? "停用" : "启用" }}</el-button><el-button v-if="!row.model.isDefault" link :disabled="!row.model.enabled || pending !== null || deleting !== null" @click="change(row, true)">设为默认</el-button><span v-if="pending === row.model.id" class="muted">处理中</span><el-button link type="danger" aria-haspopup="dialog" :aria-label="`删除模型${row.model.displayName}`" :disabled="pending !== null || deleting !== null || loading" @click="deleting = row">删除</el-button></template></el-table-column>
      </el-table>
      <p class="muted">共 {{ shown.length }} 个模型。新增时选择已配置的服务连接，发布价格并确认配置后再启用。</p>
    </PageState>
    <ModelFormDialog v-if="editing" :initial="editing" :connections="(data ?? []).map(row => row.model)" @close="editing = null" @saved="saved" />
    <PriceFormDialog v-if="pricing" :model="pricing" @close="pricing = null" @saved="saved" />
    <DeleteRecordDialog v-if="deleting" title="删除模型" :object-name="deleting.model.displayName" impact="删除模型会一并清理其未使用价格和用户模型偏好。默认模型需先将同类型的其他模型设为默认；若模型与任务、使用记录等关联，系统会说明无法删除的具体原因。" :remove="removeModel" @close="deleting = null" @deleted="deleted" />
  </div>
</template>
