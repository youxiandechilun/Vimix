/** 后端接口类型（与 Spring Boot 记录一一对应）。积分字段 *Micro 为十进制整数字符串（1 积分 = 10^6）。 */

export type MicroString = string;
export type IsoTime = string;

export interface ApiEnvelope<T> {
  code: string;
  message: string;
  data: T;
  traceId: string;
}

export interface PageResult<T> {
  list: T[];
  total: number;
  page: number;
  pageSize: number;
}

export type Channel = "EMAIL" | "SMS";
export type Purpose = "REGISTER" | "LOGIN" | "BIND" | "RECOVER";

export interface AuthOptions {
  registrationMethods: ("PASSWORD" | "EMAIL" | "PHONE")[];
  emailLoginAvailable: boolean;
  phoneLoginAvailable: boolean;
  emailDevChannel: boolean;
  phoneDevChannel: boolean;
}

export interface SendResult {
  resendSeconds: number;
  ttlSeconds: number;
  delivery: string;
}

export interface LoginResult {
  token: string;
  userId: number;
}

export interface MembershipBadge {
  planName: string;
  levelRank: number;
  isMember: boolean;
  badgeColor: string | null;
  endsAt: IsoTime | null;
}

export interface Profile {
  id: number;
  nickname: string;
  avatarUrl: string | null;
  accountName: string | null;
  email: string | null;
  emailVerified: boolean;
  phone: string | null;
  phoneVerified: boolean;
  hasPassword: boolean;
  membership: MembershipBadge;
  displayTimezone: string | null;
  isDev: boolean;
  createdAt: IsoTime;
}

export interface UserSetting {
  displayTimezone: string | null;
  downloadDir: string | null;
  notifyInApp: boolean;
  notifyEmail: boolean;
  notifySms: boolean;
  cacheLimitMb: number;
}

export interface PlanVersion {
  id: number;
  planId: number;
  planCode: string;
  planName: string;
  levelRank: number;
  isBase: boolean;
  badgeColor: string | null;
  versionNo: number;
  priceMinor: number;
  currency: string;
  periodDays: number;
  creatorLimit: number;
  assetImageLimit: number;
  assetVideoLimit: number;
  assetAudioLimit: number;
  assetTextLimit: number;
  maxImageBytes: number;
  maxVideoBytes: number;
  maxAudioBytes: number;
  maxVideoSeconds: number;
  maxAudioSeconds: number;
  storageBytes: number;
  workRetentionDays: number | null;
  workPermanent: boolean;
  recoveryDays: number;
  cycleGrantMicro: MicroString;
  purchasable: boolean;
  enabled: boolean;
}

export interface Entitlement {
  id: number;
  planVersionId: number;
  startsAt: IsoTime;
  endsAt: IsoTime;
  status: string;
}

export interface Cycle {
  id: number;
  cycleNo: number;
  startsAt: IsoTime;
  endsAt: IsoTime;
  targetGrantMicro: MicroString;
  grantedTotalMicro: MicroString;
}

export interface CapacityUsage {
  creators: number;
  creatorLimit: number;
  images: number;
  imageLimit: number;
  videos: number;
  videoLimit: number;
  audios: number;
  audioLimit: number;
  texts: number;
  textLimit: number;
  storageBytes: number;
  storageLimit: number;
  creatorOver: boolean;
  assetOver: boolean;
}

export interface MembershipView {
  plan: PlanVersion;
  entitlement: Entitlement | null;
  queued: Entitlement | null;
  cycles: Cycle[];
  usage: CapacityUsage;
  plans: PlanVersion[];
}

export interface CreditBatch {
  id: number;
  sourceType: "GRANT" | "PURCHASE" | "ADJUSTMENT";
  sourceRef: string;
  totalMicro: MicroString;
  usedMicro: MicroString;
  reservedMicro: MicroString;
  creditedAt: IsoTime;
  isDev: boolean;
}

export interface CreditSummary {
  balanceMicro: MicroString;
  reservedMicro: MicroString;
  refundFrozenMicro: MicroString;
  availableMicro: MicroString;
  grantRemainingMicro: MicroString;
  purchaseRemainingMicro: MicroString;
  batches: CreditBatch[];
}

export interface CreditPackage {
  id: number;
  packageId: number;
  code: string;
  name: string;
  versionNo: number;
  priceMinor: number;
  currency: string;
  creditMicro: MicroString;
  enabled: boolean;
}

export interface PaymentStatus {
  available: boolean;
  devSandbox: boolean;
  reason: string | null;
  /** DEV_SANDBOX／EPAY */
  provider: string | null;
  /** 易支付可选方式：alipay／wxpay／qqpay */
  payTypes: string[];
}

export type OrderStatus = "CREATED" | "PAYING" | "PAID_PENDING_CREDIT" | "CREDITED" | "FAILED" | "CLOSED"
  | "REFUNDING" | "REFUNDED" | "RECONCILING";

export interface Order {
  id: number;
  orderNo: string;
  orderType: "CREDIT_PACKAGE" | "MEMBERSHIP";
  skuName: string;
  amountMinor: number;
  currency: string;
  creditMicro: MicroString;
  status: OrderStatus;
  isDev: boolean;
  expiresAt: IsoTime;
  creditedAt: IsoTime | null;
  createdAt: IsoTime;
}

export interface CreditOverview {
  summary: CreditSummary;
  packages: CreditPackage[];
  payment: PaymentStatus;
  recentOrders: Order[];
}

export interface LedgerEntry {
  id: number;
  eventKey: string;
  entryType: string;
  amountMicro: MicroString;
  balanceAfterMicro: MicroString;
  availableAfterMicro: MicroString;
  batchId: number | null;
  batchSourceType: string | null;
  authorizationId: number | null;
  orderId: number | null;
  note: string | null;
  isDev: boolean;
  createdAt: IsoTime;
}

export interface Shortfall {
  availableMicro: MicroString;
  requiredMicro: MicroString;
  shortfallMicro: MicroString;
}

export type ModelKind = "TEXT" | "IMAGE" | "VIDEO" | "TRANSCRIPTION" | "SPEECH";

export interface ModelOption {
  id: number;
  code: string;
  displayName: string;
  kind: ModelKind;
  acceptsImages: boolean;
  reasoningEfforts: string[];
  contextWindow: number | null;
  maxOutputTokens: number | null;
  inputTypes: string[];
  maxDurationSeconds: number | null;
  supportsCancel: boolean;
  isDev: boolean;
  priceVersionId: number | null;
  rateUncachedInput: number | null;
  rateOutput: number | null;
  rateCacheRead: number | null;
  rateCacheWrite: number | null;
  unitPriceMicro: MicroString | null;
  priceReady: boolean;
  maxImageInputImages?: number;
  videoInputCapabilities?: {
    firstFrame: boolean;
    maxReferenceImages: number;
    referenceImagesWithFirstFrame: boolean;
    referenceImagesWithoutFirstFrame: boolean;
    referenceImagesReady: boolean;
    unavailableReason: string | null;
  } | null;
}

export interface KindPreference {
  kind: ModelKind;
  selectedModelId: number | null;
  reasoningEffort: string | null;
  status: "OK" | "UNAVAILABLE" | "UNSELECTED" | "LOCAL";
  effective: ModelOption | null;
  options: ModelOption[];
}
