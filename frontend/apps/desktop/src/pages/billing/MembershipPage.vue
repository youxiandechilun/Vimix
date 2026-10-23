<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { billingApi } from "@/api/modules";
import { PAY_TYPE_LABELS, usePayment } from "@/composables/usePayment";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import type { CreditOverview, MembershipView, PlanVersion } from "@/types/api";
import { dateOnly, fileSize, money, points } from "@/utils/format";

/**
 * 独立会员订阅页。权益与价格全部来自后台版本；支付通道不可用时订阅与购买禁用；
 * 到账以服务端订单状态为准，页面仅轮询展示。
 */
const session = useSession();
const toast = useToast();
const ui = useUi();
const membership = ref<MembershipView | null>(null);
const credits = ref<CreditOverview | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);
let loadRequest = 0;
const buying = ref<number | null>(null);
const payType = ref<string | null>(null);
const flow = usePayment(async (o) => {
  buying.value = null;
  await Promise.all([load(), session.load()]);
  if (o.status === "CREDITED") toast.success("会员已生效");
});
const order = flow.order;

async function load(): Promise<void> {
  const request = ++loadRequest;
  loading.value = true;
  loadError.value = null;
  try {
    const [m, c] = await Promise.all([billingApi.membership(), billingApi.credits()]);
    if (request !== loadRequest) return;
    membership.value = m;
    credits.value = c;
  } catch (error) {
    if (request === loadRequest) loadError.value = errorMessage(error);
  } finally {
    if (request === loadRequest) loading.value = false;
  }
}
onMounted(() => void load());
onBeforeUnmount(() => { loadRequest++; });
useReturnRefresh(load);
watch(() => ui.shortfall, (s) => { if (s === null) void load(); });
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

function buyCredits(): void {
  const available = credits.value?.summary.availableMicro ?? "0";
  ui.shortfall = { requiredMicro: "0", availableMicro: available, shortfallMicro: "0", returnTo: "/membership", retry: null, purchaseOnly: true };
}

async function subscribe(p: PlanVersion): Promise<void> {
  if (!payment.value) return;
  buying.value = p.id;
  try {
    const created = await billingApi.buyMembership(p.id, "/membership");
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
  <div class="page membership-page">
    <PageHeader title="会员订阅" description="管理会员权益、套餐与订阅。" />
    <div v-if="loadError" class="load-error" role="alert">
      <span>会员信息加载失败：{{ loadError }}</span>
      <button type="button" class="btn" :disabled="loading" @click="load">重试</button>
    </div>
    <ContentTransition :view-key="membership && credits ? 'ready' : loading ? 'loading' : 'error'">
      <div v-if="(!membership || !credits) && loading" class="skeleton" style="height: 600px" role="status" aria-label="正在加载会员信息" />
    <template v-else-if="membership && credits">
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
        <RouterLink to="/credits" class="btn lg w">积分流水</RouterLink>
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
    </ContentTransition>
  </div>
</template>

<style scoped>
.card { box-shadow: none; }
.load-error { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin-bottom: 16px; padding: 16px 20px; border-radius: var(--radius); background: var(--danger-soft); color: var(--danger); }
.cur { display: flex; gap: 20px; padding: 16px 18px; background: var(--bg-mint); }
.crown, .coin, .pc { width: 62px; height: 62px; border-radius: 50%; display: grid; place-items: center; flex: none; background: var(--gold-soft); color: var(--gold); }
.coin { background: var(--primary-soft); color: var(--primary-text); }
.pc { width: 52px; height: 52px; background: none; color: var(--text); }
.pc.gold { background: var(--gold-soft); color: var(--gold); }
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
.notes { display: flex; gap: 14px; align-items: flex-start; margin-top: 12px; padding: 12px 18px; border-radius: 12px; background: var(--info-soft); color: var(--text-2); }
.notes ol { margin: 0; padding-left: 18px; line-height: 1.8; }
.pay { margin-left: auto; align-self: center; }
.ptypes { display: flex; align-items: center; gap: 10px; margin-top: 12px; }
.pt { display: inline-flex; align-items: center; gap: 6px; padding: 6px 12px; border: 1px solid var(--border); border-radius: 10px; cursor: pointer; }
.pt.on { border-color: var(--accent); background: var(--surface-soft); }
</style>
