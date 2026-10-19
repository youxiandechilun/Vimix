<script setup lang="ts">
import { ref } from "vue";
import { money, points, time } from "@/api";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";
import type { OrderRow } from "@/pages/listing/types";
import { orderStatusLabel, orderStatusType, orderTypeLabel, paymentChannelLabel } from "./labels";

defineProps<{ order: Readonly<OrderRow> }>();
const emit = defineEmits<{ close: [] }>();
const dialogRef = ref<AdminDialogHandle>();
const isClosing = ref(false);

async function close(): Promise<void> {
  if (isClosing.value) return;
  isClosing.value = true;
  await dialogRef.value?.close();
}
</script>

<template>
  <AdminDialog ref="dialogRef" title="订单详情" width="min(780px, calc(100vw - 32px))" align-center :before-close="close" @closed="emit('close')">
    <dl class="order-details">
      <div class="full-width"><dt>订单号</dt><dd class="mono">{{ order.orderNo }}</dd></div>
      <div><dt>订单状态</dt><dd><el-tag :type="orderStatusType(order.status)">{{ orderStatusLabel(order.status) }}</el-tag></dd></div>
      <div><dt>数据来源</dt><dd><el-tag :type="order.isDev ? 'warning' : 'info'">{{ order.isDev ? "开发数据" : "正式数据" }}</el-tag></dd></div>
      <div><dt>商品名称</dt><dd>{{ order.skuName }}</dd></div>
      <div><dt>商品类型</dt><dd>{{ orderTypeLabel(order.orderType) }}</dd></div>
      <div><dt>订单金额</dt><dd>{{ money(order.amountMinor, order.currency) }}</dd></div>
      <div><dt>购买积分</dt><dd>{{ points(order.creditMicro) }} 积分</dd></div>
      <div><dt>支付方式</dt><dd>{{ paymentChannelLabel(order.channel) }}</dd></div>
      <div><dt>用户编号</dt><dd>{{ order.userId }}</dd></div>
      <div class="full-width"><dt>支付交易号</dt><dd class="mono">{{ order.providerTxId || "暂无支付交易号" }}</dd></div>
      <div><dt>创建时间</dt><dd>{{ time(order.createdAt) }}</dd></div>
      <div><dt>支付时间</dt><dd>{{ time(order.paidAt) }}</dd></div>
      <div><dt>到账时间</dt><dd>{{ time(order.creditedAt) }}</dd></div>
    </dl>
    <p class="detail-note">时间均为北京时间。积分、会员权益以订单到账结果为准。</p>
    <template #footer><el-button :disabled="isClosing" @click="close">关闭</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.order-details { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); margin: 0; border: 1px solid var(--el-border-color-lighter); }
.order-details > div { display: grid; grid-template-columns: 104px minmax(0, 1fr); border-bottom: 1px solid var(--el-border-color-lighter); }
.order-details > div:last-child { border-bottom: 0; }
.order-details .full-width { grid-column: 1 / -1; }
.order-details dt, .order-details dd { margin: 0; padding: 12px; overflow-wrap: anywhere; }
.order-details dt { background: var(--el-fill-color-light); color: var(--el-text-color-regular); }
.order-details dd { display: flex; align-items: center; color: var(--el-text-color-primary); }
.detail-note { margin: 14px 0 0; color: var(--el-text-color-secondary); font-size: 13px; line-height: 1.6; }
@media (max-width: 640px) {
  .order-details { grid-template-columns: minmax(0, 1fr); }
  .order-details > div { grid-template-columns: 88px minmax(0, 1fr); }
  .order-details dt, .order-details dd { padding: 10px; }
}
</style>
