import { onBeforeUnmount, ref } from "vue";
import { billingApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { Order, PaymentStatus } from "@/types/api";

export const PAY_TYPE_LABELS: Record<string, string> = { alipay: "支付宝", wxpay: "微信支付", qqpay: "QQ 钱包" };

/**
 * 下单后的支付流程：开发沙箱直接走模拟签名回调；易支付在系统浏览器打开支付页，客户端轮询订单（服务端会同时向平台查询）。
 * 到账只以服务端订单状态为准；轮询最多 15 分钟。
 */
export function usePayment(onFinished: (order: Order) => void) {
  const order = ref<Order | null>(null);
  const error = ref<string | null>(null);
  const waiting = ref(false);
  const payUrl = ref<string | null>(null);
  let timer: ReturnType<typeof setInterval> | null = null;
  let deadline = 0;

  function stop(): void {
    if (timer) clearInterval(timer);
    timer = null;
    waiting.value = false;
  }

  async function open(url: string): Promise<void> {
    if (window.vimixDesktop) await window.vimixDesktop.openExternal(url);
    else window.open(url, "_blank", "noopener");
  }

  async function pay(created: Order, payment: PaymentStatus, type: string | null): Promise<void> {
    error.value = null;
    order.value = created;
    payUrl.value = null;
    try {
      if (payment.devSandbox) {
        await billingApi.devPay(created.orderNo);
      } else if (payment.provider === "EPAY") {
        const start = await billingApi.pay(created.orderNo, type ?? payment.payTypes[0] ?? "alipay");
        payUrl.value = start.payUrl;
        await open(start.payUrl);
      }
    } catch (e) {
      error.value = errorMessage(e);
      return;
    }
    stop();
    waiting.value = true;
    deadline = Date.now() + 15 * 60_000;
    timer = setInterval(async () => {
      try {
        order.value = await billingApi.order(created.orderNo);
        if (["CREDITED", "FAILED", "REFUNDED"].includes(order.value.status) || Date.now() > deadline) {
          stop();
          onFinished(order.value);
        }
      } catch (e) {
        error.value = errorMessage(e);
      }
    }, payment.devSandbox ? 1500 : 3000);
  }

  function reopen(): void {
    if (payUrl.value) void open(payUrl.value);
  }

  onBeforeUnmount(stop);
  return { order, error, waiting, payUrl, pay, reopen, stop };
}
