<script setup lang="ts">
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import { menu } from "@/navigation";
import { useAdmin } from "@/session";
const route = useRoute();
const router = useRouter();
const admin = useAdmin();
const first = computed(() => menu.find((item) => admin.can(item.permission)));
const forbidden = computed(() => route.path === "/forbidden" || route.path === "/");
</script>

<template>
  <el-result :icon="forbidden ? 'warning' : 'info'" :title="forbidden ? '无访问权限' : '页面不存在'"
    :sub-title="forbidden ? '当前管理员未获得此页面的访问权限，请联系负责权限配置的管理员。' : '请检查地址，或从导航菜单打开页面。'">
    <template #extra><el-button v-if="first" type="primary" @click="router.replace(first.path)">返回可访问页面</el-button></template>
  </el-result>
</template>
