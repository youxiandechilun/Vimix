<script setup lang="ts">
import { computed, nextTick, onScopeDispose, ref, watch } from 'vue';
import type { FormInstance, FormRules, TableInstance } from 'element-plus';
import { ElMessage } from 'element-plus';
import { run } from '@/api';
import AdminDialog from '@/components/AdminDialog.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import ModelKindTag from '../ModelKindTag.vue';
import type { ModelKind } from '../types';
import { discoverModels, importModels } from './api';
import { configurationIssue, selectedModels } from './catalog';
import type { ImportResult, ManualModelAccess } from './catalog';
import { createCatalogValidationGuard, useCatalogImport } from './use-catalog-import';
import ImportModelCapabilities from './ImportModelCapabilities.vue';

const props = defineProps<{ kind: ModelKind }>();
const emit = defineEmits<{ close: []; saved: [result: ImportResult]; manual: [access: ManualModelAccess] }>();
const { access, result, fetching, error, selected, configurations, editingId, configuration,
  fetchModels, selectionChanged, configure, setConfiguration, clear } = useCatalogImport(props.kind, discoverModels);
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const tableRef = ref<TableInstance>();
const editorRef = ref<HTMLElement>();
const saving = ref(false);
const keyword = ref('');
const validation = createCatalogValidationGuard();
watch(access, validation.invalidate, { deep: true, flush: 'sync' });
onScopeDispose(validation.close);
const shown = computed(() => (result.value?.models ?? []).filter(row => `${row.modelId} ${row.displayName}`.toLowerCase().includes(keyword.value.trim().toLowerCase())));
const rules: FormRules = {
  baseUrl: [{ validator: (_rule, value: string, callback) => {
    try { const url = new URL(value.trim()); callback(['http:', 'https:'].includes(url.protocol) ? undefined : new Error('请填写完整的服务 URL')); }
    catch { callback(new Error('请填写完整的服务 URL')); }
  }, trigger: 'blur' }],
  apiKey: [{ validator: (_rule, value: string, callback) => callback(value.trim() ? undefined : new Error('请填写 API Key')), trigger: 'blur' }],
};
async function fetchCatalog(): Promise<void> {
  if (!validation.isActive() || saving.value || fetching.value) return;
  if (!await validation.validate(async () => await formRef.value?.validate().catch(() => false) ?? false)) return;
  if (!validation.isActive() || saving.value || fetching.value) return;
  keyword.value = '';
  await fetchModels();
}
async function editModel(id: string): Promise<void> {
  configure(id);
  await nextTick();
  editorRef.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
}
async function close(): Promise<void> {
  if (!validation.isActive() || saving.value) return;
  validation.close();
  clear();
  await dialogRef.value?.close();
}
async function manual(): Promise<void> {
  if (!validation.isActive() || saving.value) return;
  const input = { baseUrl: access.value.baseUrl, apiKey: access.value.apiKey };
  validation.close();
  clear();
  await dialogRef.value?.close(() => emit('manual', input));
}
async function save(): Promise<void> {
  if (!validation.isActive() || saving.value || fetching.value || !result.value) return;
  saving.value = true;
  try {
    if (!await validation.validate(async () => await formRef.value?.validate().catch(() => false) ?? false)) return;
    if (!validation.isActive() || !result.value) return;
    if (!selected.value.size || selected.value.size > 200) { ElMessage.warning('请勾选 1—200 个模型'); return; }
    for (const id of selected.value) {
      const draft = configurations.value.get(id);
      const issue = draft ? configurationIssue(draft) : '请配置模型';
      if (issue) { await editModel(id); ElMessage.warning(`${id}：${issue}`); return; }
    }
    const baseUrl = access.value.baseUrl.trim();
    const connection = { id: 0, displayName: new URL(baseUrl).hostname.slice(0, 64), baseUrl, apiKey: access.value.apiKey.trim() };
    const models = selectedModels(result.value.models, selected.value, configurations.value);
    const next = await run(() => importModels({ connection, models, reason: '管理后台批量添加并启用模型' }));
    if (next && validation.isActive()) {
      ElMessage.success(`新增并启用 ${next.createdCount} 个模型，重新启用 ${next.enabledCount} 个已有模型`);
      validation.close();
      clear();
      await dialogRef.value?.close(() => emit('saved', next));
    }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" title="添加模型" width="min(960px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="access" :rules="rules" label-position="top" :disabled="saving" @submit.prevent="fetchCatalog">
      <section class="form-section">
        <h3>接口配置</h3>
        <div class="form-grid">
          <el-form-item label="服务 URL" prop="baseUrl"><el-input v-model="access.baseUrl" placeholder="https://api.example.com/v1" maxlength="500" /></el-form-item>
          <el-form-item label="API Key" prop="apiKey"><el-input v-model="access.apiKey" type="password" show-password autocomplete="new-password" maxlength="4096" placeholder="填写 API Key" /></el-form-item>
          <el-form-item label="模型列表接口"><el-select v-model="access.protocol"><el-option value="openai-completions" label="OpenAI 兼容" /><el-option value="anthropic-messages" label="Anthropic" /></el-select></el-form-item>
        </div>
        <el-button type="primary" :loading="fetching" @click="fetchCatalog">{{ result ? '重新获取模型 ID' : '获取模型 ID' }}</el-button>
      </section>
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="catalog-notice" />
      <template v-if="result">
        <section class="form-section">
          <h3>勾选要启用的模型</h3>
          <div class="catalog-toolbar"><el-input v-model="keyword" clearable placeholder="搜索模型 ID 或名称" aria-label="搜索模型 ID 或名称" /><span aria-live="polite">已勾选 {{ selected.size }} / 200 个</span><el-button :disabled="!selected.size" @click="tableRef?.clearSelection()">清除勾选</el-button></div>
          <el-alert v-if="result.truncated" :title="`当前已获取 ${result.models.length} 个模型，服务目录未全部读取。可使用手动添加录入其余模型。`" type="warning" :closable="false" show-icon class="catalog-notice" />
          <el-table ref="tableRef" :data="shown" row-key="modelId" border max-height="290" empty-text="没有匹配的模型，可使用手动添加填写模型 ID" @selection-change="selectionChanged">
            <el-table-column type="selection" :reserve-selection="true" width="48" />
            <el-table-column prop="modelId" label="模型 ID" min-width="200" show-overflow-tooltip />
            <el-table-column label="模型名称" min-width="160" show-overflow-tooltip><template #default="{ row }">{{ configurations.get(row.modelId)?.displayName ?? row.displayName }}</template></el-table-column>
            <el-table-column label="类型" width="104" align="center"><template #default="{ row }"><ModelKindTag v-if="configurations.has(row.modelId)" :kind="configurations.get(row.modelId)!.kind" /><span v-else class="catalog-muted">待选择</span></template></el-table-column>
            <el-table-column label="配置" width="108" align="center"><template #default="{ row }"><span v-if="!selected.has(row.modelId)" class="catalog-muted">—</span><span v-else>{{ configurationIssue(configurations.get(row.modelId)!) ? '待完善' : '已填写' }}</span></template></el-table-column>
            <el-table-column label="操作" fixed="right" width="86" align="center"><template #default="{ row }"><el-button link type="primary" :disabled="!selected.has(row.modelId)" :aria-label="`配置 ${row.modelId}`" @click="editModel(row.modelId)">配置</el-button></template></el-table-column>
          </el-table>
        </section>
        <section v-if="configuration" ref="editorRef" class="form-section model-editor">
          <div class="editor-heading"><h3>配置所选模型</h3><el-select :model-value="editingId" aria-label="正在配置的模型" @change="configure"><el-option v-for="id in selected" :key="id" :value="id" :label="id" /></el-select></div>
          <p class="form-hint">模型目录只提供 ID，请分别填写每个模型的类型、协议与能力。</p>
          <el-form-item label="模型名称"><el-input v-model="configuration.displayName" maxlength="64" /></el-form-item>
          <ImportModelCapabilities :key="editingId ?? ''" :model-value="configuration" @update:model-value="setConfiguration" />
        </section>
        <p class="form-hint">勾选的模型会一并启用。新模型配置价格后才能调用；已有模型保留原能力与价格。</p>
      </template>
    </el-form>
    <template #footer><el-button :disabled="saving" @click="manual">手动添加</el-button><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :disabled="!result || !selected.size || selected.size > 200 || fetching" :loading="saving" @click="save">{{ selected.size ? `添加并启用 ${selected.size} 个模型` : '添加并启用' }}</el-button></template>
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
.model-editor { padding: 16px; border: 1px solid var(--el-border-color); border-radius: var(--el-border-radius-base); }
</style>
