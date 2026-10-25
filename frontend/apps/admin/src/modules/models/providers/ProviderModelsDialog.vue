<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import type { TableInstance } from 'element-plus';
import AdminDialog from '@/components/AdminDialog.vue';
import AdminPagination from '@/components/AdminPagination.vue';
import PageState from '@/components/PageState.vue';
import TableSelection from '@/components/TableSelection.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import { paginationState } from '@/components/pagination-state';
import { useTableViewport } from '@/composables/use-table-viewport';
import ModelKindTag from '../ModelKindTag.vue';
import type { DiscoveredModel } from '../catalog/catalog';
import { kindLabels } from '../types';
import type { ModelConnection, ModelView } from '../types';
import { filterProviderModels, initialProviderModelsState, providerModels, retainProviderSelection } from './provider-model-list';
import type { ProviderModelsState } from './provider-model-list';
import { parseProviderModelIds, providerProtocols } from './provider-form';

type ModelListRow = { rowKey: string; source: 'saved'; view: ModelView }
  | { rowKey: string; source: 'candidate'; candidate: DiscoveredModel };
const props = defineProps<{
  provider: ModelConnection; models: ModelView[]; candidates: DiscoveredModel[];
  state: ProviderModelsState; loading: boolean; error: string | null; pending: boolean;
  catalogLoading: boolean; catalogError: string | null; catalogTruncated: boolean; catalogProtocol: string;
}>();
const emit = defineEmits<{
  close: []; edit: [id: number]; price: [id: number]; delete: [id: number];
  status: [ids: number[], enabled: boolean]; reload: []; 'update:state': [state: ProviderModelsState];
  discover: [protocol: string]; manual: [modelId: string]; configureDraft: [modelId: string];
  removeCandidate: [modelId: string]; 'update:catalogProtocol': [value: string];
}>();
const dialogRef = ref<AdminDialogHandle>();
const tableRef = ref<TableInstance>();
const closing = ref(false);
const manualId = ref('');
const manualError = ref('');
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
  <AdminDialog ref="dialogRef" :title="`${provider.displayName} · 模型列表`" width="min(1180px, calc(100vw - 32px))"
    :before-close="close" :close-on-click-modal="false" :close-on-press-escape="!pending && !closing" :show-close="!pending" @closed="emit('close')">
    <div class="provider-models-body">
      <div class="provider-context"><span class="provider-url">{{ provider.baseUrl }}</span><el-tag :type="provider.hasApiKey ? 'success' : 'warning'" size="small">{{ provider.hasApiKey ? 'API Key 已配置' : 'API Key 未配置' }}</el-tag></div>
      <div class="catalog-controls">
        <div class="catalog-fetch"><el-select :model-value="catalogProtocol" :disabled="catalogDisabled" aria-label="模型目录协议" @update:model-value="emit('update:catalogProtocol', $event)"><el-option v-for="protocol in providerProtocols" :key="protocol.value" :value="protocol.value" :label="protocol.label" /></el-select><el-button type="primary" :loading="catalogLoading" :disabled="disabled || !provider.hasApiKey" @click="emit('discover', catalogProtocol)">获取模型</el-button><el-button :loading="loading" :disabled="pending || closing" @click="emit('reload')">刷新</el-button></div>
        <el-form class="manual-model-form" @submit.prevent="manual"><el-form-item :error="manualError"><el-input v-model="manualId" :disabled="catalogDisabled" maxlength="200" placeholder="手动添加模型 ID" aria-label="手动添加模型 ID" /><el-button :disabled="catalogDisabled || !manualId.trim()" @click="manual">加入列表</el-button></el-form-item></el-form>
      </div>
      <el-alert v-if="catalogError" :title="catalogError" type="error" :closable="false" show-icon class="catalog-notice" />
      <p v-if="catalogTruncated" class="catalog-limit">上游目录较长，当前仅显示前 2000 个模型；未列出的模型可手动添加。</p>
      <el-form inline class="models-filter" @submit.prevent="search">
        <el-form-item label="类型"><el-select v-model="filters.kind" style="width: 150px"><el-option value="" label="全部类型" /><el-option v-for="(label, kind) in kindLabels" :key="kind" :value="kind" :label="label" /></el-select></el-form-item>
        <el-form-item label="模型"><el-input v-model="filters.keyword" clearable placeholder="名称、ID 或协议" @keyup.enter="search" /></el-form-item>
        <el-form-item label="状态"><el-select v-model="filters.enabled" clearable style="width: 110px"><el-option value="enabled" label="启用" /><el-option value="disabled" label="停用" /></el-select></el-form-item>
        <el-form-item><el-button type="primary" :disabled="disabled" @click="search">查询</el-button><el-button :disabled="disabled" @click="reset">重置</el-button></el-form-item>
      </el-form>
      <div class="models-actions"><TableSelection :count="selectedIds.length" @clear="update({ selectedIds: [] })" /><div class="toolbar"><el-button :disabled="disabled || !selectedIds.length" @click="emit('status', selectedIds, true)">启用所选</el-button><el-button :disabled="disabled || !selectedIds.length" @click="emit('status', selectedIds, false)">停用所选</el-button></div></div>
      <PageState :loading="loading" :error="error" :empty="!loading && filtered.length === 0" :empty-text="models.length || props.candidates.length ? '没有符合条件的模型' : '尚未添加模型，可获取模型或手动添加模型 ID'" @retry="emit('reload')">
        <el-table ref="tableRef" :data="rows" border row-key="rowKey" @selection-change="selectionChanged">
          <el-table-column type="selection" :reserve-selection="true" :selectable="(row: ModelListRow) => row.source === 'saved' && !disabled" :fixed="isNarrow ? false : 'left'" width="48" />
          <el-table-column label="模型" min-width="250"><template #default="{ row }"><template v-if="row.source === 'saved'"><span class="model-name">{{ row.view.model.displayName }}</span><el-tag v-if="row.view.model.isDev" type="warning" size="small">开发模拟</el-tag><span class="model-meta">{{ row.view.model.modelId }}</span><span class="model-meta">{{ row.view.model.protocol }}</span></template><template v-else><span class="model-name">{{ row.candidate.displayName || row.candidate.modelId }}</span><span v-if="row.candidate.displayName !== row.candidate.modelId" class="model-meta">{{ row.candidate.modelId }}</span></template></template></el-table-column>
          <el-table-column v-if="!state.kind" label="类型" width="110" align="center"><template #default="{ row }"><ModelKindTag v-if="row.source === 'saved'" :kind="row.view.model.kind" /><span v-else>—</span></template></el-table-column>
          <template v-if="!state.kind || state.kind === 'TEXT'">
            <el-table-column label="看图" width="82" align="center"><template #default="{ row }"><el-tag v-if="row.source === 'saved' && row.view.model.kind === 'TEXT'" :type="row.view.model.acceptsImages ? 'success' : 'info'" size="small">{{ row.view.model.acceptsImages ? '支持' : '不支持' }}</el-tag><span v-else>—</span></template></el-table-column>
            <el-table-column label="上下文" width="112" align="center"><template #default="{ row }">{{ row.source === 'saved' && row.view.model.kind === 'TEXT' ? row.view.model.contextWindow?.toLocaleString('zh-CN') ?? '未配置' : '—' }}</template></el-table-column>
            <el-table-column label="最大输出" width="112" align="center"><template #default="{ row }">{{ row.source === 'saved' && row.view.model.kind === 'TEXT' ? row.view.model.maxOutputTokens?.toLocaleString('zh-CN') ?? '未配置' : '—' }}</template></el-table-column>
          </template>
          <el-table-column v-else label="能力" min-width="185"><template #default="{ row }"><template v-if="row.source === 'saved'"><span v-if="row.view.model.kind === 'TRANSCRIPTION'">音频转文字</span><span v-else>{{ inputSummary(row.view.model.inputTypes) }}</span><span v-if="row.view.model.maxDurationSeconds" class="model-meta">最长 {{ row.view.model.maxDurationSeconds }} 秒</span></template><span v-else>—</span></template></el-table-column>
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
.provider-models-body { min-width: 0; }
.provider-context { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 16px; margin-bottom: 16px; }
.provider-url { color: var(--el-text-color-secondary); overflow-wrap: anywhere; font-size: 13px; }
.catalog-controls { display: flex; justify-content: space-between; gap: 12px 20px; flex-wrap: wrap; margin-bottom: 20px; }
.catalog-fetch { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
.catalog-fetch :deep(.el-select) { width: 208px; }
.catalog-fetch :deep(.el-button + .el-button) { margin-left: 0; }
.manual-model-form { width: min(360px, 100%); }
.manual-model-form :deep(.el-form-item) { margin-bottom: 0; }
.manual-model-form :deep(.el-form-item__content) { flex-wrap: nowrap; gap: 8px; }
.catalog-notice { margin-bottom: 16px; }
.catalog-limit { color: var(--el-text-color-secondary); font-size: 12px; margin: 0 0 16px; }
.models-actions { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px; margin-bottom: 16px; }
.models-actions :deep(.table-selection) { margin: 0; }
.model-name { display: inline-block; font-weight: 500; margin-right: 6px; overflow-wrap: anywhere; }
.model-meta { display: block; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.admin-pagination { margin-top: 20px; }
@media (max-width: 560px) { .catalog-controls { gap: 12px; } .catalog-fetch { width: 100%; } .catalog-fetch :deep(.el-select) { flex: 1; min-width: 148px; } .manual-model-form { width: 100%; } }
</style>
