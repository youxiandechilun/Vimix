<script setup lang="ts">
import { ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useAdmin } from "@/session";
import { run } from "@/api";

const admin = useAdmin();
const router = useRouter();
const route = useRoute();
const username = ref("");
const password = ref("");
const busy = ref(false);

async function submit(): Promise<void> {
  busy.value = true;
  const ok = await run(() => admin.login(username.value.trim(), password.value));
  busy.value = false;
  if (ok !== null) void router.replace(String(route.query.redirect ?? "/users"));
}
</script>

<template>
  <div class="wrap">
    <el-card class="card" shadow="never">
      <h2>Vimix 管理后台</h2>
      <p class="muted">管理员身份与普通用户账号分开；登录后 7 天内免登录，退出登录即失效。</p>
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="管理员账号"><el-input v-model="username" autocomplete="username" /></el-form-item>
        <el-form-item label="密码"><el-input v-model="password" type="password" show-password autocomplete="current-password" /></el-form-item>
        <el-button type="primary" native-type="submit" :loading="busy" :disabled="!username || !password" style="width: 100%">登录</el-button>
      </el-form>
    </el-card>
  </div>
</template>

<style scoped>
.wrap { height: 100%; display: grid; place-items: center; background: linear-gradient(180deg, #f7fbf8, #eaf3ee); }
.card { width: 380px; }
h2 { margin: 0 0 6px; }
p { margin: 0 0 18px; font-size: 13px; }
</style>
