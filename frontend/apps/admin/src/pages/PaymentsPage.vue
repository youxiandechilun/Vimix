<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { computed, onMounted, onScopeDispose, ref } from "vue";
import { ElMessage } from "element-plus";
import { run } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { channelName, getPaymentChannels, paymentDraft, paymentProviders, paymentStatuses } from "@/modules/payments/api";
import type { PaymentChannel, PaymentDraft, PaymentProvider, PaymentStatus } from "@/modules/payments/api";
import PaymentFormDialog from "@/modules/payments/PaymentFormDialog.vue";

const { data, loading, error, reload } = useResource(getPaymentChannels);
const status = ref<PaymentStatus | "">("");
const appliedStatus = ref<PaymentStatus | "">("");
const pending = ref<string | null>(null);
const editController = new AbortController();
onScopeDispose(() => editController.abort());
const editing = ref<{ channel: PaymentChannel; draft: PaymentDraft } | null>(null);
const shown = computed(() => (data.value ?? []).filter((row) => !appliedStatus.value || row.status === appliedStatus.value));
onMounted(reload);
function reset(): void { status.value = ""; appliedStatus.value = ""; }

async function edit(channel: PaymentChannel): Promise<void> {
  if (pending.value !== null) return;
  pending.value = channel.channel;
  try {
    // 列表契约包含完整通道配置；编辑前重新读取，不假设存在详情接口。
    const latest = await run(() => getPaymentChannels(editController.signal));
    if (!latest) return;
    data.value = latest;
    const current = latest.find((row) => row.channel === channel.channel);
    if (!current) { ElMessage.warning("该支付通道已不存在，请刷新后重试"); return; }
    const draft = await run(async () => paymentDraft(current));
    if (draft) editing.value = { channel: current, draft };
  } finally { pending.value = null; }
}
function saved(channels: PaymentChannel[]): void { data.value = channels; editing.value = null; }
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => shown.value);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>支付通道</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-form inline @submit.prevent="appliedStatus = status">
      <el-form-item label="状态"><el-select v-model="status" clearable style="width: 160px"><el-option v-for="(label, value) in paymentStatuses" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item><el-button type="primary" @click="appliedStatus = status">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading" :error="error" :empty="data !== null && shown.length === 0" :empty-text="data?.length ? '没有符合筛选条件的支付通道' : '暂无支付通道，请检查后端初始化配置'" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="shown" border row-key="channel" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="通道" min-width="150"><template #default="{ row }">{{ channelName(row.channel) }}</template></el-table-column>
        <el-table-column label="服务商" min-width="180"><template #default="{ row }">{{ paymentProviders[row.provider as PaymentProvider] }}<el-tag v-if="row.provider === 'DEV_SANDBOX'" type="warning" size="small" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'">{{ paymentStatuses[row.status as PaymentStatus] }}</el-tag></template></el-table-column>
        <el-table-column label="商户号" min-width="180"><template #default="{ row }">{{ row.merchantId || "—" }}</template></el-table-column>
        <el-table-column label="商户密钥" min-width="150"><template #default="{ row }"><el-tag v-if="row.provider === 'EPAY'" :type="row.secretConfigured ? 'success' : 'warning'">{{ row.secretConfigured ? '已配置' : '未配置' }}</el-tag><span v-else>无需配置</span></template></el-table-column>
        <el-table-column label="操作" width="110" fixed="right"><template #default="{ row }"><el-button link type="primary" :disabled="pending !== null" :loading="pending === row.channel" @click="edit(row)">配置</el-button></template></el-table-column>
      </el-table>
      <p class="muted">易支付使用通用 epay 协议，可通过异步通知和主动查询确认到账。支付通道未启用时，客户端购买入口保持禁用。</p>
    </PageState>
    <PaymentFormDialog v-if="editing" :channel="editing.channel" :draft="editing.draft" @close="editing = null" @saved="saved" />
  </div>
</template>
