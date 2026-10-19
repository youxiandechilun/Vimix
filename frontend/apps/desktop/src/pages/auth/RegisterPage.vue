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
import { useToast } from "@/stores/toast";
import type { AuthOptions, Channel } from "@/types/api";

/** UI-02：只展示后台开放的注册方式；找回密码使用已绑定邮箱／手机号验证。 */
type Method = "PASSWORD" | "EMAIL" | "PHONE";
const route = useRoute();
const router = useRouter();
const session = useSession();
const toast = useToast();
const options = ref<AuthOptions | null>(null);
const method = ref<Method>("PASSWORD");
const account = ref("");
const nickname = ref("");
const password = ref("");
const password2 = ref("");
const target = ref("");
const code = ref("");
const error = ref<string | null>(null);
const busy = ref(false);
const showRecover = ref(route.query.mode === "recover");
const recoverChannel = ref<Channel>("EMAIL");
const recoverTarget = ref("");
const recoverCode = ref("");
const recoverPassword = ref("");
const recoverPassword2 = ref("");
const recoverError = ref<string | null>(null);
const recoverBusy = ref(false);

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

function sendRecoverCode() {
  return authApi.sendCode(recoverChannel.value, recoverTarget.value.trim(), "RECOVER");
}

function passwordRule(value: string): string | null {
  if (value.length < 8 || value.length > 64 || !/[A-Za-z]/.test(value) || !/\d/.test(value)) return "密码需 8—64 位，且同时包含字母和数字";
  return null;
}

async function register(): Promise<void> {
  error.value = null;
  if (method.value === "PASSWORD") {
    if (!/^[A-Za-z][A-Za-z0-9_]{3,31}$/.test(account.value)) { error.value = "账号需以字母开头，4—32 位字母、数字或下划线"; return; }
    error.value = passwordRule(password.value);
  } else if (password.value) {
    error.value = passwordRule(password.value);
  }
  if (error.value) return;
  if (password.value !== password2.value) { error.value = "两次输入的密码不一致"; return; }
  busy.value = true;
  try {
    const result = method.value === "PASSWORD"
      ? await authApi.registerPassword(account.value, password.value, nickname.value || account.value)
      : await authApi.registerCode(channel.value, target.value.trim(), code.value.trim(), password.value, nickname.value);
    await session.signIn(result.token);
    toast.success("注册成功，欢迎使用 Vimix");
    void router.replace("/workbench/new");
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}

async function recover(): Promise<void> {
  recoverError.value = passwordRule(recoverPassword.value);
  if (recoverError.value) return;
  if (recoverPassword.value !== recoverPassword2.value) { recoverError.value = "两次输入的新密码不一致"; return; }
  recoverBusy.value = true;
  try {
    await authApi.recover(recoverChannel.value, recoverTarget.value.trim(), recoverCode.value.trim(), recoverPassword.value);
    toast.success("密码已重置，请使用新密码登录");
    void router.replace("/login");
  } catch (e) {
    recoverError.value = errorMessage(e);
  } finally {
    recoverBusy.value = false;
  }
}
</script>

<template>
  <div class="auth">
    <AuthHero class="hero-narrow" />
    <div class="cards">
      <RouterLink to="/login" class="back"><VIcon name="chevron-left" :size="18" />返回登录</RouterLink>
      <div class="pair">
        <section class="card panel" aria-labelledby="reg-title">
          <h2 id="reg-title">创建账号</h2>
          <p class="sub">加入 Vimix，开启 AI 视频创作之旅</p>
          <div v-if="options && !methods.length" class="closed" role="note">当前平台未开放注册，请联系管理员。</div>
          <template v-else>
            <div v-if="methods.length > 1" class="tabs" role="tablist">
              <button v-for="m in methods" :key="m" type="button" role="tab" :aria-selected="method === m" :class="{ on: method === m }"
                      @click="method = m; error = null">{{ m === "PASSWORD" ? "账号密码" : m === "EMAIL" ? "邮箱验证码" : "手机号验证码" }}</button>
            </div>
            <form class="form" @submit.prevent="register">
              <template v-if="method === 'PASSWORD'">
                <AuthInput v-model="account" icon="user" label="账号" placeholder="请输入账号" hint="4—32 位，字母开头，支持字母、数字、下划线" />
              </template>
              <template v-else>
                <AuthInput v-model="target" :icon="method === 'EMAIL' ? 'mail' : 'phone'" :label="method === 'EMAIL' ? '邮箱' : '手机号'"
                           :placeholder="method === 'EMAIL' ? '请输入邮箱' : '请输入手机号'" />
                <div class="code-row">
                  <AuthInput v-model="code" icon="shield" label="验证码" placeholder="请输入验证码" class="grow" />
                  <CodeSender :disabled="!target.trim()" :send="sendRegisterCode"
                              @error="(m) => (error = m)" />
                </div>
              </template>
              <AuthInput v-model="password" icon="lock" type="password" label="密码" autocomplete="new-password"
                         :placeholder="method === 'PASSWORD' ? '请输入密码' : '设置密码（可选）'" hint="8—64 位字符，需包含字母和数字" />
              <AuthInput v-model="password2" icon="lock" type="password" label="确认密码" placeholder="请再次输入密码" autocomplete="new-password" />
              <div v-if="error" class="error" role="alert">{{ error }}</div>
              <button type="submit" class="btn primary submit" :disabled="busy">{{ busy ? "提交中…" : "注册" }}</button>
              <p class="center muted small">注册方式由平台开放</p>
            </form>
          </template>
          <p class="center foot">已有账号？<RouterLink to="/login" class="link-btn">立即登录 <VIcon name="arrow-right" :size="16" /></RouterLink></p>
        </section>

        <section v-if="showRecover" class="card panel recover" aria-labelledby="rec-title">
          <button type="button" class="x" aria-label="关闭找回密码" @click="showRecover = false"><VIcon name="close" /></button>
          <h3 id="rec-title">找回密码</h3>
          <p class="sub small">通过验证身份，重置你的账号密码</p>
          <div class="tabs">
            <button type="button" :class="{ on: recoverChannel === 'EMAIL' }" @click="recoverChannel = 'EMAIL'">邮箱验证</button>
            <button type="button" :class="{ on: recoverChannel === 'SMS' }" @click="recoverChannel = 'SMS'">手机号验证</button>
          </div>
          <form class="form tight" @submit.prevent="recover">
            <AuthInput v-model="recoverTarget" :icon="recoverChannel === 'EMAIL' ? 'mail' : 'phone'" label="已绑定标识"
                       :placeholder="recoverChannel === 'EMAIL' ? '请输入注册邮箱' : '请输入注册手机号'" />
            <div class="code-row">
              <AuthInput v-model="recoverCode" icon="shield" label="验证码" placeholder="请输入验证码" class="grow" />
              <CodeSender :disabled="!recoverTarget.trim()" :send="sendRecoverCode"
                          @error="(m) => (recoverError = m)" />
            </div>
            <AuthInput v-model="recoverPassword" icon="lock" type="password" label="新密码" placeholder="请输入新密码" autocomplete="new-password" />
            <AuthInput v-model="recoverPassword2" icon="lock" type="password" label="确认新密码" placeholder="请再次输入新密码" autocomplete="new-password" />
            <div v-if="recoverError" class="error" role="alert">{{ recoverError }}</div>
            <button type="submit" class="btn primary submit soft-green" :disabled="recoverBusy">{{ recoverBusy ? "提交中…" : "重置密码" }}</button>
            <p class="muted small">未绑定邮箱或手机号的账号请联系管理员人工核验，不会自动合并账号。</p>
          </form>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.auth { height: 100%; display: flex; overflow: auto;
  background: radial-gradient(1200px 700px at 80% 0%, #e3f5ea 0%, transparent 60%), linear-gradient(160deg, #f7fcf9 0%, #eef8f2 100%); }
.hero-narrow { padding-left: 90px; min-width: 520px; transform: scale(.93); transform-origin: left top; }
.cards { flex: none; padding: 122px 18px 0 0; }
.back { display: inline-flex; align-items: center; gap: 6px; color: var(--text-2); font-size: 16px; margin: 0 0 18px 4px; }
.pair { display: flex; gap: 10px; align-items: stretch; }
.panel { width: 432px; padding: 42px 32px 32px; border-radius: 18px; position: relative; }
.recover { width: 396px; }
h2 { margin: 0; font-size: 32px; font-weight: 800; }
h3 { margin: 0; font-size: 24px; font-weight: 800; }
.sub { margin: 10px 0 24px; color: var(--muted); font-size: 17px; }
.small { font-size: 14px; }
.tabs { display: flex; border-bottom: 1px solid var(--border); margin-bottom: 28px; }
.tabs button { flex: 1; height: 44px; border: 0; background: none; font-size: 16px; color: var(--text-2); border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.form { display: flex; flex-direction: column; gap: 18px; }
.code-row { display: flex; gap: 12px; align-items: flex-start; }
.submit { height: 56px; font-size: 18px; margin-top: 4px; }
.soft-green { background: #3f8f63; border-color: #3f8f63; }
.center { text-align: center; }
.foot { margin-top: 40px; font-size: 16px; color: var(--text-2); }
.error { color: var(--danger); font-size: 14px; }
.closed { padding: 24px; background: var(--warning-soft); color: var(--warning); border-radius: 12px; }
.x { position: absolute; top: 18px; right: 18px; border: 0; background: none; color: var(--muted); }
</style>
