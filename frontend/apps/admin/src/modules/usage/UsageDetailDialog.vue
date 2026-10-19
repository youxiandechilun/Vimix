<script setup lang="ts">
import { onMounted, ref } from "vue";
import { time } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { usageApi } from "./api";
import { contentTypes, integrityLabels, mediaStatuses, purposeLabels, taskStatuses, usagePoints, usageQuantity, usageStatuses } from "./labels";

const props = defineProps<{ recordId: number }>();
const emit = defineEmits<{ close: [] }>();
const dialog = ref<AdminDialogHandle>();
const isClosing = ref(false);
const { data, loading, error, reload } = useResource((signal) => usageApi.detail(props.recordId, signal));
onMounted(reload);
async function close(): Promise<void> {
  if (isClosing.value) return;
  isClosing.value = true;
  await dialog.value?.close();
}
</script>

<template>
  <AdminDialog ref="dialog" title="使用记录详情" width="min(1080px, calc(100vw - 32px))" align-center :before-close="close" @closed="emit('close')">
    <PageState :loading="loading && !data" :error="isClosing ? null : error" @retry="reload">
      <template v-if="data">
        <dl class="usage-detail-grid">
          <dt>用户</dt><dd>{{ data.summary.user.nickname }}<span v-if="data.summary.user.accountName">（{{ data.summary.user.accountName }}）</span></dd>
          <dt>内容类型</dt><dd>{{ contentTypes[data.summary.contentType] }}<el-tag v-if="data.summary.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></dd>
          <dt>使用场景</dt><dd>{{ purposeLabels[data.summary.purpose] ?? "其他场景" }}</dd>
          <dt>模型</dt><dd>{{ data.summary.modelName }}</dd>
          <dt>扣费状态</dt><dd>{{ usageStatuses[data.summary.status] }}</dd>
          <dt>使用数量</dt><dd>{{ usageQuantity(data.summary) }}</dd>
          <dt>已消耗积分</dt><dd>{{ usagePoints(data.summary.consumedMicro) }}</dd>
          <dt>使用时间</dt><dd>{{ time(data.summary.createdAt) }}</dd>
        </dl>
        <h3>积分明细</h3>
        <dl class="usage-detail-grid">
          <dt>预占上限</dt><dd>{{ usagePoints(data.billing.reservedMicro) }}</dd>
          <dt>文字扣费</dt><dd>{{ usagePoints(data.billing.settledTextMicro) }}</dd>
          <dt>媒体扣费</dt><dd>{{ usagePoints(data.billing.settledMediaMicro) }}</dd>
          <dt>待确认用量</dt><dd>{{ data.billing.pendingCalls }} 次请求 / {{ data.billing.unknownMedia }} 个媒体结果</dd>
        </dl>
        <p class="usage-note">消耗积分为已实际结算的金额，预占上限不代表已扣费。用量不完整时保留“待确认”，不会按 0 计算。</p>
        <h3>执行结果</h3>
        <el-table :data="data.tasks" border row-key="id" empty-text="暂无关联执行记录">
          <el-table-column label="使用场景" min-width="120"><template #default="{ row }">{{ purposeLabels[row.taskType] ?? "其他场景" }}</template></el-table-column>
          <el-table-column label="执行状态" min-width="120"><template #default="{ row }">{{ taskStatuses[row.status] ?? "未知状态" }}</template></el-table-column>
          <el-table-column label="错误说明" min-width="260" show-overflow-tooltip><template #default="{ row }">{{ row.errorMessage || row.errorCode || "—" }}</template></el-table-column>
          <el-table-column label="更新时间" width="180"><template #default="{ row }">{{ time(row.updatedAt) }}</template></el-table-column>
        </el-table>
        <h3>文字用量</h3>
        <el-table :data="data.calls" border row-key="id" empty-text="暂无文字调用记录">
          <el-table-column label="模型" min-width="130"><template #default="{ row }">{{ row.modelCode === data.summary.modelCode ? data.summary.modelName : row.modelCode }}</template></el-table-column>
          <el-table-column label="输入用量" width="120" align="right"><template #default="{ row }">{{ row.inputTokens ?? "待确认" }}</template></el-table-column>
          <el-table-column label="输出用量" width="120" align="right"><template #default="{ row }">{{ row.outputTokens ?? "待确认" }}</template></el-table-column>
          <el-table-column label="缓存读取" width="110" align="right"><template #default="{ row }">{{ row.cacheReadTokens ?? "待确认" }}</template></el-table-column>
          <el-table-column label="缓存写入" width="110" align="right"><template #default="{ row }">{{ row.cacheWriteTokens ?? "待确认" }}</template></el-table-column>
          <el-table-column label="用量状态" min-width="120"><template #default="{ row }">{{ integrityLabels[row.integrity] ?? "待核实" }}</template></el-table-column>
          <el-table-column label="精确积分" min-width="160"><template #default="{ row }">{{ row.exactPoints ?? "待确认" }}</template></el-table-column>
          <el-table-column prop="businessRequestId" label="业务请求号" min-width="200" show-overflow-tooltip />
          <el-table-column label="供应商请求号" min-width="200" show-overflow-tooltip><template #default="{ row }">{{ row.providerRequestId || "未提供" }}</template></el-table-column>
        </el-table>
        <h3>媒体交付</h3>
        <el-table :data="data.mediaUnits" border row-key="id" empty-text="暂无媒体交付记录">
          <el-table-column label="模型" min-width="160"><template #default="{ row }">{{ row.modelCode === data.summary.modelCode ? data.summary.modelName : row.modelCode }}</template></el-table-column>
          <el-table-column label="交付状态" min-width="140"><template #default="{ row }">{{ mediaStatuses[row.status] ?? "未知状态" }}</template></el-table-column>
          <el-table-column label="单价（积分）" min-width="140" align="right"><template #default="{ row }">{{ usagePoints(row.unitPriceMicro) }}</template></el-table-column>
        </el-table>
      </template>
    </PageState>
    <template #footer><el-button :disabled="isClosing" @click="close">关闭</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.usage-detail-grid { display: grid; grid-template-columns: 108px minmax(0, 1fr) 108px minmax(0, 1fr); margin: 0; border: 1px solid var(--el-border-color-lighter); border-bottom: 0; }
.usage-detail-grid dt, .usage-detail-grid dd { margin: 0; padding: 10px 12px; border-bottom: 1px solid var(--el-border-color-lighter); overflow-wrap: anywhere; }
.usage-detail-grid dt { color: var(--el-text-color-regular); background: var(--el-fill-color-light); }
.usage-note { color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.7; }
@media (max-width: 640px) { .usage-detail-grid { grid-template-columns: 100px minmax(0, 1fr); } }
</style>
