<script setup lang="ts">
import { computed, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { billingApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { PAY_TYPE_LABELS, usePayment } from "@/composables/usePayment";
import { useUi } from "@/stores/ui";
import { useToast } from "@/stores/toast";
import type { CreditOverview } from "@/types/api";
import { money, points } from "@/utils/format";

/**
 * UI-27：原操作内的积分不足与购买。保留原会话草稿；到账以服务端订单状态为准；
 * 到账后只刷新余额，由用户主动继续，不自动提交或重试任务。易支付在系统浏览器完成支付。
 */
const ui = useUi();
const toast = useToast();
const overview = ref<CreditOverview | null>(null);
const selected = ref<number | null>(null);
const payType = ref<string | null>(null);
const busy = ref(false);
const loadError = ref<string | null>(null);
const payment = usePayment(async (o) => {
  overview.value = await billingApi.credits().catch(() => overview.value);
  if (o.status === "CREDITED") toast.success("积分已到账，可返回继续");
});
const order = payment.order;
const error = computed(() => payment.error.value ?? loadError.value);

const open = computed(() => ui.shortfall !== null);
const credited = computed(() => order.value?.status === "CREDITED");
const purchaseOnly = computed(() => ui.shortfall?.purchaseOnly === true);
const epay = computed(() => overview.value?.payment.provider === "EPAY");

watch(open, async (isOpen) => {
  payment.stop();
  order.value = null;
  payment.error.value = null;
  loadError.value = null;
  if (!isOpen) return;
  try {
    overview.value = await billingApi.credits();
    selected.value = overview.value.packages[0]?.id ?? null;
    payType.value = overview.value.payment.payTypes[0] ?? null;
  } catch (e) {
    loadError.value = errorMessage(e);
  }
});

function close(): void {
  ui.shortfall = null;
}

async function buy(): Promise<void> {
  if (!selected.value || !ui.shortfall || !overview.value) return;
  busy.value = true;
  loadError.value = null;
  try {
    const created = await billingApi.buyPackage(selected.value, ui.shortfall.returnTo);
    await payment.pay(created, overview.value.payment, payType.value);
  } catch (e) {
    loadError.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}

function continueOriginal(): void {
  const retry = ui.shortfall?.retry;
  close();
  retry?.();
}
</script>

<template>
  <ModalDialog :open="open" :title="purchaseOnly ? '购买积分' : '积分不足'" :width="640" @close="close">
    <p class="lead">{{ purchaseOnly ? `当前可用 ${points(overview?.summary.availableMicro)} 积分，选择积分包后完成支付。` : "补足积分后可继续本次任务。" }}</p>
    <div v-if="!purchaseOnly" class="stats">
      <div><span>本次预计</span><strong>{{ points(ui.shortfall?.requiredMicro) }}<small> 积分</small></strong></div>
      <div><span>可用</span><strong>{{ points(overview?.summary.availableMicro ?? ui.shortfall?.availableMicro) }}<small> 积分</small></strong></div>
      <div><span>还差</span><strong>{{ points(ui.shortfall?.shortfallMicro) }}<small> 积分</small></strong></div>
    </div>
    <h3>选择积分包</h3>
    <div v-if="!overview" class="skeleton" style="height: 110px" />
    <div v-else-if="!overview.packages.length" class="note warn"><VIcon name="alert" />暂无可购买的积分包。</div>
    <div v-else class="packages" role="radiogroup" aria-label="积分包">
      <label v-for="p in overview.packages" :key="p.id" class="package" :class="{ on: selected === p.id }">
        <input v-model="selected" type="radio" name="pkg" :value="p.id" :disabled="order !== null" />
        <span class="grow"><strong>{{ p.name }}</strong> · {{ points(p.creditMicro, 0) }} 积分</span>
        <span class="price">{{ money(p.priceMinor, p.currency) }}</span>
      </label>
    </div>
    <div v-if="epay && overview?.payment.payTypes.length" class="paytypes" role="radiogroup" aria-label="支付方式">
      <label v-for="t in overview.payment.payTypes" :key="t" class="pt" :class="{ on: payType === t }">
        <input v-model="payType" type="radio" name="paytype" :value="t" :disabled="order !== null" />{{ PAY_TYPE_LABELS[t] ?? t }}</label>
    </div>
    <div class="note info"><VIcon name="info" />购买积分无需开通会员；已到账积分默认不过期。</div>
    <div v-if="overview && !overview.payment.available" class="note warn"><VIcon name="alert" />{{ overview.payment.reason }}</div>
    <div v-else-if="overview?.payment.devSandbox" class="note dev"><span class="tag dev">开发沙箱</span>本机开发支付通道，模拟签名回调，不产生真实扣款。</div>
    <div v-if="order" class="note" :class="credited ? 'ok' : 'info'">
      <VIcon :name="credited ? 'check-circle' : 'clock'" />订单 {{ order.orderNo }}：{{ credited ? "已到账" : order.status === "FAILED" ? "支付失败" : order.status === "CLOSED" ? "已关闭" : "等待支付确认（以服务端到账为准）" }}
    </div>
    <div v-if="order && epay && !credited && payment.payUrl.value" class="note info"><VIcon name="link" />已在浏览器打开支付页，完成支付后此处自动到账。
      <button type="button" class="link-btn" @click="payment.reopen">重新打开</button></div>
    <div v-if="error" class="note warn" role="alert"><VIcon name="alert" />{{ error }}</div>
    <template #footer>
      <div class="foot">
        <button type="button" class="link-btn" @click="close">{{ purchaseOnly ? "关闭" : "稍后处理" }}</button>
        <template v-if="!purchaseOnly"><span class="sep">|</span>
          <button type="button" class="link-btn" @click="close">返回修改</button></template>
        <span class="grow" />
        <button v-if="credited" type="button" class="btn primary lg" @click="continueOriginal">{{ purchaseOnly ? "完成" : "返回并继续" }}</button>
        <button v-else type="button" class="btn primary lg" :disabled="busy || !overview?.payment.available || !selected || order !== null"
                @click="buy">{{ busy ? "处理中…" : "购买积分" }}</button>
      </div>
      <p v-if="!purchaseOnly" class="tip">本次草稿和原任务保留；积分到账后由你手动继续，不会自动重新提交。</p>
    </template>
  </ModalDialog>
</template>

<style scoped>
.lead { margin: -4px 0 16px; color: var(--text-2); font-size: 16px; }
.stats { display: grid; grid-template-columns: repeat(3, 1fr); background: var(--primary-soft); border-radius: 12px; padding: 16px 0; }
.stats div { display: flex; flex-direction: column; align-items: center; gap: 6px; border-right: 1px solid var(--primary-soft-2); }
.stats div:last-child { border: 0; }
.stats span { color: var(--text-2); }
.stats strong { font-size: 28px; }
.stats small { font-size: 14px; font-weight: 500; }
h3 { font-size: 16px; margin: 20px 0 10px; }
.packages { display: flex; flex-direction: column; gap: 10px; }
.package { display: flex; align-items: center; gap: 12px; padding: 14px 16px; border: 1px solid var(--border); border-radius: 10px; cursor: pointer; }
.package.on { border-color: var(--accent); background: var(--surface-soft); }
.package input { accent-color: var(--primary); width: 18px; height: 18px; }
.price { color: var(--text-2); font-weight: 600; }
.note { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin-top: 12px; font-size: 14px; }
.note.info { background: var(--info-soft); color: var(--info); }
.note.warn { background: var(--warning-soft); color: var(--warning); }
.note.ok { background: var(--primary-soft); color: var(--primary-text); }
.note.dev { background: var(--violet-soft); color: var(--violet); }
.foot { display: flex; align-items: center; gap: 12px; width: 100%; }
.sep { color: var(--faint); }
.tip { text-align: center; color: var(--muted); font-size: 13px; margin: 10px 0 0; width: 100%; }
.paytypes { display: flex; gap: 10px; margin-top: 12px; }
.pt { display: inline-flex; align-items: center; gap: 8px; padding: 8px 14px; border: 1px solid var(--border); border-radius: 10px; cursor: pointer; }
.pt.on { border-color: var(--accent); background: var(--surface-soft); }
</style>
