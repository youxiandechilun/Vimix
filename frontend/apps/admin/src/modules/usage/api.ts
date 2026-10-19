import { api, query } from "../../api";
import { parseUsageDetail, parseUsagePage } from "./contracts";
import type { UsageFilters } from "./types";

export const usageApi = {
  list: (filters: UsageFilters, signal: AbortSignal) => api.get(`/usage-records${query({ type: filters.type, keyword: filters.keyword, status: filters.status, page: filters.page, pageSize: filters.pageSize, startDate: filters.startDate, endDate: filters.endDate })}`, { signal, parse: parseUsagePage }),
  detail: (id: number, signal: AbortSignal) => api.get(`/usage-records/${id}`, { signal, parse: parseUsageDetail }),
};
