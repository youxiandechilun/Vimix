export interface UserSummary { id: number; accountName: string | null; nickname: string; email: string | null; phone: string | null; status: string; isDev: boolean; createdAt: string }
export interface CreditBatch { id: number; sourceType: string; totalMicro: string; usedMicro: string; reservedMicro: string; creditedAt: string; isDev: boolean }
export interface UserDetail {
  user: UserSummary;
  membership: { plan: { planName: string }; entitlement: { endsAt: string } | null; queued: { startsAt: string } | null };
  credits: { balanceMicro: string; reservedMicro: string; availableMicro: string; grantRemainingMicro: string; purchaseRemainingMicro: string; batches: CreditBatch[] };
  usage: { creators: number; creatorLimit: number; images: number; imageLimit: number; videos: number; videoLimit: number; storageBytes: number; storageLimit: number };
}
export interface TaskRow { id: number; userId: number; userName: string; taskType: string; status: string; errorCode: string | null; errorMessage: string | null; isDev: boolean; createdAt: string; updatedAt: string }
export interface AuditRow { id: number; adminName: string | null; action: string; targetType: string; targetId: string; reason: string | null; detail: string | null; createdAt: string }
export interface OrderRow { id: number; orderNo: string; userId: number; orderType: string; skuName: string; amountMinor: number; currency: string; creditMicro: string; channel: string; providerTxId: string | null; status: string; isDev: boolean; paidAt: string | null; creditedAt: string | null; createdAt: string }
export interface CostRow { authorizationId: number; userId: number; purpose: string; modelCode: string; status: string; maxMicro: string; settledTextMicro: string; settledMediaMicro: string; usageCalls: number; pendingUsage: number; mediaUnits: number; unknownMedia: number; isDev: boolean; createdAt: string }
export interface CreditStat { entryType: string; amountMicro: string; count: number }
export interface PlanVersion {
  id: number; planId: number; planCode: string; planName: string; levelRank: number; isBase: boolean; badgeColor: string | null;
  versionNo: number; priceMinor: number; currency: string; periodDays: number; creatorLimit: number; assetImageLimit: number;
  assetVideoLimit: number; assetAudioLimit: number; assetTextLimit: number; maxImageBytes: number; maxVideoBytes: number;
  maxAudioBytes: number; maxVideoSeconds: number; maxAudioSeconds: number; storageBytes: number; workRetentionDays: number | null;
  workPermanent: boolean; recoveryDays: number; cycleGrantMicro: string; purchasable: boolean; enabled: boolean;
}
export interface PlanDraft {
  planId: number | null; code: string; name: string; levelRank: number; badgeColor: string | null; priceYuan: number; currency: string;
  periodDays: number; creatorLimit: number; assetImageLimit: number; assetVideoLimit: number; assetAudioLimit: number; assetTextLimit: number;
  maxImageMb: number; maxVideoMb: number; maxAudioMb: number; maxVideoSeconds: number; maxAudioSeconds: number; storageGb: number;
  workRetentionDays: number; workPermanent: boolean; recoveryDays: number; cycleGrantPoints: number; purchasable: boolean;
}
export interface PackageRow { id: number; packageId: number; code: string; name: string; versionNo: number; priceMinor: number; currency: string; creditMicro: string; enabled: boolean }
export interface PackageDraft { packageId: number | null; code: string; name: string; priceYuan: number; currency: string; points: number }
export interface UsageRow { id: number; businessRequestId: string; modelCode: string; protocol: string; uncachedInputTokens: number | null; outputTokens: number | null; cacheReadTokens: number | null; cacheWriteTokens: number | null; exactPoints: number | null; integrity: string; createdAt: string }
export interface MediaRow { id: number; unitKey: string; modelCode: string; unitPriceMicro: string; status: string }
export interface Authorization { id: number; userId: number; purpose: string; status: string; maxMicro: string; settledTextMicro: string; settledMediaMicro: string; isDev: boolean; createdAt: string }
export interface Pending { authorization: Authorization; usages: UsageRow[]; mediaUnits: MediaRow[] }
export interface EvidenceDraft { input: number | undefined; output: number | undefined; cacheRead: number | undefined; cacheWrite: number | undefined; evidence: string }
