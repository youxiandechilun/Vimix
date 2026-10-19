import { api } from "@/api";
import { parsePaymentChannels, paymentInput } from "./contracts";
import type { PaymentChannel, PaymentDraft } from "./types";
export { paymentDraft } from "./contracts";
export { paymentProviders, paymentStatuses, payTypes, channelName } from "./types";
export type { PaymentChannel, PaymentDraft, PaymentProvider, PaymentStatus } from "./types";
export const getPaymentChannels = (signal?: AbortSignal): Promise<PaymentChannel[]> => api.get("/payment-channels", { signal, parse: parsePaymentChannels });

export function savePaymentChannel(channel: string, draft: PaymentDraft, reason: string): Promise<PaymentChannel[]> {
  return api.put(`/payment-channels/${encodeURIComponent(channel)}`, paymentInput(draft, reason), { parse: parsePaymentChannels });
}
