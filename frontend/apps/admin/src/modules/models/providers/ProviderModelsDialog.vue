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
import { kindLabels } from '../types';
import type { ModelConnection, ModelView } from '../types';
import { filterProviderModels, initialProviderModelsState, providerModels, retainProviderSelection } from './provider-model-list';
import type { ProviderModelsState } from './provider-model-list';

const props = defineProps<{
  provider: ModelConnection; models: ModelView[];
  state: ProviderModelsState; loading: boolean; error: string | null; pending: boolean;
}>();
const emit = defineEmits<{
  close: []; catalog: []; edit: [id: number]; price: [id: number]; delete: [id: number];
  status: [ids: number[], enabled: boolean]; reload: []; 'update:state': [state: ProviderModelsState];
}>();
const dialogRef = ref<AdminDialogHandle>();
const tableRef = ref<TableInstance>();
const closing = ref(false);
const { isNarrow } = useTableViewport();
const filters = ref({ kind: props.state.kind, keyword: props.state.keyword, enabled: props.state.enabled });
const models = computed(() => providerModels(props.models, props.provider.id));
const filtered = computed(() => filterProviderModels(models.value, props.state));
const page = computed(() => paginationState(filtered.value.length, props.state.pageSize, props.state.page).currentPage);
const rows = computed(() => filtered.value.slice((page.value - 1) * props.state.pageSize, page.value * props.state.pageSize));
const selectedIds = computed(() => retainProviderSelection(models.value, props.state.selectedIds));
const disabled = computed(() => closing.value || props.pending || props.loading);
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
function selectionChanged(selected: ModelView[]): void {
  if (!restoring) update({ selectedIds: retainProviderSelection(models.value, selected.map(row => row.model.id)) });
}
watch(page, value => { if (props.state.page !== value) update({ page: value }); });
watch([rows, selectedIds], async () => {
  restoring = true;
  try {
    await nextTick();
    tableRef.value?.clearSelection();
    const selected = new Set(selectedIds.value);
    for (const row of models.value) if (selected.has(row.model.id)) tableRef.value?.toggleRowSelection(row, true, true);
  } finally { restoring = false; }
}, { immediate: true, flush: 'post' });
async function close(): Promise<void> {
  if (closing.value || props.pending) return;
  closing.value = true;
  await dialogRef.value?.close();
}
async function leave(action: 'catalog' | 'edit' | 'price' | 'delete', id?: number): Promise<void> {
  if (disabled.value) return;
  closing.value = true;
  await dialogRef.value?.close(() => {
    if (action === 'catalog') emit('catalog');
    else if (id !== undefined) {
      if (action === 'edit') emit('edit', id);
      else if (action === 'price') emit('price', id);
      else emit('delete', id);
    }
  });
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`${provider.displayName} · ${state.kind ? kindLabels[state.kind] : '全部'}模型`" width="min(1180px, calc(100vw - 32px))"
    :before-close="close" :close-on-click-modal="false" :close-on-press-escape="!pending && !closing" :show-close="!pending" @closed="emit('close')">
    <div class="provider-models-body">
      <div class="provider-context"><span class="provider-url">{{ provider.baseUrl }}</span><el-tag :type="provider.hasApiKey ? 'success' : 'warning'" size="small">{{ provider.hasApiKey ? 'API Key 已配置' : 'API Key 未配置' }}</el-tag></div>
      <el-form inline class="models-filter" @submit.prevent="search">
        <el-form-item label="类型"><el-select v-model="filters.kind" style="width: 150px"><el-option value="" label="全部类型" /><el-option v-for="(label, kind) in kindLabels" :key="kind" :value="kind" :label="label" /></el-select></el-form-item>
        <el-form-item label="模型"><el-input v-model="filters.keyword" clearable placeholder="名称、ID 或协议" @keyup.enter="search" /></el-form-item>
        <el-form-item label="状态"><el-select v-model="filters.enabled" clearable style="width: 110px"><el-option value="enabled" label="启用" /><el-option value="disabled" label="停用" /></el-select></el-form-item>
        <el-form-item><el-button type="primary" :disabled="disabled" @click="search">查询</el-button><el-button :disabled="disabled" @click="reset">重置</el-button></el-form-item>
      </el-form>
      <div class="models-actions"><div class="toolbar"><el-button type="primary" :disabled="disabled || !provider.hasApiKey" @click="leave('catalog')">重新获取目录</el-button><el-button :loading="loading" :disabled="pending || closing" @click="emit('reload')">刷新</el-button></div><div class="toolbar"><el-button :disabled="disabled || !selectedIds.length" @click="emit('status', selectedIds, true)">启用所选</el-button><el-button :disabled="disabled || !selectedIds.length" @click="emit('status', selectedIds, false)">停用所选</el-button></div></div>
      <PageState :loading="loading" :error="error" :empty="!loading && filtered.length === 0" :empty-text="models.length ? '没有符合条件的模型' : '尚未添加模型，可重新获取目录后配置'" @retry="emit('reload')">
        <TableSelection :count="selectedIds.length" @clear="update({ selectedIds: [] })" />
        <el-table ref="tableRef" :data="rows" border row-key="model.id" @selection-change="selectionChanged">
          <el-table-column type="selection" :reserve-selection="true" :selectable="() => !disabled" :fixed="isNarrow ? false : 'left'" width="48" />
          <el-table-column label="模型" min-width="270"><template #default="{ row }"><span class="model-name">{{ row.model.displayName }}</span><el-tag v-if="row.model.isDev" type="warning" size="small">开发模拟</el-tag><span class="model-meta">{{ row.model.modelId }}</span><span class="model-meta">{{ row.model.protocol }}</span></template></el-table-column>
          <el-table-column v-if="!state.kind" label="类型" width="110" align="center"><template #default="{ row }"><ModelKindTag :kind="row.model.kind" /></template></el-table-column>
          <template v-if="!state.kind || state.kind === 'TEXT'">
            <el-table-column label="看图" width="82" align="center"><template #default="{ row }"><el-tag v-if="row.model.kind === 'TEXT'" :type="row.model.acceptsImages ? 'success' : 'info'" size="small">{{ row.model.acceptsImages ? '支持' : '不支持' }}</el-tag><span v-else>—</span></template></el-table-column>
            <el-table-column label="上下文" width="112" align="center"><template #default="{ row }">{{ row.model.kind === 'TEXT' ? row.model.contextWindow?.toLocaleString('zh-CN') ?? '未配置' : '—' }}</template></el-table-column>
            <el-table-column label="最大输出" width="112" align="center"><template #default="{ row }">{{ row.model.kind === 'TEXT' ? row.model.maxOutputTokens?.toLocaleString('zh-CN') ?? '未配置' : '—' }}</template></el-table-column>
          </template>
          <el-table-column v-else label="能力" min-width="185"><template #default="{ row }"><span v-if="row.model.kind === 'TRANSCRIPTION'">音频转文字</span><span v-else>{{ inputSummary(row.model.inputTypes) }}</span><span v-if="row.model.maxDurationSeconds" class="model-meta">最长 {{ row.model.maxDurationSeconds }} 秒</span></template></el-table-column>
          <el-table-column label="状态" width="82" align="center"><template #default="{ row }"><el-tag :type="row.model.enabled ? 'success' : 'info'">{{ row.model.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
          <el-table-column label="操作" width="230" :fixed="isNarrow ? false : 'right'" align="center"><template #default="{ row }"><el-button link type="primary" :disabled="disabled" @click="leave('edit', row.model.id)">能力配置</el-button><el-button link type="primary" :disabled="disabled" @click="leave('price', row.model.id)">价格</el-button><el-button link :type="row.model.enabled ? 'danger' : 'success'" :disabled="disabled" @click="emit('status', [row.model.id], !row.model.enabled)">{{ row.model.enabled ? '停用' : '启用' }}</el-button><el-button link type="danger" :disabled="disabled" :aria-label="`删除模型${row.model.displayName}`" @click="leave('delete', row.model.id)">删除</el-button></template></el-table-column>
        </el-table>
      </PageState>
      <AdminPagination :current-page="page" :page-size="state.pageSize" :total="filtered.length" :disabled="disabled" @update:current-page="update({ page: $event })" @update:page-size="update({ page: 1, pageSize: $event })" />
    </div>
    <template #footer><el-button :disabled="pending || closing" @click="close">关闭</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.provider-models-body { min-width: 0; }
.provider-context { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 16px; margin-bottom: 20px; }
.provider-url { color: var(--el-text-color-secondary); overflow-wrap: anywhere; font-size: 13px; }
.models-actions { display: flex; justify-content: space-between; flex-wrap: wrap; gap: 12px; margin-bottom: 16px; }
.model-name { display: inline-block; font-weight: 500; margin-right: 6px; overflow-wrap: anywhere; }
.model-meta { display: block; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.admin-pagination { margin-top: 20px; }
</style>
