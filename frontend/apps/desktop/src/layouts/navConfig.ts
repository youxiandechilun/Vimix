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
  key: "creators" | "assets" | "works";
  label: string;
  icon: string;
  children: NavChild[];
}

export const NAV_GROUPS: NavGroup[] = [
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
      { key: "IMAGE", label: "图片", icon: "image", to: "/assets?type=IMAGE", match: (p, q) => p === "/assets" && (q.type === "IMAGE" || !q.type) },
      { key: "VIDEO", label: "视频", icon: "video", to: "/assets?type=VIDEO", match: (p, q) => p === "/assets" && q.type === "VIDEO" },
      { key: "AUDIO", label: "音频", icon: "audio", to: "/assets?type=AUDIO", match: (p, q) => p === "/assets" && q.type === "AUDIO" },
      { key: "TEXT", label: "文本", icon: "text", to: "/assets?type=TEXT", match: (p, q) => p === "/assets" && q.type === "TEXT" },
      { key: "profiles", label: "人物与商品", icon: "users", to: "/assets/profiles", match: (p) => p.startsWith("/assets/profiles") },
    ],
  },
  {
    key: "works",
    label: "作品库",
    icon: "play",
    // 二级项为“全部博主 + 各来源分组”，由 SideNav 按作品分组动态生成（见 worksChildren）
    children: [],
  },
];

/** 作品库二级导航：全部博主 → 各来源分组（博主或原作者快照） → 未归属。恢复区由页面入口进入。 */
export function worksChildren(groups: { sourceGroupKey: string; sourceGroupName: string; sourceCreatorId: number | null }[],
  avatarOf: (creatorId: number | null) => string | null): NavChild[] {
  const inGroup = (key: string | null) => (p: string, q: Record<string, unknown>) =>
    (p === "/works" || p === "/works/recovery") && (q.group ?? null) === key;
  const named = groups.filter((g) => g.sourceGroupKey !== "unassigned");
  return [
    { key: "all", label: "全部博主", icon: "users", to: "/works", match: inGroup(null) },
    ...named.map((g) => ({ key: g.sourceGroupKey, label: g.sourceGroupName, icon: "creator", to: `/works?group=${encodeURIComponent(g.sourceGroupKey)}`,
      avatar: { src: avatarOf(g.sourceCreatorId), name: g.sourceGroupName }, match: inGroup(g.sourceGroupKey) })),
    { key: "unassigned", label: "未归属博主", icon: "user", to: "/works?group=unassigned", match: inGroup("unassigned") },
  ];
}
