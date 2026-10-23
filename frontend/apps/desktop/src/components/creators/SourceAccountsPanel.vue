<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { sourceAccountApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useToast } from "@/stores/toast";
import type { SourceAccount, SourceAccountPool, SourceAccountPolicy } from "@/types/content";
import { dateTime } from "@/utils/format";

const toast = useToast();
const pool = ref<SourceAccountPool | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);
const strategy = ref<SourceAccountPolicy["strategy"]>("ROUND_ROBIN");
const preferred = ref<number | null>(null);
const saving = ref(false);
const pending = ref<Set<number>>(new Set());
const loginAccountId = ref<number | null>(null);
const addOpen = ref(false);
const newLabel = ref("");
const method = ref<"scan" | "password">("scan");
const creating = ref(false);
const editing = ref<SourceAccount | null>(null);
const editLabel = ref("");
const desktop = Boolean(window.vimixDesktop);
const needsAttention = computed(() => pool.value?.accounts.filter(a => ["NEEDS_RELOGIN", "NEEDS_VERIFY", "COOLDOWN"].includes(a.status)).length ?? 0);
const dirtyPolicy = computed(() => pool.value && (strategy.value !== pool.value.policy.strategy || (strategy.value === "FIXED" && preferred.value !== pool.value.policy.preferredAccountId)));
const labels: Record<SourceAccount["status"], string> = { PENDING: "待登录", CONNECTED: "已连接", NEEDS_RELOGIN: "登录已过期", NEEDS_VERIFY: "需要验证", COOLDOWN: "请求受限" };
let timer: ReturnType<typeof setTimeout> | null = null;
let active = true;
let disposed = false;
function schedule(): void {
  if (timer) clearTimeout(timer);
  if (!active || disposed) return;
  timer = setTimeout(async () => { try { await load(false); } finally { schedule(); } }, 5000);
}
async function load(resetPolicy = true): Promise<void> {
  try {
    const result = await sourceAccountApi.list();
    if (disposed) return;
    pool.value = result;
    if (resetPolicy) { strategy.value = result.policy.strategy; preferred.value = result.policy.preferredAccountId; }
    loadError.value = null;
  } catch (e) { loadError.value = errorMessage(e); }
  finally { loading.value = false; }
}
onMounted(async () => { await load(); schedule(); });
onActivated(() => { active = true; void load(); schedule(); });
onDeactivated(() => { active = false; if (timer) clearTimeout(timer); });
onBeforeUnmount(() => { active = false; disposed = true; if (timer) clearTimeout(timer); });

async function run(id: number, action: () => Promise<unknown>): Promise<void> {
  pending.value = new Set([...pending.value, id]);
  try { await action(); } catch (e) { toast.error(errorMessage(e)); }
  finally { const next = new Set(pending.value); next.delete(id); pending.value = next; await load(false); }
}
async function login(account: SourceAccount, mode: "login" | "verify" = "login"): Promise<void> {
  const token = getToken();
  if (!window.vimixDesktop || !token) { toast.error("请在 Vimix 桌面客户端中打开抖音官方登录窗口"); return; }
  loginAccountId.value = account.id;
  try {
    const result = await window.vimixDesktop.connectDouyin(token, { accountId: account.id, mode, method: method.value });
    if (result.ok) toast.success("抖音会话已保存，后续采集将按当前策略选择账号");
    else toast.error(result.message ?? "未完成登录");
  } catch (e) { toast.error(errorMessage(e)); }
  finally { loginAccountId.value = null; await load(false); }
}
async function add(): Promise<void> {
  creating.value = true;
  try {
    const account = await sourceAccountApi.create(newLabel.value.trim());
    addOpen.value = false;
    newLabel.value = "";
    await load(false);
    if (desktop) await login(account);
    else toast.success("账号已添加，请在桌面客户端打开此账号的登录窗口");
  } catch (e) { toast.error(errorMessage(e)); }
  finally { creating.value = false; }
}
async function savePolicy(): Promise<void> {
  saving.value = true;
  try {
    const updated = await sourceAccountApi.policy(strategy.value, strategy.value === "FIXED" ? preferred.value : null);
    if (pool.value) pool.value.policy = updated;
    toast.success("采集账号策略已更新");
  } catch (e) { toast.error(errorMessage(e)); }
  finally { saving.value = false; }
}
async function remove(account: SourceAccount): Promise<void> {
  if (!window.confirm(`移除“${account.label}”的登录信息？已收录的视频、评论和抖音账号内容会保留。`)) return;
  await run(account.id, async () => {
    const token = getToken();
    if (window.vimixDesktop && token) {
      const result = await window.vimixDesktop.disconnectDouyin(token, account.id);
      if (!result.ok) throw new Error(result.message || "移除失败");
    } else await sourceAccountApi.remove(account.id);
    toast.success("已移除账号登录信息");
  });
  await load();
}
async function saveLabel(): Promise<void> {
  const account = editing.value;
  if (!account || !editLabel.value.trim()) return;
  await run(account.id, async () => { await sourceAccountApi.edit(account.id, editLabel.value.trim(), account.enabled); editing.value = null; });
}
async function checkLogin(account: SourceAccount): Promise<void> {
  await run(account.id, async () => { await sourceAccountApi.check(account.id); toast.success("登录会话检查通过"); });
}
async function toggleEnabled(account: SourceAccount): Promise<void> {
  await run(account.id, () => sourceAccountApi.edit(account.id, account.label, !account.enabled));
}
async function copyVerification(account: SourceAccount): Promise<void> {
  if (!account.verificationUrl) return;
  try { await navigator.clipboard.writeText(account.verificationUrl); toast.success("官方验证链接已复制，请本人完成验证"); }
  catch { toast.error("复制失败，可点击打开官方验证页面"); }
}
</script>

<template>
  <div class="account-panel">
    <PageHeader title="抖音账号管理" description="连接自己的抖音账号，用于获取博主作品、视频和评论。"><button type="button" class="btn primary" :disabled="creating" @click="addOpen = true"><VIcon name="plus" :size="16" />添加账号</button></PageHeader>
    <div class="overview" aria-label="账号概况"><div><span class="muted">全部账号</span><strong>{{ pool?.accounts.length ?? 0 }}</strong></div><div><span class="muted">可用于采集</span><strong class="green">{{ pool?.availableCount ?? 0 }}</strong></div><div><span class="muted">待处理</span><strong>{{ needsAttention }}</strong></div></div>
    <section class="policy card"><div class="policy-title"><VIcon name="refresh" /><div><h2>采集账号分配</h2><p class="muted">新任务按策略分配账号，同一次分页保持同一登录会话。</p></div></div>
      <div class="policy-form"><label>使用方式<select v-model="strategy" class="input" aria-label="采集账号使用方式"><option value="ROUND_ROBIN">自动轮流使用可用账号</option><option value="FIXED">固定使用一个账号</option></select></label>
        <label v-if="strategy === 'FIXED'">采集账号<select v-model="preferred" class="input" aria-label="固定采集账号"><option :value="null">请选择账号</option><option v-for="a in pool?.accounts ?? []" :key="a.id" :value="a.id">{{ a.label }} · {{ labels[a.status] }}</option></select></label>
        <button type="button" class="btn" :disabled="saving || !dirtyPolicy || (strategy === 'FIXED' && !preferred)" @click="savePolicy">{{ saving ? '保存中…' : '保存设置' }}</button></div>
      <p class="policy-note muted">待登录、已停用和需要验证的账号不参与分配。没有登录账号时沿用访客身份；遇到安全验证或请求受限时暂停采集，并在下方提示处理。</p>
      <p v-if="pool?.policy.pausedUntil && new Date(pool.policy.pausedUntil).getTime() > Date.now()" class="notice">请求过于频繁，采集暂缓至 {{ dateTime(pool.policy.pausedUntil) }}。请稍后检查账号登录状态。</p>
    </section>
    <div class="list-head"><h2>已添加的账号</h2><button type="button" class="link-btn muted" @click="load(false)"><VIcon name="refresh" :size="16" />刷新状态</button></div>
    <ContentTransition :view-key="loading ? 'loading' : 'ready'">
      <p v-if="loadError" class="notice" role="alert">{{ loadError }}</p>
    <div v-if="loading" class="skeleton" style="height: 150px" />
    <div v-else-if="!pool?.accounts.length" class="empty card"><span class="empty-icon"><VIcon name="user" :size="32" /></span><h3>添加第一个抖音账号</h3><p class="muted">在官方窗口扫码登录，或选择账号密码登录。</p><button type="button" class="btn soft" @click="addOpen = true">添加并登录</button></div>
    <div v-else class="accounts">
      <article v-for="a in pool.accounts" :key="a.id" class="account card" :class="{ disabled: !a.enabled }">
        <div class="account-main"><span class="account-icon"><VIcon name="user" :size="26" /></span><div class="identity"><div class="name-row"><h3>{{ a.label }}</h3><span class="state" :class="a.enabled ? a.status.toLowerCase() : 'off'">{{ a.enabled ? labels[a.status] : '已停用' }}</span></div><p class="muted">{{ a.lastUsedAt ? `最近采集 ${dateTime(a.lastUsedAt)}` : '尚未用于采集' }}<span v-if="a.verifiedAt"> · 最近登录 {{ dateTime(a.verifiedAt) }}</span></p></div>
          <button type="button" class="link-btn muted" :disabled="pending.has(a.id) || loginAccountId === a.id" @click="editing = a; editLabel = a.label">修改备注</button></div>
        <p v-if="a.lastError" class="account-message" role="status"><VIcon name="info" :size="16" />{{ a.lastError }}</p>
        <p v-if="loginAccountId === a.id" class="account-message">官方登录窗口已打开，请完成登录或验证后关闭窗口。</p>
        <div class="account-actions">
          <button v-if="a.status === 'NEEDS_VERIFY'" type="button" class="btn primary sm" :disabled="loginAccountId !== null" @click="login(a, 'verify')"><VIcon name="shield" :size="16" />{{ a.verificationUrl ? '打开官方验证' : '打开抖音完成验证' }}</button>
          <button v-else type="button" class="btn soft sm" :disabled="loginAccountId !== null" @click="login(a)">{{ a.status === 'PENDING' ? '打开登录窗口' : '重新登录' }}</button>
          <button v-if="a.verificationUrl" type="button" class="btn sm" @click="copyVerification(a)"><VIcon name="link" :size="15" />复制验证链接</button>
          <button v-if="a.status !== 'PENDING'" type="button" class="btn sm" :disabled="pending.has(a.id) || loginAccountId === a.id" @click="checkLogin(a)">{{ pending.has(a.id) ? '处理中…' : '检查登录' }}</button>
          <span class="grow" />
          <button type="button" class="link-btn muted" :disabled="pending.has(a.id) || loginAccountId === a.id" @click="toggleEnabled(a)">{{ a.enabled ? '停用' : '启用' }}</button>
          <button type="button" class="link-btn danger" :disabled="pending.has(a.id) || loginAccountId === a.id" @click="remove(a)">移除</button>
        </div>
      </article>
    </div>
    </ContentTransition>
    <p class="login-help muted"><VIcon name="shield" :size="16" />密码、验证码和人脸验证均在抖音官方页面完成。不同账号使用独立登录窗口；Vimix 加密保存登录会话。</p>
    <ModalDialog :open="addOpen" title="添加抖音账号" :width="500" @close="addOpen = false">
      <form class="add-form" @submit.prevent="add"><label>账号备注<input v-model="newLabel" class="input" maxlength="64" placeholder="例如：日常账号、工作账号" aria-label="抖音账号备注" /></label>
        <fieldset><legend>登录方式</legend><label><input v-model="method" type="radio" value="scan" />扫码登录</label><label><input v-model="method" type="radio" value="password" />账号密码登录</label></fieldset>
        <p class="muted">将在抖音官方登录框中完成登录。可在官方页面切换扫码、账号密码或验证码方式；完成后关闭窗口即可保存会话。</p>
        <p v-if="!desktop" class="notice">当前为浏览器预览。可以添加和管理账号，登录操作需要在 Vimix 桌面客户端完成。</p>
        <button type="submit" class="btn primary lg full" :disabled="creating">{{ creating ? '打开中…' : desktop ? '添加并打开抖音登录' : '添加账号' }}</button>
      </form>
    </ModalDialog>
    <ModalDialog :open="Boolean(editing)" title="修改账号备注" :width="440" @close="editing = null"><form class="add-form" @submit.prevent="saveLabel"><input v-model="editLabel" class="input" maxlength="64" aria-label="账号备注" /><button type="submit" class="btn primary" :disabled="!editLabel.trim() || Boolean(editing && pending.has(editing.id))">保存备注</button></form></ModalDialog>
  </div>
</template>

<style scoped>
h2 { margin: 0; font-size: 17px; } h3 { margin: 0; font-size: 17px; } .card { box-shadow: none; }
.overview { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin-bottom: 20px; }
.overview > div { display: flex; align-items: center; gap: 16px; padding: 18px 22px; border: 1px solid var(--border); background: var(--surface); border-radius: 12px; }
.overview span { font-size: 13px; } .overview strong { margin-left: auto; font-size: 28px; } .green { color: var(--primary-text); }
.policy { padding: 22px; margin-bottom: 24px; background: var(--surface-soft); }
.policy-title { display: flex; gap: 12px; align-items: flex-start; } .policy-title > svg { margin-top: 2px; color: var(--primary-text); }
.policy-title p { margin: 6px 0 0; font-size: 13px; } .policy-form { display: flex; align-items: flex-end; flex-wrap: wrap; gap: 12px; margin-top: 20px; }
.policy-form label, .add-form > label { display: flex; flex-direction: column; gap: 8px; font-size: 13px; } .policy-form select { min-width: 250px; height: 40px; }
.policy-note { margin: 14px 0 0; font-size: 12px; line-height: 1.7; } .notice { margin: 12px 0 0; padding: 10px 12px; border-radius: 8px; background: var(--warning-soft); color: var(--warning); font-size: 13px; line-height: 1.65; }
.list-head { display: flex; justify-content: space-between; margin-bottom: 14px; } .empty { min-height: 260px; padding: 30px; gap: 10px; } .empty p { margin: 0 0 8px; font-size: 14px; }
.empty-icon, .account-icon { background: var(--primary-soft); color: var(--primary-text); border-radius: 14px; display: grid; place-items: center; flex: none; }
.empty-icon { width: 60px; height: 60px; margin-bottom: 4px; } .account-icon { width: 50px; height: 50px; }
.accounts { display: grid; gap: 12px; } .account { padding: 20px; } .account.disabled { background: var(--surface-soft); } .account-main { display: flex; align-items: center; gap: 14px; }
.identity { flex: 1; min-width: 0; } .name-row { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; } .identity h3 { overflow-wrap: anywhere; } .identity p { margin: 6px 0 0; font-size: 12px; line-height: 1.6; }
.state { padding: 3px 9px; border-radius: 5px; font-size: 12px; background: var(--surface-muted); color: var(--muted); white-space: nowrap; }
.state.connected { background: var(--primary-soft); color: var(--primary-text); } .state.needs_verify, .state.cooldown, .state.needs_relogin { color: var(--warning); background: var(--warning-soft); }
.account-message { display: flex; align-items: flex-start; gap: 7px; margin: 14px 0 0; font-size: 13px; color: var(--warning); line-height: 1.65; } .account-message svg { flex: none; margin-top: 3px; }
.account-actions { display: flex; flex-wrap: wrap; gap: 14px; align-items: center; margin-top: 18px; padding-top: 14px; border-top: 1px solid var(--border); }
.account-actions .link-btn, .account-main .link-btn { font-size: 13px; } .login-help { display: flex; gap: 8px; align-items: flex-start; font-size: 12px; line-height: 1.7; margin: 18px 0 0; }
.login-help svg { margin-top: 2px; flex: none; } .add-form { display: grid; gap: 20px; padding: 6px 0; } .add-form p { margin: 0; font-size: 13px; line-height: 1.7; }
fieldset { border: 0; padding: 0; margin: 0; display: flex; flex-wrap: wrap; gap: 22px; } legend { font-size: 13px; margin-bottom: 10px; } fieldset label { display: flex; align-items: center; gap: 6px; font-size: 14px; } input[type=radio] { accent-color: var(--primary); }
.full { width: 100%; } .danger { color: var(--danger); }
@media(max-width:1350px) { .overview > div { padding: 16px; gap: 10px; } .overview { gap: 8px; } }
</style>
