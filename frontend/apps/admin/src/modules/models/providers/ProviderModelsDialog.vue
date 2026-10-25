<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import type { InputInstance, TableInstance } from 'element-plus';
import { Plus, Refresh, Search, WarningFilled } from '@element-plus/icons-vue';
import AdminDialog from '@/components/AdminDialog.vue';
import AdminPagination from '@/components/AdminPagination.vue';
import PageState from '@/components/PageState.vue';
import TableSelection from '@/components/TableSelection.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import { paginationState } from '@/components/pagination-state';
import { useTableViewport } from '@/composables/use-table-viewport';
import ModelKindTag from '../ModelKindTag.vue';
import { protocolLabels } from '../protocol-capabilities';
import type { DiscoveredModel } from '../catalog/catalog';
import { kindLabels } from '../types';
import type { ModelConnection, ModelView } from '../types';
import { filterProviderModels, initialProviderModelsState, providerModels, retainProviderSelection } from './provider-model-list';
import type { ProviderModelsState } from './provider-model-list';
import { catalogProtocols, parseProviderModelIds } from './provider-form';
import type { ModelCatalogProtocol } from './provider-form';

type ModelListRow = { rowKey: string; source: 'saved'; view: ModelView }
  | { rowKey: string; source: 'candidate'; candidate: DiscoveredModel };
const props = defineProps<{
  provider: ModelConnection; models: ModelView[]; candidates: DiscoveredModel[];
  state: ProviderModelsState; loading: boolean; error: string | null; pending: boolean;
  catalogLoading: boolean; catalogError: string | null; catalogTraceId: string; catalogTruncated: boolean; catalogProtocol: ModelCatalogProtocol;
}>();
const emit = defineEmits<{
  close: []; edit: [id: number]; price: [id: number]; delete: [id: number];
  status: [ids: number[], enabled: boolean]; reload: []; 'update:state': [state: ProviderModelsState];
  discover: [protocol: string]; manual: [modelId: string]; configureDraft: [modelId: string];
  removeCandidate: [modelId: string]; 'update:catalogProtocol': [value: ModelCatalogProtocol];
}>();
const dialogRef = ref<AdminDialogHandle>();
const tableRef = ref<TableInstance>();
const closing = ref(false);
const manualId = ref('');
const manualError = ref('');
const manualOpen = ref(false);
const manualInputRef = ref<InputInstance>();
const { isNarrow } = useTableViewport();
const filters = ref({ kind: props.state.kind, keyword: props.state.keyword, enabled: props.state.enabled });
const models = computed(() => providerModels(props.models, props.provider.id));
const savedRows = computed<ModelListRow[]>(() => models.value.map(view => ({ rowKey: `saved:${view.model.id}`, source: 'saved', view })));
const candidates = computed(() => {
  if (props.state.kind || props.state.enabled) return [];
  const stored = new Set(models.value.map(row => row.model.modelId));
  const keyword = props.state.keyword.trim().toLowerCase();
  return props.candidates.filter(row => !stored.has(row.modelId)
    && (!keyword || `${row.modelId} ${row.displayName}`.toLowerCase().includes(keyword)));
});
const filtered = computed<ModelListRow[]>(() => {
  const savedIds = new Set(filterProviderModels(models.value, props.state).map(row => row.model.id));
  return [...candidates.value.map(candidate => ({ rowKey: `candidate:${candidate.modelId}`, source: 'candidate' as const, candidate })),
    ...savedRows.value.filter(row => row.source === 'saved' && savedIds.has(row.view.model.id))];
});
const page = computed(() => paginationState(filtered.value.length, props.state.pageSize, props.state.page).currentPage);
const rows = computed(() => filtered.value.slice((page.value - 1) * props.state.pageSize, page.value * props.state.pageSize));
const selectedIds = computed(() => retainProviderSelection(models.value, props.state.selectedIds));
const disabled = computed(() => closing.value || props.pending || props.loading);
const catalogDisabled = computed(() => disabled.value || props.catalogLoading);
let restoring = false;
const inputLabels: Record<string, string> = { text: '文字', image: '图片', video: '视频', audio: '音频' };
function inputSummary(types: string | null): string {
  return types?.split(',').map(type => inputLabels[type.trim()] ?? type.trim()).filter(Boolean).join('、') || '未配置输入类型';
}
function capacity(value: number | null): string {
  if (value === null) return '未配置';
  return value > 0 && value % 1024 === 0 ? `${value / 1024}K` : value.toLocaleString('zh-CN');
}
function exactCapacity(value: number | null): string {
  return value === null ? '未配置' : `${value.toLocaleString('zh-CN')} Token`;
}
async function openManual(): Promise<void> {
  manualOpen.value = true;
  await nextTick();
  manualInputRef.value?.focus();
}
function update(patch: Partial<ProviderModelsState>): void { emit('update:state', { ...props.state, ...patch }); }
function search(): void { update({ ...filters.value, keyword: filters.value.keyword.trim(), page: 1 }); }
function reset(): void {
  const state = initialProviderModelsState();
  filters.value = { kind: state.kind, keyword: '', enabled: '' };
  update({ ...state, pageSize: props.state.pageSize, selectedIds: props.state.selectedIds });
}
function selectionChanged(selected: ModelListRow[]): void {
  if (!restoring) update({ selectedIds: retainProviderSelection(models.value,
    selected.flatMap(row => row.source === 'saved' ? [row.view.model.id] : [])) });
}
watch(() => [props.state.kind, props.state.keyword, props.state.enabled] as const,
  () => { filters.value = { kind: props.state.kind, keyword: props.state.keyword, enabled: props.state.enabled }; });
watch(page, value => { if (props.state.page !== value) update({ page: value }); });
watch([rows, selectedIds], async () => {
  restoring = true;
  try {
    await nextTick();
    tableRef.value?.clearSelection();
    const selected = new Set(selectedIds.value);
    for (const row of savedRows.value) if (row.source === 'saved' && selected.has(row.view.model.id)) tableRef.value?.toggleRowSelection(row, true, true);
  } finally { restoring = false; }
}, { immediate: true, flush: 'post' });
async function close(): Promise<void> {
  if (closing.value || props.pending) return;
  closing.value = true;
  await dialogRef.value?.close();
}
function manual(): void {
  if (catalogDisabled.value) return;
  let id: string;
  try {
    const ids = parseProviderModelIds(manualId.value);
    if (ids.length !== 1 || !ids[0]) throw new Error('请填写一个有效的模型 ID');
    id = ids[0];
    if (models.value.some(row => row.model.modelId === id)) throw new Error('该模型已在列表中，请直接编辑已有配置');
  } catch (cause: unknown) { manualError.value = cause instanceof Error ? cause.message : '模型 ID 无效'; return; }
  manualError.value = '';
  emit('manual', id);
  manualId.value = '';
}
async function leave(action: 'edit' | 'price' | 'delete' | 'draft', id: number | string): Promise<void> {
  if (disabled.value) return;
  closing.value = true;
  await dialogRef.value?.close(() => {
    if (action === 'draft' && typeof id === 'string') emit('configureDraft', id);
    else if (typeof id === 'number') {
      if (action === 'edit') emit('edit', id);
      else if (action === 'price') emit('price', id);
      else emit('delete', id);
    }
  });
}
</script>

<template>
  <AdminDialog ref="dialogRef" class="provider-models-dialog" :title="`${provider.displayName} · 模型列表`" width="min(1120px, calc(100vw - 32px))"
    :before-close="close" :close-on-click-modal="false" :close-on-press-escape="!pending && !closing" :show-close="!pending" @closed="emit('close')">
    <div class="provider-models-body">
      <div class="provider-context"><el-tooltip :content="provider.baseUrl" placement="top"><span class="provider-url">{{ provider.baseUrl }}</span></el-tooltip><span class="provider-key" :class="{ 'is-missing': !provider.hasApiKey }">{{ provider.hasApiKey ? 'API Key 已配置' : 'API Key 未配置' }}</span></div>
      <div class="catalog-toolbar">
        <div class="catalog-fetch"><el-select :model-value="catalogProtocol" :disabled="catalogDisabled" aria-label="模型列表接口" @update:model-value="emit('update:catalogProtocol', $event)"><el-option v-for="protocol in catalogProtocols" :key="protocol.value" :value="protocol.value" :label="protocol.label" /></el-select><el-button type="primary" :loading="catalogLoading" :disabled="disabled || !provider.hasApiKey" @click="emit('discover', catalogProtocol)">获取模型</el-button></div>
        <div class="catalog-tools"><el-button :icon="Refresh" :loading="loading" :disabled="pending || closing" @click="emit('reload')">刷新</el-button><el-button :icon="Plus" :disabled="catalogDisabled" :aria-expanded="manualOpen" @click="openManual">手动添加</el-button></div>
      </div>
      <form v-if="manualOpen" class="manual-model-form" @submit.prevent="manual">
        <label for="manual-provider-model">模型 ID</label><el-input id="manual-provider-model" ref="manualInputRef" v-model="manualId" :disabled="catalogDisabled" maxlength="200" placeholder="输入模型 ID" :aria-invalid="Boolean(manualError)" :aria-describedby="manualError ? 'manual-provider-model-error' : undefined" />
        <el-button native-type="submit" type="primary" plain :disabled="catalogDisabled || !manualId.trim()">加入列表</el-button><el-button :disabled="catalogDisabled" @click="manualOpen = false">收起</el-button><p v-if="manualError" id="manual-provider-model-error" class="manual-error" role="alert">{{ manualError }}</p>
      </form>
      <div v-if="catalogError" class="catalog-error" role="alert">
        <el-icon class="catalog-error-icon"><WarningFilled /></el-icon><div class="catalog-error-copy"><p>{{ catalogError }}</p><details v-if="catalogTraceId"><summary>错误详情</summary><span>请求标识：{{ catalogTraceId }}</span></details></div>
        <div class="catalog-error-actions"><el-button link type="primary" :loading="catalogLoading" :disabled="disabled || !provider.hasApiKey" @click="emit('discover', catalogProtocol)">重试</el-button><el-button link type="primary" :disabled="catalogDisabled" @click="openManual">手动添加</el-button></div>
      </div>
      <p v-if="catalogTruncated" class="catalog-limit">上游目录较长，当前仅显示前 2000 个模型；未列出的模型可手动添加。</p>
      <form class="models-filter" @submit.prevent="search">
        <el-input v-model="filters.keyword" class="model-search" :prefix-icon="Search" clearable placeholder="搜索名称、ID 或协议" aria-label="搜索模型名称、ID 或协议" />
        <el-select v-model="filters.kind" :empty-values="[null, undefined]" aria-label="模型类型"><el-option value="" label="全部类型" /><el-option v-for="(label, kind) in kindLabels" :key="kind" :value="kind" :label="label" /></el-select>
        <el-select v-model="filters.enabled" :empty-values="[null, undefined]" aria-label="模型状态"><el-option value="" label="全部状态" /><el-option value="enabled" label="启用" /><el-option value="disabled" label="停用" /></el-select>
        <div class="filter-actions"><el-button native-type="submit" type="primary" plain :disabled="disabled">查询</el-button><el-button :disabled="disabled" @click="reset">重置</el-button></div>
      </form>
      <div v-if="selectedIds.length" class="models-actions"><TableSelection :count="selectedIds.length" @clear="update({ selectedIds: [] })" /><div class="batch-actions"><el-button size="small" :disabled="disabled" @click="emit('status', selectedIds, true)">启用所选</el-button><el-button size="small" :disabled="disabled" @click="emit('status', selectedIds, false)">停用所选</el-button></div></div>
      <PageState :loading="loading" :error="error" :empty="!loading && filtered.length === 0" :empty-text="models.length || props.candidates.length ? '没有符合条件的模型' : '尚未添加模型，可获取模型或手动添加模型 ID'" @retry="emit('reload')">
        <el-table ref="tableRef" :data="rows" :max-height="isNarrow ? 360 : 'max(220px, calc(90dvh - 360px))'" row-key="rowKey" @selection-change="selectionChanged">
          <el-table-column type="selection" :reserve-selection="true" :selectable="(row: ModelListRow) => row.source === 'saved' && !disabled" :fixed="isNarrow ? false : 'left'" width="44" />
          <el-table-column label="模型" min-width="300"><template #default="{ row }"><template v-if="row.source === 'saved'"><span class="model-name">{{ row.view.model.displayName || row.view.model.modelId }}</span><el-tag v-if="row.view.model.isDev" type="warning" size="small">开发模拟</el-tag><div class="model-details"><el-tooltip v-if="row.view.model.displayName && row.view.model.displayName !== row.view.model.modelId" :content="row.view.model.modelId"><span class="model-id">{{ row.view.model.modelId }}</span></el-tooltip><el-tooltip :content="protocolLabels[row.view.model.protocol] ?? row.view.model.protocol"><span class="model-protocol">{{ protocolLabels[row.view.model.protocol] ?? row.view.model.protocol }}</span></el-tooltip></div></template><template v-else><span class="model-name">{{ row.candidate.displayName || row.candidate.modelId }}</span><span v-if="row.candidate.displayName && row.candidate.displayName !== row.candidate.modelId" class="model-meta">{{ row.candidate.modelId }}</span></template></template></el-table-column>
          <el-table-column v-if="!state.kind" label="类型" width="110" align="center"><template #default="{ row }"><ModelKindTag v-if="row.source === 'saved'" :kind="row.view.model.kind" /><span v-else class="model-meta">待配置</span></template></el-table-column>
          <el-table-column label="能力" min-width="220"><template #default="{ row }"><template v-if="row.source === 'saved'"><template v-if="row.view.model.kind === 'TEXT'"><span>看图：{{ row.view.model.acceptsImages ? '支持' : '不支持' }}</span><div class="capacity-summary"><el-tooltip :content="`上下文：${exactCapacity(row.view.model.contextWindow)}`"><span>上下文 {{ capacity(row.view.model.contextWindow) }}</span></el-tooltip><el-tooltip :content="`最大输出：${exactCapacity(row.view.model.maxOutputTokens)}`"><span>输出 {{ capacity(row.view.model.maxOutputTokens) }}</span></el-tooltip></div></template><template v-else><span>{{ row.view.model.kind === 'TRANSCRIPTION' ? '音频转文字' : inputSummary(row.view.model.inputTypes) }}</span><span v-if="row.view.model.maxDurationSeconds" class="model-meta">最长 {{ row.view.model.maxDurationSeconds }} 秒</span></template></template><span v-else class="model-meta">配置后显示</span></template></el-table-column>
          <el-table-column label="状态" width="90" align="center"><template #default="{ row }"><el-tag v-if="row.source === 'saved'" :type="row.view.model.enabled ? 'success' : 'info'">{{ row.view.model.enabled ? '启用' : '停用' }}</el-tag><el-tag v-else type="warning">待配置</el-tag></template></el-table-column>
          <el-table-column label="操作" width="230" :fixed="isNarrow ? false : 'right'" align="center"><template #default="{ row }"><template v-if="row.source === 'saved'"><el-button link type="primary" :disabled="disabled" @click="leave('edit', row.view.model.id)">能力配置</el-button><el-button link type="primary" :disabled="disabled" @click="leave('price', row.view.model.id)">价格</el-button><el-button link :type="row.view.model.enabled ? 'danger' : 'success'" :disabled="disabled" @click="emit('status', [row.view.model.id], !row.view.model.enabled)">{{ row.view.model.enabled ? '停用' : '启用' }}</el-button><el-button link type="danger" :disabled="disabled" :aria-label="`删除模型${row.view.model.displayName}`" @click="leave('delete', row.view.model.id)">删除</el-button></template><template v-else><el-button link type="primary" :disabled="disabled" :aria-label="`配置模型${row.candidate.modelId}`" @click="leave('draft', row.candidate.modelId)">能力配置</el-button><el-button link type="danger" :disabled="catalogDisabled" :aria-label="`移除候选模型${row.candidate.modelId}`" @click="emit('removeCandidate', row.candidate.modelId)">移除</el-button></template></template></el-table-column>
        </el-table>
      </PageState>
      <AdminPagination :current-page="page" :page-size="state.pageSize" :total="filtered.length" :disabled="disabled" @update:current-page="update({ page: $event })" @update:page-size="update({ page: 1, pageSize: $event })" />
    </div>
    <template #footer><el-button :disabled="pending || closing" @click="close">关闭</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.provider-models-dialog :deep(.el-dialog__body) { max-height: calc(90dvh - 150px); }
.provider-models-body { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
.provider-context { display: flex; align-items: center; gap: 12px; min-width: 0; color: var(--el-text-color-secondary); font-size: 12px; }
.provider-url { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.provider-key { flex-shrink: 0; padding-inline-start: 12px; border-inline-start: 1px solid var(--el-border-color); }
.provider-key.is-missing { color: var(--el-color-warning); }
.catalog-toolbar, .catalog-fetch, .catalog-tools, .filter-actions, .batch-actions { display: flex; align-items: center; gap: 8px; min-width: 0; }
.catalog-toolbar { justify-content: space-between; gap: 12px; }
.catalog-fetch :deep(.el-select) { width: 220px; }
.provider-models-body :deep(.el-button + .el-button) { margin-inline-start: 0; }
.manual-model-form { display: grid; grid-template-columns: auto minmax(0, 1fr) auto auto; align-items: center; gap: 8px; padding: 12px; background: var(--el-fill-color-light); }
.manual-model-form label { font-size: 13px; }
.manual-error { grid-column: 2 / -1; margin: 0; color: var(--el-color-danger); font-size: 12px; }
.catalog-error { display: flex; align-items: flex-start; gap: 8px; padding: 10px 12px; border: 1px solid var(--el-color-danger-light-7); border-radius: 4px; background: var(--el-color-danger-light-9); }
.catalog-error-icon { flex-shrink: 0; margin-top: 3px; color: var(--el-color-danger); }
.catalog-error-copy { flex: 1; min-width: 0; color: var(--el-text-color-regular); font-size: 13px; }
.catalog-error-copy p { margin: 0; overflow-wrap: anywhere; line-height: 1.6; }
.catalog-error-copy details { margin-top: 4px; color: var(--el-text-color-secondary); font-size: 12px; }
.catalog-error-copy summary { width: fit-content; cursor: pointer; }
.catalog-error-copy details span { display: block; margin-top: 2px; overflow-wrap: anywhere; }
.catalog-error-actions { display: flex; flex-shrink: 0; gap: 12px; padding-top: 1px; }
.catalog-limit { margin: 0; color: var(--el-text-color-secondary); font-size: 12px; }
.models-filter { display: grid; grid-template-columns: minmax(180px, 1fr) 144px 128px auto; gap: 8px; }
.models-actions { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px; padding: 8px 12px; background: var(--el-color-primary-light-9); }
.models-actions :deep(.table-selection) { min-height: 28px; margin: 0; }
.model-name { display: inline-block; font-weight: 500; margin-right: 6px; overflow-wrap: anywhere; }
.model-details, .capacity-summary { display: flex; align-items: center; gap: 8px; min-width: 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; }
.model-id, .model-protocol { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.model-id { max-width: 50%; }
.model-id + .model-protocol { padding-inline-start: 8px; border-inline-start: 1px solid var(--el-border-color); }
.model-meta { display: block; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.capacity-summary { gap: 12px; flex-wrap: wrap; }
.provider-models-body :deep(.page-state) { min-width: 0; }
.provider-models-body :deep(.el-table td.el-table__cell) { padding-block: 8px; }
.provider-models-body :deep(.el-table .el-button + .el-button) { margin-inline-start: 8px; }
.admin-pagination { margin-top: 4px; }
@media (max-width: 760px) {
  .models-filter { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto; }
  .model-search { grid-column: 1 / -1; }
  .catalog-fetch :deep(.el-select) { width: 190px; }
  .catalog-error { flex-wrap: wrap; }
  .catalog-error-actions { margin-inline-start: 24px; }
}
@media (max-width: 560px) {
  .provider-models-dialog :deep(.el-dialog__body) { max-height: calc(92dvh - 150px); }
  .provider-models-body { gap: 10px; }
  .catalog-error { display: grid; grid-template-columns: 16px minmax(0, 1fr); gap: 4px 8px; }
  .catalog-error-actions { grid-column: 2; margin-inline-start: 0; }
  .catalog-toolbar { flex-wrap: wrap; gap: 8px; }
  .catalog-fetch { flex: 1 1 100%; }
  .catalog-fetch :deep(.el-select) { width: auto; flex: 1; min-width: 0; }
  .catalog-tools { width: 100%; justify-content: flex-end; }
  .models-filter { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); }
  .filter-actions { grid-column: 1 / -1; justify-content: flex-end; }
  .manual-model-form { grid-template-columns: minmax(0, 1fr) auto; padding: 10px; }
  .manual-model-form label { grid-column: 1 / -1; }
  .manual-model-form :deep(.el-input) { grid-column: 1 / -1; }
  .manual-error { grid-column: 1 / -1; }
  .manual-model-form > .el-button { justify-self: end; }
  .models-actions { padding: 8px; }
  .batch-actions { margin-inline-start: auto; }
}
</style>
