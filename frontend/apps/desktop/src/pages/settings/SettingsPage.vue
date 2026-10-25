<script setup lang="ts">
import PageHeader from "@/components/common/PageHeader.vue";
import PageTransition from "@/components/common/PageTransition.vue";
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import AccountSection from "@/components/settings/AccountSection.vue";
import GeneralSection from "@/components/settings/GeneralSection.vue";
import SecuritySection from "@/components/settings/SecuritySection.vue";
import ModelsSection from "@/components/settings/ModelsSection.vue";
import ArchivedChatsSection from "@/components/settings/ArchivedChatsSection.vue";
import { useLibrary } from "@/stores/library";
import { SETTINGS_NAV_GROUP } from "@/layouts/navConfig";

/** 设置分区由主导航统一切换，主区完整用于设置内容；各分区缓存未保存的编辑。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const section = computed(() => String(route.params.section ?? "account"));
const sectionLabel = computed(() => SETTINGS_NAV_GROUP.children.find(s => s.key === section.value)?.label ?? "账号资料");

function back(): void {
  const last = library.projects[0];
  void router.push(last ? `/workbench/${last.id}` : "/workbench/new");
}
</script>

<template>
  <div class="settings">
    <PageHeader title="设置" description="管理账号资料、通用偏好、安全与生成模型。"><button type="button" class="btn" @click="back"><VIcon name="arrow-left" :size="16" />返回工作台</button></PageHeader>
    <div class="body">
      <section class="content card" :aria-label="sectionLabel">
          <PageTransition appear>
            <KeepAlive>
              <AccountSection v-if="section === 'account'" class="settings-section" />
              <GeneralSection v-else-if="section === 'general'" class="settings-section" />
              <SecuritySection v-else-if="section === 'security'" class="settings-section" />
              <ModelsSection v-else-if="section === 'models'" class="settings-section" />
              <ArchivedChatsSection v-else class="settings-section" />
            </KeepAlive>
          </PageTransition>
      </section>
    </div>
  </div>
</template>

<style scoped>
.settings { height: 100%; min-height: 0; display: flex; flex-direction: column; padding: 0 28px 26px; }
.body { flex: 1; min-height: 0; display: flex; padding: 0; }
.content { position: relative; flex: 1; min-width: 0; min-height: 0; overflow: hidden; padding: 0; box-shadow: none; isolation: isolate; }
/* 每个缓存分区自己滚动；直接匹配根节点，也兼容已缓存的页面模板。 */
.content > :deep(*) { height: 100%; min-height: 0; overflow: auto; overscroll-behavior: contain; padding: 22px 22px 18px; }
</style>
