<script setup lang="ts">
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import AccountSection from "@/components/settings/AccountSection.vue";
import GeneralSection from "@/components/settings/GeneralSection.vue";
import SecuritySection from "@/components/settings/SecuritySection.vue";
import ModelsSection from "@/components/settings/ModelsSection.vue";
import MembershipSection from "@/components/settings/MembershipSection.vue";
import { useLibrary } from "@/stores/library";

/** UI-20～24：设置在主区打开并保留左侧导航；五个分区共用同一外壳，标题栏与品牌区同高。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const SECTIONS = [
  { key: "account", label: "账号资料", icon: "user" },
  { key: "general", label: "通用", icon: "settings" },
  { key: "security", label: "账号安全", icon: "shield" },
  { key: "models", label: "生成模型", icon: "box" },
  { key: "membership", label: "会员与订阅", icon: "crown" },
] as const;
const section = computed(() => String(route.params.section ?? "account"));

function back(): void {
  const last = library.projects[0];
  void router.push(last ? `/workbench/${last.id}` : "/workbench/new");
}
</script>

<template>
  <div class="settings">
    <header class="bar drag"><h1>设置</h1><button type="button" class="link-btn back no-drag" @click="back"><VIcon name="arrow-left" />返回工作台</button></header>
    <div class="body">
      <aside class="menu card" aria-label="设置分区">
        <RouterLink v-for="s in SECTIONS" :key="s.key" :to="`/settings/${s.key}`" class="mi" :class="{ on: section === s.key }">
          <VIcon :name="s.icon" :size="22" /><span>{{ s.label }}</span></RouterLink>
      </aside>
      <section class="content card">
          <KeepAlive>
            <AccountSection v-if="section === 'account'" />
            <GeneralSection v-else-if="section === 'general'" />
            <SecuritySection v-else-if="section === 'security'" />
            <ModelsSection v-else-if="section === 'models'" />
            <MembershipSection v-else />
          </KeepAlive>
      </section>
    </div>
  </div>
</template>

<style scoped>
.settings { height: 100%; display: flex; flex-direction: column; }
.bar { height: var(--brand-height); flex: none; display: flex; align-items: center; justify-content: space-between; padding: 0 270px 0 32px; border-bottom: 1px solid var(--border); }
.bar h1 { margin: 0; font-size: 32px; }
.back { display: inline-flex; align-items: center; gap: 10px; font-size: 17px; color: var(--text); }
.body { flex: 1; min-height: 0; display: flex; gap: 10px; padding: 16px 20px 26px; }
.menu { width: 286px; flex: none; padding: 16px 14px; box-shadow: none; display: flex; flex-direction: column; gap: 14px; background: rgba(255, 255, 255, .6); }
.mi { display: flex; align-items: center; gap: 14px; height: 50px; padding: 0 16px; border-radius: 10px; color: var(--text); text-decoration: none; font-size: 18px; }
.mi:hover { background: var(--bg-mint); }
.mi.on { background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.content { flex: 1; min-width: 0; overflow: auto; scrollbar-gutter: stable; padding: 22px 22px 18px; box-shadow: none; }
.content > :deep(*) { animation: sec-in .12s ease-out; }
@keyframes sec-in { from { opacity: 0; } to { opacity: 1; } }
</style>
