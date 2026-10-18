<script setup lang="ts">
import { computed, onMounted } from "vue";
import { useRoute, useRouter } from "vue-router";
import { menu } from "@/router";
import { useAdmin } from "@/session";
import { run } from "@/api";

/** 后台外壳：按权限码显示菜单；无权限的页面服务端同样拒绝。 */
const admin = useAdmin();
const route = useRoute();
const router = useRouter();
const items = computed(() => menu.filter((m) => admin.can(m.permission)));

onMounted(async () => {
  if (!admin.me) await run(() => admin.load());
});

async function logout(): Promise<void> {
  await admin.logout().catch(() => undefined);
  void router.replace("/login");
}
</script>

<template>
  <el-container class="shell">
    <el-aside width="216px" class="aside">
      <div class="brand">Vimix <small>管理后台</small></div>
      <el-menu :default-active="route.path" router class="menu">
        <el-menu-item v-for="m in items" :key="m.path" :index="m.path">{{ m.title }}</el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <span class="muted">本机开发环境 · 所有操作写入审计</span>
        <span class="grow" />
        <span>{{ admin.me?.displayName }}</span>
        <el-button link type="primary" @click="logout">退出</el-button>
      </el-header>
      <el-main class="main"><RouterView /></el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.shell { height: 100%; }
.aside { background: #fff; border-right: 1px solid #e3e9e5; }
.brand { height: 56px; display: flex; align-items: center; gap: 8px; padding: 0 20px; font-size: 20px; font-weight: 800; color: var(--vx-primary); }
.brand small { font-size: 13px; color: #7a857f; font-weight: 500; }
.menu { border-right: 0; }
.header { display: flex; align-items: center; gap: 14px; background: #fff; border-bottom: 1px solid #e3e9e5; height: 56px; }
.grow { flex: 1; }
.main { padding: 0; }
</style>
