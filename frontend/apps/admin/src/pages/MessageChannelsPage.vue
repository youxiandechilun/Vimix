<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, onScopeDispose, ref } from "vue";
import { ElMessage } from "element-plus";
import { run, time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { getAccess, testChannel } from "@/modules/access/api";
import { channelDraft } from "@/modules/access/channel-config";
import type { ChannelDraft } from "@/modules/access/channel-config";
import ChannelFormDialog from "@/modules/access/ChannelFormDialog.vue";
import { channelLabels, channelStatusLabels, providerLabels } from "@/modules/access/types";
import type { AccessConfig, ChannelRow, MessageChannel, MessageProvider } from "@/modules/access/types";

const { data, loading, error, reload } = useResource(getAccess);
const editing = ref<{ channel: ChannelRow; draft: ChannelDraft } | null>(null);
const pending = ref<MessageChannel | null>(null);
const editController = new AbortController();
onScopeDispose(() => editController.abort());
const targets = ref<Record<MessageChannel, string>>({ EMAIL: "", SMS: "" });
const targetErrors = ref<Record<MessageChannel, string>>({ EMAIL: "", SMS: "" });
onMounted(reload);

async function edit(channel: ChannelRow): Promise<void> {
  if (pending.value) return;
  pending.value = channel.channel;
  try {
    // 此接口返回完整通道配置；重新读取后定位记录，不以陈旧表格行直接回填。
    const next = await run(() => getAccess(editController.signal));
    if (!next) return;
    data.value = next;
    const current = next.channels.find((row) => row.channel === channel.channel);
    if (!current) { ElMessage.warning("该消息通道已不存在，请刷新后重试"); return; }
    const draft = await run(async () => channelDraft(current));
    if (draft) editing.value = { channel: current, draft };
  } finally { pending.value = null; }
}

async function test(channel: ChannelRow): Promise<void> {
  if (pending.value) return;
  const target = targets.value[channel.channel].trim();
  const isValid = channel.provider === "DEV_MAILBOX" || (channel.channel === "EMAIL" ? /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(target) : /^\+?\d{6,15}$/.test(target));
  targetErrors.value[channel.channel] = isValid ? "" : channel.channel === "EMAIL" ? "请填写有效的接收邮箱" : "请填写 6 至 15 位接收手机号";
  if (!isValid) return;
  pending.value = channel.channel;
  try {
    const next = await run(() => testChannel(channel.channel, target));
    if (!next) return;
    data.value = next;
    const result = next.channels.find((row) => row.channel === channel.channel);
    if (result?.status === "VERIFIED") ElMessage.success(result.lastTestResult ?? "测试消息已受理，请确认是否收到");
    else ElMessage.warning(result?.lastTestResult ?? "测试未通过，请检查通道配置后重试");
  } finally { pending.value = null; }
}

function saved(next: AccessConfig): void { data.value = next; editing.value = null; }
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.channels ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>消息通道</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <PageState :loading="loading" :error="error" :empty="data?.channels.length === 0" empty-text="暂无消息通道" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="data?.channels ?? []" border row-key="channel" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="通道" width="90"><template #default="{ row }">{{ channelLabels[row.channel as MessageChannel] }}</template></el-table-column>
        <el-table-column label="服务商" min-width="170"><template #default="{ row }">{{ providerLabels[row.provider as MessageProvider] }}<el-tag v-if="row.provider === 'DEV_MAILBOX'" type="warning" size="small" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column label="发件人／签名" min-width="180"><template #default="{ row }">{{ row.sender || "—" }}</template></el-table-column>
        <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'VERIFIED' ? 'success' : row.status === 'FAILED' ? 'danger' : 'info'">{{ channelStatusLabels[row.status as ChannelRow['status']] }}</el-tag></template></el-table-column>
        <el-table-column label="最近测试" min-width="240"><template #default="{ row }">{{ time(row.lastTestAt) }}<div class="muted">{{ row.lastTestResult || "尚未测试" }}</div></template></el-table-column>
        <el-table-column label="测试接收目标" width="250"><template #default="{ row }"><el-form-item :error="targetErrors[row.channel as MessageChannel]" style="margin: 8px 0"><el-input v-model="targets[row.channel as MessageChannel]" :aria-label="`${channelLabels[row.channel as MessageChannel]}测试接收目标`" :placeholder="row.channel === 'EMAIL' ? '接收测试的邮箱' : '接收测试的手机号'" :disabled="row.provider === 'DEV_MAILBOX' || pending !== null" /></el-form-item></template></el-table-column>
        <el-table-column label="操作" width="160" fixed="right"><template #default="{ row }"><el-button link type="primary" :disabled="pending !== null" @click="edit(row)">配置</el-button><el-button link :loading="pending === row.channel" :disabled="pending !== null || row.provider === 'NONE'" @click="test(row)">发送测试</el-button></template></el-table-column>
      </el-table>
      <p class="muted">服务商受理测试消息后，请确认接收端已收到。开发信箱只记录本机消息，不代表真实送达。</p>
    </PageState>
    <ChannelFormDialog v-if="editing" :channel="editing.channel" :draft="editing.draft" @close="editing = null" @saved="saved" />
  </div>
</template>
