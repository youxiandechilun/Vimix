export type DashboardDays = 7 | 14 | 30;
export interface CodeCount { code: string; count: number }
export interface UserStats {
  total: number; active: number; newUsers: number;
  trend: { date: string; count: number }[];
}
export interface CommerceStats {
  orders: number; creditedOrders: number; creditedAmountMinor: number; currency: "CNY";
  orderTrend: { date: string; orders: number; creditedAmountMinor: number }[];
  statuses: CodeCount[];
}
export interface TaskStats {
  total: number; succeeded: number; failed: number; running: number; successRate: number | null;
  trend: { date: string; total: number; succeeded: number; failed: number }[];
  types: CodeCount[]; statuses: CodeCount[];
}
export interface ModelStats { total: number; enabled: number; byKind: CodeCount[] }
export interface DashboardData {
  meta: {
    days: DashboardDays; startDate: string; endDate: string; timeZone: "Asia/Shanghai";
    includeDev: boolean; generatedAt: string;
  };
  users: UserStats | null; commerce: CommerceStats | null;
  tasks: TaskStats | null; models: ModelStats | null;
}
