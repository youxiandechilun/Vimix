<script setup lang="ts">
import { onMounted, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import SideNav from "./SideNav.vue";
import PageTransition from "@/components/common/PageTransition.vue";
import CreditShortfallDialog from "@/components/billing/CreditShortfallDialog.vue";
import { useSession } from "@/stores/session";
import { useLibrary } from "@/stores/library";
import { errorMessage, getToken } from "@/api/http";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";
import { clearDeletedProjectCaches } from "@/utils/deleted-project-cache";

/** 应用外壳：固定左侧分级导航＋主内容区；工作台即首页，设置在主区打开并保留导航。 */
const session = useSession();
const library = useLibrary();
const toast = useToast();
const router = useRouter();
/** 返回时直接显示上次内容并静默刷新的页面（按组件名匹配）；工作台等实时页面不缓存。 */
const CACHED = ["CreatorsPage", "CreatorDetailPage", "SourceAccountsPage", "ReferencesPage", "RulesPage", "AssetsPage", "ProfilesPage", "WorksPage", "RecoveryPage", "SettingsPage", "MembershipPage", "CreditLedgerPage"];

// 登录后空闲时预加载各页面代码，首次切换不再等待下载
function prefetchPages(): void {
  const load = () => {
    void import("@/pages/creators/CreatorsPage.vue");
    void import("@/pages/creators/CreatorDetailPage.vue");
    void import("@/pages/references/ReferencesPage.vue");
    void import("@/pages/references/ReferenceDetailPage.vue");
    void import("@/pages/references/AnalysisReportPage.vue");
    void import("@/pages/rules/RulesPage.vue");
    void import("@/pages/assets/AssetsPage.vue");
    void import("@/pages/assets/AssetDetailPage.vue");
    void import("@/pages/assets/ProfilesPage.vue");
    void import("@/pages/works/WorksPage.vue");
    void import("@/pages/works/WorkDetailPage.vue");
    void import("@/pages/works/RecoveryPage.vue");
    void import("@/pages/settings/SettingsPage.vue");
    void import("@/pages/billing/MembershipPage.vue");
    void import("@/pages/billing/CreditLedgerPage.vue");
    void import("@/pages/workbench/WorkbenchPage.vue");
    void import("@/pages/workbench/PlanEditorPage.vue");
    void import("@/pages/studio/StudioPage.vue");
    void import("@/pages/studio/StudioProjectsPage.vue");
    void import("@/pages/works/PendingWorkResults.vue");
  };
  const idle = (window as Window & { requestIdleCallback?: (cb: () => void) => void }).requestIdleCallback;
  if (idle) idle(load);
  else setTimeout(load, 800);
}
const route = useRoute();
const ui = useUi();

// 积分不足／购买弹窗属于原操作上下文：离开该页面即关闭（草稿与任务由服务端保留）
watch(() => route.path, () => { ui.shortfall = null; });

onMounted(async () => {
  prefetchPages();
  try {
    await Promise.all([session.profile ? Promise.resolve() : session.load(), library.refresh()]);
    const owner = session.profile?.id, token = getToken();
    if (owner) void clearDeletedProjectCaches(owner).then(ids => {
      if (session.profile?.id !== owner || token !== getToken()) return;
      library.projects = library.projects.filter(project => !ids.includes(project.id));
      library.studioProjects = library.studioProjects.filter(project => !ids.includes(project.id));
      if (ids.includes(Number(route.params.projectId))) void router.replace(route.path.startsWith('/studio') ? '/studio' : '/workbench/new');
    });
  } catch (error) {
    toast.error(errorMessage(error));
    if (!session.loggedIn) void router.replace("/login");
  }
});
</script>

<template>
  <div class="shell">
    <SideNav />
    <main class="main">
      <RouterView v-slot="{ Component, route }">
        <PageTransition appear>
          <KeepAlive :include="CACHED" :max="12">
            <component :is="Component" :key="(route.meta.viewKey as string | undefined) ?? route.path" />
          </KeepAlive>
        </PageTransition>
      </RouterView>
    </main>
    <CreditShortfallDialog />
  </div>
</template>

<style scoped>
.shell { display: flex; height: 100%; background: var(--bg); }
/* 路由动画只作用于主内容，导航与窗口控制保持固定。 */
.main { flex: 1; min-width: 0; height: 100%; position: relative; isolation: isolate; }
</style>
