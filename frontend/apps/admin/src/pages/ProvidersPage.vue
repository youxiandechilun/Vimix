<script setup lang="ts">
import { computed, onMounted, onScopeDispose, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessageBox } from 'element-plus';
import { run, time } from '@/api';
import PageState from '@/components/PageState.vue';
import { useResource } from '@/composables/use-resource';
import CatalogImportDialog from '@/modules/models/catalog/CatalogImportDialog.vue';
import ProviderFormDialog from '@/modules/models/providers/ProviderFormDialog.vue';
import { deleteProvider, getProviders } from '@/modules/models/providers/api';
import type { ModelConnection } from '@/modules/models/types';

const router = useRouter();
const { data, loading, error, reload } = useResource(getProviders);
const keyword = ref('');
const appliedKeyword = ref('');
const page = ref(1);
const pageSize = ref(20);
const editing = ref<ModelConnection | null>(null);
const formOpen = ref(false);
const importing = ref<ModelConnection | null>(null);
const pending = ref<number | null>(null);
const editRequest = new AbortController();
let active = true;
onScopeDispose(() => { active = false; editRequest.abort(); });
const shown = computed(() => (data.value ?? []).filter(row => `${row.displayName} ${row.baseUrl}`.toLowerCase().includes(appliedKeyword.value)));
const paged = computed(() => shown.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value));
onMounted(reload);
function search(): void { appliedKeyword.value = keyword.value.trim().toLowerCase(); page.value = 1; }
function reset(): void { keyword.value = ''; search(); }
function create(): void { editing.value = null; formOpen.value = true; }
async function edit(row: ModelConnection, discover = false): Promise<void> {
  if (pending.value !== null) return;
  pending.value = row.id;
  try {
    const latest = await run(() => getProviders(editRequest.signal));
    if (!latest || !active) return;
    data.value = latest;
    const current = latest.find(item => item.id === row.id);
    if (!current) { await reload(); return; }
    if (discover) importing.value = current;
    else { editing.value = current; formOpen.value = true; }
  } finally { pending.value = null; }
}
async function saved(provider: ModelConnection, discover: boolean): Promise<void> {
  formOpen.value = false;
  editing.value = null;
  await reload();
  if (discover && active) importing.value = provider;
}
async function closeForm(): Promise<void> { formOpen.value = false; editing.value = null; await reload(); }
async function closeImport(): Promise<void> { importing.value = null; await reload(); }
async function remove(row: ModelConnection): Promise<void> {
  if (pending.value !== null || row.modelCount) return;
  try { await ElMessageBox.confirm(`删除供应商“${row.displayName}”？已保存的 URL 和 API Key 将一并删除。`, '删除供应商', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }); }
  catch { return; }
  pending.value = row.id;
  try {
    const removed = await run(async () => { await deleteProvider(row.id, '管理后台删除空供应商'); return true; }, '供应商已删除');
    if (removed) { page.value = 1; await reload(); }
  } finally { pending.value = null; }
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>供应商</h2><div class="toolbar"><el-button :loading="loading" :disabled="pending !== null" @click="reload">刷新</el-button><el-button type="primary" :disabled="pending !== null" @click="create">新增供应商</el-button></div></div>
    <el-form inline @submit.prevent="search">
      <el-form-item label="供应商"><el-input v-model="keyword" clearable placeholder="搜索供应商名称或 URL" @keyup.enter="search" /></el-form-item>
      <el-form-item><el-button type="primary" @click="search">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading" :error="error" :empty="data !== null && shown.length === 0" :empty-text="data?.length ? '没有符合条件的供应商' : '暂无供应商，请新增供应商后获取模型'" @retry="reload">
      <el-table :data="paged" border row-key="id">
        <el-table-column prop="displayName" label="供应商" min-width="170" show-overflow-tooltip />
        <el-table-column prop="baseUrl" label="服务 URL" min-width="260" show-overflow-tooltip />
        <el-table-column label="API Key" width="110" align="center"><template #default="{ row }"><el-tag :type="row.hasApiKey ? 'success' : 'warning'">{{ row.hasApiKey ? '已配置' : '未配置' }}</el-tag></template></el-table-column>
        <el-table-column prop="modelCount" label="模型数" width="90" align="center" />
        <el-table-column label="更新时间" width="180"><template #default="{ row }">{{ time(row.updatedAt) }}</template></el-table-column>
        <el-table-column label="操作" width="300" fixed="right"><template #default="{ row }">
          <el-button link type="primary" @click="router.push(`/model-providers/${row.id}`)">查看模型</el-button>
          <el-button link type="primary" :disabled="pending !== null" :loading="pending === row.id" @click="edit(row, true)">获取模型</el-button>
          <el-button link type="primary" :disabled="pending !== null" @click="edit(row)">编辑</el-button>
          <el-button link type="danger" :disabled="pending !== null || loading || row.modelCount > 0" :title="row.modelCount ? '请先删除该供应商下的模型' : undefined" @click="remove(row)">删除</el-button>
        </template></el-table-column>
      </el-table>
      <el-pagination v-model:current-page="page" v-model:page-size="pageSize" :total="shown.length" :page-sizes="[20, 50, 100]" layout="total, sizes, prev, pager, next" class="provider-pagination" @size-change="page = 1" />
    </PageState>
    <ProviderFormDialog v-if="formOpen" :initial="editing" @close="closeForm" @saved="saved" />
    <CatalogImportDialog v-if="importing" :provider="importing" kind="TEXT" @close="closeImport" @saved="closeImport" />
  </div>
</template>

<style scoped>
.provider-pagination { margin-top: 20px; flex-wrap: wrap; gap: 8px; }
</style>
