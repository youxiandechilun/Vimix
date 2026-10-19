import type { PolicyRow } from "./types";

const MAX_SECONDS = 2_147_483_647;

export interface VerificationPolicyDraft {
  codeLength: number;
  ttlMinutes: number | undefined;
  ttlExtraSeconds: number | undefined;
  resendSeconds: number | undefined;
  maxAttempts: number | undefined;
}

export function policyDraft(policy: PolicyRow): VerificationPolicyDraft {
  return {
    codeLength: policy.codeLength,
    ttlMinutes: Math.floor(policy.ttlSeconds / 60),
    ttlExtraSeconds: policy.ttlSeconds % 60,
    resendSeconds: policy.resendSeconds,
    maxAttempts: policy.maxAttempts,
  };
}

function isIntegerWithin(value: number | undefined, min: number, max: number): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= min && value <= max;
}

export function policyFieldError(field: keyof VerificationPolicyDraft, draft: VerificationPolicyDraft): string | null {
  if (field === "codeLength") return isIntegerWithin(draft.codeLength, 4, 8) ? null : "请选择 4 至 8 位验证码";
  if (field === "resendSeconds") {
    if (typeof draft.resendSeconds === "number" && draft.resendSeconds > MAX_SECONDS) return "再次发送间隔过长，请缩短后重试";
    return isIntegerWithin(draft.resendSeconds, 10, MAX_SECONDS) ? null : "请填写不小于 10 的整数秒数";
  }
  if (field === "maxAttempts") return isIntegerWithin(draft.maxAttempts, 1, 10) ? null : "请填写 1 至 10 的整数次数";
  if (field === "ttlExtraSeconds" && !isIntegerWithin(draft.ttlExtraSeconds, 0, 59)) return "补充秒数需为 0 至 59 的整数";
  if (field === "ttlMinutes" && !isIntegerWithin(draft.ttlMinutes, 1, Math.floor(MAX_SECONDS / 60))) {
    return typeof draft.ttlMinutes === "number" && draft.ttlMinutes > Math.floor(MAX_SECONDS / 60)
      ? "有效期过长，请缩短后重试" : "请填写不小于 1 的整数分钟数";
  }
  if (isIntegerWithin(draft.ttlMinutes, 1, Math.floor(MAX_SECONDS / 60)) && isIntegerWithin(draft.ttlExtraSeconds, 0, 59)
    && draft.ttlMinutes * 60 + draft.ttlExtraSeconds > MAX_SECONDS) return "有效期超出允许范围，请减少分钟数或补充秒数";
  return null;
}

export function policyFromDraft(draft: VerificationPolicyDraft): PolicyRow {
  for (const field of ["codeLength", "ttlMinutes", "ttlExtraSeconds", "resendSeconds", "maxAttempts"] as const) {
    const error = policyFieldError(field, draft);
    if (error) throw new Error(error);
  }
  const { ttlMinutes, ttlExtraSeconds, resendSeconds, maxAttempts } = draft;
  // 字段可被用户清空，提交边界再次收窄，不把空值替换成 0 或自动舍入。
  if (ttlMinutes === undefined || ttlExtraSeconds === undefined || resendSeconds === undefined || maxAttempts === undefined) {
    throw new Error("请完整填写验证规则");
  }
  return { codeLength: draft.codeLength, ttlSeconds: ttlMinutes * 60 + ttlExtraSeconds, resendSeconds, maxAttempts };
}

export function policyDuration(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  const remainder = seconds % 60;
  return remainder ? `${minutes} 分钟 ${remainder} 秒` : `${minutes} 分钟`;
}
