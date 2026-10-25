<script setup lang="ts">
import { computed, ref, watch, nextTick } from "vue";
import type { MenuInstance } from "element-plus";
import { useRoute } from "vue-router";
import { navigation } from "@/navigation";
import { useAdmin } from "@/session";

defineEmits<{ select: [] }>();
const admin = useAdmin();
const route = useRoute();
const navigationPath = computed(() => typeof route.meta.navigationPath === 'string' ? route.meta.navigationPath : route.path);
const menu = ref<MenuInstance>();
const groups = computed(() => navigation.map((group) => ({
  ...group, items: group.items.filter((item) => admin.can(item.permission)),
})).filter((group) => group.items.length > 0));
const activeGroup = computed(() => groups.value.find((group) => !group.standalone && group.items.some((item) => item.path === navigationPath.value))?.key);
watch(activeGroup, async (group) => {
  await nextTick();
  if (group) menu.value?.open(group);
}, { immediate: true });
</script>

<template>
  <nav aria-label="后台导航">
    <el-menu ref="menu" :default-active="navigationPath"
      router class="admin-menu" @select="$emit('select')">
      <template v-for="group in groups" :key="group.key">
      <el-menu-item v-if="group.standalone && group.items[0]" :index="group.items[0].path" class="standalone-menu">
        <el-icon aria-hidden="true"><component :is="group.icon" /></el-icon><span>{{ group.title }}</span>
      </el-menu-item>
      <el-sub-menu v-else :index="group.key">
        <template #title><el-icon aria-hidden="true"><component :is="group.icon" /></el-icon><span>{{ group.title }}</span></template>
        <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
          <el-icon aria-hidden="true"><component :is="item.icon" /></el-icon><span>{{ item.title }}</span>
        </el-menu-item>
      </el-sub-menu>
      </template>
    </el-menu>
  </nav>
</template>

<style scoped>
.admin-menu { --el-menu-bg-color: #001529; --el-menu-text-color: #c4ced8; --el-menu-hover-bg-color: #102a43; --el-menu-active-color: #fff; border: 0; padding: 8px 0; }
.admin-menu :deep(.el-menu) { background: #000f1f; }
.admin-menu :deep(.el-sub-menu__title) { height: 48px; font-size: 14px; }
.admin-menu :deep(.el-menu-item) { height: 42px; line-height: 42px; margin: 2px 0; }
.admin-menu :deep(.standalone-menu) { height: 48px; }
.admin-menu :deep(.el-menu-item.is-active) { background: var(--vx-primary); color: #fff; }
.admin-menu :deep(.el-icon) { font-size: 17px; margin-inline-end: 10px; }
</style>
