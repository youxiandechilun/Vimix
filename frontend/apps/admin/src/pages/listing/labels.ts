export const purposes: Record<string, string> = { CHAT: "对话", ANALYSIS: "视频分析", DISTILL: "规则提炼", GENERATION: "生成", COMPOSE: "合成" };
export const authorizationStatuses: Record<string, string> = { RESERVED: "已预占", RUNNING: "进行中", AWAITING_USAGE: "等待用量", RECONCILING: "待对账", SETTLED: "已结算", RELEASED: "已释放" };
export const integrityLabels: Record<string, string> = { COMPLETE: "完整", WAIVED: "平台承担", MISSING: "缺失用量", CONFLICT: "用量矛盾", INCONSISTENT: "用量矛盾", INVALID: "用量无效", PARTIAL: "部分缺失" };
export const creditSources: Record<string, string> = { GRANT: "周期赠送", PURCHASE: "购买积分", ADJUSTMENT: "人工补偿" };
