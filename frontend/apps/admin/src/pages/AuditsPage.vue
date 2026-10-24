<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref } from "vue";
import { time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { listingApi } from "./listing/api";

const actions: Record<string, string> = { ADMIN_LOGIN: "管理员登录", USER_STATUS: "修改用户状态", USER_PASSWORD_RESET: "重置用户密码", CREDIT_ADJUST: "补偿积分", PLAN_VERSION: "发布套餐版本", PLAN_ENABLE: "修改套餐状态", PACKAGE_VERSION: "发布积分包版本", PACKAGE_ENABLE: "修改积分包状态", MODEL_SAVE: "保存模型", MODEL_ENABLE: "修改模型状态", MODEL_DEFAULT: "设置默认模型", MODEL_PRICE: "发布模型价格", REGISTRATION_METHOD: "修改注册方式", MESSAGE_CHANNEL: "保存消息通道", MESSAGE_CHANNEL_TEST: "测试消息通道", VERIFY_POLICY: "修改验证码规则", PAYMENT_CHANNEL: "保存支付通道", BILLING_USAGE_EVIDENCE: "补录用量证据", BILLING_WAIVE: "平台承担待核费用" };
const targets: Record<string, string> = { user: "用户", plan: "会员套餐", plan_version: "套餐版本", package: "积分包", package_version: "积分包版本", model: "模型", model_config: "模型配置", method: "注册方式", channel: "消息通道", policy: "验证码规则", payment_channel: "支付通道", billing_authorization: "计费单元", admin: "管理员" };
const page = ref(1);
const pageSize = ref(20);
const { data, loading, error, reload } = useResource((signal) => listingApi.audits(page.value, signal, pageSize.value));
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>审计日志</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无审计记录" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="操作时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="管理员" width="130"><template #default="{ row }">{{ row.adminName ?? "系统" }}</template></el-table-column>
        <el-table-column label="操作" min-width="170"><template #default="{ row }">{{ actions[row.action] ?? row.action }}</template></el-table-column>
        <el-table-column label="对象类型" width="130"><template #default="{ row }">{{ targets[row.targetType] ?? row.targetType }}</template></el-table-column>
        <el-table-column label="原因" min-width="180" show-overflow-tooltip><template #default="{ row }">{{ row.reason || "—" }}</template></el-table-column>
        <el-table-column label="摘要" min-width="240" show-overflow-tooltip><template #default="{ row }">{{ row.detail || "—" }}</template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.total ?? 0" :disabled="loading" @current-change="reload" @size-change="reload" /></div>
    </PageState>
  </div>
</template>
