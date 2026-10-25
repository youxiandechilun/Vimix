<script setup lang="ts">
import { computed, nextTick, onMounted, onScopeDispose, ref, watch } from 'vue';
import type { FormInstance, FormRules, TableInstance } from 'element-plus';
import { ElMessage } from 'element-plus';
import { errorMessage, getToken } from '@/api';
import { serviceUrlError } from '../model-form';
import AdminDialog from '@/components/AdminDialog.vue';
import PageState from '@/components/PageState.vue';
import { useResource } from '@/composables/use-resource';
import { useTableViewport } from '@/composables/use-table-viewport';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import ModelKindTag from '../ModelKindTag.vue';
import type { ModelConnection, ModelKind } from '../types';
import { getModels } from '../api';
import { discoverModels, importModels } from './api';
import { configurationIssue, selectedModels } from './catalog';
import type { DiscoveredModel, ImportResult } from './catalog';
import { catalogSaveReason, hasRetainedPrice, importPriceIssue, selectedPrices } from './import-pricing';
import { createCatalogSubmissionGuard, createCatalogValidationGuard, importUnconfirmedMessage, useCatalogImport } from './use-catalog-import';
import ImportModelCapabilities from './ImportModelCapabilities.vue';
import ImportModelPrice from './ImportModelPrice.vue';
import { providerProtocols } from '../providers/provider-form';

const props = defineProps<{ kind: ModelKind; provider: ModelConnection; initialProtocol?: string; modelIds?: string[] }>();
const emit = defineEmits<{ close: []; saved: [result: ImportResult] }>();
const { isNarrow } = useTableViewport();
const token = getToken();
const sessionCurrent = (): boolean => token === getToken();
const submission = createCatalogSubmissionGuard();
const unconfirmed = submission.unconfirmed;
const existing = useResource(getModels);
const canUseCatalog = computed(() => existing.data.value !== null && !existing.loading.value && !existing.error.value);
const { access, result, fetching, error, selected, configurations, prices, editingId, configuration, price, ambiguousIds,
  fetchModels, selectionChanged, configure, setConfiguration, setPrice, addManualModel, clear } = useCatalogImport(props.kind, discoverModels,
    () => sessionCurrent() && submission.canEdit() && canUseCatalog.value, props.provider, () => existing.data.value ?? [], props.initialProtocol);
let initialized = false;
async function initializeCatalog(): Promise<void> {
  await existing.reload();
  if (!canUseCatalog.value || !validation.isActive() || !sessionCurrent() || initialized) return;
  initialized = true;
  await fetchCatalog();
}
onMounted(initializeCatalog);
async function loadSpecifiedModels(): Promise<void> {
  clear();
  try {
    for (const id of props.modelIds ?? []) addManualModel(id);
    await nextTick();
    if (!validation.isActive() || !sessionCurrent()) return;
    for (const row of result.value?.models ?? []) tableRef.value?.toggleRowSelection(row, true);
  } catch (cause: unknown) { manualError.value = cause instanceof Error ? cause.message : '指定模型 ID 无效'; }
}
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const tableRef = ref<TableInstance>();
const editorRef = ref<HTMLElement>();
const saving = ref(false);
const keyword = ref('');
const manualId = ref('');
const manualError = ref('');
const validation = createCatalogValidationGuard();
watch(access, validation.invalidate, { deep: true, flush: 'sync' });
onScopeDispose(validation.close);
const shown = computed(() => (result.value?.models ?? []).filter(row => `${row.modelId} ${row.displayName}`.toLowerCase().includes(keyword.value.trim().toLowerCase())));
const rules: FormRules = {
  baseUrl: [{ validator: (_rule, value: string, callback) => {
    const issue = serviceUrlError(value); callback(issue ? new Error(issue) : undefined);
  }, trigger: 'blur' }],
};
function selectable(row: DiscoveredModel): boolean {
  return !saving.value && !fetching.value && canUseCatalog.value && !ambiguousIds.value.has(row.modelId);
}
async function fetchCatalog(): Promise<void> {
  if (!(validation.isActive() && sessionCurrent()) || saving.value || fetching.value || unconfirmed.value || !canUseCatalog.value) return;
  if (!await validation.validate(async () => await formRef.value?.validate().catch(() => false) ?? false)) return;
  if (!(validation.isActive() && sessionCurrent()) || saving.value || fetching.value || unconfirmed.value || !canUseCatalog.value) return;
  keyword.value = '';
  if (props.modelIds?.length) { await loadSpecifiedModels(); return; }
  await fetchModels();
}
async function editModel(id: string): Promise<void> {
  configure(id);
  await nextTick();
  editorRef.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
}
async function close(): Promise<void> {
  if (!(validation.isActive() && sessionCurrent()) || saving.value) return;
  validation.close();
  clear();
  await dialogRef.value?.close();
}
async function manual(): Promise<void> {
  if (!(validation.isActive() && sessionCurrent()) || saving.value || fetching.value || unconfirmed.value || !canUseCatalog.value) return;
  manualError.value = '';
  if (!await validation.validate(async () => await formRef.value?.validate().catch(() => false) ?? false)) return;
  try {
    const row = addManualModel(manualId.value);
    manualId.value = '';
    keyword.value = '';
    await nextTick();
    tableRef.value?.toggleRowSelection(row, true);
    await editModel(row.modelId);
  } catch (cause: unknown) { manualError.value = cause instanceof Error ? cause.message : '模型 ID 无效'; }
}
async function save(): Promise<void> {
  if (!(validation.isActive() && sessionCurrent()) || saving.value || fetching.value || !result.value || unconfirmed.value || !canUseCatalog.value) return;
  saving.value = true;
  try {
    if (!await validation.validate(async () => await formRef.value?.validate().catch(() => false) ?? false)) return;
    if (!(validation.isActive() && sessionCurrent()) || !result.value) return;
    if (!selected.value.size || selected.value.size > 200) { ElMessage.warning('请勾选 1—200 个模型'); return; }
    for (const id of selected.value) {
      const draft = configurations.value.get(id);
      const issue = draft ? configurationIssue(draft) ?? importPriceIssue(draft, prices.value.get(id)) : '请配置模型';
      if (issue) { await editModel(id); ElMessage.warning(`${id}：${issue}`); return; }
    }
    const connection = { id: props.provider.id };
    const models = selectedModels(result.value.models, selected.value, configurations.value);
    const modelPrices = selectedPrices(models, prices.value);
    let next: ImportResult;
    try {
      next = await importModels({ connection, models, prices: modelPrices, reason: catalogSaveReason });
    } catch (cause: unknown) {
      if (!(validation.isActive() && sessionCurrent())) return;
      submission.recordFailure(cause);
      if (unconfirmed.value) ElMessage.warning(importUnconfirmedMessage);
      else ElMessage.error(errorMessage(cause));
      return;
    }
    if (next && (validation.isActive() && sessionCurrent())) {
      ElMessage.success(`已保存 ${next.models.length} 个模型，其中 ${next.models.filter(row => row.model.enabled).length} 个已启用`);
      validation.close();
      clear();
      await dialogRef.value?.close(() => emit('saved', next));
    }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`获取模型 · ${provider.displayName}`" width="min(960px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-alert v-if="unconfirmed" :title="importUnconfirmedMessage" type="warning" :closable="false" show-icon class="catalog-notice" />
    <PageState v-if="existing.loading.value || existing.error.value" :loading="existing.loading.value" :error="existing.error.value" @retry="initializeCatalog" />
    <el-form ref="formRef" :model="access" :rules="rules" label-position="top" :disabled="saving || unconfirmed || !canUseCatalog" @submit.prevent="fetchCatalog">
      <section class="form-section">
        <h3>供应商</h3>
        <div class="form-grid">
          <el-form-item label="供应商名称"><el-input :model-value="provider.displayName" readonly /></el-form-item>
          <el-form-item label="服务 URL" prop="baseUrl"><el-input :model-value="provider.baseUrl" readonly /></el-form-item>
          <el-form-item label="模型列表接口"><el-select v-model="access.protocol"><el-option v-for="option in providerProtocols" :key="option.value" :value="option.value" :label="option.label" /></el-select></el-form-item>
        </div>
        <el-button type="primary" :loading="fetching" :disabled="saving || unconfirmed || !canUseCatalog" @click="fetchCatalog">{{ modelIds?.length ? '重新载入指定模型' : result ? '重新获取模型 ID' : '获取模型 ID' }}</el-button>
        <p class="form-hint">{{ modelIds?.length ? '已载入本次指定的模型 ID，分别配置后保存。' : '使用已保存的 API Key 获取目录。目录最多读取 2000 个模型，每次最多保存 200 个。' }}</p>
      </section>
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="catalog-notice" />
      <section class="manual-model">
        <el-form-item label="手动添加模型 ID" :error="manualError"><div class="manual-model-controls"><el-input v-model="manualId" maxlength="200" placeholder="目录未提供时可直接填写模型 ID" @keydown.enter.prevent="manual" /><el-button :disabled="fetching || saving || unconfirmed || !canUseCatalog" @click="manual">加入列表</el-button></div></el-form-item>
      </section>
      <template v-if="result">
        <section class="form-section">
          <h3>勾选要添加的模型</h3>
          <div class="catalog-toolbar"><el-input v-model="keyword" clearable placeholder="搜索模型 ID 或名称" aria-label="搜索模型 ID 或名称" /><span aria-live="polite">已勾选 {{ selected.size }} / 200 个</span><el-button :disabled="!selected.size || fetching || saving || unconfirmed || !canUseCatalog" @click="tableRef?.clearSelection()">清除勾选</el-button></div>
          <el-alert v-if="result.truncated" :title="`当前已获取 ${result.models.length} 个模型，服务目录未全部读取。可使用手动添加录入其余模型。`" type="warning" :closable="false" show-icon class="catalog-notice" />
          <el-table ref="tableRef" :data="shown" row-key="modelId" border max-height="290" empty-text="没有匹配的模型，可使用手动添加填写模型 ID" @selection-change="selectionChanged">
            <el-table-column v-if="!unconfirmed" type="selection" :reserve-selection="true" :selectable="selectable" width="48" />
            <el-table-column v-else label="选择" width="64" align="center"><template #default="{ row }">{{ selected.has(row.modelId) ? '已选' : '—' }}</template></el-table-column>
            <el-table-column prop="modelId" label="模型 ID" min-width="200" show-overflow-tooltip />
            <el-table-column label="模型名称" min-width="160" show-overflow-tooltip><template #default="{ row }">{{ configurations.get(row.modelId)?.displayName ?? row.displayName }}</template></el-table-column>
            <el-table-column label="类型" width="104" align="center"><template #default="{ row }"><ModelKindTag v-if="configurations.has(row.modelId)" :kind="configurations.get(row.modelId)!.kind" /><span v-else class="catalog-muted">待选择</span></template></el-table-column>
            <el-table-column label="状态" width="90" align="center"><template #default="{ row }"><el-tag v-if="selected.has(row.modelId)" :type="configurations.get(row.modelId)?.enabled ? 'success' : 'info'">{{ configurations.get(row.modelId)?.enabled ? '启用' : '停用' }}</el-tag><span v-else class="catalog-muted">—</span></template></el-table-column>
            <el-table-column label="配置" width="110" align="center"><template #default="{ row }"><span v-if="ambiguousIds.has(row.modelId)" class="catalog-muted">已有多个配置</span><span v-else-if="!selected.has(row.modelId)" class="catalog-muted">—</span><span v-else>{{ configurationIssue(configurations.get(row.modelId)!) || importPriceIssue(configurations.get(row.modelId)!, prices.get(row.modelId)) ? '待完善' : configurations.get(row.modelId)?.id ? '沿用已保存' : '已填写' }}</span></template></el-table-column>
            <el-table-column label="操作" :fixed="isNarrow ? false : 'right'" width="86" align="center"><template #default="{ row }"><el-button link type="primary" :disabled="!selected.has(row.modelId) || fetching || saving || unconfirmed || !canUseCatalog" :aria-label="`配置 ${row.modelId}`" @click="editModel(row.modelId)">配置</el-button></template></el-table-column>
          </el-table>
        </section>
        <section v-if="configuration" ref="editorRef" class="form-section model-editor">
          <div class="editor-heading"><h3>配置所选模型</h3><el-select :model-value="editingId" aria-label="正在配置的模型" @change="configure"><el-option v-for="id in selected" :key="id" :value="id" :label="id" /></el-select></div>
          <p class="form-hint">{{ configuration.id ? '该模型已添加，沿用已保存的名称和能力。这里可调整价格和启停；其他配置请在当前模型列表中编辑。' : '模型目录只提供 ID，请分别填写每个模型的类型、协议与能力。' }}</p>
          <el-form-item label="模型名称"><el-input v-model="configuration.displayName" maxlength="64" :disabled="Boolean(configuration.id) || saving || unconfirmed || !canUseCatalog" /></el-form-item>
          <ImportModelCapabilities :key="editingId ?? ''" :model-value="configuration" :locked="Boolean(configuration.id) || saving || unconfirmed || !canUseCatalog" @update:model-value="setConfiguration" />
          <ImportModelPrice v-if="price" :key="`${editingId}:price`" :model-value="price" :kind="configuration.kind" :enabled="configuration.enabled" :retained="hasRetainedPrice(configuration, price)" @update:model-value="setPrice" />
          <el-form-item label="保存后的状态"><el-switch v-model="configuration.enabled" inline-prompt active-text="启用" inactive-text="停用" /></el-form-item>
        </section>
        <p class="form-hint">每个模型分别设置类型、协议、价格和启用状态。新模型默认停用；启用前请先填写它的独立价格。已有多个配置的同名 ID 请在当前模型列表中分别编辑。</p>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="close">{{ unconfirmed ? '关闭并核对列表' : '取消' }}</el-button><el-button type="primary" :disabled="!result || !selected.size || selected.size > 200 || fetching || unconfirmed || !canUseCatalog" :loading="saving" @click="save">{{ selected.size ? `保存 ${selected.size} 个模型` : '保存模型' }}</el-button></template>
  </AdminDialog>
</template>
<style scoped>
.catalog-toolbar { display: flex; gap: 12px; align-items: center; margin-bottom: 12px; flex-wrap: wrap; }
.catalog-toolbar :deep(.el-input) { width: min(360px, 100%); }
.catalog-toolbar span, .catalog-muted { color: var(--el-text-color-secondary); font-size: 14px; }
.catalog-notice { margin: 12px 0; }
.editor-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; flex-wrap: wrap; }
.editor-heading h3 { margin: 0; }
.editor-heading :deep(.el-select) { width: min(400px, 100%); }
.manual-model { margin-top: 16px; }
.manual-model-controls { display: flex; width: 100%; gap: 12px; }
.manual-model-controls :deep(.el-input) { flex: 1; min-width: 0; }
</style>
