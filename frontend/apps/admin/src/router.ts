import { createRouter, createWebHashHistory } from "vue-router";
import { getToken } from "./api";

/** 后台路由；菜单与权限码对应关系在 menu 中维护。 */
export const menu = [
  { path: "/users", title: "用户", permission: "users" },
  { path: "/plans", title: "会员套餐", permission: "plans" },
  { path: "/packages", title: "积分包", permission: "plans" },
  { path: "/models", title: "模型与价格", permission: "models" },
  { path: "/access", title: "登录注册与通道", permission: "channels" },
  { path: "/payments", title: "支付通道", permission: "channels" },
  { path: "/orders", title: "订单", permission: "credits" },
  { path: "/costs", title: "成本与积分", permission: "credits" },
  { path: "/reconcile", title: "计费对账", permission: "credits" },
  { path: "/tasks", title: "任务", permission: "tasks" },
  { path: "/host", title: "Agent 宿主", permission: "models" },
  { path: "/audits", title: "审计日志", permission: "audit" },
] as const;

export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: "/login", component: () => import("./pages/LoginPage.vue"), meta: { public: true } },
    {
      path: "/",
      component: () => import("./components/AdminLayout.vue"),
      children: [
        { path: "", redirect: "/users" },
        { path: "users", component: () => import("./pages/UsersPage.vue") },
        { path: "plans", component: () => import("./pages/PlansPage.vue") },
        { path: "packages", component: () => import("./pages/PackagesPage.vue") },
        { path: "models", component: () => import("./pages/ModelsPage.vue") },
        { path: "access", component: () => import("./pages/AccessPage.vue") },
        { path: "payments", component: () => import("./pages/PaymentsPage.vue") },
        { path: "orders", component: () => import("./pages/OrdersPage.vue") },
        { path: "costs", component: () => import("./pages/CostsPage.vue") },
        { path: "reconcile", component: () => import("./pages/ReconcilePage.vue") },
        { path: "tasks", component: () => import("./pages/TasksPage.vue") },
        { path: "host", component: () => import("./pages/HostPage.vue") },
        { path: "audits", component: () => import("./pages/AuditsPage.vue") },
      ],
    },
    { path: "/:pathMatch(.*)*", redirect: "/users" },
  ],
});

router.beforeEach((to) => {
  if (!to.meta.public && !getToken()) return { path: "/login", query: { redirect: to.fullPath } };
  return true;
});
