<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import { computed, onMounted, ref, watch } from "vue";
import type { FormInstance, FormRules } from "element-plus";
import { points, run, time } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { useAdmin } from "@/session";
import { listingApi } from "./listing/api";
import { useEditorClose } from "./listing/use-editor-close";
import { authorizationStatuses, integrityLabels, purposes } from "./listing/labels";
import type { Authorization, EvidenceDraft, Pending, UsageRow } from "./listing/types";
import UserDetailDialog from "@/modules/users/UserDetailDialog.vue";
import { useUserDetail } from "@/modules/users/use-user-detail";

const admin = useAdmin();
const userView = useUserDetail();
const page = ref(1);
const pageSize = ref(10);
const { data, loading, error, reload } = useResource(listingApi.reconciliations);
const visible = computed(() => (data.value ?? []).slice((page.value - 1) * pageSize.value, page.value * pageSize.value));
const target = ref<{ auth: Authorization; usage: UsageRow } | null>(null);
const evidenceForm = ref<FormInstance>();
const evidence = ref<EvidenceDraft>({ input: undefined, output: undefined, cacheRead: undefined, cacheWrite: undefined, evidence: "" });
const busy = ref(false);
watch(() => [data.value?.length ?? 0, pageSize.value] as const, ([count, size]) => { page.value = Math.min(page.value, Math.max(1, Math.ceil(count / size))); });
const { closeEditor, afterClosed } = useEditorClose(() => target.value !== null, () => busy.value,
  () => evidence.value.evidence !== "" || [evidence.value.input, evidence.value.output, evidence.value.cacheRead, evidence.value.cacheWrite].some((value) => value !== undefined),
  () => { target.value = null; });
const tokenRule = { required: true, validator: (_rule: unknown, value: unknown, callback: (error?: Error) => void) => callback(typeof value === "number" && Number.isSafeInteger(value) && value >= 0 ? undefined : new Error("请输入大于或等于 0 的整数")), trigger: "blur" };
const rules: FormRules<EvidenceDraft> = { input: [tokenRule], output: [tokenRule], cacheRead: [tokenRule], cacheWrite: [tokenRule], evidence: [{ required: true, whitespace: true, message: "请填写可以核验的证据来源", trigger: "blur" }] };
const pendingUsages = (p: Pending): UsageRow[] => p.usages.filter((u) => u.integrity !== "COMPLETE" && u.integrity !== "WAIVED");
const unknownMedia = (p: Pending): number => p.mediaUnits.filter((m) => m.status === "UNKNOWN").length;
function openEvidence(auth: Authorization, usage: UsageRow): void {
  if (busy.value) return;
  evidence.value = { input: undefined, output: undefined, cacheRead: undefined, cacheWrite: undefined, evidence: "" };
  target.value = { auth, usage };
  evidenceForm.value?.clearValidate();
}
onMounted(reload);

async function submitEvidence(): Promise<void> {
  const selected = target.value;
  if (!selected || busy.value || !await evidenceForm.value?.validate().catch(() => false)) return;
  busy.value = true;
  try {
    const reason = await askReason("按证据补录用量", "请说明核对过程；补录值按原价格版本与协议映射结算");
    if (!reason) return;
    const result = await run(() => listingApi.evidence(selected.auth.id, selected.usage.id, evidence.value, reason), "已补录并重新结算");
    if (result) { target.value = null; await reload(); }
  } finally { busy.value = false; }
}
async function waive(p: Pending): Promise<void> {
  if (busy.value) return;
  busy.value = true;
  try {
    const reason = await askReason("由平台承担待核费用",
      `将 ${pendingUsages(p).length} 条缺失用量与 ${unknownMedia(p)} 个未知媒体记为平台承担，只结算已核实部分并释放其余预占。此操作会影响结算，请填写原因`);
    if (!reason) return;
    if (await run(() => listingApi.waive(p.authorization.id, reason), "待核费用已由平台承担")) await reload();
  } finally { busy.value = false; }
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>计费对账</h2><el-button :loading="loading" :disabled="busy" @click="reload">刷新</el-button></div>
    <PageState :loading="loading && !data" :error="error" :empty="data?.length === 0" empty-text="没有待对账的计费单元" @retry="reload">
      <el-alert v-if="data?.length === 200" type="warning" :closable="false" show-icon title="当前展示最近 200 个待处理单元，处理后刷新以继续查看。" style="margin-bottom: 16px" />
      <el-card v-for="p in visible" :key="p.authorization.id" shadow="never" style="margin-bottom: 16px">
        <template #header>
          <div class="toolbar">
            <b>{{ purposes[p.authorization.purpose] ?? p.authorization.purpose }}</b>
            <el-tag type="danger">{{ authorizationStatuses[p.authorization.status] ?? "待核对" }}</el-tag>
            <el-tag v-if="p.authorization.isDev" type="warning">开发</el-tag>
            <span class="muted">{{ time(p.authorization.createdAt) }}</span>
            <el-button v-if="admin.can('users')" link type="primary" aria-haspopup="dialog" :disabled="busy || userView.busy.value" @click="userView.open(p.authorization.userId)">查看用户</el-button>
            <el-button type="warning" plain :loading="busy" @click="waive(p)">由平台承担</el-button>
          </div>
          <p class="muted">预占上限 {{ points(p.authorization.maxMicro, 2) }} 积分 · 文本已结算 {{ points(p.authorization.settledTextMicro) }} · 媒体已结算 {{ points(p.authorization.settledMediaMicro) }}</p>
        </template>
        <el-table :data="p.usages" border row-key="id" empty-text="暂无文本请求">
          <el-table-column type="selection" fixed="left" width="48" />
          <el-table-column label="业务请求号" min-width="240" show-overflow-tooltip><template #default="{ row }"><span class="mono">{{ row.businessRequestId }}</span></template></el-table-column>
          <el-table-column prop="modelCode" label="模型" min-width="150" />
          <el-table-column label="输入 / 输出 / 缓存读 / 写" min-width="220"><template #default="{ row }">{{ row.uncachedInputTokens ?? "—" }} / {{ row.outputTokens ?? "—" }} / {{ row.cacheReadTokens ?? "—" }} / {{ row.cacheWriteTokens ?? "—" }}</template></el-table-column>
          <el-table-column label="精确积分" width="130" align="right"><template #default="{ row }">{{ row.exactPoints ?? "—" }}</template></el-table-column>
          <el-table-column label="用量状态" width="130"><template #default="{ row }"><el-tag :type="row.integrity === 'COMPLETE' ? 'success' : row.integrity === 'WAIVED' ? 'info' : 'danger'">{{ integrityLabels[row.integrity] ?? "需核对" }}</el-tag></template></el-table-column>
          <el-table-column label="操作" fixed="right" width="130"><template #default="{ row }"><el-button v-if="row.integrity !== 'COMPLETE' && row.integrity !== 'WAIVED'" link type="primary" :disabled="busy" @click="openEvidence(p.authorization, row)">按证据补录</el-button><span v-else class="muted">已处理</span></template></el-table-column>
        </el-table>
        <el-alert v-if="unknownMedia(p)" type="warning" :closable="false" show-icon :title="'有 ' + unknownMedia(p) + ' 个媒体结果未知，请向供应商核验原任务；无证据时可由平台承担。'" style="margin-top: 12px" />
      </el-card>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.length ?? 0" :disabled="loading || busy" /></div>
    </PageState>
    <UserDetailDialog v-if="userView.selectedId.value !== null" :key="userView.selectedId.value" :user-id="userView.selectedId.value" @close="userView.close" @busy-change="userView.setBusy" />
    <el-dialog :model-value="target !== null" title="按证据补录用量" width="min(560px, calc(100vw - 32px))" :close-on-click-modal="!busy" :close-on-press-escape="!busy" :show-close="!busy" :before-close="closeEditor" @closed="afterClosed">
      <p class="muted mono">{{ target?.usage.businessRequestId }}</p>
      <el-form ref="evidenceForm" :model="evidence" :rules="rules" label-width="150px" :disabled="busy" status-icon>
        <el-form-item label="原始输入 token" prop="input"><el-input-number v-model="evidence.input" :min="0" :max="Number.MAX_SAFE_INTEGER" :precision="0" /></el-form-item>
        <el-form-item label="输出 token" prop="output"><el-input-number v-model="evidence.output" :min="0" :max="Number.MAX_SAFE_INTEGER" :precision="0" /></el-form-item>
        <el-form-item label="缓存读取 token" prop="cacheRead"><el-input-number v-model="evidence.cacheRead" :min="0" :max="Number.MAX_SAFE_INTEGER" :precision="0" /></el-form-item>
        <el-form-item label="缓存写入 token" prop="cacheWrite"><el-input-number v-model="evidence.cacheWrite" :min="0" :max="Number.MAX_SAFE_INTEGER" :precision="0" /></el-form-item>
        <el-form-item label="证据来源" prop="evidence"><el-input v-model="evidence.evidence" type="textarea" :rows="3" maxlength="2000" show-word-limit placeholder="供应商账单行、业务请求号查询结果等" /></el-form-item>
      </el-form>
      <p class="muted">请据实填写，包括数值为 0 的字段。OpenAI 类输入包含缓存；Anthropic 输入不含缓存，系统将按原协议核验并归一化。</p>
      <template #footer><el-button :disabled="busy" @click="closeEditor">取消</el-button><el-button type="primary" :loading="busy" @click="submitEvidence">补录并结算</el-button></template>
    </el-dialog>
  </div>
</template>
