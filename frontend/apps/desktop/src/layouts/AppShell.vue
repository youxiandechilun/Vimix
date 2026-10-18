<script setup lang="ts">
import { onMounted, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import SideNav from "./SideNav.vue";
import CreditShortfallDialog from "@/components/billing/CreditShortfallDialog.vue";
import { useSession } from "@/stores/session";
import { useLibrary } from "@/stores/library";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";

/** 应用外壳：固定左侧分级导航＋主内容区；工作台即首页，设置在主区打开并保留导航。 */
const session = useSession();
const library = useLibrary();
const toast = useToast();
const router = useRouter();
const route = useRoute();
const ui = useUi();

// 积分不足／购买弹窗属于原操作上下文：离开该页面即关闭（草稿与任务由服务端保留）
watch(() => route.path, () => { ui.shortfall = null; });

onMounted(async () => {
  try {
    await Promise.all([session.profile ? Promise.resolve() : session.load(), library.refresh()]);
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
        <component :is="Component" :key="route.path" />
      </RouterView>
    </main>
    <CreditShortfallDialog />
  </div>
</template>

<style scoped>
.shell { display: flex; height: 100%; background: linear-gradient(180deg, #f7fbf8 0%, #f2f8f4 100%); }
.main { flex: 1; min-width: 0; height: 100%; position: relative; }
</style>
