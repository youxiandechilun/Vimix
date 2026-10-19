<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { ref } from "vue";
import { useRouter } from "vue-router";
import AuthInput from "@/components/auth/AuthInput.vue";
import CodeSender from "@/components/auth/CodeSender.vue";
import VIcon from "@/components/common/VIcon.vue";
import { authApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import type { Channel } from "@/types/api";
import { passwordRule } from "./rules";

/** 找回密码：通过已绑定邮箱／手机号验证后重置密码；未绑定的账号需联系管理员核验。 */
const router = useRouter();
const toast = useToast();
const channel = ref<Channel>("EMAIL");
const target = ref("");
const code = ref("");
const password = ref("");
const password2 = ref("");
const error = ref<string | null>(null);
const busy = ref(false);

function sendCode() {
  return authApi.sendCode(channel.value, target.value.trim(), "RECOVER");
}

function switchChannel(next: Channel): void {
  channel.value = next;
  target.value = "";
  code.value = "";
  error.value = null;
}

async function submit(): Promise<void> {
  error.value = !target.value.trim() || !code.value.trim() ? "请填写已绑定的邮箱／手机号和验证码" : passwordRule(password.value);
  if (error.value) return;
  if (password.value !== password2.value) { error.value = "两次输入的新密码不一致"; return; }
  busy.value = true;
  try {
    await authApi.recover(channel.value, target.value.trim(), code.value.trim(), password.value);
    toast.success("密码已重置，请使用新密码登录");
    void router.replace("/login");
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <section class="panel card" aria-labelledby="rec-title">
    <RouterLink to="/login" class="back"><VIcon name="chevron-left" :size="18" />返回登录</RouterLink>
    <h2 id="rec-title">找回密码</h2>
    <p class="sub">通过验证身份，重置你的账号密码</p>
    <div class="tabs" role="tablist">
      <button type="button" role="tab" :aria-selected="channel === 'EMAIL'" :class="{ on: channel === 'EMAIL' }" @click="switchChannel('EMAIL')">邮箱验证</button>
      <button type="button" role="tab" :aria-selected="channel === 'SMS'" :class="{ on: channel === 'SMS' }" @click="switchChannel('SMS')">手机号验证</button>
    </div>
    <form class="form" @submit.prevent="submit">
      <ContentTransition :view-key="channel" preserve class="auth-form-motion">
        <AuthInput v-model="target" :icon="channel === 'EMAIL' ? 'mail' : 'phone'" label="已绑定标识"
                 :placeholder="channel === 'EMAIL' ? '请输入注册邮箱' : '请输入注册手机号'" />
      <div class="code-row">
        <AuthInput v-model="code" icon="shield" label="验证码" placeholder="请输入验证码" class="grow" />
        <CodeSender :disabled="!target.trim()" :send="sendCode" @error="(m) => (error = m)" />
      </div>
      <AuthInput v-model="password" icon="lock" type="password" label="新密码" placeholder="请输入新密码" autocomplete="new-password" hint="8—64 位字符，需包含字母和数字" />
      <AuthInput v-model="password2" icon="lock" type="password" label="确认新密码" placeholder="请再次输入新密码" autocomplete="new-password" />
      <div v-if="error" class="error" role="alert">{{ error }}</div>
      <button type="submit" class="btn primary submit" :disabled="busy">{{ busy ? "提交中…" : "重置密码" }}</button>
      <p class="muted small">未绑定邮箱或手机号的账号请联系管理员人工核验，不会自动合并账号。</p>
      </ContentTransition>
    </form>
  </section>
</template>

<style scoped src="./auth-card.css"></style>
