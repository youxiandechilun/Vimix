import { api, query, type PageResult } from "@/api";
import type { DateFilters } from "@/http/date-filters";
import type { AuditRow, CostRow, CreditStat, EvidenceDraft, OrderRow, PackageDraft, PackageRow, Pending, PlanDraft, PlanVersion, TaskRow, UserDetail, UserSummary } from "./types";
import { parseVoid } from "@/http/parse";
import { parseAuditPage, parseCostPage, parseCreditStats, parseOrderPage, parsePackages, parsePending, parsePendingList, parsePlan, parsePlans, parseTaskPage, parseUserDetail, parseUserPage } from "./contracts";

export const listingApi = {
  users: (keyword: string, page: number, signal: AbortSignal, pageSize = 20) => api.get<PageResult<UserSummary>>(`/users${query({ keyword: keyword.trim(), page, pageSize })}`, { signal, parse: parseUserPage }),
  user: (id: number, signal: AbortSignal) => api.get<UserDetail>(`/users/${id}`, { signal, parse: parseUserDetail }),
  userStatus: (id: number, status: "ACTIVE" | "DISABLED", reason: string) => api.post<UserDetail>(`/users/${id}/status`, { status, reason }, { parse: parseUserDetail }),
  resetUserPassword: (id: number, newPassword: string, reason: string): Promise<void> => api.post(`/users/${id}/password`, { newPassword, reason }, { parse: parseVoid }),
  deleteUser: (id: number, reason: string): Promise<void> => api.delete(`/users/${id}`, { reason }, { parse: parseVoid }),
  grant: (id: number, points: number, reason: string) => api.post<UserDetail>(`/users/${id}/credits`, { points, reason }, { parse: parseUserDetail }),
  tasks: (status: string, type: string, page: number, signal: AbortSignal, pageSize = 20) => api.get<PageResult<TaskRow>>(`/tasks${query({ status, type, page, pageSize })}`, { signal, parse: parseTaskPage }),
  audits: (page: number, signal: AbortSignal, pageSize = 20) => api.get<PageResult<AuditRow>>(`/audits${query({ page, pageSize })}`, { signal, parse: parseAuditPage }),
  orders: (status: string, userId: number | undefined, page: number, signal: AbortSignal, dates: DateFilters = {}, pageSize = 20) => api.get<PageResult<OrderRow>>(`/orders${query({ status, userId, page, pageSize, startDate: dates.startDate, endDate: dates.endDate })}`, { signal, parse: parseOrderPage }),
  costs: (page: number, signal: AbortSignal, pageSize = 20) => api.get<PageResult<CostRow>>(`/costs${query({ page, pageSize })}`, { signal, parse: parseCostPage }),
  creditStats: (signal: AbortSignal) => api.get<CreditStat[]>("/credit-stats", { signal, parse: parseCreditStats }),
  plans: (signal: AbortSignal) => api.get<PlanVersion[]>("/plans", { signal, parse: parsePlans }),
  packages: (signal: AbortSignal) => api.get<PackageRow[]>("/packages", { signal, parse: parsePackages }),
  deletePlanVersion: (id: number, reason: string): Promise<void> => api.delete(`/plan-versions/${id}`, { reason }, { parse: parseVoid }),
  deletePackageVersion: (id: number, reason: string): Promise<void> => api.delete(`/package-versions/${id}`, { reason }, { parse: parseVoid }),
  async planEnabled(id: number, enabled: boolean, reason: string): Promise<boolean> {
    await api.post<void>(`/plan-versions/${id}/enabled`, { enabled, reason }, { parse: parseVoid });
    return true;
  },
  async packageEnabled(id: number, enabled: boolean, reason: string): Promise<boolean> {
    await api.post<void>(`/package-versions/${id}/enabled`, { enabled, reason }, { parse: parseVoid });
    return true;
  },
  savePlan(f: PlanDraft, reason: string): Promise<PlanVersion> {
    const mb = 1024 * 1024;
    return api.post<PlanVersion>("/plans", { planId: f.planId, code: f.code.trim(), name: f.name.trim(), levelRank: f.levelRank, badgeColor: f.badgeColor,
      priceMinor: Math.round(f.priceYuan * 100), currency: f.currency, periodDays: f.periodDays, creatorLimit: f.creatorLimit,
      assetImageLimit: f.assetImageLimit, assetVideoLimit: f.assetVideoLimit, assetAudioLimit: f.assetAudioLimit, assetTextLimit: f.assetTextLimit,
      maxImageBytes: Math.round(f.maxImageMb * mb), maxVideoBytes: Math.round(f.maxVideoMb * mb), maxAudioBytes: Math.round(f.maxAudioMb * mb),
      maxVideoSeconds: f.maxVideoSeconds, maxAudioSeconds: f.maxAudioSeconds, storageBytes: Math.round(f.storageGb * 1024 * mb),
      workRetentionDays: f.workPermanent ? null : f.workRetentionDays, workPermanent: f.workPermanent, recoveryDays: f.recoveryDays,
      cycleGrantPoints: f.cycleGrantPoints, purchasable: f.purchasable, reason }, { parse: parsePlan });
  },
  savePackage: (f: PackageDraft, reason: string) => api.post<PackageRow[]>("/packages", { packageId: f.packageId, code: f.code.trim(), name: f.name.trim(), priceMinor: Math.round(f.priceYuan * 100), currency: f.currency, points: f.points, reason }, { parse: parsePackages }),
  reconciliations: (signal: AbortSignal) => api.get<Pending[]>("/reconciliations", { signal, parse: parsePendingList }),
  evidence: (id: number, usageId: number, draft: EvidenceDraft, reason: string) => api.post<Pending>(`/reconciliations/${id}/usages/${usageId}`, { ...draft, evidence: draft.evidence.trim(), reason }, { parse: parsePending }),
  waive: (id: number, reason: string) => api.post<Pending>(`/reconciliations/${id}/waive`, { reason }, { parse: parsePending }),
  host: (signal: AbortSignal) => api.get("/host", { signal }),
};
