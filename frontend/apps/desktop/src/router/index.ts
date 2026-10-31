import { createRouter, createWebHashHistory, type RouteRecordRaw } from "vue-router";
import { getToken } from "@/api/http";
import { useUi } from "@/stores/ui";
import { workbenchApi } from "@/api/modules";
import { studioWorkspaceRedirect } from "./project-workspace";

/** 路由与页面设计规范第 3 章一致；UI-07／UI-08 为工作台会话状态，不建立独立页面。 */
const routes: RouteRecordRaw[] = [
  {
    // 登录／注册／找回密码共用外壳，切换时主视觉不重绘
    path: "/auth",
    component: () => import("@/pages/auth/AuthLayout.vue"),
    meta: { public: true },
    redirect: "/login",
    children: [
      { path: "/login", component: () => import("@/pages/auth/LoginPage.vue"), meta: { public: true } },
      { path: "/register", component: () => import("@/pages/auth/RegisterPage.vue"), meta: { public: true },
        beforeEnter: (to) => (to.query.mode === "recover" ? { path: "/recover" } : true) },
      { path: "/recover", component: () => import("@/pages/auth/RecoverPage.vue"), meta: { public: true } },
    ],
  },
  {
    path: "/",
    component: () => import("@/layouts/AppShell.vue"),
    children: [
      { path: "", redirect: "/workbench/new" },
      { path: "studio/projects", component: () => import("@/pages/studio/StudioProjectsPage.vue"), meta: { nav: "studio", sub: "projects" } },
      { path: "studio/:projectId(\\d+)?", component: () => import("@/pages/studio/StudioPage.vue"), meta: { nav: "studio", viewKey: "studio" } },
      { path: "tasks", component: () => import("@/pages/tasks/TasksPage.vue"), meta: { nav: "tasks" } },
      { path: "workbench/new", component: () => import("@/pages/workbench/WorkbenchPage.vue"), meta: { nav: "workbench" } },
      { path: "workbench/:projectId(\\d+)", component: () => import("@/pages/workbench/WorkbenchPage.vue"), meta: { nav: "workbench" } },
      { path: "workbench/:projectId(\\d+)/plan", component: () => import("@/pages/workbench/PlanEditorPage.vue"), meta: { nav: "workbench" } },
      { path: "workbench/:projectId(\\d+)/canvas", component: () => import("@/pages/workbench/ElementCanvasPage.vue"), meta: { nav: "creators", sub: "references" } },
      { path: "creators", component: () => import("@/pages/creators/CreatorsPage.vue"), meta: { nav: "creators", sub: "creators" } },
      { path: "source-accounts", component: () => import("@/pages/creators/SourceAccountsPage.vue"), meta: { nav: "source-accounts" } },
      { path: "creators/:creatorId(\\d+)", component: () => import("@/pages/creators/CreatorDetailPage.vue"), meta: { nav: "creators", sub: "creators" } },
      { path: "references", component: () => import("@/pages/references/ReferencesPage.vue"), meta: { nav: "creators", sub: "references" } },
      { path: "references/:videoId(\\d+)", component: () => import("@/pages/references/ReferenceDetailPage.vue"), meta: { nav: "creators", sub: "references" } },
      { path: "references/:videoId(\\d+)/analysis", component: () => import("@/pages/references/AnalysisReportPage.vue"), meta: { nav: "creators", sub: "references" } },
      { path: "rules/:ruleId(\\d+)?", component: () => import("@/pages/rules/RulesPage.vue"), meta: { nav: "creators", sub: "rules" } },
      { path: "assets", component: () => import("@/pages/assets/AssetsPage.vue"), meta: { nav: "assets" } },
      { path: "assets/profiles/:profileId(\\d+)?", component: () => import("@/pages/assets/ProfilesPage.vue"), meta: { nav: "assets", sub: "profiles" } },
      { path: "assets/:assetId(\\d+)", component: () => import("@/pages/assets/AssetDetailPage.vue"), meta: { nav: "assets" } },
      { path: "works", component: () => import("@/pages/works/WorksPage.vue"), meta: { nav: "works" } },
      { path: "works/pending", component: () => import("@/pages/works/PendingWorkResults.vue"), meta: { nav: "works", sub: "pending" } },
      { path: "works/recovery", component: () => import("@/pages/works/RecoveryPage.vue"), meta: { nav: "works", sub: "recovery" } },
      { path: "works/:workId(\\d+)", component: () => import("@/pages/works/WorkDetailPage.vue"), meta: { nav: "works" } },
      { path: "membership", component: () => import("@/pages/billing/MembershipPage.vue"), meta: { nav: "billing", sub: "membership" } },
      { path: "credits", component: () => import("@/pages/billing/CreditLedgerPage.vue"), meta: { nav: "billing", sub: "credits" } },
      { path: "settings/membership", redirect: "/membership" },
      { path: "settings/source-accounts", redirect: "/source-accounts" },
      { path: "settings/:section(account|general|security|models|archived)", component: () => import("@/pages/settings/SettingsPage.vue"), meta: { nav: "settings", viewKey: "settings" } },
      { path: "settings", redirect: "/settings/account" },
    ],
  },
  { path: "/:pathMatch(.*)*", redirect: "/workbench/new" },
];

export const router = createRouter({ history: createWebHashHistory(), routes });

router.beforeEach(async (to, from) => {
  if (!to.meta.public && !getToken()) return { path: "/login", query: { redirect: to.fullPath } };
  if (from.matched.length && to.path !== from.path) {
    const ui = useUi();
    if (ui.hasUnsaved() && !window.confirm("当前有未保存的编辑。离开将放弃本次修改，确定离开吗？")) return false;
  }
  return await studioWorkspaceRedirect(to, { token: getToken, project: workbenchApi.get }) ?? true;
});
