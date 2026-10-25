import type { RouteComponent } from "vue-router";
import type { Component } from "vue";
import type { ModelKind } from "./modules/models/types";
import { House, UserFilled, User, Tickets, Coin, ShoppingCart, Wallet, Connection, Key, Message, MessageBox, CreditCard, Setting, Notebook } from "@element-plus/icons-vue";

interface NavigationItem {
  path: string;
  title: string;
  permission: string;
  icon: Component;
  component: () => Promise<RouteComponent>;
  modelKind?: ModelKind;
}
interface NavigationGroup { key: string; title: string; icon: Component; standalone?: boolean; items: NavigationItem[] }

/** 路由、菜单、面包屑与权限展示的同一来源。服务端仍校验每次操作。 */
export const navigation: NavigationGroup[] = [
  { key: "dashboard", title: "首页", icon: House, standalone: true, items: [
    { path: "/dashboard", title: "首页", permission: "dashboard", icon: House, component: () => import("./pages/DashboardPage.vue") },
  ] },
  { key: "accounts", title: "用户与商品", icon: UserFilled, items: [
    { path: "/users", title: "用户管理", permission: "users", icon: User, component: () => import("./pages/UsersPage.vue") },
    { path: "/plans", title: "会员套餐", permission: "plans", icon: Tickets, component: () => import("./pages/PlansPage.vue") },
    { path: "/packages", title: "积分包", permission: "plans", icon: Coin, component: () => import("./pages/PackagesPage.vue") },
  ] },
  { key: "billing", title: "订单与计费", icon: Wallet, items: [
    { path: "/orders", title: "订单管理", permission: "credits", icon: ShoppingCart, component: () => import("./pages/OrdersPage.vue") },
    { path: "/usage-records", title: "使用记录", permission: "credits", icon: Notebook, component: () => import("./pages/UsageRecordsPage.vue") },
  ] },
  { key: "models", title: "模型管理", icon: Connection, items: [
    { path: "/model-providers", title: "供应商", permission: "models", icon: Connection, component: () => import("./pages/ProvidersPage.vue") },
    { path: "/models/text", title: "文本模型", permission: "models", icon: Connection, modelKind: "TEXT", component: () => import("./pages/ModelsPage.vue") },
    { path: "/models/image", title: "图片模型", permission: "models", icon: Connection, modelKind: "IMAGE", component: () => import("./pages/ModelsPage.vue") },
    { path: "/models/video", title: "视频模型", permission: "models", icon: Connection, modelKind: "VIDEO", component: () => import("./pages/ModelsPage.vue") },
    { path: "/models/transcription", title: "语音转文字", permission: "models", icon: Connection, modelKind: "TRANSCRIPTION", component: () => import("./pages/ModelsPage.vue") },
  ] },
  { key: "channels", title: "登录与通道", icon: Key, items: [
    { path: "/access", title: "登录注册方式", permission: "channels", icon: Key, component: () => import("./pages/AccessPage.vue") },
    { path: "/message-channels", title: "消息通道", permission: "channels", icon: Message, component: () => import("./pages/MessageChannelsPage.vue") },
    { path: "/dev-mailbox", title: "开发信箱", permission: "channels", icon: MessageBox, component: () => import("./pages/DevMailboxPage.vue") },
    { path: "/payments", title: "支付通道", permission: "channels", icon: CreditCard, component: () => import("./pages/PaymentsPage.vue") },
  ] },
  { key: "system", title: "系统管理", icon: Setting, items: [
    { path: "/audits", title: "审计日志", permission: "audit", icon: Notebook, component: () => import("./pages/AuditsPage.vue") },
  ] },
];

export const menu = navigation.flatMap((group) => group.items);
