<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, onMounted, ref, watch } from "vue";
import { useRouter } from "vue-router";
import AuthInput from "@/components/auth/AuthInput.vue";
import CodeSender from "@/components/auth/CodeSender.vue";
import VIcon from "@/components/common/VIcon.vue";
import { authApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { AuthOptions, Channel } from "@/types/api";
import { ACCOUNT_PATTERN, passwordRule } from "./rules";

/** UI-02：只展示后台开放的注册方式；与登录卡片同位切换。 */
type Method = "PASSWORD" | "EMAIL" | "PHONE";
const router = useRouter();
const session = useSession();
const toast = useToast();
const options = ref<AuthOptions | null>(null);
const method = ref<Method>("PASSWORD");
const account = ref("");
const password = ref("");
const password2 = ref("");
const target = ref("");
const code = ref("");
const error = ref<string | null>(null);
const busy = ref(false);

const methods = computed(() => (options.value?.registrationMethods ?? []) as Method[]);
const channel = computed<Channel>(() => (method.value === "EMAIL" ? "EMAIL" : "SMS"));
watch(methods, (m) => { if (m.length && !m.includes(method.value)) method.value = m[0] as Method; });

onMounted(async () => {
  try {
    options.value = await authApi.options();
  } catch (e) {
    error.value = errorMessage(e);
  }
});

function sendRegisterCode() {
  return authApi.sendCode(channel.value, target.value.trim(), "REGISTER");
}

async function register(): Promise<void> {
  error.value = null;
  if (method.value === "PASSWORD") {
    if (!ACCOUNT_PATTERN.test(account.value)) { error.value = "账号需以字母开头，4—32 位字母、数字或下划线"; return; }
    error.value = passwordRule(password.value);
  } else if (password.value) {
    error.value = passwordRule(password.value);
  }
  if (error.value) return;
  if (password.value !== password2.value) { error.value = "两次输入的密码不一致"; return; }
  busy.value = true;
  try {
    const result = method.value === "PASSWORD"
      ? await authApi.registerPassword(account.value, password.value, account.value)
      : await authApi.registerCode(channel.value, target.value.trim(), code.value.trim(), password.value, "");
    await session.signIn(result.token);
    toast.success("注册成功，欢迎使用 Vimix");
    void router.replace("/workbench/new");
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <section class="panel card" aria-labelledby="reg-title">
    <RouterLink to="/login" class="back"><VIcon name="chevron-left" :size="18" />返回登录</RouterLink>
    <h2 id="reg-title">创建账号</h2>
    <p class="sub">加入 Vimix，开启 AI 视频创作之旅</p>
    <div v-if="options && !methods.length" class="closed" role="note">当前平台未开放注册，请联系管理员。</div>
    <template v-else>
      <div v-if="methods.length > 1" class="tabs" role="tablist">
        <button v-for="m in methods" :key="m" type="button" role="tab" :aria-selected="method === m" :class="{ on: method === m }"
                @click="method = m; error = null">{{ m === "PASSWORD" ? "账号密码" : m === "EMAIL" ? "邮箱验证码" : "手机号验证码" }}</button>
      </div>
      <form class="form" @submit.prevent="register">
        <ContentTransition :view-key="method" preserve class="auth-form-motion">
          <AuthInput v-if="method === 'PASSWORD'" v-model="account" icon="user" label="账号" placeholder="请输入账号" hint="4—32 位，字母开头，支持字母、数字、下划线" />
        <template v-else>
          <AuthInput v-model="target" :icon="method === 'EMAIL' ? 'mail' : 'phone'" :label="method === 'EMAIL' ? '邮箱' : '手机号'"
                     :placeholder="method === 'EMAIL' ? '请输入邮箱' : '请输入手机号'" />
          <div class="code-row">
            <AuthInput v-model="code" icon="shield" label="验证码" placeholder="请输入验证码" class="grow" />
            <CodeSender :disabled="!target.trim()" :send="sendRegisterCode" @error="(m) => (error = m)" />
          </div>
        </template>
        <AuthInput v-model="password" icon="lock" type="password" label="密码" autocomplete="new-password"
                   :placeholder="method === 'PASSWORD' ? '请输入密码' : '设置密码（可选）'" hint="8—64 位字符，需包含字母和数字" />
        <AuthInput v-model="password2" icon="lock" type="password" label="确认密码" placeholder="请再次输入密码" autocomplete="new-password" />
        <div v-if="error" class="error" role="alert">{{ error }}</div>
        <button type="submit" class="btn primary submit" :disabled="busy">{{ busy ? "提交中…" : "注册" }}</button>
        </ContentTransition>
      </form>
    </template>
    <p class="center foot-line">已有账号？<RouterLink to="/login" class="link-btn">立即登录 <VIcon name="arrow-right" :size="16" /></RouterLink></p>
  </section>
</template>

<style scoped src="./auth-card.css"></style>
<style scoped>
.foot-line { margin: 24px 0 0; font-size: 16px; color: var(--text-2); }
</style>
