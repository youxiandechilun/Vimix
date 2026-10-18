<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { billingApi } from "@/api/modules";
import { PAY_TYPE_LABELS, usePayment } from "@/composables/usePayment";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";
import type { CreditOverview, LedgerEntry, MembershipView, PlanVersion } from "@/types/api";
import { dateOnly, dateTime, fileSize, money, points } from "@/utils/format";

/**
 * UI-24：会员权益与积分。权益与价格全部来自后台版本；支付通道不可用时订阅与购买禁用；
 * 到账以服务端订单状态为准，页面仅轮询展示。
 */
const session = useSession();
const toast = useToast();
const ui = useUi();
const membership = ref<MembershipView | null>(null);
const credits = ref<CreditOverview | null>(null);
const ledgerOpen = ref(false);
const ledger = ref<LedgerEntry[]>([]);
const ledgerPage = ref(1);
const ledgerTotal = ref(0);
const ledgerType = ref<string>("");
const buying = ref<number | null>(null);
const payType = ref<string | null>(null);
const flow = usePayment(async (o) => {
  buying.value = null;
  await Promise.all([load(), session.load()]);
  if (o.status === "CREDITED") toast.success("会员已生效");
});
const order = flow.order;

const ENTRY_LABEL: Record<string, string> = {
  CREDIT: "积分到账", RESERVE: "任务预留", SETTLE: "用量结算", RELEASE: "预留释放", REVERSAL: "冲正", ADJUST: "人工调整",
  REFUND_FREEZE: "退款冻结", REFUND_DONE: "退款完成", REFUND_UNFREEZE: "退款解冻",
};

async function load(): Promise<void> {
  const [m, c] = await Promise.all([billingApi.membership(), billingApi.credits()]);
  membership.value = m;
  credits.value = c;
}
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
watch(() => ui.shortfall, (s) => { if (s === null) void load().catch(() => undefined); });
watch(() => credits.value?.payment.payTypes, (types) => { if (!payType.value) payType.value = types?.[0] ?? null; });

const plan = computed(() => membership.value?.plan);
const cycle = computed(() => membership.value?.cycles.at(-1) ?? null);
const paidPlans = computed(() => (membership.value?.plans ?? []).filter((p) => !p.isBase && p.enabled).sort((a, b) => a.levelRank - b.levelRank));
const payment = computed(() => credits.value?.payment);

function retention(p: PlanVersion): string {
  return p.workPermanent ? "永久保存" : `${p.workRetentionDays ?? 7} 天＋${p.recoveryDays} 天恢复期`;
}
function actionLabel(p: PlanVersion): string {
  if (!plan.value || plan.value.isBase) return "订阅";
  if (p.planId === plan.value.planId) return "续费";
  return p.levelRank > plan.value.levelRank ? "升级" : "订阅";
}

async function openLedger(): Promise<void> {
  ledgerOpen.value = true;
  ledgerPage.value = 1;
  await loadLedger();
}
async function loadLedger(): Promise<void> {
  try {
    const page = await billingApi.ledger(ledgerPage.value, ledgerType.value ? [ledgerType.value] : []);
    ledger.value = page.list;
    ledgerTotal.value = page.total;
  } catch (e) {
    toast.error(errorMessage(e));
  }
}
watch(ledgerType, () => { ledgerPage.value = 1; void loadLedger(); });

function buyCredits(): void {
  const available = credits.value?.summary.availableMicro ?? "0";
  ui.shortfall = { requiredMicro: "0", availableMicro: available, shortfallMicro: "0", returnTo: "/settings/membership", retry: null, purchaseOnly: true };
}

async function subscribe(p: PlanVersion): Promise<void> {
  if (!payment.value) return;
  buying.value = p.id;
  try {
    const created = await billingApi.buyMembership(p.id, "/settings/membership");
    await flow.pay(created, payment.value, payType.value);
    if (flow.error.value) {
      buying.value = null;
      toast.error(flow.error.value);
    }
  } catch (e) {
    buying.value = null;
    toast.error(errorMessage(e));
  }
}
</script>

<template>
  <div>
    <h2 class="t">会员与订阅</h2><p class="sub">管理会员权益与积分。</p>
    <div v-if="!membership || !credits" class="skeleton" style="height: 600px" />
    <template v-else>
      <div class="cur card">
        <span class="crown"><VIcon name="crown" :size="30" /></span>
        <div><div class="name"><strong>{{ plan?.planName }}</strong><span class="tag warn">当前等级</span>
          <span v-if="membership.queued" class="tag info">已购续期 {{ dateOnly(membership.queued.startsAt) }} 起</span></div>
          <p v-if="membership.entitlement">有效期至 {{ dateOnly(membership.entitlement.endsAt) }}</p><p v-else>基础账号，长期有效</p>
          <p v-if="cycle">当前会员周期 {{ dateOnly(cycle.startsAt) }} — {{ dateOnly(cycle.endsAt) }}，已赠送 {{ points(cycle.grantedTotalMicro, 0) }} / {{ points(cycle.targetGrantMicro, 0) }} 积分</p>
          <p v-if="plan && plan.cycleGrantMicro !== '0'">每周期按套餐赠送 {{ points(plan.cycleGrantMicro, 0) }} 积分。</p></div>
      </div>
      <div class="bal card">
        <span class="coin"><VIcon name="layers" :size="30" /></span>
        <div class="grow"><strong>积分余额</strong>
          <div class="num">{{ points(credits.summary.availableMicro) }}<small v-if="credits.summary.reservedMicro !== '0'">另有 {{ points(credits.summary.reservedMicro) }} 预留中</small>
            <span v-if="credits.summary.batches.some((b) => b.isDev)" class="tag dev">含开发积分</span></div>
          <p class="muted">已到账积分默认不过期，会员到期不清零。赠送剩余 {{ points(credits.summary.grantRemainingMicro) }} · 购买剩余 {{ points(credits.summary.purchaseRemainingMicro) }}</p></div>
        <button type="button" class="btn lg w" @click="openLedger">查看明细</button>
        <button type="button" class="btn lg w" :class="{ primary: payment?.available }" :disabled="!payment?.available || !credits.packages.length" @click="buyCredits">购买积分</button>
      </div>
      <div class="plans">
        <div v-for="p in paidPlans" :key="p.id" class="plan card" :class="{ on: p.planId === plan?.planId }">
          <div class="ph"><span class="pc" :class="{ gold: p.planId === plan?.planId }"><VIcon name="crown" :size="26" /></span>
            <div><strong>{{ p.planName }}</strong><p class="muted">{{ p.levelRank > 1 ? "享受更高的存储容量、更长的作品保留期和更多积分。" : "满足基础创作需求，包含基础存储与积分权益。" }}</p></div></div>
          <ul>
            <li><span class="li"><VIcon name="user" /></span>博主库容量<em>{{ p.creatorLimit }} 位</em></li>
            <li><span class="li"><VIcon name="folder" /></span>素材库容量<em>{{ fileSize(p.storageBytes) }}</em></li>
            <li><span class="li"><VIcon name="file" /></span>作品保留期<em>{{ retention(p) }}</em></li>
            <li><span class="li"><VIcon name="layers" /></span>每周期赠积分<em>{{ points(p.cycleGrantMicro, 0) }} / {{ p.periodDays }} 天</em></li>
          </ul>
          <div class="pf"><strong>{{ p.purchasable ? money(p.priceMinor, p.currency) + ` / ${p.periodDays} 天` : "价格待配置" }}</strong>
            <button type="button" class="btn lg" :class="{ primary: payment?.available && p.purchasable }" :disabled="!payment?.available || !p.purchasable || buying !== null" @click="subscribe(p)">
              {{ buying === p.id ? "处理中…" : actionLabel(p) }}</button></div>
        </div>
      </div>
      <div v-if="payment?.provider === 'EPAY' && payment.payTypes.length" class="ptypes"><span class="muted">支付方式</span>
        <label v-for="t in payment.payTypes" :key="t" class="pt" :class="{ on: payType === t }"><input v-model="payType" type="radio" name="mptype" :value="t" />{{ PAY_TYPE_LABELS[t] ?? t }}</label>
        <button v-if="flow.payUrl.value && buying !== null" type="button" class="link-btn" @click="flow.reopen">重新打开支付页</button></div>
      <div v-if="order" class="ord" :class="{ ok: order.status === 'CREDITED' }"><VIcon :name="order.status === 'CREDITED' ? 'check-circle' : 'clock'" />
        订单 {{ order.orderNo }}：{{ order.status === "CREDITED" ? "已生效" : order.status === "FAILED" ? "支付失败" : order.status === "CLOSED" ? "已关闭" : "等待支付确认（以服务端到账为准）" }}</div>
      <div class="notes"><VIcon name="info" :size="22" />
        <ol><li>素材永久保留，超容量时暂停新增。</li><li>作品按保存期限保留；到期后 {{ plan?.recoveryDays ?? 30 }} 天内可下载或选择恢复。</li><li>续费不会自动恢复作品。</li></ol>
        <span class="pay">{{ !payment?.available ? (payment?.reason ?? "支付通道未配置，订阅与购买暂不可用。") : payment.devSandbox ? "当前为本机开发沙箱支付，不产生真实扣款。" : "" }}</span></div>
    </template>
    <ModalDialog :open="ledgerOpen" title="积分明细" drawer :width="560" @close="ledgerOpen = false">
      <select v-model="ledgerType" class="input" aria-label="明细类型"><option value="">全部类型</option>
        <option v-for="(v, k) in ENTRY_LABEL" :key="k" :value="k">{{ v }}</option></select>
      <ul class="led">
        <li v-for="e in ledger" :key="e.id"><div class="grow"><strong>{{ ENTRY_LABEL[e.entryType] ?? e.entryType }}</strong>
          <span v-if="e.isDev" class="tag dev">开发</span><small class="muted">{{ dateTime(e.createdAt) }}{{ e.note ? ` · ${e.note}` : "" }}</small></div>
          <div class="amt"><b :class="{ neg: e.amountMicro.startsWith('-') }">{{ e.amountMicro.startsWith("-") ? "" : "+" }}{{ points(e.amountMicro, 6) }}</b><small class="muted">可用 {{ points(e.availableAfterMicro) }}</small></div></li>
        <li v-if="!ledger.length" class="muted">暂无记录</li>
      </ul>
      <div class="pg"><button type="button" class="btn" :disabled="ledgerPage <= 1" @click="ledgerPage--; loadLedger()">上一页</button>
        <span class="muted">{{ ledgerPage }} / {{ Math.max(1, Math.ceil(ledgerTotal / 20)) }}</span>
        <button type="button" class="btn" :disabled="ledgerPage * 20 >= ledgerTotal" @click="ledgerPage++; loadLedger()">下一页</button></div>
    </ModalDialog>
  </div>
</template>

<style scoped>
.t { margin: 0; font-size: 24px; }
.sub { margin: 6px 0 16px; color: var(--primary-text); opacity: .8; }
.card { box-shadow: none; }
.cur { display: flex; gap: 20px; padding: 16px 18px; background: var(--bg-mint); }
.crown, .coin, .pc { width: 62px; height: 62px; border-radius: 50%; display: grid; place-items: center; flex: none; background: #fdebc8; color: #c98a12; }
.coin { background: var(--primary-soft); color: var(--primary); }
.pc { width: 52px; height: 52px; background: none; color: var(--text); }
.pc.gold { background: #fdebc8; color: #c98a12; }
.name { display: flex; gap: 10px; align-items: center; }
.name strong { font-size: 20px; }
.cur p { margin: 6px 0 0; color: var(--text-2); }
.bal { display: flex; align-items: center; gap: 20px; padding: 16px 18px; margin-top: 14px; }
.num { font-size: 32px; font-weight: 700; color: var(--primary-text); display: flex; align-items: baseline; gap: 12px; }
.num small { font-size: 13px; color: var(--muted); font-weight: 400; }
.bal p { margin: 4px 0 0; }
.w { width: 134px; height: 52px; }
.plans { display: grid; grid-template-columns: repeat(auto-fit, minmax(300px, 1fr)); gap: 12px; margin-top: 14px; }
.plan { padding: 16px; display: flex; flex-direction: column; }
.plan.on { background: var(--bg-mint); border-color: var(--primary-soft-2); }
.ph { display: flex; gap: 12px; padding-bottom: 12px; border-bottom: 1px solid var(--border); }
.ph strong { font-size: 20px; }
.ph p { margin: 6px 0 0; }
.plan ul { list-style: none; margin: 0; padding: 4px 0; flex: 1; border-bottom: 1px solid var(--border); }
.plan li { display: flex; align-items: center; gap: 14px; height: 46px; border-bottom: 1px solid var(--border); font-weight: 600; }
.plan li:last-child { border: 0; }
.plan li em { margin-left: auto; font-style: normal; color: var(--text-2); font-weight: 400; }
.li { width: 40px; height: 40px; border-radius: 50%; background: var(--primary-soft); display: grid; place-items: center; }
.pf { display: flex; justify-content: space-between; align-items: center; padding-top: 14px; }
.pf strong { font-size: 19px; }
.pf .btn { width: 146px; height: 46px; }
.ord { display: flex; gap: 8px; align-items: center; margin-top: 12px; padding: 10px 14px; border-radius: 10px; background: var(--info-soft); color: var(--info); }
.ord.ok { background: var(--primary-soft); color: var(--primary-text); }
.notes { display: flex; gap: 14px; align-items: flex-start; margin-top: 12px; padding: 12px 18px; border-radius: 12px; background: #f3f6fb; color: var(--text-2); }
.notes ol { margin: 0; padding-left: 18px; line-height: 1.8; }
.pay { margin-left: auto; align-self: center; }
.led { list-style: none; margin: 14px 0; padding: 0; display: flex; flex-direction: column; }
.led li { display: flex; gap: 12px; padding: 12px 0; border-bottom: 1px solid var(--border); }
.led small { display: block; margin-top: 4px; }
.led .tag { margin-left: 6px; }
.amt { text-align: right; }
.amt b { color: var(--primary-text); }
.amt b.neg { color: var(--text); }
.pg { display: flex; justify-content: center; align-items: center; gap: 14px; }
.ptypes { display: flex; align-items: center; gap: 10px; margin-top: 12px; }
.pt { display: inline-flex; align-items: center; gap: 6px; padding: 6px 12px; border: 1px solid var(--border); border-radius: 10px; cursor: pointer; }
.pt.on { border-color: var(--accent); background: var(--surface-soft); }
</style>
