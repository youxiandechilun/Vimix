import { api } from "@/api";
import { parsePaymentChannels } from "./contracts";
import type { PaymentChannel, PaymentDraft, PaymentInput } from "./types";
export { paymentDraft } from "./contracts";
export { paymentProviders, paymentStatuses, payTypes, channelName } from "./types";
export type { PaymentChannel, PaymentDraft, PaymentProvider, PaymentStatus } from "./types";
export const getPaymentChannels = (signal?: AbortSignal): Promise<PaymentChannel[]> => api.get("/payment-channels", { signal, parse: parsePaymentChannels });

export function savePaymentChannel(channel: string, draft: PaymentDraft, reason: string): Promise<PaymentChannel[]> {
  const input: PaymentInput = {
    provider: draft.provider, status: draft.status, merchantId: draft.merchantId.trim() || null, secretEnv: draft.secretEnv.trim() || null, reason,
    config: draft.provider === "EPAY" ? { gateway: draft.gateway.trim(), payTypes: draft.payTypes, notifyBaseUrl: draft.notifyBaseUrl.trim() || null, returnUrl: draft.returnUrl.trim() || null } : null,
  };
  return api.put(`/payment-channels/${encodeURIComponent(channel)}`, input, { parse: parsePaymentChannels });
}
