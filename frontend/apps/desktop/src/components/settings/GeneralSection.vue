<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { accountApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useTheme } from "@/stores/theme";
import type { UserSetting } from "@/types/api";
import { fileSize, setDisplayZone } from "@/utils/format";

/** UI-21：下载位置、通知与显示时区保存到账号设置；本地缓存只清理客户端临时文件，不影响素材与作品。 */
const session = useSession();
const toast = useToast();
const theme = useTheme();
const isDark = computed({
  get: () => theme.isDark,
  set: (enabled: boolean) => {
    if (!theme.setDark(enabled)) toast.error("主题已切换，但本机存储不可用，重启后可能无法保留。");
  },
});
const form = ref<UserSetting>({ displayTimezone: null, downloadDir: null, notifyInApp: true, notifyEmail: false, notifySms: false, cacheLimitMb: 2048 });
const defaultDir = ref("");
const cacheBytes = ref<number | null>(null);
const saved = ref(false);
const saving = ref(false);
const desktop = window.vimixDesktop;
const ZONES = [
  { value: null, label: "北京时间（默认）" }, { value: "Asia/Hong_Kong", label: "香港" }, { value: "Asia/Tokyo", label: "东京" },
  { value: "Asia/Singapore", label: "新加坡" }, { value: "Europe/London", label: "伦敦" }, { value: "America/Los_Angeles", label: "洛杉矶" },
  { value: "America/New_York", label: "纽约" }, { value: "UTC", label: "协调世界时 UTC" },
];
const canEmail = computed(() => !!session.profile?.emailVerified);
const canSms = computed(() => !!session.profile?.phoneVerified);

onMounted(async () => {
  try {
    form.value = { ...(session.settings ?? await accountApi.settings()) };
    if (desktop) {
      defaultDir.value = await desktop.defaultDownloadDir();
      cacheBytes.value = await desktop.cacheSize();
    }
  } catch (e) {
    toast.error(errorMessage(e));
  }
});

async function chooseDir(): Promise<void> {
  const dir = await desktop?.chooseDirectory(form.value.downloadDir ?? defaultDir.value);
  if (dir) form.value.downloadDir = dir;
}

async function clearCache(): Promise<void> {
  if (!desktop) return;
  cacheBytes.value = await desktop.clearCache();
  toast.success("缓存已清理");
}

async function save(): Promise<void> {
  saving.value = true;
  try {
    session.settings = await accountApi.saveSettings(form.value);
    setDisplayZone(session.settings.displayTimezone ?? session.profile?.displayTimezone);
    saved.value = true;
    if (form.value.notifyInApp && "Notification" in window && Notification.permission === "default") void Notification.requestPermission();
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <div>
    <h2 class="t">通用</h2><p class="sub">管理应用的常规设置，让创作体验更符合你的使用习惯。</p>
    <div class="row">
      <div class="l wide"><strong id="dark-mode-label">深色模式</strong><p class="muted">立即生效，保存在当前设备。</p></div>
      <label class="sw"><input v-model="isDark" type="checkbox" role="switch" aria-labelledby="dark-mode-label" :aria-checked="isDark" /><span class="track" /><em>{{ isDark ? "已开启" : "已关闭" }}</em></label>
    </div>
    <div class="row">
      <div class="l"><strong>下载位置</strong></div>
      <div class="c"><div class="path"><VIcon name="folder" /><span class="ellipsis">{{ form.downloadDir || "默认下载目录" }}</span></div>
        <p class="muted ellipsis" :title="form.downloadDir || defaultDir">用于保存从平台下载的素材、生成的视频等文件。<template v-if="!form.downloadDir && defaultDir">当前：{{ defaultDir }}</template></p></div>
      <div class="a"><button type="button" class="btn lg" :disabled="!desktop" @click="chooseDir">选择文件夹</button>
        <button v-if="form.downloadDir" type="button" class="link-btn muted" @click="form.downloadDir = null">恢复默认</button></div>
    </div>
    <div class="row">
      <div class="l wide"><strong>站内与桌面通知</strong><p class="muted">接收任务完成、到期提醒、到账等通知，<br />及时了解创作进度。</p></div>
      <label class="sw"><input v-model="form.notifyInApp" type="checkbox" /><span class="track" /><em>{{ form.notifyInApp ? "已开启" : "已关闭" }}</em></label>
    </div>
    <div class="row">
      <div class="l wide"><strong>完成任务提醒</strong><p class="muted">视频生成、素材处理等任务完成或作品即将到期时，<br />通过已绑定的邮箱／手机提醒我。</p></div>
      <div class="multi">
        <label class="sw" :class="{ off: !canEmail }" :title="canEmail ? '' : '请先在账号安全中绑定邮箱'"><input v-model="form.notifyEmail" type="checkbox" :disabled="!canEmail" /><span class="track" /><em>邮箱</em></label>
        <label class="sw" :class="{ off: !canSms }" :title="canSms ? '' : '请先在账号安全中绑定手机'"><input v-model="form.notifySms" type="checkbox" :disabled="!canSms" /><span class="track" /><em>短信</em></label>
      </div>
    </div>
    <div class="row">
      <div class="l wide"><strong>显示时区</strong><p class="muted">影响所有时间的显示；结算与期限以服务端时间为准。</p></div>
      <select v-model="form.displayTimezone" class="input zone" aria-label="显示时区"><option v-for="z in ZONES" :key="String(z.value)" :value="z.value">{{ z.label }}</option></select>
    </div>
    <div class="row">
      <div class="l wide"><strong>本地缓存</strong><p class="muted">清理应用产生的临时缓存文件，<br />不会删除永久素材或已保存作品。</p></div>
      <div class="cache"><span class="pill">{{ cacheBytes === null ? "—" : `${fileSize(cacheBytes)} 可清理缓存` }}</span>
        <button type="button" class="btn lg" :disabled="!desktop || !cacheBytes" @click="clearCache">清理缓存</button></div>
    </div>
    <div class="save"><button type="button" class="btn primary lg big" :disabled="saving" @click="save">保存设置</button>
      <span class="muted"><VIcon name="check-circle" class="ok" />{{ saved ? "设置已保存到账号" : "设置将保存到你的账号" }}</span></div>
  </div>
</template>

<style scoped>
.t { margin: 0; font-size: 28px; }
.sub { margin: 6px 0 14px; color: var(--primary-text); opacity: .8; }
.row { display: flex; align-items: center; gap: 20px; padding: 16px 26px; border-top: 1px solid var(--border); }
.l { width: 196px; flex: none; align-self: flex-start; padding-top: 8px; }
.l.wide { width: auto; flex: 1; }
.l strong { font-size: 18px; }
.l p { margin: 10px 0 0; line-height: 1.7; }
.c { flex: 1; min-width: 0; }
.c p { margin: 10px 0 0; }
.path { display: flex; align-items: center; gap: 12px; height: 52px; padding: 0 18px; border-radius: 8px; background: var(--surface-muted); }
.a { display: flex; flex-direction: column; gap: 6px; align-items: center; }
.a .btn { width: 152px; height: 50px; }
.sw { display: inline-flex; align-items: center; gap: 14px; cursor: pointer; }
.sw input { position: absolute; opacity: 0; width: 0; height: 0; }
.track { width: 64px; height: 36px; border-radius: 99px; background: var(--switch-track); position: relative; transition: background .15s; }
.track::after { content: ""; position: absolute; top: 4px; left: 4px; width: 28px; height: 28px; border-radius: 50%; background: var(--switch-thumb); transition: transform .15s; }
.sw input:checked + .track { background: var(--primary); }
.sw input:checked + .track::after { transform: translateX(28px); background: var(--on-primary); }
.sw input:focus-visible + .track { outline: 2px solid var(--accent); outline-offset: 2px; }
.sw em { font-style: normal; color: var(--primary-text); min-width: 52px; }
.sw.off { opacity: .5; cursor: not-allowed; }
.multi { display: flex; gap: 24px; }
.zone { width: 260px; }
.cache { display: flex; gap: 34px; align-items: center; }
.pill { display: inline-flex; align-items: center; height: 52px; min-width: 258px; padding: 0 18px; background: var(--surface-muted); border-radius: 8px; }
.cache .btn { width: 152px; height: 50px; }
.save { display: flex; flex-direction: column; align-items: center; gap: 10px; padding-top: 18px; border-top: 1px solid var(--border); }
.big { width: 250px; height: 54px; font-size: 17px; }
.save span { display: inline-flex; gap: 8px; align-items: center; }
.ok { color: var(--primary-text); }
</style>
