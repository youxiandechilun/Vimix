<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import { onMounted, ref } from "vue";
import { errorMessage, time } from "@/api";
import { dateRangeFilters } from "@/http/date-filters";
import type { DateRange } from "@/http/date-filters";
import PageState from "@/components/PageState.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useResource } from "@/composables/use-resource";
import { useTableSelection } from "@/composables/use-table-selection";
import { usageApi } from "@/modules/usage/api";
import UsageDetailDialog from "@/modules/usage/UsageDetailDialog.vue";
import { contentTypes, purposeLabels, usagePoints, usageQuantity, usageStatuses } from "@/modules/usage/labels";
import type { ContentType, UsageFilters, UsageStatus } from "@/modules/usage/types";

const keyword = ref("");
const type = ref<ContentType | "">("");
const status = ref<UsageStatus | "">("");
const dates = ref<DateRange | null>(null);
const dateError = ref<string>();
const page = ref(1);
const pageSize = ref(20);
const applied = ref<Omit<UsageFilters, "page" | "pageSize">>({ keyword: "", type: "", status: "" });
const selectedId = ref<number | null>(null);
const { data, loading, error, reload } = useResource((signal) => usageApi.list({ ...applied.value, page: page.value, pageSize: pageSize.value }, signal));
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
function search(): void {
  try {
    applied.value = { keyword: keyword.value.trim(), type: type.value, status: status.value, ...dateRangeFilters(dates.value) };
    dateError.value = undefined;
    page.value = 1;
    void reload();
  } catch (cause: unknown) { dateError.value = errorMessage(cause); }
}
function reset(): void { keyword.value = ""; type.value = ""; status.value = ""; dates.value = null; search(); }
onMounted(reload);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>使用记录</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-form inline class="filter-bar" @submit.prevent="search">
      <el-form-item label="用户"><el-input v-model="keyword" placeholder="搜索昵称或账号" clearable :maxlength="100" style="width: 210px" /></el-form-item>
      <el-form-item label="内容类型"><el-select v-model="type" clearable placeholder="全部类型" style="width: 140px"><el-option v-for="(label, value) in contentTypes" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item label="扣费状态"><el-select v-model="status" clearable placeholder="全部状态" style="width: 160px"><el-option v-for="(label, value) in usageStatuses" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item label="使用日期（北京时间）" :error="dateError"><el-date-picker v-model="dates" type="daterange" value-format="YYYY-MM-DD" format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" unlink-panels clearable style="width: 300px; max-width: 100%" @change="dateError = undefined" /></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table ref="tableRef" v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无符合条件的使用记录" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="用户" min-width="150"><template #default="{ row }"><span>{{ row.user.nickname }}</span><small v-if="row.user.accountName" class="usage-account">{{ row.user.accountName }}</small></template></el-table-column>
        <el-table-column label="内容类型" width="110"><template #default="{ row }">{{ contentTypes[row.contentType as ContentType] }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column label="使用场景" min-width="120"><template #default="{ row }">{{ purposeLabels[row.purpose] ?? "其他场景" }}</template></el-table-column>
        <el-table-column prop="modelName" label="模型" min-width="160" show-overflow-tooltip />
        <el-table-column label="使用数量" min-width="160" align="right"><template #default="{ row }">{{ usageQuantity(row) }}</template></el-table-column>
        <el-table-column label="消耗积分" min-width="130" align="right"><template #default="{ row }">{{ usagePoints(row.consumedMicro) }}</template></el-table-column>
        <el-table-column label="扣费状态" width="130"><template #default="{ row }"><el-tag :type="row.status === 'SETTLED' ? 'success' : row.status === 'RECONCILING' ? 'warning' : 'info'">{{ usageStatuses[row.status as UsageStatus] }}</el-tag></template></el-table-column>
        <el-table-column label="使用时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="操作" fixed="right" width="110"><template #default="{ row }"><el-button link type="primary" aria-haspopup="dialog" @click="selectedId = row.id">查看详情</el-button></template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.total ?? 0" :disabled="loading" @current-change="reload" @size-change="reload" /></div>
    </PageState>
    <p class="usage-note">记录已创建计费授权的模型使用；文字、图片、视频按所用模型类型区分。图片和视频数量为“已交付 / 计划数量”，文字数量为四类模型计量单位合计，不等于汉字字数。纯本地合成等未创建计费授权的操作不在此列表中。</p>
    <UsageDetailDialog v-if="selectedId !== null" :key="selectedId" :record-id="selectedId" @close="selectedId = null" />
  </div>
</template>

<style scoped>
.usage-account { display: block; color: var(--el-text-color-secondary); font-size: 12px; }
.usage-note { margin: 16px 0 0; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.8; }
</style>
