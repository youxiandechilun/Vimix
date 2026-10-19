<script setup lang="ts">
import { computed, onMounted, onScopeDispose, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { menu, navigation } from "@/navigation";
import { useAdmin } from "@/session";
import { run } from "@/api";
import { useResource } from "@/composables/use-resource";
import AdminNav from "./AdminNav.vue";
import PageState from "./PageState.vue";
import AdminPageView from "./AdminPageView.vue";
import AdminBrand from "./AdminBrand.vue";

/** 后台外壳：按权限码显示菜单；无权限的页面服务端同样拒绝。 */
const admin = useAdmin();
const route = useRoute();
const router = useRouter();
const mobileOpen = ref(false);
const sidebarHidden = ref(false);
const loggingOut = ref(false);
const mainContent = ref<HTMLElement>();
let disposed = false;
onScopeDispose(() => { disposed = true; });
const session = useResource(async (signal) => { await admin.load({ signal }); return true; });
const { loading, error, reload } = session;
const currentGroup = computed(() => navigation.find((group) => group.items.some((item) => item.path === route.path)));
const forbidden = computed(() => typeof route.meta.permission === "string" && !admin.can(route.meta.permission));
watch(() => [route.path, admin.me] as const, () => {
  mobileOpen.value = false;
  if (route.path === "/" && admin.me) {
    const first = menu.find((item) => admin.can(item.permission));
    if (first) void router.replace(first.path);
  }
});
onMounted(() => { if (!admin.me) void reload(); });
watch(() => admin.token, (token) => { if (token && !admin.me) void reload(); });

async function logout(): Promise<void> {
  if (loggingOut.value) return;
  loggingOut.value = true;
  await run(() => admin.logout());
  loggingOut.value = false;
  if (!disposed) await router.replace("/login");
}
</script>

<template>
  <div class="shell" :class="{ 'sidebar-hidden': sidebarHidden }">
    <a href="#main-content" class="skip-link" @click.prevent="mainContent?.focus()">跳到页面内容</a>
    <aside class="aside">
      <div class="brand"><AdminBrand inverted /></div>
      <AdminNav v-if="admin.me" />
    </aside>
    <div class="workspace">
      <header class="header">
        <el-button class="desktop-nav-toggle" text :aria-expanded="!sidebarHidden" @click="sidebarHidden = !sidebarHidden">{{ sidebarHidden ? '展开导航' : '收起导航' }}</el-button>
        <el-button class="mobile-nav-toggle" text :aria-expanded="mobileOpen" @click="mobileOpen = true">打开导航</el-button>
        <el-breadcrumb separator="/" class="breadcrumb" aria-label="当前位置">
          <el-breadcrumb-item>{{ currentGroup?.standalone ? '管理后台' : currentGroup?.title ?? '管理后台' }}</el-breadcrumb-item>
          <el-breadcrumb-item>{{ route.meta.title ?? '管理后台' }}</el-breadcrumb-item>
        </el-breadcrumb>
        <span class="grow" />
        <span class="admin-name" :title="admin.me?.displayName">{{ admin.me?.displayName }}</span>
        <el-button text type="primary" :loading="loggingOut" @click="logout">退出登录</el-button>
      </header>
      <main id="main-content" ref="mainContent" tabindex="-1" class="main">
        <PageState v-if="!admin.me" class="session-state" :loading="loading" :error="error" @retry="reload">
          <el-skeleton v-if="loading" :rows="6" animated />
        </PageState>
        <el-result v-else-if="forbidden" icon="warning" title="无访问权限" sub-title="当前管理员未获得此页面的访问权限。">
          <template #extra><el-button type="primary" @click="router.replace('/')">返回可访问页面</el-button></template>
        </el-result>
        <AdminPageView v-else />
      </main>
    </div>
    <el-drawer v-model="mobileOpen" title="管理导航" direction="ltr" size="min(300px, 88vw)" class="mobile-navigation">
      <template #header="{ titleId, titleClass }">
        <div :id="titleId" :class="titleClass"><AdminBrand inverted /></div>
      </template>
      <AdminNav v-if="admin.me" @select="mobileOpen = false" />
    </el-drawer>
  </div>
</template>

<style scoped>
.shell { min-height: 100%; display: grid; grid-template-columns: 224px minmax(0, 1fr); }
.shell.sidebar-hidden { grid-template-columns: minmax(0, 1fr); }
.sidebar-hidden .aside { display: none; }
.aside { background: #001529; height: 100dvh; position: sticky; top: 0; overflow-y: auto; }
.brand { min-height: 56px; display: flex; align-items: center; padding: 0 24px; border-bottom: 1px solid #193047; }
.workspace { min-width: 0; }
.header { display: flex; align-items: center; gap: 12px; padding: 0 20px; background: #fff; border-bottom: 1px solid var(--vx-border); min-height: 56px; }
.breadcrumb { min-width: 0; }
.admin-name { max-width: 160px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; font-size: 13px; }
.grow { flex: 1; }
.main { min-width: 0; outline: none; }
.session-state { padding: 28px; }
.mobile-nav-toggle { display: none; }
.skip-link { position: fixed; top: -60px; inset-inline-start: 16px; background: #fff; color: var(--vx-primary); padding: 12px; z-index: 3000; }
.skip-link:focus { top: 8px; }
@media (max-width: 960px) {
  .shell { grid-template-columns: minmax(0, 1fr); }
  .aside, .desktop-nav-toggle { display: none; }
  .mobile-nav-toggle { display: inline-flex; }
  .header { padding-inline: 16px; gap: 8px; min-height: 60px; }
}
@media (max-width: 560px) {
  .breadcrumb { display: none; }
  .admin-name { max-width: 100px; }
}
</style>
