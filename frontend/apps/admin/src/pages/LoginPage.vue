<script setup lang="ts">
import { onBeforeUnmount, ref } from "vue";
import type { InputInstance } from "element-plus";
import { useRoute, useRouter } from "vue-router";
import { useAdmin } from "@/session";
import { errorMessage, isCancelled } from "@/api";
import { safeReturnPath } from "@/auth/return-path";
import { menu } from "@/navigation";
import AdminBrand from "@/components/AdminBrand.vue";

const admin = useAdmin();
const router = useRouter();
const route = useRoute();
const username = ref("");
const password = ref("");
const busy = ref(false);
const usernameError = ref("");
const passwordError = ref("");
const submissionError = ref("");
const usernameInput = ref<InputInstance>();
const passwordInput = ref<InputInstance>();
let requestController: AbortController | null = null;

onBeforeUnmount(() => requestController?.abort());

function clearError(field: "username" | "password"): void {
  if (field === "username") usernameError.value = "";
  else passwordError.value = "";
  submissionError.value = "";
}

async function submit(): Promise<void> {
  if (busy.value) return;
  usernameError.value = !username.value.trim() ? "请输入管理员账号" : "";
  passwordError.value = !password.value ? "请输入密码" : "";
  if (usernameError.value || passwordError.value) {
    if (usernameError.value) usernameInput.value?.focus();
    else passwordInput.value?.focus();
    return;
  }
  submissionError.value = "";
  busy.value = true;
  requestController = new AbortController();
  try {
    await admin.login(username.value.trim(), password.value, { signal: requestController.signal });
    const allowedPaths = menu.filter((item) => admin.can(item.permission)).map((item) => item.path);
    await router.replace(safeReturnPath(route.query.redirect, allowedPaths));
  } catch (error: unknown) {
    if (!isCancelled(error)) submissionError.value = errorMessage(error);
  } finally {
    busy.value = false;
    requestController = null;
  }
}
</script>

<template>
  <main class="login-page" aria-labelledby="login-title">
    <section class="login-panel">
      <AdminBrand class="login-brand" large />
      <h1 id="login-title">管理员登录</h1>
      <p class="login-hint">请使用独立的管理员账号登录。</p>
      <el-alert v-if="submissionError" class="login-error" type="error" :closable="false" show-icon>
        {{ submissionError }}
      </el-alert>
      <el-form label-position="top" :disabled="busy" :aria-busy="busy" @submit.prevent="submit">
        <el-form-item label="管理员账号" for="admin-username" :error="usernameError">
          <el-input id="admin-username" ref="usernameInput" v-model="username" name="username" autocomplete="username"
            maxlength="64" placeholder="请输入管理员账号" size="large" :aria-invalid="Boolean(usernameError)"
            @input="clearError('username')" />
        </el-form-item>
        <el-form-item label="密码" for="admin-password" :error="passwordError">
          <el-input id="admin-password" ref="passwordInput" v-model="password" name="password" type="password" show-password
            autocomplete="current-password" placeholder="请输入密码" size="large" :aria-invalid="Boolean(passwordError)"
            @input="clearError('password')" />
        </el-form-item>
        <el-button class="login-submit" type="primary" size="large" native-type="submit" :loading="busy">
          {{ busy ? "正在登录" : "登录" }}
        </el-button>
      </el-form>
      <p class="session-hint">登录状态最长保留 7 天。共用设备使用后请退出登录。</p>
    </section>
  </main>
</template>

<style scoped>
.login-page { min-height: 100%; min-height: 100dvh; box-sizing: border-box; display: grid; place-items: center; padding: 32px 20px; background: #f0f2f5; }
.login-panel { width: min(100%, 420px); box-sizing: border-box; padding: 36px; border: 1px solid #e4e7ed; border-radius: 4px; background: #fff; }
.login-brand { margin-bottom: 28px; }
h1 { margin: 0 0 10px; color: #303133; font-size: 24px; line-height: 1.4; font-weight: 600; overflow-wrap: anywhere; }
.login-hint { margin: 0 0 28px; color: #606266; font-size: 14px; line-height: 1.6; }
.login-error { margin-bottom: 20px; overflow-wrap: anywhere; }
.login-panel :deep(.el-form-item) { margin-bottom: 24px; }
.login-panel :deep(.el-form-item__label) { color: #4b4d52; font-size: 14px; }
.login-panel :deep(.el-input__inner) { font-size: 16px; }
.login-panel :deep(.el-input__inner::placeholder) { color: #70747b; }
.login-panel :deep(.el-input__wrapper) { min-height: 44px; box-sizing: border-box; }
.login-submit { width: 100%; min-height: 44px; font-size: 16px; }
.session-hint { margin: 24px 0 0; color: #606266; font-size: 14px; line-height: 1.7; }
@media (max-width: 480px) {
  .login-page { padding: 24px 16px; }
  .login-panel { padding: 28px 24px; }
  h1 { font-size: 24px; }
}
</style>
