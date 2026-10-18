<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, run } from "@/api";
import { askReason } from "@/components/ReasonDialog";

/** 支付通道：商户密钥只填环境变量名；开发沙箱仅本机可用，界面与订单均带开发标记。 */
interface Channel { channel: string; provider: string; status: string; merchantId: string | null; secretEnv: string | null; configJson: string | null }
const rows = ref<Channel[]>([]);
const editing = ref<Channel | null>(null);
const form = ref({ provider: "NONE", status: "DISABLED", merchantId: "", secretEnv: "", gateway: "", payTypes: ["alipay", "wxpay"] as string[],
  notifyBaseUrl: "", returnUrl: "" });
const PAY_TYPES = [["alipay", "支付宝"], ["wxpay", "微信支付"], ["qqpay", "QQ 钱包"]] as const;

async function load(): Promise<void> {
  rows.value = (await run(() => api.get<Channel[]>("/payment-channels"))) ?? [];
}
onMounted(load);

function edit(c: Channel): void {
  editing.value = c;
  let cfg: Record<string, unknown> = {};
  try { cfg = c.configJson ? JSON.parse(c.configJson) : {}; } catch { cfg = {}; }
  form.value = { provider: c.provider, status: c.status, merchantId: c.merchantId ?? "", secretEnv: c.secretEnv ?? "",
    gateway: typeof cfg.gateway === "string" ? cfg.gateway : "", payTypes: Array.isArray(cfg.payTypes) ? (cfg.payTypes as string[]) : ["alipay", "wxpay"],
    notifyBaseUrl: typeof cfg.notifyBaseUrl === "string" ? cfg.notifyBaseUrl : "", returnUrl: typeof cfg.returnUrl === "string" ? cfg.returnUrl : "" };
}

async function save(): Promise<void> {
  if (!editing.value) return;
  const reason = await askReason(`配置支付通道 ${editing.value.channel}`);
  if (!reason) return;
  const f = form.value;
  const next = await run(() => api.put<Channel[]>(`/payment-channels/${editing.value!.channel}`, { provider: f.provider, status: f.status,
    merchantId: f.merchantId || null, secretEnv: f.secretEnv || null,
    config: f.provider === "EPAY" ? { gateway: f.gateway.trim(), payTypes: f.payTypes, notifyBaseUrl: f.notifyBaseUrl.trim() || null, returnUrl: f.returnUrl.trim() || null } : null,
    reason }), "已保存");
  if (next) { rows.value = next; editing.value = null; }
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>支付通道</h2><el-button @click="load">刷新</el-button></div>
    <el-alert type="info" :closable="false" show-icon style="margin-bottom: 12px" title="易支付按通用 epay 协议接入：跳转支付、MD5 验签异步通知，并主动查询订单确认到账（本机无公网回调地址时依赖查询）。未启用时客户端的订阅与购买保持禁用。" />
    <el-table :data="rows" border>
      <el-table-column prop="channel" label="通道" width="140" />
      <el-table-column label="服务商" width="180"><template #default="{ row }"><span class="mono">{{ row.provider }}</span>
        <el-tag v-if="row.provider === 'DEV_SANDBOX'" size="small" type="warning" class="dev-tag">开发沙箱</el-tag></template></el-table-column>
      <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">{{ row.status }}</el-tag></template></el-table-column>
      <el-table-column label="商户号" prop="merchantId" />
      <el-table-column label="密钥变量"><template #default="{ row }"><span class="mono">{{ row.secretEnv ?? "—" }}</span></template></el-table-column>
      <el-table-column label="操作" width="90"><template #default="{ row }"><el-button link type="primary" @click="edit(row)">配置</el-button></template></el-table-column>
    </el-table>
    <el-dialog :model-value="editing !== null" title="支付通道" width="620px" @close="editing = null">
      <el-form label-width="110px">
        <el-form-item label="服务商"><el-select v-model="form.provider" style="width: 100%"><el-option value="NONE" label="未配置" /><el-option value="DEV_SANDBOX" label="本机开发沙箱" />
          <el-option value="EPAY" label="易支付（通用 epay 协议）" /></el-select></el-form-item>
        <template v-if="form.provider === 'EPAY'">
          <el-form-item label="网关地址"><el-input v-model="form.gateway" placeholder="https://pay.example.com/（submit.php 与 api.php 所在目录）" /></el-form-item>
          <el-form-item label="支付方式"><el-checkbox-group v-model="form.payTypes"><el-checkbox v-for="[v, l] in PAY_TYPES" :key="v" :value="v">{{ l }}</el-checkbox></el-checkbox-group></el-form-item>
          <el-form-item label="通知公网地址"><el-input v-model="form.notifyBaseUrl" placeholder="平台可访问的本服务地址；留空则仅靠主动查询确认到账" /></el-form-item>
          <el-form-item label="支付后返回页"><el-input v-model="form.returnUrl" placeholder="留空使用内置提示页" /></el-form-item>
        </template>
        <el-form-item label="状态"><el-select v-model="form.status" style="width: 100%"><el-option value="ACTIVE" label="启用" /><el-option value="DISABLED" label="停用" /></el-select></el-form-item>
        <el-form-item :label="form.provider === 'EPAY' ? '商户 ID（pid）' : '商户号'"><el-input v-model="form.merchantId" /></el-form-item>
        <el-form-item :label="form.provider === 'EPAY' ? '商户密钥变量' : '密钥环境变量'"><el-input v-model="form.secretEnv" placeholder="只填写变量名，如 EPAY_KEY；值写入 data\secrets\backend.env" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="editing = null">取消</el-button><el-button type="primary" @click="save">保存</el-button></template>
    </el-dialog>
  </div>
</template>
