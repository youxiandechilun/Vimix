<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onMounted, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { billingApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useUi } from "@/stores/ui";
import type { CreditOverview, LedgerEntry } from "@/types/api";
import { dateTime, points } from "@/utils/format";

/** 独立积分流水页：保留筛选与页码，只在记录区滚动；金额与余额均来自服务端。 */
const ui = useUi();
const overview = ref<CreditOverview | null>(null);
const overviewError = ref<string | null>(null);
const ledger = ref<LedgerEntry[]>([]);
const contentKey = ref("initial");
const tableViewport = ref<HTMLElement | null>(null);
const ledgerPage = ref(1);
const ledgerTotal = ref(0);
const ledgerType = ref("");
const loading = ref(false);
const ledgerError = ref<string | null>(null);
const pageCount = computed(() => Math.max(1, Math.ceil(ledgerTotal.value / 20)));
let ledgerRequest = 0;

const ENTRY_LABEL: Record<string, string> = {
  CREDIT: "积分到账", RESERVE: "任务预留", SETTLE: "用量结算", RELEASE: "预留释放", REVERSAL: "冲正", ADJUST: "人工调整",
  REFUND_FREEZE: "退款冻结", REFUND_DONE: "退款完成", REFUND_UNFREEZE: "退款解冻",
};

async function loadOverview(): Promise<void> {
  overviewError.value = null;
  try {
    overview.value = await billingApi.credits();
  } catch (error) {
    overviewError.value = errorMessage(error);
  }
}

async function loadLedger(): Promise<void> {
  const request = ++ledgerRequest;
  const key = JSON.stringify([ledgerPage.value, ledgerType.value]);
  loading.value = true;
  ledgerError.value = null;
  try {
    const result = await billingApi.ledger(ledgerPage.value, ledgerType.value ? [ledgerType.value] : []);
    if (request !== ledgerRequest) return;
    ledger.value = result.list;
    ledgerTotal.value = result.total;
    contentKey.value = key;
  } catch (error) {
    if (request === ledgerRequest) ledgerError.value = errorMessage(error);
  } finally {
    if (request === ledgerRequest) loading.value = false;
  }
}

async function refresh(): Promise<void> {
  await Promise.all([loadOverview(), loadLedger()]);
}

function changePage(page: number): void {
  ledgerPage.value = page;
  if (tableViewport.value) tableViewport.value.scrollTop = 0;
  void loadLedger();
}

function buyCredits(): void {
  if (!overview.value) return;
  ui.shortfall = {
    requiredMicro: "0", availableMicro: overview.value.summary.availableMicro, shortfallMicro: "0",
    returnTo: "/credits", retry: null, purchaseOnly: true,
  };
}

watch(ledgerType, () => { ledgerPage.value = 1; if (tableViewport.value) tableViewport.value.scrollTop = 0; void loadLedger(); });
watch(() => ui.shortfall, (current, previous) => {
  if (current === null && previous?.returnTo === "/credits") void refresh();
});
onMounted(() => void refresh());
useReturnRefresh(refresh);
</script>

<template>
  <div class="credits-page">
    <PageHeader title="积分流水" description="查看积分到账、任务预留与用量结算记录。">
      <button type="button" class="btn primary no-drag" :disabled="!overview?.payment.available || !overview.packages.length" @click="buyCredits">
        <VIcon name="plus" />购买积分
      </button>
    </PageHeader>
    <div v-if="overviewError" class="load-error" role="status">{{ overviewError }}<button type="button" class="link-btn" @click="loadOverview">重试</button></div>
    <div class="summary" aria-label="积分概览">
      <div class="card stat available"><span>可用积分</span><strong>{{ overview ? points(overview.summary.availableMicro) : "—" }}</strong></div>
      <div class="card stat"><span>任务预留</span><strong>{{ overview ? points(overview.summary.reservedMicro) : "—" }}</strong></div>
      <div class="card stat"><span>账户余额</span><strong>{{ overview ? points(overview.summary.balanceMicro) : "—" }}</strong></div>
    </div>
    <section class="records card" aria-label="积分流水记录">
      <div class="toolbar">
        <label for="ledger-type">流水类型</label>
        <select id="ledger-type" v-model="ledgerType" class="input"><option value="">全部类型</option>
          <option v-for="(label, type) in ENTRY_LABEL" :key="type" :value="type">{{ label }}</option>
        </select>
        <span class="grow" />
        <button type="button" class="btn" :disabled="loading" @click="refresh"><VIcon name="refresh" />刷新</button>
      </div>
      <div v-if="ledgerError" class="load-error" role="status">{{ ledgerError }}<button type="button" class="link-btn" @click="loadLedger">重试</button></div>
      <div ref="tableViewport" class="table-wrap" :aria-busy="loading">
        <ContentTransition :view-key="contentKey" :pending="loading && !ledger.length">
          <table>
          <thead><tr><th>时间</th><th>流水类型</th><th class="amount">积分变动</th><th class="amount">变动后可用</th><th>说明</th></tr></thead>
          <tbody>
            <tr v-for="entry in ledger" :key="entry.id">
              <td class="time">{{ dateTime(entry.createdAt) }}</td>
              <td><span class="entry-type">{{ ENTRY_LABEL[entry.entryType] ?? entry.entryType }}<span v-if="entry.isDev" class="tag dev">开发</span></span></td>
              <td class="amount"><strong :class="{ positive: !entry.amountMicro.startsWith('-') }">{{ entry.amountMicro.startsWith("-") ? "" : "+" }}{{ points(entry.amountMicro, 6) }}</strong></td>
              <td class="amount">{{ points(entry.availableAfterMicro) }}</td>
              <td class="note">{{ entry.note || "—" }}</td>
            </tr>
            <tr v-if="!ledger.length"><td colspan="5" class="empty">{{ loading ? "正在加载积分流水…" : ledgerError ? "积分流水暂未加载" : "暂无积分流水" }}</td></tr>
          </tbody>
        </table>
        </ContentTransition>
      </div>
      <footer class="pagination">
        <span class="muted">共 {{ ledgerTotal }} 条</span>
        <div class="row"><button type="button" class="btn" :disabled="loading || ledgerPage <= 1" @click="changePage(ledgerPage - 1)">上一页</button>
          <span class="muted">第 {{ ledgerPage }} / {{ pageCount }} 页</span>
          <button type="button" class="btn" :disabled="loading || ledgerPage >= pageCount" @click="changePage(ledgerPage + 1)">下一页</button></div>
      </footer>
    </section>
  </div>
</template>

<style scoped>
.credits-page { height: 100%; min-height: 0; display: flex; flex-direction: column; gap: 20px; padding: 0 28px 28px; overflow: hidden; }
.credits-page > .page-header { margin-bottom: 0; }
.summary { flex: none; display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; }
.stat { padding: 20px; display: flex; flex-direction: column; gap: 12px; box-shadow: none; }
.stat > span { color: var(--muted); }
.stat strong { font-size: 28px; line-height: 1.2; font-variant-numeric: tabular-nums; }
.stat.available { background: var(--bg-mint); }
.stat.available strong { color: var(--primary-text); }
.records { display: flex; flex-direction: column; flex: 1; min-height: 0; overflow: hidden; box-shadow: none; }
.toolbar { display: flex; flex: none; align-items: center; gap: 12px; padding: 16px 18px; border-bottom: 1px solid var(--border); }
.toolbar .input { width: 180px; }
.table-wrap { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; scrollbar-gutter: stable; }
table { width: 100%; min-width: 760px; border-collapse: collapse; text-align: left; }
th { position: sticky; top: 0; z-index: 1; background: var(--surface-soft); color: var(--muted); font-weight: 500; }
th, td { padding: 16px 18px; border-bottom: 1px solid var(--border); }
.time { white-space: nowrap; color: var(--text-2); }
.entry-type { display: inline-flex; align-items: center; gap: 8px; white-space: nowrap; }
.amount { text-align: right; font-variant-numeric: tabular-nums; white-space: nowrap; }
.positive { color: var(--primary-text); }
.note { min-width: 180px; max-width: 360px; overflow-wrap: anywhere; color: var(--muted); }
td.empty { display: table-cell; height: 180px; text-align: center; vertical-align: middle; border-bottom: 0; }
.pagination { flex: none; display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 14px 18px; border-top: 1px solid var(--border); }
.pagination .row { gap: 14px; }
.load-error { display: flex; flex: none; gap: 12px; padding: 12px 18px; color: var(--danger); background: var(--danger-soft); border-radius: 8px; }
@media (max-width: 1050px) {
  .credits-page { padding-right: 20px; padding-left: 20px; }
  .stat { padding: 16px; }
}
</style>
