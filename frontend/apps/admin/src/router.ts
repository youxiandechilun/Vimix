import { createRouter, createWebHashHistory } from "vue-router";
import { getToken } from "./api";
import { menu } from "./navigation";

export { menu } from "./navigation";

export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: "/login", component: () => import("./pages/LoginPage.vue"), meta: { public: true, title: "管理员登录" } },
    {
      path: "/",
      component: () => import("./components/AdminLayout.vue"),
      children: [
        { path: "", component: () => import("./pages/RouteStatusPage.vue") },
        // 旧的拆分记录入口统一进入使用记录，保留书签的可达性。
        ...["costs", "credit-stats", "reconcile", "tasks"].map((path) => ({ path, redirect: "/usage-records" })),
        { path: "host", redirect: "/model-providers" },
        { path: "models", redirect: "/model-providers" },
        { path: "model-providers/:id", component: () => import("./pages/ModelsPage.vue"), meta: { title: "供应商模型", permission: "models", navigationPath: "/model-providers" } },
        { path: "verification-policy", redirect: "/access" },
        ...menu.map((item) => ({
          path: item.path.slice(1), component: item.component,
          meta: { title: item.title, permission: item.permission, modelKind: item.modelKind },
        })),
        { path: "forbidden", component: () => import("./pages/RouteStatusPage.vue"), meta: { title: "无访问权限" } },
        { path: ":pathMatch(.*)*", component: () => import("./pages/RouteStatusPage.vue"), meta: { title: "页面不存在" } },
      ],
    },
  ],
});

router.afterEach((to) => {
  document.title = `${typeof to.meta.title === "string" ? to.meta.title + " · " : ""}Vimix 管理后台`;
});

router.beforeEach((to) => {
  if (!to.meta.public && !getToken()) return { path: "/login", query: { redirect: to.fullPath } };
  return true;
});
