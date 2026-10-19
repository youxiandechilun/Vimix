<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref } from "vue";
import { run } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { getAccess, updateMethod } from "@/modules/access/api";
import { methodLabels } from "@/modules/access/types";
import type { AccessMethod, MethodRow } from "@/modules/access/types";

const { data, loading, error, reload } = useResource(getAccess);
const pending = ref<AccessMethod | null>(null);
onMounted(reload);

async function toggleMethod(method: MethodRow): Promise<void> {
  if (pending.value) return;
  pending.value = method.method;
  try {
    const hint = method.method === "PASSWORD" ? "关闭后停止新的账号密码注册，已有账号仍可使用密码登录。"
      : method.enabled ? "关闭后将停止对应的验证码注册与登录。" : "请先确认对应消息通道已经测试通过。";
    const reason = await askReason(`${method.enabled ? "关闭" : "开放"}${methodLabels[method.method]}`, hint);
    if (!reason) return;
    const next = await run(() => updateMethod(method.method, !method.enabled, reason), "登录注册方式已更新");
    if (next) data.value = next;
  } finally { pending.value = null; }
}
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.methods ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>登录注册方式</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <PageState :loading="loading" :error="error" :empty="data?.methods.length === 0" empty-text="暂无登录注册方式" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="data?.methods ?? []" border row-key="method" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="方式" min-width="240"><template #default="{ row }">{{ methodLabels[row.method as AccessMethod] }}</template></el-table-column>
        <el-table-column label="状态" width="120"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? "开放" : "关闭" }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="120" fixed="right"><template #default="{ row }"><el-button link type="primary" :loading="pending === row.method" :disabled="pending !== null" @click="toggleMethod(row)">{{ row.enabled ? "关闭" : "开放" }}</el-button></template></el-table-column>
      </el-table>
      <p class="muted">账号密码登录始终保留。邮箱和手机号方式需对应消息通道测试通过；验证码登录仅用于已有账号，不会自动注册。</p>
    </PageState>
  </div>
</template>
