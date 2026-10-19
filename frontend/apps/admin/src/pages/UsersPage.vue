<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import UserDetailDialog from "@/modules/users/UserDetailDialog.vue";
import { useUserDetail } from "@/modules/users/use-user-detail";
import { listingApi } from "./listing/api";
import DeleteRecordDialog from "@/components/deletion/DeleteRecordDialog.vue";
import type { UserSummary } from "./listing/types";

const route = useRoute();
const router = useRouter();
const keyword = ref("");
const appliedKeyword = ref("");
const page = ref(1);
const pageSize = ref(20);
const deleting = ref<UserSummary | null>(null);
const { selectedId, busy: operationBusy, open, close, setBusy } = useUserDetail();
const list = useResource((signal) => listingApi.users(appliedKeyword.value, page.value, signal, pageSize.value));
const { data, loading, error, reload } = list;
function search(): void { appliedKeyword.value = keyword.value.trim(); page.value = 1; void reload(); }
function reset(): void { keyword.value = ""; search(); }
function removeUser(reason: string): Promise<void> {
  if (!deleting.value) return Promise.reject(new Error("未选择用户"));
  return listingApi.deleteUser(deleting.value.id, reason);
}
async function deleted(): Promise<void> {
  deleting.value = null;
  clearSelection();
  await reload();
}
async function closeDetail(): Promise<void> {
  if (operationBusy.value) return;
  close();
  if (route.query.user === undefined) return;
  const query = { ...route.query };
  delete query.user;
  await router.replace({ query, hash: route.hash });
}
watch(() => route.query.user, (value) => {
  const id = typeof value === "string" ? Number(value) : NaN;
  if (Number.isSafeInteger(id) && id > 0) open(id);
}, { immediate: true });
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>用户管理</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-form inline class="filter-bar" @submit.prevent="search">
      <el-form-item label="搜索用户"><el-input v-model="keyword" placeholder="账号名、昵称、邮箱或手机号" clearable maxlength="100" style="width: 290px" /></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无符合条件的用户" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="账号" min-width="160"><template #default="{ row }">{{ row.accountName || "未设置账号名" }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column prop="nickname" label="昵称" min-width="130" />
        <el-table-column label="邮箱" min-width="200"><template #default="{ row }">{{ row.email || "—" }}</template></el-table-column>
        <el-table-column label="手机号" width="150"><template #default="{ row }">{{ row.phone || "—" }}</template></el-table-column>
        <el-table-column label="账号状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'">{{ row.status === "ACTIVE" ? "正常" : row.status === "DISABLED" ? "已停用" : "未知状态" }}</el-tag></template></el-table-column>
        <el-table-column label="注册时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="操作" fixed="right" width="180"><template #default="{ row }">
          <el-button link type="primary" aria-haspopup="dialog" :disabled="operationBusy || deleting !== null" @click="open(row.id)">查看详情</el-button>
          <el-button link type="danger" aria-haspopup="dialog" :aria-label="`删除用户${row.nickname}`" :disabled="operationBusy || deleting !== null || loading" @click="deleting = row">删除</el-button>
        </template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.total ?? 0" :disabled="loading" @current-change="reload" @size-change="reload" /></div>
    </PageState>
    <UserDetailDialog v-if="selectedId !== null" :user-id="selectedId" @close="closeDetail" @updated="reload" @busy-change="setBusy" />
    <DeleteRecordDialog v-if="deleting" title="删除用户" :object-name="`${deleting.nickname}（${deleting.accountName || deleting.email || deleting.phone || '未设置账号名'}）`" impact="删除后该用户无法再登录。已有订单、积分或创作记录的用户无法删除，系统会说明具体原因。" :remove="removeUser" @close="deleting = null" @deleted="deleted" />
  </div>
</template>
