<script setup lang="ts">
import { onMounted, ref } from "vue";
import { ElMessage } from "element-plus";
import { api, run, time } from "@/api";
import { askReason } from "@/components/ReasonDialog";

/** 登录注册方式、邮件／短信通道与验证码策略；开发信箱只在本机开发通道下有内容。 */
interface MethodRow { method: "PASSWORD" | "EMAIL" | "PHONE"; enabled: boolean }
interface ChannelRow { channel: "EMAIL" | "SMS"; provider: string; status: string; sender: string | null; secretEnv: string | null; configJson: string | null;
  lastTestAt: string | null; lastTestResult: string | null }
interface PolicyRow { codeLength: number; ttlSeconds: number; resendSeconds: number; maxAttempts: number }
interface AccessConfig { methods: MethodRow[]; channels: ChannelRow[]; policy: PolicyRow }
interface DevMail { id: number; channel: string; target: string; content: string; createdAt: string }

const LABEL: Record<string, string> = { PASSWORD: "账号密码注册", EMAIL: "邮箱验证码注册与登录", PHONE: "手机号验证码注册与登录" };
const tab = ref("methods");
const config = ref<AccessConfig | null>(null);
const mails = ref<DevMail[]>([]);
const editing = ref<ChannelRow | null>(null);
const channelForm = ref({ provider: "NONE", sender: "", secretEnv: "",
  host: "", port: 465, security: "SSL", username: "", fromName: "Vimix",
  url: "", method: "POST", contentType: "JSON", headers: "", body: "", successContains: "" });
const testTarget = ref<Record<string, string>>({ EMAIL: "", SMS: "" });
const SMS_EXAMPLE = '{"mobile":"{phone}","templateParam":{"code":"{code}"},"signName":"{sender}"}';
const policy = ref<PolicyRow>({ codeLength: 6, ttlSeconds: 300, resendSeconds: 60, maxAttempts: 5 });

async function load(): Promise<void> {
  config.value = await run(() => api.get<AccessConfig>("/access"));
  if (config.value) policy.value = { ...config.value.policy };
  mails.value = (await run(() => api.get<DevMail[]>("/dev-mailbox"))) ?? [];
}
onMounted(load);

async function toggleMethod(m: MethodRow): Promise<void> {
  const hint = m.method === "PASSWORD" ? "只停止新的账号密码注册，已有账号仍可用密码登录；请填写原因"
    : m.enabled ? "关闭后客户端将不再显示该验证码注册与登录方式（账号密码登录不受影响）；请填写原因" : "开放前请确认对应通道已测试通过；请填写原因";
  const reason = await askReason(`${m.enabled ? "关闭" : "开启"}${LABEL[m.method]}`, hint);
  if (!reason) return;
  const next = await run(() => api.post<AccessConfig>(`/access/methods/${m.method}`, { enabled: !m.enabled, reason }), "已更新");
  if (next) config.value = next;
}

function editChannel(c: ChannelRow): void {
  editing.value = c;
  let cfg: Record<string, unknown> = {};
  try { cfg = c.configJson ? JSON.parse(c.configJson) : {}; } catch { cfg = {}; }
  const str = (k: string, d = "") => (typeof cfg[k] === "string" ? (cfg[k] as string) : d);
  channelForm.value = { provider: c.provider, sender: c.sender ?? "", secretEnv: c.secretEnv ?? "",
    host: str("host"), port: typeof cfg.port === "number" ? cfg.port : 465, security: str("security", "SSL"), username: str("username"), fromName: str("fromName", "Vimix"),
    url: str("url"), method: str("method", "POST"), contentType: str("contentType", "JSON"),
    headers: cfg.headers ? Object.entries(cfg.headers as Record<string, string>).map(([k, v]) => `${k}: ${v}`).join("\n") : "",
    body: str("body"), successContains: str("successContains") };
}

function parseHeaders(text: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const line of text.split("\n")) {
    const i = line.indexOf(":");
    if (i > 0) out[line.slice(0, i).trim()] = line.slice(i + 1).trim();
  }
  return out;
}

async function saveChannel(): Promise<void> {
  if (!editing.value) return;
  const reason = await askReason(`配置${editing.value.channel === "EMAIL" ? "邮件" : "短信"}通道`, "保存后需重新测试通过才会启用");
  if (!reason) return;
  const f = channelForm.value;
  const channelConfig = f.provider === "SMTP" ? { host: f.host, port: f.port, security: f.security, username: f.username || null, fromName: f.fromName || null }
    : f.provider === "HTTP_SMS" ? { url: f.url, method: f.method, contentType: f.contentType, headers: parseHeaders(f.headers), body: f.body || null, successContains: f.successContains || null }
      : null;
  const next = await run(() => api.put<AccessConfig>(`/access/channels/${editing.value!.channel}`, { provider: f.provider, sender: f.sender || null,
    secretEnv: f.secretEnv || null, config: channelConfig, reason }), "已保存");
  if (next) { config.value = next; editing.value = null; }
}

async function testChannel(c: ChannelRow): Promise<void> {
  const target = testTarget.value[c.channel]?.trim() ?? "";
  if (c.provider !== "DEV_MAILBOX" && !target) {
    ElMessage.warning(c.channel === "EMAIL" ? "请先填写接收测试邮件的邮箱" : "请先填写接收测试短信的手机号");
    return;
  }
  const next = await run(() => api.post<AccessConfig>(`/access/channels/${c.channel}/test?target=${encodeURIComponent(target)}`), "测试已执行");
  if (next) config.value = next;
}

async function savePolicy(): Promise<void> {
  const reason = await askReason("修改验证码策略");
  if (!reason) return;
  const next = await run(() => api.put<AccessConfig>(`/access/policy?reason=${encodeURIComponent(reason)}`, policy.value), "已保存");
  if (next) config.value = next;
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>登录注册与通道</h2><el-button @click="load">刷新</el-button></div>
    <el-tabs v-model="tab">
      <el-tab-pane label="登录注册方式" name="methods">
        <el-table :data="config?.methods ?? []" border style="max-width: 640px">
          <el-table-column label="方式"><template #default="{ row }">{{ LABEL[row.method] }}</template></el-table-column>
          <el-table-column label="状态" width="120"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? "开放" : "关闭" }}</el-tag></template></el-table-column>
          <el-table-column label="操作" width="120"><template #default="{ row }"><el-button link type="primary" @click="toggleMethod(row)">{{ row.enabled ? "关闭" : "开放" }}</el-button></template></el-table-column>
        </el-table>
        <p class="muted">关闭邮箱／手机号后，客户端同时隐藏对应的验证码注册与验证码登录；账号密码登录始终保留（关闭“账号密码注册”只停止新注册）。邮箱／手机号需对应通道测试通过才可开放；登录只登录已有账号，不隐式注册。</p>
      </el-tab-pane>
      <el-tab-pane label="邮件与短信通道" name="channels">
        <el-table :data="config?.channels ?? []" border>
          <el-table-column label="通道" width="90"><template #default="{ row }">{{ row.channel === "EMAIL" ? "邮件" : "短信" }}</template></el-table-column>
          <el-table-column label="服务商" width="160"><template #default="{ row }"><span class="mono">{{ row.provider }}</span>
            <el-tag v-if="row.provider === 'DEV_MAILBOX'" size="small" type="warning" class="dev-tag">开发通道</el-tag></template></el-table-column>
          <el-table-column label="发件人／签名" prop="sender" />
          <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'VERIFIED' ? 'success' : 'info'" size="small">{{ row.status }}</el-tag></template></el-table-column>
          <el-table-column label="最近测试" min-width="200"><template #default="{ row }">{{ time(row.lastTestAt) }} <span class="muted">{{ row.lastTestResult ?? "" }}</span></template></el-table-column>
          <el-table-column label="测试目标" width="200"><template #default="{ row }"><el-input v-model="testTarget[row.channel]" size="small"
            :placeholder="row.channel === 'EMAIL' ? '接收测试的邮箱' : '接收测试的手机号'" :disabled="row.provider === 'DEV_MAILBOX'" /></template></el-table-column>
          <el-table-column label="操作" width="150"><template #default="{ row }">
            <el-button link type="primary" @click="editChannel(row)">配置</el-button><el-button link @click="testChannel(row)">测试</el-button></template></el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="验证码策略" name="policy">
        <el-form label-width="140px" style="max-width: 420px">
          <el-form-item label="验证码位数"><el-input-number v-model="policy.codeLength" :min="4" :max="8" /></el-form-item>
          <el-form-item label="有效期（秒）"><el-input-number v-model="policy.ttlSeconds" :min="60" :max="1800" /></el-form-item>
          <el-form-item label="重发间隔（秒）"><el-input-number v-model="policy.resendSeconds" :min="30" :max="600" /></el-form-item>
          <el-form-item label="最大尝试次数"><el-input-number v-model="policy.maxAttempts" :min="1" :max="10" /></el-form-item>
          <el-button type="primary" @click="savePolicy">保存策略</el-button>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="开发信箱" name="mailbox">
        <el-alert type="warning" :closable="false" title="仅本机开发通道：验证码写入此处，不代表真实送达。" style="margin-bottom: 10px" />
        <el-table :data="mails" border size="small">
          <el-table-column label="时间" width="170"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
          <el-table-column prop="channel" label="通道" width="80" />
          <el-table-column prop="target" label="目标" width="200" />
          <el-table-column prop="content" label="内容" />
        </el-table>
      </el-tab-pane>
    </el-tabs>
    <el-dialog :model-value="editing !== null" :title="`配置${editing?.channel === 'EMAIL' ? '邮件' : '短信'}通道`" width="640px" @close="editing = null">
      <el-form label-width="130px">
        <el-form-item label="服务商"><el-select v-model="channelForm.provider" style="width: 100%">
          <el-option value="NONE" label="未配置" /><el-option value="DEV_MAILBOX" label="本机开发信箱（仅 local）" />
          <el-option v-if="editing?.channel === 'EMAIL'" value="SMTP" label="SMTP 邮件（通用）" />
          <el-option v-if="editing?.channel === 'SMS'" value="HTTP_SMS" label="HTTP 短信网关（通用模板）" /></el-select></el-form-item>
        <template v-if="channelForm.provider === 'SMTP'">
          <el-form-item label="SMTP 服务器"><el-input v-model="channelForm.host" placeholder="smtp.qq.com / smtp.163.com / smtp.exmail.qq.com" /></el-form-item>
          <el-form-item label="端口与加密"><el-input-number v-model="channelForm.port" :min="1" :max="65535" />
            <el-select v-model="channelForm.security" style="width: 130px; margin-left: 8px"><el-option value="SSL" label="SSL/TLS" /><el-option value="STARTTLS" label="STARTTLS" /><el-option value="NONE" label="不加密" /></el-select></el-form-item>
          <el-form-item label="登录账号"><el-input v-model="channelForm.username" placeholder="通常为发件邮箱" /></el-form-item>
          <el-form-item label="发件邮箱"><el-input v-model="channelForm.sender" placeholder="noreply@example.com" /></el-form-item>
          <el-form-item label="发件人名称"><el-input v-model="channelForm.fromName" /></el-form-item>
          <el-form-item label="密码／授权码变量"><el-input v-model="channelForm.secretEnv" placeholder="如 SMTP_PASSWORD，值写入 data\secrets\backend.env" /></el-form-item>
        </template>
        <template v-else-if="channelForm.provider === 'HTTP_SMS'">
          <el-alert type="info" :closable="false" style="margin-bottom: 10px" title="占位符：{phone} 手机号、{code} 验证码、{content} 完整短信、{sender} 签名、{secret} 密钥值" />
          <el-form-item label="网关地址"><el-input v-model="channelForm.url" placeholder="https://sms.example.com/send" /></el-form-item>
          <el-form-item label="请求方式"><el-select v-model="channelForm.method" style="width: 110px"><el-option value="POST" label="POST" /><el-option value="GET" label="GET" /></el-select>
            <el-select v-model="channelForm.contentType" style="width: 150px; margin-left: 8px"><el-option value="JSON" label="JSON" /><el-option value="FORM" label="表单" /><el-option value="NONE" label="无请求体" /></el-select></el-form-item>
          <el-form-item label="请求头"><el-input v-model="channelForm.headers" type="textarea" :rows="2" placeholder="每行一个，如 Authorization: Bearer {secret}" /></el-form-item>
          <el-form-item label="请求体模板"><el-input v-model="channelForm.body" type="textarea" :rows="3" :placeholder="SMS_EXAMPLE" /></el-form-item>
          <el-form-item label="成功标识"><el-input v-model="channelForm.successContains" placeholder="响应包含此文字才算成功（留空只看 HTTP 2xx）" /></el-form-item>
          <el-form-item label="短信签名"><el-input v-model="channelForm.sender" /></el-form-item>
          <el-form-item label="密钥环境变量"><el-input v-model="channelForm.secretEnv" placeholder="如 SMS_API_KEY，值写入 data\secrets\backend.env" /></el-form-item>
        </template>
      </el-form>
      <template #footer><el-button @click="editing = null">取消</el-button><el-button type="primary" @click="saveChannel">保存</el-button></template>
    </el-dialog>
  </div>
</template>
