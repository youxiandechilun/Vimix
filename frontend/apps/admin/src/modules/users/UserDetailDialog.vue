<script setup lang="ts">
import { onMounted, onScopeDispose, ref, watch } from "vue";
import { bytes, points, run, time } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { useAdmin } from "@/session";
import { listingApi } from "@/pages/listing/api";
import { creditSources } from "@/pages/listing/labels";

const props = defineProps<{ userId: number }>();
const emit = defineEmits<{ close: []; updated: []; "busy-change": [busy: boolean] }>();
const admin = useAdmin();
const dialogRef = ref<AdminDialogHandle>();
const operationBusy = ref(false);
const grantPoints = ref(100);
const isClosing = ref(false);
const isNarrow = ref(false);
let detailRequest: AbortController | null = null;
let viewport: MediaQueryList | null = null;

const detail = useResource(async (signal) => {
  if (!admin.can("users") || !Number.isSafeInteger(props.userId) || props.userId <= 0) throw new Error("无法查看该用户详情");
  const request = new AbortController();
  detailRequest = request;
  const abort = (): void => request.abort();
  if (signal.aborted) request.abort();
  else signal.addEventListener("abort", abort, { once: true });
  try { return await listingApi.user(props.userId, request.signal); }
  finally {
    signal.removeEventListener("abort", abort);
    if (detailRequest === request) detailRequest = null;
  }
});
const { data, loading, error, reload } = detail;
watch(() => props.userId, () => {
  data.value = null;
  grantPoints.value = 100;
  void reload();
}, { immediate: true });

function viewportChanged(event: MediaQueryListEvent): void { isNarrow.value = event.matches; }
onMounted(() => {
  viewport = window.matchMedia("(max-width: 560px)");
  isNarrow.value = viewport.matches;
  viewport.addEventListener("change", viewportChanged);
});
onScopeDispose(() => {
  detailRequest?.abort();
  viewport?.removeEventListener("change", viewportChanged);
});

function setBusy(value: boolean): void {
  operationBusy.value = value;
  emit("busy-change", value);
}
async function close(): Promise<void> {
  if (operationBusy.value || isClosing.value) return;
  isClosing.value = true;
  emit("busy-change", true);
  detailRequest?.abort();
  await dialogRef.value?.close();
}
function closed(): void {
  emit("busy-change", false);
  emit("close");
}
async function setStatus(status: "ACTIVE" | "DISABLED"): Promise<void> {
  const user = data.value?.user;
  if (!user || operationBusy.value || isClosing.value || !admin.can("users")) return;
  setBusy(true);
  try {
    const reason = await askReason(status === "DISABLED" ? `停用账号「${user.nickname}」` : `恢复账号「${user.nickname}」`);
    if (!reason) return;
    const next = await run(() => listingApi.userStatus(user.id, status, reason), "账号状态已更新");
    if (next) { data.value = next; emit("updated"); }
  } finally { setBusy(false); }
}
async function grant(): Promise<void> {
  const user = data.value?.user;
  const amount = grantPoints.value;
  if (!user || operationBusy.value || isClosing.value || !admin.can("credits") || !Number.isSafeInteger(amount) || amount < 1 || amount > 1_000_000) return;
  setBusy(true);
  try {
    const reason = await askReason(`为「${user.nickname}」补偿 ${amount.toLocaleString("zh-CN")} 积分`, "补偿积分作为独立批次入账，请填写工单号或事故说明等依据");
    if (!reason) return;
    const next = await run(() => listingApi.grant(user.id, amount, reason), "补偿积分已入账");
    if (next) { data.value = next; emit("updated"); }
  } finally { setBusy(false); }
}
</script>

<template>
  <AdminDialog ref="dialogRef" :title="data ? `${data.user.nickname} · 用户详情` : '用户详情'" width="min(860px, calc(100vw - 32px))" align-center :before-close="close" :close-on-click-modal="!operationBusy" :close-on-press-escape="!operationBusy" :show-close="!operationBusy" @closed="closed">
    <PageState :loading="loading && !data" :error="isClosing ? null : error" @retry="reload">
      <template v-if="data">
        <el-descriptions :column="isNarrow ? 1 : 2" border>
          <el-descriptions-item label="账号">{{ data.user.accountName || "未设置" }}</el-descriptions-item>
          <el-descriptions-item label="昵称">{{ data.user.nickname }}</el-descriptions-item>
          <el-descriptions-item label="邮箱">{{ data.user.email || "未设置" }}</el-descriptions-item>
          <el-descriptions-item label="手机号">{{ data.user.phone || "未设置" }}</el-descriptions-item>
          <el-descriptions-item label="账号状态"><el-tag :type="data.user.status === 'ACTIVE' ? 'success' : 'danger'">{{ data.user.status === "ACTIVE" ? "正常" : data.user.status === "DISABLED" ? "已停用" : "未知状态" }}</el-tag></el-descriptions-item>
          <el-descriptions-item label="注册时间">{{ time(data.user.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="会员">{{ data.membership.plan.planName }}</el-descriptions-item>
          <el-descriptions-item label="会员到期">{{ data.membership.entitlement ? time(data.membership.entitlement.endsAt) : "长期" }}</el-descriptions-item>
          <el-descriptions-item label="余额">{{ points(data.credits.balanceMicro) }}</el-descriptions-item>
          <el-descriptions-item label="可用积分">{{ points(data.credits.availableMicro) }}</el-descriptions-item>
          <el-descriptions-item label="预占积分">{{ points(data.credits.reservedMicro) }}</el-descriptions-item>
          <el-descriptions-item label="赠送剩余">{{ points(data.credits.grantRemainingMicro) }}</el-descriptions-item>
          <el-descriptions-item label="购买剩余">{{ points(data.credits.purchaseRemainingMicro) }}</el-descriptions-item>
          <el-descriptions-item label="博主数量">{{ data.usage.creators }} / {{ data.usage.creatorLimit }}</el-descriptions-item>
          <el-descriptions-item label="存储用量">{{ bytes(data.usage.storageBytes) }} / {{ bytes(data.usage.storageLimit) }}</el-descriptions-item>
        </el-descriptions>
        <h3>积分批次</h3>
        <el-table :data="data.credits.batches" border row-key="id" empty-text="暂无积分批次">
          <el-table-column type="selection" fixed="left" width="48" />
          <el-table-column label="来源" min-width="110"><template #default="{ row }">{{ creditSources[row.sourceType] ?? row.sourceType }}</template></el-table-column>
          <el-table-column label="总额" width="100" align="right"><template #default="{ row }">{{ points(row.totalMicro, 2) }}</template></el-table-column>
          <el-table-column label="已用" width="100" align="right"><template #default="{ row }">{{ points(row.usedMicro, 2) }}</template></el-table-column>
          <el-table-column label="预占" width="100" align="right"><template #default="{ row }">{{ points(row.reservedMicro, 2) }}</template></el-table-column>
          <el-table-column label="入账时间" min-width="180"><template #default="{ row }">{{ time(row.creditedAt) }}</template></el-table-column>
        </el-table>
        <h3>账号操作</h3>
        <div class="toolbar">
          <el-button v-if="data.user.status === 'ACTIVE'" type="danger" plain :loading="operationBusy" :disabled="isClosing || !admin.can('users')" @click="setStatus('DISABLED')">停用账号</el-button>
          <el-button v-else type="success" plain :loading="operationBusy" :disabled="isClosing || !admin.can('users')" @click="setStatus('ACTIVE')">恢复账号</el-button>
        </div>
        <h3>积分补偿</h3>
        <div class="toolbar">
          <el-input-number v-model="grantPoints" aria-label="补偿积分数量" :min="1" :max="1000000" :precision="0" :disabled="operationBusy || isClosing || !admin.can('credits')" />
          <el-button type="primary" plain :loading="operationBusy" :disabled="isClosing || !admin.can('credits') || !Number.isSafeInteger(grantPoints)" @click="grant">补偿积分</el-button>
        </div>
      </template>
    </PageState>
    <template #footer><el-button :disabled="operationBusy || isClosing" @click="close">关闭</el-button></template>
  </AdminDialog>
</template>
