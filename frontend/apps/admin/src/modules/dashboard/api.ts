import { api, query } from "@/api";
import { parseDashboard } from "./contracts";
import type { DashboardData, DashboardDays } from "./types";

export function getDashboard(days: DashboardDays, includeDev: boolean, signal?: AbortSignal): Promise<DashboardData> {
  return api.get(`/dashboard${query({ days, includeDev: String(includeDev) })}`, { signal, parse: parseDashboard });
}
