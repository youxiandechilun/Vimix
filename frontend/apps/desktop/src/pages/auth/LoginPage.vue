<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import AuthHero from "./AuthHero.vue";
import AuthInput from "@/components/auth/AuthInput.vue";
import CodeSender from "@/components/auth/CodeSender.vue";
import VIcon from "@/components/common/VIcon.vue";
import { authApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import type { AuthOptions, Channel } from "@/types/api";

/** UI-01：三种登录方式共用表单；验证码登录只用于已绑定标识，未注册不隐式创建账号。 */
type Method = "PASSWORD" | "EMAIL" | "PHONE";
const route = useRoute();
const router = useRouter();
const session = useSession();
const method = ref<Method>("PASSWORD");
const identifier = ref("");
const password = ref("");
const target = ref("");
const code = ref("");
const error = ref<string | null>(null);
const notice = ref<string | null>(null);
const busy = ref(false);
const options = ref<AuthOptions | null>(null);

const channel = computed<Channel>(() => (method.value === "EMAIL" ? "EMAIL" : "SMS"));
const codeAvailable = computed(() => method.value === "EMAIL" ? options.value?.emailLoginAvailable : options.value?.phoneLoginAvailable);
/** 只显示后台开放且通道可用的登录方式；账号密码始终可用。 */
const loginMethods = computed<Method[]>(() => {
  const list: Method[] = ["PASSWORD"];
  if (options.value?.emailLoginAvailable) list.push("EMAIL");
  if (options.value?.phoneLoginAvailable) list.push("PHONE");
  return list;
});
watch(loginMethods, (list) => { if (!list.includes(method.value)) method.value = "PASSWORD"; });
const devChannel = computed(() => method.value === "EMAIL" ? options.value?.emailDevChannel : options.value?.phoneDevChannel);

onMounted(async () => {
  try {
    options.value = await authApi.options();
  } catch (e) {
    error.value = errorMessage(e);
  }
});

function sendLoginCode() {
  return authApi.sendCode(channel.value, target.value.trim(), "LOGIN");
}

function switchMethod(next: Method): void {
  method.value = next;
  error.value = null;
  notice.value = null;
}

async function submit(): Promise<void> {
  error.value = null;
  if (method.value === "PASSWORD" && (!identifier.value.trim() || !password.value)) {
    error.value = "请输入账号和密码";
    return;
  }
  if (method.value !== "PASSWORD" && (!target.value.trim() || !code.value.trim())) {
    error.value = method.value === "EMAIL" ? "请输入邮箱和验证码" : "请输入手机号和验证码";
    return;
  }
  busy.value = true;
  try {
    const result = method.value === "PASSWORD"
      ? await authApi.loginPassword(identifier.value.trim(), password.value)
      : await authApi.loginCode(channel.value, target.value.trim(), code.value.trim());
    await session.signIn(result.token);
    const redirect = typeof route.query.redirect === "string" ? route.query.redirect : "/workbench/new";
    void router.replace(redirect);
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}

function onSent(delivery: string): void {
  notice.value = delivery === "DEV_MAILBOX" ? "验证码已写入本机开发信箱（开发通道，非真实送达），可在管理后台查看。" : "验证码已发送，请查收。";
}
</script>

<template>
  <div class="auth">
    <AuthHero />
    <section class="panel card" aria-labelledby="login-title">
      <h2 id="login-title">登录 Vimix</h2>
      <p class="sub">开启 AI 视频创作之旅</p>
      <div v-if="loginMethods.length > 1" class="tabs" role="tablist">
        <button v-for="m in loginMethods" :key="m" type="button" role="tab" :aria-selected="method === m"
                :class="{ on: method === m }" @click="switchMethod(m)">
          {{ m === "PASSWORD" ? "账号密码" : m === "EMAIL" ? "邮箱验证码" : "手机号验证码" }}
        </button>
      </div>
      <form class="form" @submit.prevent="submit">
        <template v-if="method === 'PASSWORD'">
          <AuthInput v-model="identifier" icon="user" label="账号" placeholder="请输入账号、已绑定邮箱或手机号" autocomplete="username" />
          <AuthInput v-model="password" icon="lock" type="password" label="密码" placeholder="请输入密码" autocomplete="current-password" />
        </template>
        <template v-else>
          <div v-if="options && !codeAvailable" class="warn" role="note">
            <VIcon name="info" :size="16" />{{ method === "EMAIL" ? "邮件" : "短信" }}通道尚未配置，暂不能使用验证码登录。
          </div>
          <AuthInput v-model="target" :icon="method === 'EMAIL' ? 'mail' : 'phone'" :label="method === 'EMAIL' ? '邮箱' : '手机号'"
                     :placeholder="method === 'EMAIL' ? '请输入已绑定邮箱' : '请输入已绑定手机号'" />
          <div class="code-row">
            <AuthInput v-model="code" icon="shield" label="验证码" placeholder="请输入验证码" class="grow" />
            <CodeSender :disabled="!codeAvailable || !target.trim()" :send="sendLoginCode"
                        @sent="onSent" @error="(m) => (error = m)" />
          </div>
          <div v-if="devChannel" class="dev"><span class="tag dev">开发通道</span>本机开发信箱，不代表真实送达</div>
        </template>
        <div v-if="error" class="error" role="alert">{{ error }}</div>
        <div v-else-if="notice" class="ok" role="status">{{ notice }}</div>
        <button type="submit" class="btn primary submit" :disabled="busy">{{ busy ? "登录中…" : "登录" }}</button>
      </form>
      <div class="foot">
        <RouterLink to="/register?mode=recover" class="muted">忘记密码？</RouterLink>
        <RouterLink to="/register" class="link-btn">注册账号 <VIcon name="arrow-right" :size="18" /></RouterLink>
      </div>
    </section>
    <div class="legal muted"><span>用户协议</span><span>|</span><span>隐私政策</span></div>
  </div>
</template>

<style scoped>
.auth { position: relative; height: 100%; display: flex; align-items: flex-start; overflow: auto;
  background: radial-gradient(1200px 700px at 80% 0%, #e3f5ea 0%, transparent 60%), linear-gradient(160deg, #f7fcf9 0%, #eef8f2 100%); }
.panel { width: 556px; margin: 158px 114px 0 0; padding: 70px 56px 52px 62px; border-radius: 18px; flex: none; }
h2 { margin: 0; font-size: 38px; font-weight: 800; }
.sub { margin: 12px 0 34px; color: var(--muted); font-size: 18px; }
.tabs { display: flex; border-bottom: 1px solid var(--border); margin-bottom: 36px; }
.tabs button { flex: 1; height: 48px; border: 0; background: none; font-size: 18px; color: var(--text-2); border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.form { display: flex; flex-direction: column; gap: 26px; }
.code-row { display: flex; gap: 14px; align-items: flex-start; }
.submit { height: 62px; font-size: 19px; border-radius: 10px; margin-top: 8px; }
.foot { display: flex; justify-content: space-between; margin-top: 30px; font-size: 17px; }
.error { color: var(--danger); font-size: 14px; }
.ok { color: var(--primary-text); font-size: 14px; }
.warn { display: flex; align-items: center; gap: 6px; color: var(--warning); background: var(--warning-soft); padding: 10px 12px; border-radius: 10px; font-size: 14px; }
.dev { display: flex; align-items: center; gap: 8px; color: var(--muted); font-size: 13px; margin-top: -14px; }
.legal { position: absolute; bottom: 36px; left: 0; right: 0; display: flex; justify-content: center; gap: 22px; font-size: 15px; }
</style>
