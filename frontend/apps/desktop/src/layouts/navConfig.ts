/** 一级／二级导航唯一配置：菜单、路由与高亮关系只在此维护。 */
export interface NavChild {
  key: string;
  label: string;
  icon: string;
  to: string;
  /** 博主分组显示头像（缺省用图标） */
  avatar?: { src: string | null; name: string };
  /** 判断当前路由是否命中该二级项 */
  match: (path: string, query: Record<string, unknown>) => boolean;
}

export interface NavGroup {
  key: "creators" | "assets" | "works" | "tasks" | "source-accounts" | "billing" | "settings";
  label: string;
  icon: string;
  /** 有独立页面的一级入口直接跳转，不显示空的二级菜单。 */
  to?: string;
  children: NavChild[];
}

export const NAV_GROUPS: NavGroup[] = [
  {
    key: "tasks",
    label: "任务列表",
    icon: "history",
    to: "/tasks",
    children: [],
  },
  {
    key: "creators",
    label: "博主库",
    icon: "creator",
    children: [
      { key: "creators", label: "我的博主", icon: "creator", to: "/creators", match: (p) => p.startsWith("/creators") },
      { key: "references", label: "参考视频", icon: "play", to: "/references", match: (p) => p.startsWith("/references") },
      { key: "rules", label: "创作规则", icon: "text", to: "/rules", match: (p) => p.startsWith("/rules") },
    ],
  },
  {
    key: "assets",
    label: "素材库",
    icon: "folder",
    children: [
      { key: "library", label: "全部素材", icon: "folder", to: "/assets", match: (p) => p === "/assets" || /^\/assets\/\d+$/.test(p) },
      { key: "profiles", label: "人物与商品", icon: "users", to: "/assets/profiles", match: (p) => p.startsWith("/assets/profiles") },
    ],
  },
  {
    key: "works",
    label: "作品库",
    icon: "play",
    // 二级项为“全部博主 + 各来源分组 + 恢复区”，由 SideNav 动态生成（见 worksChildren）。
    children: [],
  },
  {
    key: "billing",
    label: "会员与积分",
    icon: "crown",
    children: [
      { key: "membership", label: "会员订阅", icon: "crown", to: "/membership", match: (p) => p === "/membership" },
      { key: "credits", label: "积分流水", icon: "history", to: "/credits", match: (p) => p === "/credits" },
    ],
  },
  {
    key: "source-accounts",
    label: "抖音账号管理",
    icon: "users",
    to: "/source-accounts",
    children: [],
  },
];

/** 从左下角头像进入设置后，将设置分区放到主导航的上方。 */
export const SETTINGS_NAV_GROUP: NavGroup = {
  key: "settings",
  label: "设置",
  icon: "settings",
  children: [
    { key: "account", label: "账号资料", icon: "user", to: "/settings/account", match: (p) => p === "/settings/account" },
    { key: "general", label: "通用", icon: "settings", to: "/settings/general", match: (p) => p === "/settings/general" },
    { key: "security", label: "账号安全", icon: "shield", to: "/settings/security", match: (p) => p === "/settings/security" },
    { key: "models", label: "生成模型", icon: "box", to: "/settings/models", match: (p) => p === "/settings/models" },
    { key: "archived", label: "已归档聊天", icon: "archive", to: "/settings/archived", match: (p) => p === "/settings/archived" },
  ],
};

/** 作品库二级导航：全部博主 → 各来源分组（博主或原作者快照） → 未归属 → 恢复区。 */
export function worksChildren(groups: { sourceGroupKey: string; sourceGroupName: string; sourceCreatorId: number | null }[],
  avatarOf: (creatorId: number | null) => string | null): NavChild[] {
  const inGroup = (key: string | null) => (p: string, q: Record<string, unknown>) =>
    p === "/works" && (q.group ?? null) === key;
  const named = groups.filter((g) => g.sourceGroupKey !== "unassigned");
  return [
    { key: "all", label: "全部博主", icon: "users", to: "/works", match: inGroup(null) },
    ...named.map((g) => ({ key: g.sourceGroupKey, label: g.sourceGroupName, icon: "creator", to: `/works?group=${encodeURIComponent(g.sourceGroupKey)}`,
      avatar: { src: avatarOf(g.sourceCreatorId), name: g.sourceGroupName }, match: inGroup(g.sourceGroupKey) })),
    { key: "unassigned", label: "未归属博主", icon: "user", to: "/works?group=unassigned", match: inGroup("unassigned") },
    { key: "pending", label: "待保存结果", icon: "history", to: "/works/pending", match: (p) => p === "/works/pending" },
    { key: "recovery", label: "恢复区", icon: "restore", to: "/works/recovery", match: (p) => p === "/works/recovery" },
  ];
}
