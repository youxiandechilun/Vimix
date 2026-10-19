import { array, flag, integer, micro, nullable, numeric, shape, text } from "@/http/parse";
import type { Parser } from "@/http/parse";
import type { PageResult } from "@/api";
import type { AuditRow, Authorization, CostRow, CreditBatch, CreditStat, MediaRow, OrderRow, PackageRow, Pending, PlanVersion, TaskRow, UsageRow, UserDetail, UserSummary } from "./types";

const optionalText = nullable(text);
const optionalInteger = nullable(integer);
const parseUser = shape<UserSummary>({
  id: integer, accountName: optionalText, nickname: text, email: optionalText, phone: optionalText,
  status: text, isDev: flag, createdAt: text,
});
const parseBatch = shape<CreditBatch>({
  id: integer, sourceType: text, totalMicro: micro, usedMicro: micro, reservedMicro: micro, creditedAt: text, isDev: flag,
});
export const parseUserDetail = shape<UserDetail>({
  user: parseUser,
  membership: shape({ plan: shape({ planName: text }), entitlement: nullable(shape({ endsAt: text })), queued: nullable(shape({ startsAt: text })) }),
  credits: shape({ balanceMicro: micro, reservedMicro: micro, availableMicro: micro, grantRemainingMicro: micro, purchaseRemainingMicro: micro, batches: array(parseBatch) }),
  usage: shape({ creators: integer, creatorLimit: integer, images: integer, imageLimit: integer, videos: integer, videoLimit: integer, storageBytes: integer, storageLimit: integer }),
});
function page<T>(parse: Parser<T>): Parser<PageResult<T>> {
  return shape({ list: array(parse), total: integer, page: integer, pageSize: integer });
}
export const parseUserPage = page(parseUser);
export const parseTaskPage = page(shape<TaskRow>({
  id: integer, userId: integer, userName: text, taskType: text, status: text, errorCode: optionalText,
  errorMessage: optionalText, isDev: flag, createdAt: text, updatedAt: text,
}));
export const parseAuditPage = page(shape<AuditRow>({
  id: integer, adminName: optionalText, action: text, targetType: text, targetId: text, reason: optionalText, detail: optionalText, createdAt: text,
}));
export const parseOrderPage = page(shape<OrderRow>({
  id: integer, orderNo: text, userId: integer, orderType: text, skuName: text, amountMinor: integer, currency: text,
  creditMicro: micro, channel: text, providerTxId: optionalText, status: text, isDev: flag, paidAt: optionalText, creditedAt: optionalText, createdAt: text,
}));
export const parseCostPage = page(shape<CostRow>({
  authorizationId: integer, userId: integer, purpose: text, modelCode: text, status: text, maxMicro: micro, settledTextMicro: micro,
  settledMediaMicro: micro, usageCalls: integer, pendingUsage: integer, mediaUnits: integer, unknownMedia: integer, isDev: flag, createdAt: text,
}));
export const parseCreditStats = array(shape<CreditStat>({ entryType: text, amountMicro: micro, count: integer }));
export const parsePlan = shape<PlanVersion>({
  id: integer, planId: integer, planCode: text, planName: text, levelRank: integer, isBase: flag, badgeColor: optionalText,
  versionNo: integer, priceMinor: integer, currency: text, periodDays: integer, creatorLimit: integer, assetImageLimit: integer,
  assetVideoLimit: integer, assetAudioLimit: integer, assetTextLimit: integer, maxImageBytes: integer, maxVideoBytes: integer,
  maxAudioBytes: integer, maxVideoSeconds: integer, maxAudioSeconds: integer, storageBytes: integer, workRetentionDays: optionalInteger,
  workPermanent: flag, recoveryDays: integer, cycleGrantMicro: micro, purchasable: flag, enabled: flag,
});
export const parsePlans = array(parsePlan);
export const parsePackages = array(shape<PackageRow>({
  id: integer, packageId: integer, code: text, name: text, versionNo: integer, priceMinor: integer, currency: text, creditMicro: micro, enabled: flag,
}));
const parseUsage = shape<UsageRow>({
  id: integer, businessRequestId: text, modelCode: text, protocol: text, uncachedInputTokens: optionalInteger, outputTokens: optionalInteger,
  cacheReadTokens: optionalInteger, cacheWriteTokens: optionalInteger, exactPoints: nullable(numeric), integrity: text, createdAt: text,
});
const parseMedia = shape<MediaRow>({ id: integer, unitKey: text, modelCode: text, unitPriceMicro: micro, status: text });
const parseAuthorization = shape<Authorization>({
  id: integer, userId: integer, purpose: text, status: text, maxMicro: micro, settledTextMicro: micro, settledMediaMicro: micro, isDev: flag, createdAt: text,
});
export const parsePending = shape<Pending>({ authorization: parseAuthorization, usages: array(parseUsage), mediaUnits: array(parseMedia) });
export const parsePendingList = array(parsePending);
