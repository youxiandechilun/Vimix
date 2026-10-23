<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import CodeSender from "@/components/auth/CodeSender.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { accountApi, authApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { AuthOptions, Channel } from "@/types/api";

/** UI-22：密码、邮箱、手机与退出登录。绑定新联系方式需向新目标发送验证码；解绑要求至少保留一种登录方式（服务端校验）。 */
const session = useSession();
const toast = useToast();
const route = useRoute();
const router = useRouter();
const profile = computed(() => session.profile);
const options = ref<AuthOptions | null>(null);
const oldPwd = ref("");
const newPwd = ref("");
const confirmPwd = ref("");
const show = ref({ old: false, next: false, confirm: false });
const pwdError = ref<string | null>(null);
const channel = ref<Channel>(route.query.bind === "SMS" ? "SMS" : "EMAIL");
const target = ref("");
const code = ref("");
const delivery = ref<string | null>(null);
const bindError = ref<string | null>(null);
const unbindOpen = ref(false);
const logoutOpen = ref(false);
const pwdSection = ref<HTMLElement | null>(null);
const bindSection = ref<HTMLElement | null>(null);

onMounted(async () => {
  options.value = await authApi.options().catch(() => null);
  if (route.query.bind) bindSection.value?.scrollIntoView({ behavior: "smooth" });
});

const current = computed(() => (channel.value === "EMAIL" ? profile.value?.email : profile.value?.phone) ?? null);
const devChannel = computed(() => (channel.value === "EMAIL" ? options.value?.emailDevChannel : options.value?.phoneDevChannel) ?? false);
const targetValid = computed(() => channel.value === "EMAIL" ? /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(target.value.trim()) : /^1\d{10}$/.test(target.value.trim()));

function mask(value: string | null | undefined, kind: Channel): string {
  if (!value) return "未绑定";
  if (kind === "SMS") return value.length > 7 ? `${value.slice(0, 3)}****${value.slice(-4)}` : value;
  const [user, domain] = value.split("@");
  return `${(user ?? "").slice(0, 1)}***@${domain ?? ""}`;
}

function startBind(c: Channel): void {
  channel.value = c;
  target.value = "";
  code.value = "";
  bindError.value = null;
  bindSection.value?.scrollIntoView({ behavior: "smooth" });
}

function sendBindCode() {
  return accountApi.bindCode(channel.value, target.value.trim());
}

async function savePassword(): Promise<void> {
  pwdError.value = null;
  if (newPwd.value.length < 8 || !/[A-Za-z]/.test(newPwd.value) || !/\d/.test(newPwd.value)) {
    pwdError.value = "新密码至少 8 位，且需同时包含字母和数字";
    return;
  }
  if (newPwd.value !== confirmPwd.value) {
    pwdError.value = "两次输入的新密码不一致";
    return;
  }
  try {
    await accountApi.password(profile.value?.hasPassword ? oldPwd.value : null, newPwd.value);
    oldPwd.value = newPwd.value = confirmPwd.value = "";
    await session.load();
    toast.success("密码已更新，其他设备需要重新登录");
  } catch (e) {
    pwdError.value = errorMessage(e);
  }
}

async function confirmBind(): Promise<void> {
  bindError.value = null;
  try {
    session.profile = await accountApi.bind(channel.value, target.value.trim(), code.value.trim());
    toast.success(channel.value === "EMAIL" ? "邮箱已绑定" : "手机已绑定");
    target.value = code.value = "";
    delivery.value = null;
    if (route.query.bind) void router.replace({ query: {} });
  } catch (e) {
    bindError.value = errorMessage(e);
  }
}

async function unbind(): Promise<void> {
  unbindOpen.value = false;
  try {
    session.profile = await accountApi.unbind(channel.value);
    toast.success("已解绑");
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function logoutOthers(): Promise<void> {
  try {
    await accountApi.logoutOthers();
    toast.success("其他设备已退出登录");
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function logout(): Promise<void> {
  await session.signOut().catch(() => undefined);
  void router.replace("/login");
}
</script>

<template>
  <div v-if="profile">
    <h2 class="t">账号安全</h2><p class="sub">管理你的登录方式，保障账号安全。</p>
    <div class="list card">
      <div class="it"><span class="ic"><VIcon name="lock" /></span><div class="grow"><strong>登录密码</strong><p class="muted">用于登录账号，建议定期更换密码以保障安全。</p></div>
        <span v-if="profile.hasPassword" class="st ok"><VIcon name="check-circle" />已设置</span><span v-else class="st"><VIcon name="info" />未设置</span>
        <button type="button" class="btn lg" @click="pwdSection?.scrollIntoView({ behavior: 'smooth' })">{{ profile.hasPassword ? "修改密码" : "设置密码" }}</button></div>
      <div class="it"><span class="ic"><VIcon name="mail" /></span><div class="grow"><strong>邮箱</strong><p class="muted">{{ profile.email ? mask(profile.email, "EMAIL") + " · " : "" }}用于接收重要的账号通知。</p></div>
        <span v-if="profile.emailVerified" class="st ok"><VIcon name="check-circle" />已绑定</span><span v-else class="st"><VIcon name="info" />未绑定</span>
        <button type="button" class="btn lg" @click="startBind('EMAIL')">{{ profile.email ? "更换邮箱" : "绑定邮箱" }}</button></div>
      <div class="it"><span class="ic"><VIcon name="phone" /></span><div class="grow"><strong>手机号</strong><p class="muted">{{ profile.phone ? mask(profile.phone, "SMS") + " · " : "" }}可用于账号安全验证，提升账号安全性。</p></div>
        <span v-if="profile.phoneVerified" class="st ok"><VIcon name="check-circle" />已绑定</span><span v-else class="st"><VIcon name="info" />未绑定</span>
        <button type="button" class="btn lg" @click="startBind('SMS')">{{ profile.phone ? "更换手机" : "绑定手机" }}</button></div>
    </div>
    <div class="two">
      <section ref="pwdSection" class="pwd">
        <h3><VIcon name="lock" />{{ profile.hasPassword ? "修改密码" : "设置密码" }}</h3>
        <p class="muted">{{ profile.hasPassword ? "请输入当前密码并设置新密码。" : "设置后可使用账号名与密码登录。" }}</p>
        <div v-if="profile.hasPassword" class="f"><label for="op">当前密码</label><div class="pw"><input id="op" v-model="oldPwd" :type="show.old ? 'text' : 'password'" class="input" placeholder="请输入当前密码" autocomplete="current-password" />
          <button type="button" :aria-label="show.old ? '隐藏' : '显示'" @click="show.old = !show.old"><VIcon :name="show.old ? 'eye-off' : 'eye'" /></button></div></div>
        <div class="f"><label for="np">新密码</label><div class="pw"><input id="np" v-model="newPwd" :type="show.next ? 'text' : 'password'" class="input" placeholder="请输入新密码" autocomplete="new-password" />
          <button type="button" :aria-label="show.next ? '隐藏' : '显示'" @click="show.next = !show.next"><VIcon :name="show.next ? 'eye-off' : 'eye'" /></button></div></div>
        <div class="f"><label for="cp">确认新密码</label><div class="pw"><input id="cp" v-model="confirmPwd" :type="show.confirm ? 'text' : 'password'" class="input" placeholder="请再次输入新密码" autocomplete="new-password" />
          <button type="button" :aria-label="show.confirm ? '隐藏' : '显示'" @click="show.confirm = !show.confirm"><VIcon :name="show.confirm ? 'eye-off' : 'eye'" /></button></div></div>
        <p v-if="pwdError" class="err" role="alert">{{ pwdError }}</p>
        <button type="button" class="btn primary lg" :disabled="!newPwd || (profile.hasPassword && !oldPwd)" @click="savePassword">保存修改</button>
      </section>
      <section ref="bindSection" class="bindbox card">
        <h3><VIcon name="shield" />验证联系方式</h3><p class="muted">用于绑定或更换邮箱／手机号。</p>
        <div class="tabs" role="tablist"><button type="button" role="tab" :aria-selected="channel === 'EMAIL'" :class="{ on: channel === 'EMAIL' }" @click="startBind('EMAIL')">邮箱验证</button>
          <button type="button" role="tab" :aria-selected="channel === 'SMS'" :class="{ on: channel === 'SMS' }" @click="startBind('SMS')">手机验证</button></div>
        <div class="cur"><VIcon :name="channel === 'EMAIL' ? 'mail' : 'phone'" />{{ current ? `当前：${mask(current, channel)}` : "尚未绑定" }}
          <button v-if="current" type="button" class="link-btn muted" @click="unbindOpen = true">解绑</button></div>
        <input v-model="target" class="input" :placeholder="channel === 'EMAIL' ? '输入新邮箱地址' : '输入新手机号'" :aria-label="channel === 'EMAIL' ? '新邮箱' : '新手机号'" />
        <div class="code"><label for="vc">验证码</label><input id="vc" v-model="code" class="input" placeholder="请输入验证码" inputmode="numeric" maxlength="6" />
          <CodeSender :disabled="!targetValid" :send="sendBindCode" @sent="(d) => (delivery = d)" @error="(m) => (bindError = m)" /></div>
        <p v-if="delivery === 'DEV_MAILBOX' || devChannel" class="dev"><span class="tag dev">开发通道</span>验证码写入本机开发收件箱（管理后台可查看），不会真实发送。</p>
        <p v-if="bindError" class="err" role="alert">{{ bindError }}</p>
        <div class="acts"><button type="button" class="btn lg" @click="target = ''; code = ''; bindError = null">取消</button>
          <button type="button" class="btn primary lg" :disabled="!targetValid || code.trim().length < 4" @click="confirmBind">确认绑定</button></div>
      </section>
    </div>
    <div class="out">
      <span class="oi"><VIcon name="logout" /></span><div class="grow"><strong>退出登录</strong><p class="muted">退出后将无法使用当前账号的创作数据和服务。<button type="button" class="link-btn" @click="logoutOthers">退出其他设备</button></p></div>
      <button type="button" class="btn lg danger-o" @click="logoutOpen = true">退出登录</button>
    </div>
    <ModalDialog :open="unbindOpen" title="解绑联系方式" @close="unbindOpen = false">
      <p>解绑后将不能再通过该{{ channel === "EMAIL" ? "邮箱" : "手机号" }}登录或接收提醒。账号至少需保留一种可用的登录方式。</p>
      <template #footer><button type="button" class="btn" @click="unbindOpen = false">取消</button><button type="button" class="btn primary" @click="unbind">确认解绑</button></template>
    </ModalDialog>
    <ModalDialog :open="logoutOpen" title="退出登录" @close="logoutOpen = false">
      <p>确认退出当前账号？进行中的任务会在服务端继续执行。</p>
      <template #footer><button type="button" class="btn" @click="logoutOpen = false">取消</button><button type="button" class="btn primary" @click="logout">退出登录</button></template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.t { margin: 0; font-size: 22px; }
.sub { margin: 6px 0 12px; color: var(--primary-text); opacity: .8; }
.list { padding: 4px 18px; box-shadow: none; }
.it { display: flex; align-items: center; gap: 22px; padding: 10px 0; border-bottom: 1px solid var(--border); }
.it:last-child { border: 0; }
.it p { margin: 4px 0 0; }
.it strong { font-size: 17px; }
.ic, .oi { width: 50px; height: 50px; border-radius: 50%; background: var(--surface-muted); display: grid; place-items: center; flex: none; }
.oi { background: var(--danger-soft); color: var(--danger); }
.st { display: inline-flex; gap: 8px; align-items: center; width: 110px; color: var(--muted); }
.st.ok { color: var(--primary-text); }
.it .btn { width: 150px; height: 48px; }
.two { display: grid; grid-template-columns: 1.3fr 1fr; gap: 14px; margin-top: 14px; }
.pwd { padding: 20px; border-radius: 12px; background: var(--bg-mint); display: flex; flex-direction: column; gap: 12px; }
h3 { display: flex; gap: 12px; align-items: center; margin: 0; font-size: 17px; }
.pwd > p, .bindbox > p { margin: -4px 0 6px 32px; }
.f { display: grid; grid-template-columns: 108px 1fr; align-items: center; }
.f label { font-weight: 600; }
.pw { position: relative; }
.pw input { width: 100%; padding-right: 44px; }
.pw button { position: absolute; right: 8px; top: 50%; transform: translateY(-50%); border: 0; background: none; color: var(--muted); }
.pwd .btn { align-self: flex-start; min-width: 150px; }
.bindbox { padding: 16px 18px; box-shadow: none; display: flex; flex-direction: column; gap: 10px; }
.tabs { display: grid; grid-template-columns: 1fr 1fr; background: var(--surface-muted); border-radius: 8px; }
.tabs button { border: 0; background: none; height: 40px; color: var(--text-2); border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); font-weight: 700; border-color: var(--primary); background: var(--primary-soft); border-radius: 8px 8px 0 0; }
.cur { display: flex; align-items: center; gap: 10px; height: 46px; padding: 0 14px; background: var(--surface-muted); border-radius: 8px; }
.cur .link-btn { margin-left: auto; }
.code { display: grid; grid-template-columns: 64px 1fr auto; gap: 10px; align-items: center; }
.code label { font-weight: 600; }
.acts { display: flex; justify-content: flex-end; gap: 12px; }
.acts .btn { min-width: 110px; }
.dev { margin: 0; font-size: 13px; color: var(--violet); display: flex; gap: 8px; align-items: center; }
.dev .tag { flex: none; white-space: nowrap; }
.err { margin: 0; color: var(--danger); font-size: 14px; }
.out { display: flex; align-items: center; gap: 20px; padding: 12px 0 0; margin-top: 12px; border-top: 1px solid var(--border); }
.out p { margin: 4px 0 0; display: flex; gap: 14px; }
.danger-o { color: var(--danger); border-color: var(--danger); width: 148px; height: 48px; }
</style>
