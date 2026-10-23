<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from "vue";
import type { FormInstance, FormRules, TableInstance } from "element-plus";
import { ElMessage } from "element-plus";
import { errorMessage, isCancelled, run } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import { blankModel } from "../types";
import type { ConnectionDraft, ModelConnection, ModelKind, ModelRow } from "../types";
import { discoverModels, importModels } from "./api";
import { selectedModels } from "./catalog";
import type { DiscoveredModel, DiscoveryResult, ImportResult } from "./catalog";
import ImportModelCapabilities from "./ImportModelCapabilities.vue";

const props = defineProps<{ connections: ModelConnection[]; kind: ModelKind }>();
const emit = defineEmits<{ close: []; saved: [result: ImportResult]; manual: [] }>();
interface ImportState { connection: ConnectionDraft; configuration: ModelRow }
const state = ref<ImportState>({ connection: { id: 0, displayName: "", baseUrl: "", apiKey: "" }, configuration: blankModel(props.kind) });
const catalogProtocol = ref('openai-completions');
const formRef = ref<FormInstance>();
const dialogRef = ref<AdminDialogHandle>();
const tableRef = ref<TableInstance>();
const fetching = ref(false);
const saving = ref(false);
const error = ref('');
const result = ref<DiscoveryResult | null>(null);
const keyword = ref('');
const selected = ref(new Set<string>());
let request: AbortController | null = null;
let revision = 0;
const busy = computed(() => fetching.value || saving.value);
const existing = computed(() => props.connections.find(row => row.id === state.value.connection.id));
const shown = computed(() => (result.value?.models ?? []).filter(row => `${row.modelId} ${row.displayName}`.toLowerCase().includes(keyword.value.trim().toLowerCase())));
const rules: FormRules<ImportState> = {
  'connection.baseUrl': [{ validator: (_rule, value: string, callback) => {
    try { const url = new URL(value); callback(['http:', 'https:'].includes(url.protocol) ? undefined : new Error('请填写完整的服务 URL')); }
    catch { callback(new Error('请填写完整的服务 URL')); }
  }, trigger: 'blur' }],
  'connection.apiKey': [{ validator: (_rule, value: string, callback) => callback(!value.trim() && !existing.value?.hasApiKey ? new Error('请填写 API Key') : undefined), trigger: 'blur' }],
  'connection.displayName': [{ validator: (_rule, value: string, callback) => callback(value.trim().length > 64 ? new Error('服务名称不能超过 64 个字') : undefined), trigger: 'blur' }],
  'configuration.contextWindow': [{ validator: (_rule, value: number, callback) => callback(state.value.configuration.kind === 'TEXT' && (!Number.isInteger(value) || value < 512 || value > 10000000) ? new Error('请填写 512—10000000 的上下文窗口') : undefined), trigger: 'blur' }],
  'configuration.maxOutputTokens': [{ validator: (_rule, value: number, callback) => callback(state.value.configuration.kind === 'TEXT' && (!Number.isInteger(value) || value < 64 || value > 1000000 || value > (state.value.configuration.contextWindow ?? 0)) ? new Error('请填写有效的最大输出，且不能超过上下文窗口') : undefined), trigger: 'blur' }],
  'configuration.maxDurationSeconds': [{ validator: (_rule, value: number, callback) => callback(state.value.configuration.kind === 'TRANSCRIPTION' && (!Number.isInteger(value) || value < 1 || value > 900) ? new Error('请填写 1—900 秒的音频时长上限') : undefined), trigger: 'blur' }],
};
function invalidate(): void {
  revision++;
  request?.abort();
  fetching.value = false;
  result.value = null;
  selected.value = new Set();
  error.value = '';
}
watch(() => [state.value.connection.id, state.value.connection.baseUrl, state.value.connection.apiKey, catalogProtocol.value], invalidate, { flush: 'sync' });
watch(() => state.value.configuration.kind, kind => { state.value.configuration = blankModel(kind); formRef.value?.clearValidate(); });
onScopeDispose(() => { revision++; request?.abort(); state.value.connection.apiKey = ''; });
function chooseConnection(id: number): void {
  const row = props.connections.find(item => item.id === id);
  state.value.connection = row ? { id: row.id, displayName: row.displayName, baseUrl: row.baseUrl, apiKey: '' }
    : { id: 0, displayName: '', baseUrl: '', apiKey: '' };
  formRef.value?.clearValidate();
}
function selectionChanged(rows: DiscoveredModel[]): void {
  const current = new Set(result.value?.models.map(row => row.modelId));
  selected.value = new Set(rows.filter(row => current.has(row.modelId)).map(row => row.modelId));
}
async function fetchModels(): Promise<void> {
  if (busy.value || !await formRef.value?.validateField(['connection.baseUrl', 'connection.apiKey']).catch(() => false)) return;
  invalidate();
  request = new AbortController();
  const current = revision;
  fetching.value = true;
  const connection = state.value.connection;
  try {
    const next = await discoverModels({ baseUrl: connection.baseUrl.trim(), apiKey: connection.apiKey.trim(), connectionId: connection.id || null, protocol: catalogProtocol.value }, request.signal);
    if (current !== revision) return;
    result.value = next;
    if (!connection.displayName.trim()) connection.displayName = new URL(connection.baseUrl).hostname.slice(0, 64);
  } catch (cause: unknown) {
    if (current === revision && !isCancelled(cause)) error.value = errorMessage(cause);
  } finally { if (current === revision) fetching.value = false; }
}
async function close(): Promise<void> {
  if (saving.value) return;
  request?.abort();
  await dialogRef.value?.close();
}
async function manual(): Promise<void> {
  if (!busy.value) await dialogRef.value?.close(() => emit('manual'));
}
async function save(): Promise<void> {
  if (busy.value || !result.value || !await formRef.value?.validate().catch(() => false)) return;
  if (selected.value.size === 0 || selected.value.size > 200) { ElMessage.warning('请勾选 1—200 个模型'); return; }
  saving.value = true;
  try {
    const connection = { ...state.value.connection, displayName: state.value.connection.displayName.trim() || new URL(state.value.connection.baseUrl).hostname.slice(0, 64), baseUrl: state.value.connection.baseUrl.trim(), apiKey: state.value.connection.apiKey.trim() };
    const models = selectedModels(result.value.models, selected.value, state.value.configuration);
    const next = await run(() => importModels({ connection, models, reason: '管理后台批量添加并启用模型' }));
    if (next) {
      ElMessage.success(`新增并启用 ${next.createdCount} 个模型，重新启用 ${next.enabledCount} 个已有模型`);
      state.value.connection.apiKey = '';
      await dialogRef.value?.close(() => emit('saved', next));
    }
  } finally { saving.value = false; }
}
</script>

<template>
  <AdminDialog ref="dialogRef" title="添加模型" width="min(960px, calc(100vw - 32px))" :before-close="close" :close-on-click-modal="false" @closed="emit('close')">
    <el-form ref="formRef" :model="state" :rules="rules" label-position="top" :disabled="busy">
      <section class="form-section">
        <h3>连接服务</h3>
        <div class="form-grid">
          <el-form-item v-if="connections.length" label="服务接口" class="form-field-wide"><el-select :model-value="state.connection.id" @change="chooseConnection"><el-option :value="0" label="填写新的 URL 和 API Key" /><el-option v-for="connection in connections" :key="connection.id" :value="connection.id" :label="`${connection.displayName} · ${connection.baseUrl}`" /></el-select></el-form-item>
          <el-form-item label="服务 URL" prop="connection.baseUrl"><el-input v-model="state.connection.baseUrl" :disabled="state.connection.id !== 0" placeholder="https://api.example.com/v1" maxlength="500" /></el-form-item>
          <el-form-item label="API Key" prop="connection.apiKey"><el-input v-model="state.connection.apiKey" type="password" show-password autocomplete="new-password" maxlength="4096" :placeholder="existing?.hasApiKey ? '留空使用已保存的 API Key' : '填写 API Key'" /></el-form-item>
          <el-form-item label="模型列表接口"><el-select v-model="catalogProtocol"><el-option value="openai-completions" label="OpenAI 兼容" /><el-option value="anthropic-messages" label="Anthropic" /></el-select></el-form-item>
          <el-form-item label="服务名称" prop="connection.displayName"><el-input v-model="state.connection.displayName" placeholder="留空使用服务地址名称" maxlength="64" /></el-form-item>
        </div>
        <el-button type="primary" :loading="fetching" @click="fetchModels">{{ result ? '重新拉取模型列表' : '拉取模型列表' }}</el-button>
      </section>
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="catalog-notice" />
      <template v-if="result">
        <section class="form-section">
          <h3>勾选要启用的模型</h3>
          <div class="catalog-toolbar"><el-input v-model="keyword" clearable placeholder="搜索模型 ID 或名称" aria-label="搜索模型 ID 或名称" /><span aria-live="polite">已勾选 {{ selected.size }} / 200 个</span><el-button :disabled="!selected.size" @click="tableRef?.clearSelection()">清除勾选</el-button></div>
          <el-alert v-if="result.truncated" :title="`当前已获取 ${result.models.length} 个模型，服务目录未全部读取。可使用手动添加录入其余模型。`" type="warning" :closable="false" show-icon class="catalog-notice" />
          <el-table ref="tableRef" :data="shown" row-key="modelId" border max-height="290" empty-text="没有匹配的模型，服务商可能未提供模型目录" @selection-change="selectionChanged">
            <el-table-column type="selection" :reserve-selection="true" width="48" />
            <el-table-column prop="modelId" label="模型 ID" min-width="250" show-overflow-tooltip />
            <el-table-column prop="displayName" label="模型名称" min-width="220" show-overflow-tooltip />
          </el-table>
        </section>
        <section class="form-section">
          <h3>所选模型的用途与能力</h3>
          <p class="form-hint">模型目录通常只提供 ID。请按服务商说明填写所选模型的共同能力；不同用途或能力的模型可分批添加，之后也可逐个编辑。</p>
          <ImportModelCapabilities v-model="state.configuration" />
          <p class="form-hint">勾选的模型会一并启用。新模型还需配置价格后才能调用；已有模型保留原能力与价格。未勾选的模型不受影响。</p>
        </section>
      </template>
    </el-form>
    <template #footer><el-button :disabled="busy" @click="manual">手动添加</el-button><el-button :disabled="saving" @click="close">取消</el-button><el-button type="primary" :disabled="!result || !selected.size || selected.size > 200 || fetching" :loading="saving" @click="save">{{ selected.size ? `添加并启用 ${selected.size} 个模型` : '添加并启用' }}</el-button></template>
  </AdminDialog>
</template>
<style scoped>
.catalog-toolbar { display: flex; gap: 12px; align-items: center; margin-bottom: 12px; flex-wrap: wrap; }
.catalog-toolbar :deep(.el-input) { width: min(360px, 100%); }
.catalog-toolbar span { color: var(--el-text-color-secondary); font-size: 14px; }
.catalog-notice { margin: 12px 0; }
</style>
