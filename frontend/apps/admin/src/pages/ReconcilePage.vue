<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, points, run, time } from "@/api";
import { askReason } from "@/components/ReasonDialog";

/**
 * 计费对账：usage 缺失／矛盾或媒体结果未知的计费单元保留预占等待处理。
 * 有证据（供应商账单、请求查询记录）时按原请求补录真实计量；没有证据时由平台承担，只结算已核实部分。不虚构 usage。
 */
interface Usage { id: number; businessRequestId: string; modelCode: string; protocol: string; uncachedInputTokens: number | null; outputTokens: number | null;
  cacheReadTokens: number | null; cacheWriteTokens: number | null; exactPoints: number | null; integrity: string; createdAt: string }
interface Media { id: number; unitKey: string; modelCode: string; unitPriceMicro: string; status: string }
interface Auth { id: number; userId: number; purpose: string; status: string; maxMicro: string; settledTextMicro: string; settledMediaMicro: string; isDev: boolean; createdAt: string }
interface Pending { authorization: Auth; usages: Usage[]; mediaUnits: Media[] }

const rows = ref<Pending[]>([]);
const target = ref<{ auth: Auth; usage: Usage } | null>(null);
const evidence = ref({ input: 0, output: 0, cacheRead: 0, cacheWrite: 0, evidence: "" });

async function load(): Promise<void> {
  rows.value = (await run(() => api.get<Pending[]>("/reconciliations"))) ?? [];
}
onMounted(load);

const pendingUsages = (p: Pending) => p.usages.filter((u) => u.integrity !== "COMPLETE" && u.integrity !== "WAIVED");
const unknownMedia = (p: Pending) => p.mediaUnits.filter((m) => m.status === "UNKNOWN");

function openEvidence(auth: Auth, usage: Usage): void {
  target.value = { auth, usage };
  evidence.value = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, evidence: "" };
}

async function submitEvidence(): Promise<void> {
  if (!target.value) return;
  const reason = await askReason("补录 usage", "请说明核对过程；补录值按原价格版本与协议映射结算");
  if (!reason) return;
  const e = evidence.value;
  const ok = await run(() => api.post(`/reconciliations/${target.value!.auth.id}/usages/${target.value!.usage.id}`,
    { input: e.input, output: e.output, cacheRead: e.cacheRead, cacheWrite: e.cacheWrite, evidence: e.evidence, reason }), "已补录并重新结算");
  if (ok) { target.value = null; void load(); }
}

async function waive(p: Pending): Promise<void> {
  const reason = await askReason(`计费单元 #${p.authorization.id} 由平台承担`,
    `将 ${pendingUsages(p).length} 条缺失用量与 ${unknownMedia(p).length} 个未知媒体记为平台承担，只结算已核实部分并释放其余预占。请填写原因`);
  if (!reason) return;
  if (await run(() => api.post(`/reconciliations/${p.authorization.id}/waive`, { reason }), "已处理")) void load();
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>计费对账</h2><el-button @click="load">刷新</el-button></div>
    <el-empty v-if="!rows.length" description="没有待对账的计费单元" />
    <el-card v-for="p in rows" :key="p.authorization.id" shadow="never" style="margin-bottom: 12px">
      <template #header>
        <div class="toolbar"><b>#{{ p.authorization.id }}</b><span>用户 {{ p.authorization.userId }}</span><el-tag size="small">{{ p.authorization.purpose }}</el-tag>
          <el-tag size="small" type="danger">{{ p.authorization.status }}</el-tag><el-tag v-if="p.authorization.isDev" size="small" type="warning">开发</el-tag>
          <span class="muted">上限 {{ points(p.authorization.maxMicro, 2) }} · 已结算 文本 {{ points(p.authorization.settledTextMicro) }} / 媒体 {{ points(p.authorization.settledMediaMicro) }} · {{ time(p.authorization.createdAt) }}</span>
          <span style="flex: 1" /><el-button type="warning" plain size="small" @click="waive(p)">无证据：平台承担</el-button></div>
      </template>
      <el-table :data="p.usages" size="small" border>
        <el-table-column label="请求" min-width="260"><template #default="{ row }"><span class="mono">{{ row.businessRequestId }}</span></template></el-table-column>
        <el-table-column prop="protocol" label="协议" width="150" />
        <el-table-column label="未缓存/输出/读/写" width="200"><template #default="{ row }">{{ row.uncachedInputTokens ?? "—" }} / {{ row.outputTokens ?? "—" }} / {{ row.cacheReadTokens ?? "—" }} / {{ row.cacheWriteTokens ?? "—" }}</template></el-table-column>
        <el-table-column label="精确积分" width="120"><template #default="{ row }">{{ row.exactPoints ?? "—" }}</template></el-table-column>
        <el-table-column label="完整性" width="100"><template #default="{ row }"><el-tag :type="row.integrity === 'COMPLETE' ? 'success' : row.integrity === 'WAIVED' ? 'info' : 'danger'" size="small">{{ row.integrity }}</el-tag></template></el-table-column>
        <el-table-column label="操作" width="110"><template #default="{ row }">
          <el-button v-if="row.integrity !== 'COMPLETE' && row.integrity !== 'WAIVED'" link type="primary" @click="openEvidence(p.authorization, row)">按证据补录</el-button></template></el-table-column>
      </el-table>
      <div v-if="unknownMedia(p).length" class="muted" style="margin-top: 8px">未知媒体结果：{{ unknownMedia(p).map((m) => m.unitKey).join("、") }}（需向供应商查询原任务；无证据时由平台承担）</div>
    </el-card>
    <el-dialog :model-value="target !== null" title="按证据补录 usage" width="520px" @close="target = null">
      <p class="muted mono">{{ target?.usage.businessRequestId }}</p>
      <el-form label-width="150px" size="small">
        <el-form-item label="输入 tokens（原始）"><el-input-number v-model="evidence.input" :min="0" /></el-form-item>
        <el-form-item label="输出 tokens"><el-input-number v-model="evidence.output" :min="0" /></el-form-item>
        <el-form-item label="缓存读取 tokens"><el-input-number v-model="evidence.cacheRead" :min="0" /></el-form-item>
        <el-form-item label="缓存写入 tokens"><el-input-number v-model="evidence.cacheWrite" :min="0" /></el-form-item>
        <el-form-item label="证据来源"><el-input v-model="evidence.evidence" type="textarea" :rows="3" placeholder="供应商账单行、请求 ID 查询结果等" /></el-form-item>
      </el-form>
      <p class="muted">按该模型协议映射归一化：OpenAI 类输入含缓存需拆分；Anthropic 输入不含缓存。原始值与协议矛盾时会被拒绝。</p>
      <template #footer><el-button @click="target = null">取消</el-button><el-button type="primary" :disabled="!evidence.evidence.trim()" @click="submitEvidence">补录</el-button></template>
    </el-dialog>
  </div>
</template>
