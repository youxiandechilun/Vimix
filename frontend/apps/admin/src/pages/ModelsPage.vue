<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';
import { useAdmin } from '@/session';
import AdminPagination from '@/components/AdminPagination.vue';
import DeleteRecordDialog from '@/components/deletion/DeleteRecordDialog.vue';
import PageState from '@/components/PageState.vue';
import ModelFormDialog from '@/modules/models/ModelFormDialog.vue';
import ModelKindTag from '@/modules/models/ModelKindTag.vue';
import PriceFormDialog from '@/modules/models/PriceFormDialog.vue';
import LocalModelsDialog from '@/modules/models/local/LocalModelsDialog.vue';
import LocalModelsPanel from '@/modules/models/local/LocalModelsPanel.vue';
import ProviderFormDialog from '@/modules/models/providers/ProviderFormDialog.vue';
import ProviderModelsDialog from '@/modules/models/providers/ProviderModelsDialog.vue';
import { useTableViewport } from '@/composables/use-table-viewport';
import { kindLabels } from '@/modules/models/types';
import { protocolLabels } from '@/modules/models/protocol-capabilities';
import type { ModelConnection, ModelKind } from '@/modules/models/types';
import { providerMatches, summarizeProviders } from '@/modules/models/providers/provider-model-list';
import { useProviderModelWorkflow } from '@/modules/models/providers/use-provider-model-workflow';

const route = useRoute();
const admin = useAdmin();
const title = computed(() => String(route.meta.title ?? '模型'));
const { isNarrow } = useTableViewport();
const keyword = ref('');
const appliedKeyword = ref('');
const currentPage = ref(1);
const pageSize = ref(10);
const { data, loading, error, reload, dialog, listState, pending, openModels, openProvider, openLocal, closeList,
  candidates, catalogLoading, catalogError, catalogTraceId, catalogTruncated, catalogProtocol, discoverCatalog, addCandidate, removeCandidate,
  finishChild, providerSaved, openModel, openDraft, modelSaved, changeModels, requestDeleteProvider,
  removeProvider, removeModel, providerDeleted } = useProviderModelWorkflow(() => '', () => admin.token);
const summaries = computed(() => data.value ? summarizeProviders(data.value) : []);
const filtered = computed(() => summaries.value.filter(row => providerMatches(row, appliedKeyword.value)));
const rows = computed(() => filtered.value.slice((currentPage.value - 1) * pageSize.value, currentPage.value * pageSize.value));
let modelsTrigger: HTMLElement | null = null;
onMounted(reload);
function search(): void { appliedKeyword.value = keyword.value.trim(); currentPage.value = 1; }
function reset(): void { keyword.value = ''; search(); }
function kindSummary(kinds: ModelKind[]): string { return kinds.map(kind => kindLabels[kind]).join(' / '); }
function protocolLabel(protocol: string): string { return protocolLabels[protocol] ?? protocol; }
function showModels(provider: ModelConnection, event: MouseEvent): void {
  modelsTrigger = event.currentTarget instanceof HTMLElement ? event.currentTarget : null;
  openModels(provider);
}
async function closeModels(): Promise<void> {
  closeList();
  await nextTick();
  if (modelsTrigger?.isConnected) modelsTrigger.focus();
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>{{ title }}</h2><div class="toolbar"><el-button :loading="loading" :disabled="pending !== null" @click="reload">刷新</el-button><el-button type="primary" :disabled="pending !== null || dialog !== null" @click="openProvider()">新增供应商</el-button></div></div>
    <el-form inline @submit.prevent="search">
      <el-form-item label="供应商"><el-input v-model="keyword" clearable placeholder="名称、URL 或已启用模型" @keyup.enter="search" /></el-form-item>
      <el-form-item><el-button type="primary" @click="search">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading" :error="error" :empty="data !== null && filtered.length === 0" :empty-text="data?.providers.length ? '没有符合条件的供应商' : '暂无供应商，请先新增供应商'" @retry="reload">
      <el-table :data="rows" border row-key="provider.id" class="provider-table">
        <el-table-column label="供应商" min-width="140" show-overflow-tooltip><template #default="{ row }"><span class="provider-name">{{ row.provider.displayName }}</span></template></el-table-column>
        <el-table-column label="模型协议" min-width="125"><template #default="{ row }"><el-tooltip v-if="row.protocols.length" :content="row.protocols.map(protocolLabel).join('、')"><span class="cell-ellipsis">{{ row.protocols.length > 1 ? `${row.protocols.length} 种协议` : protocolLabel(row.protocols[0]) }}</span></el-tooltip><span v-else class="provider-muted">尚未配置</span></template></el-table-column>
        <el-table-column label="服务 URL" min-width="170"><template #default="{ row }"><el-tooltip :content="row.provider.baseUrl"><span class="provider-url cell-ellipsis">{{ row.provider.baseUrl }}</span></el-tooltip></template></el-table-column>
        <el-table-column label="API Key" width="88" align="center"><template #default="{ row }"><el-tag :type="row.provider.hasApiKey ? 'success' : 'warning'">{{ row.provider.hasApiKey ? '已配置' : '未配置' }}</el-tag></template></el-table-column>
        <el-table-column label="模型数" width="90" align="center"><template #default="{ row }">{{ row.totalCount }}</template></el-table-column>
        <el-table-column label="已启用用途 / 模型" min-width="220"><template #default="{ row }"><el-tooltip v-if="row.enabledNames.length" :content="`${kindSummary(row.enabledKinds)} · ${row.enabledNames.join('、')}`" placement="top"><div class="enabled-models"><div class="enabled-kinds"><ModelKindTag v-for="kind in row.enabledKinds" :key="kind" :kind="kind" with-icon :label="kind === 'TRANSCRIPTION' ? '音频' : undefined" /></div><span class="cell-ellipsis enabled-names">{{ row.enabledNames.join('、') }}</span></div></el-tooltip><span v-else class="provider-muted">暂无启用模型</span></template></el-table-column>
        <el-table-column label="操作" width="180" :fixed="isNarrow ? false : 'right'" align="center"><template #default="{ row }"><el-button link type="primary" :disabled="pending !== null" :aria-label="`查看${row.provider.displayName}的模型列表`" @click="showModels(row.provider, $event)">模型列表</el-button><el-button link type="primary" :disabled="pending !== null" :aria-label="`编辑供应商${row.provider.displayName}`" @click="openProvider(row.provider)">编辑</el-button><el-tooltip :disabled="row.totalCount === 0" content="请先删除该供应商下的全部模型"><span class="delete-action"><el-button link type="danger" :disabled="pending !== null || loading || row.totalCount > 0" :aria-label="`删除空供应商${row.provider.displayName}`" @click="requestDeleteProvider(row.provider)">删除</el-button></span></el-tooltip></template></el-table-column>
      </el-table>
    </PageState>
    <AdminPagination v-model:current-page="currentPage" v-model:page-size="pageSize" :total="filtered.length" :disabled="loading || pending !== null" />
    <LocalModelsPanel :disabled="pending !== null || dialog !== null" @open="openLocal" />
    <ProviderModelsDialog v-if="dialog?.kind === 'models'" :provider="dialog.provider" :models="data?.models ?? []" v-model:state="listState" :loading="loading" :error="error" :pending="pending !== null"
      :candidates="candidates" :catalog-loading="catalogLoading" :catalog-error="catalogError" :catalog-trace-id="catalogTraceId" :catalog-truncated="catalogTruncated" v-model:catalog-protocol="catalogProtocol"
      @close="closeModels" @reload="reload" @discover="discoverCatalog" @manual="addCandidate" @remove-candidate="removeCandidate" @configure-draft="openDraft"
      @edit="openModel($event, 'edit')" @price="openModel($event, 'price')" @delete="openModel($event, 'deleteModel')" @status="changeModels" />
    <ProviderFormDialog v-else-if="dialog?.kind === 'provider'" :initial="dialog.provider" @close="dialog = null; reload()" @saved="providerSaved" />
    <ModelFormDialog v-else-if="dialog?.kind === 'draft'" mode="create" :provider="dialog.provider" :draft="dialog.draft" @close="finishChild" @saved="modelSaved" />
    <ModelFormDialog v-else-if="dialog?.kind === 'edit'" :initial="dialog.model" @close="finishChild" @saved="modelSaved" />
    <PriceFormDialog v-else-if="dialog?.kind === 'price'" :model="dialog.model" @close="finishChild" @saved="modelSaved" />
    <DeleteRecordDialog v-else-if="dialog?.kind === 'deleteProvider'" title="删除空供应商" :object-name="dialog.provider.displayName" impact="删除该供应商的地址与凭据配置。只有名下没有模型的供应商才可删除。" :remove="removeProvider" @close="dialog = null" @deleted="providerDeleted" />
    <DeleteRecordDialog v-else-if="dialog?.kind === 'deleteModel'" title="删除模型" :object-name="dialog.model.model.displayName" variant="simple" :remove="removeModel" @close="finishChild" @deleted="finishChild" />
    <LocalModelsDialog v-else-if="dialog?.kind === 'local'" :model="dialog.model" @close="dialog = null" />
  </div>
</template>

<style scoped>
.provider-name { font-weight: 500; }
.provider-url { color: var(--el-text-color-regular); font-size: 13px; }
.provider-muted, .enabled-names { color: var(--el-text-color-secondary); font-size: 13px; }
.enabled-models { display: flex; align-items: center; gap: 8px; min-width: 0; }
.enabled-kinds { display: flex; flex-wrap: wrap; gap: 4px; flex: 0 0 auto; max-width: 50%; }
.enabled-names { flex: 1; min-width: 0; }
.cell-ellipsis { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.delete-action { display: inline-flex; margin-left: 10px; }
.admin-pagination { margin-top: 20px; }
</style>
