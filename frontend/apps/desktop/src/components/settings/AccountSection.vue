<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import MemberBadge from "@/components/common/MemberBadge.vue";
import { accountApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { dateTime } from "@/utils/format";

/** UI-20：头像、昵称可改；账号名只读；邮箱与手机的绑定在“账号安全”中验证后完成。 */
const session = useSession();
const toast = useToast();
const router = useRouter();
const nickname = ref(session.profile?.nickname ?? "");
const savedAt = ref<string | null>(null);
const saving = ref(false);
const fileInput = ref<HTMLInputElement | null>(null);
watch(() => session.profile?.nickname, (n) => { if (n !== undefined) nickname.value = n; });
const profile = computed(() => session.profile);
const dirty = computed(() => nickname.value.trim() !== (profile.value?.nickname ?? "") && nickname.value.trim().length > 0);

function mask(value: string | null | undefined, kind: "email" | "phone"): string {
  if (!value) return "—";
  if (kind === "phone") return value.length > 7 ? `${value.slice(0, 3)}****${value.slice(-4)}` : value;
  const [user, domain] = value.split("@");
  return `${(user ?? "").slice(0, 1)}***@${domain ?? ""}`;
}

async function save(): Promise<void> {
  saving.value = true;
  try {
    session.profile = await accountApi.nickname(nickname.value.trim());
    savedAt.value = new Date().toISOString();
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    saving.value = false;
  }
}

async function onAvatar(event: Event): Promise<void> {
  const file = (event.target as HTMLInputElement).files?.[0];
  (event.target as HTMLInputElement).value = "";
  if (!file) return;
  if (!["image/jpeg", "image/png"].includes(file.type) || file.size > 5 * 1024 * 1024) {
    toast.error("头像仅支持 JPG、PNG，且不超过 5MB");
    return;
  }
  try {
    session.profile = await accountApi.avatar(file);
    toast.success("头像已更新");
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

function goBind(channel: "EMAIL" | "SMS"): void {
  void router.push({ path: "/settings/security", query: { bind: channel } });
}
</script>

<template>
  <div v-if="profile">
    <h2 class="t">账号资料</h2><p class="sub">管理你的个人资料，用于登录和账号相关服务。</p>
    <div class="avatar-row">
      <span class="av"><UserAvatar :src="profile.avatarUrl" :name="profile.nickname" :size="124" />
        <button type="button" class="cam" aria-label="更换头像" @click="fileInput?.click()"><VIcon name="image" :size="16" /></button></span>
      <div><strong>头像</strong><p class="muted">建议使用清晰的个人头像，支持 JPG、PNG 格式，大小不超过 5MB。</p>
        <button type="button" class="btn lg outline" @click="fileInput?.click()">更换头像</button>
        <input ref="fileInput" type="file" accept="image/jpeg,image/png" hidden @change="onAvatar" /></div>
    </div>
    <div class="rows">
      <div class="r"><label for="nick">昵称</label><div><input id="nick" v-model="nickname" class="input w" maxlength="30" /><p class="muted">用于在平台内的显示名称。</p></div></div>
      <div class="r"><label>账号</label><div><input class="input w ro" :value="profile.accountName ?? '未设置账号名'" readonly aria-label="账号" /><p class="muted">账号用于登录，不可修改。</p></div></div>
      <div class="r"><label>当前等级</label><div><MemberBadge :badge="profile.membership" class="big" />
        <p class="muted">{{ profile.membership.isMember ? `会员有效期至 ${dateTime(profile.membership.endsAt)}` : "开通会员可享受更高的创作权益与服务。" }}</p></div></div>
    </div>
    <div class="rows bind">
      <div class="r"><label>邮箱</label><div class="line"><input class="input b" :class="{ ro: !profile.email }" :value="mask(profile.email, 'email')" readonly aria-label="邮箱" />
        <span v-if="profile.emailVerified" class="st ok"><VIcon name="check-circle" />已绑定</span><span v-else class="st"><VIcon name="info" />未绑定</span>
        <button type="button" class="btn lg" @click="goBind('EMAIL')">{{ profile.email ? "更换邮箱" : "去绑定" }}</button></div></div>
      <p class="muted hint">用于接收重要的账号通知。</p>
      <div class="r"><label>手机</label><div class="line"><input class="input b" :class="{ ro: !profile.phone }" :value="mask(profile.phone, 'phone')" readonly aria-label="手机" />
        <span v-if="profile.phoneVerified" class="st ok"><VIcon name="check-circle" />已绑定</span><span v-else class="st"><VIcon name="info" />未绑定</span>
        <button type="button" class="btn lg" @click="goBind('SMS')">{{ profile.phone ? "更换手机" : "去绑定" }}</button></div></div>
      <p class="muted hint">绑定手机可提升账号安全性。</p>
    </div>
    <div class="save"><button type="button" class="btn primary lg wide" :disabled="!dirty || saving" @click="save">保存修改</button>
      <span v-if="savedAt" class="ok"><VIcon name="check-circle" />已保存修改 {{ dateTime(savedAt) }}</span></div>
  </div>
</template>

<style scoped>
.t { margin: 0; font-size: 22px; }
.sub { margin: 8px 0 22px; color: var(--primary-text); opacity: .8; }
.avatar-row { display: flex; gap: 44px; padding: 0 44px 22px; border-bottom: 1px solid var(--border); }
.avatar-row p { margin: 8px 0 14px; }
.av { position: relative; }
.cam { position: absolute; right: 0; bottom: 4px; width: 36px; height: 36px; border-radius: 50%; border: 1px solid var(--border); background: var(--surface); display: grid; place-items: center; }
.outline { border-color: var(--accent); color: var(--primary-text); }
.rows { display: flex; flex-direction: column; gap: 20px; padding: 22px 44px; border-bottom: 1px solid var(--border); }
.bind { gap: 8px; border: 0; }
.r { display: grid; grid-template-columns: 168px 1fr; align-items: start; }
.r label { padding-top: 10px; font-size: 17px; font-weight: 600; }
.r p { margin: 8px 0 0; }
.w { width: 564px; }
.b { width: 414px; }
.ro { background: var(--surface-muted); border-color: transparent; }
.line { display: flex; align-items: center; gap: 40px; }
.st { display: inline-flex; gap: 8px; align-items: center; color: var(--muted); width: 96px; }
.st.ok, .ok { color: var(--primary-text); }
.ok { display: inline-flex; gap: 8px; align-items: center; color: var(--text-2); }
.hint { margin: 0 0 12px 168px; }
.save { display: flex; align-items: center; gap: 30px; padding-left: 212px; margin-top: 8px; }
.wide { min-width: 144px; height: 50px; }
.big :deep(.badge) { font-size: 14px; }
</style>
