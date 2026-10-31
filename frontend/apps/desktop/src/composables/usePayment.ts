import { onBeforeUnmount, ref } from "vue";
import { billingApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import type { Order, PaymentStatus } from "@/types/api";

export const PAY_TYPE_LABELS: Record<string, string> = { alipay: "支付宝", wxpay: "微信支付", qqpay: "QQ 钱包" };
interface PollingOptions { intervalMs?: number; timeoutMs?: number }

/** Read order status serially; only the server can confirm payment or credited balances. */
export function usePayment(onFinished: (order: Order) => void | Promise<void>, options: PollingOptions = {}) {
  const order = ref<Order | null>(null), error = ref<string | null>(null), waiting = ref(false), payUrl = ref<string | null>(null);
  let timer: ReturnType<typeof setTimeout> | undefined, expiryTimer: ReturnType<typeof setTimeout> | undefined, controller: AbortController | undefined;
  let checkoutToken: string | null = null;
  let epoch = 0, mounted = true, starting: { orderNo: string; token: string | null; promise: Promise<void> } | null = null;
  const terminal = (value: Order) => ["CREDITED", "FAILED", "REFUNDED", "CLOSED"].includes(value.status);

  function stop(): void {
    epoch++; clearTimeout(timer); clearTimeout(expiryTimer); timer = undefined; expiryTimer = undefined; controller?.abort(); controller = undefined;
    waiting.value = false; starting = null;
  }
  async function open(url: string): Promise<void> {
    if (window.vimixDesktop) await window.vimixDesktop.openExternal(url);
    else window.open(url, "_blank", "noopener");
  }
  function pay(created: Order, payment: PaymentStatus, type: string | null): Promise<void> {
    const token = getToken();
    if (!mounted) return Promise.resolve();
    if (starting?.orderNo === created.orderNo && starting.token === token) return starting.promise;
    if (waiting.value && order.value?.orderNo === created.orderNo && checkoutToken === token) return Promise.resolve();
    stop();
    checkoutToken = token;
    const version = epoch, current = () => mounted && epoch === version && token === getToken();
    order.value = created; error.value = null; payUrl.value = null;
    const operation = { orderNo: created.orderNo, token, promise: Promise.resolve() };
    starting = operation;
    operation.promise = (async () => {
      try {
        if (!payment.available) throw Error(payment.reason || "当前支付通道不可用");
        if (terminal(created)) { if (current()) await onFinished(created); return; }
        if (payment.devSandbox) await billingApi.devPay(created.orderNo);
        else if (payment.provider === "EPAY") {
          const result = await billingApi.pay(created.orderNo, type ?? payment.payTypes[0] ?? "alipay");
          if (!current()) return;
          if (result.orderNo !== created.orderNo || !/^https?:\/\//i.test(result.payUrl)) throw Error("支付响应与当前订单不一致，请刷新订单状态");
          payUrl.value = result.payUrl; await open(result.payUrl);
        } else throw Error("当前支付通道不可用");
        if (!current()) return;
        waiting.value = true;
        const deadline = Date.now() + (options.timeoutMs ?? 15 * 60_000);
        const interval = options.intervalMs ?? (payment.devSandbox ? 1500 : 3000);
        const expire = () => {
          if (epoch === version && !current()) { stop(); return; }
          if (current() && waiting.value) { stop(); error.value = "订单状态尚未确认，已停止自动查询，可稍后刷新订单"; }
        };
        expiryTimer = setTimeout(expire, Math.max(0, deadline - Date.now()));
        const schedule = () => {
          if (!current()) { if (epoch === version) stop(); return; }
          if (Date.now() >= deadline) {
            expire(); return;
          }
          timer = setTimeout(() => { void poll(); }, Math.min(interval, deadline - Date.now()));
        };
        const poll = async () => {
          if (!current()) { if (epoch === version) stop(); return; }
          if (Date.now() >= deadline) { schedule(); return; }
          const query = new AbortController(); controller = query;
          try {
            const result = await billingApi.order(created.orderNo, query.signal);
            if (!current() || query.signal.aborted) return;
            if (result.orderNo !== created.orderNo) throw Error("返回的订单状态不属于当前订单");
            order.value = result; error.value = null;
            if (terminal(result)) { waiting.value = false; clearTimeout(expiryTimer); expiryTimer = undefined; await onFinished(result); return; }
          } catch (cause) { if (current() && !query.signal.aborted) error.value = errorMessage(cause); }
          finally { if (controller === query) controller = undefined; if (epoch === version && !current()) stop(); }
          if (current() && waiting.value) schedule();
        };
        schedule();
      } catch (cause) { if (current()) { waiting.value = false; error.value = errorMessage(cause); } }
    })().finally(() => { if (starting === operation) starting = null; });
    return operation.promise;
  }
  function reopen(): void {
    if (!mounted || checkoutToken !== getToken()) { stop(); payUrl.value = null; return; }
    if (!payUrl.value) return;
    const version = epoch, token = getToken();
    void open(payUrl.value).catch(cause => { if (mounted && epoch === version && token === getToken()) error.value = errorMessage(cause); });
  }
  onBeforeUnmount(() => { mounted = false; stop(); });
  return { order, error, waiting, payUrl, pay, reopen, stop };
}
