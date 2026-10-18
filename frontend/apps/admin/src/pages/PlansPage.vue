<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, bytes, money, points, run } from "@/api";
import { askReason } from "@/components/ReasonDialog";

/** 会员套餐：修改即发布新版本（已购权益按购买时版本快照，不追溯）。 */
interface PlanVersion {
  id: number; planId: number; planCode: string; planName: string; levelRank: number; isBase: boolean; badgeColor: string | null;
  versionNo: number; priceMinor: number; currency: string; periodDays: number; creatorLimit: number; assetImageLimit: number;
  assetVideoLimit: number; assetAudioLimit: number; assetTextLimit: number; maxImageBytes: number; maxVideoBytes: number;
  maxAudioBytes: number; maxVideoSeconds: number; maxAudioSeconds: number; storageBytes: number; workRetentionDays: number | null;
  workPermanent: boolean; recoveryDays: number; cycleGrantMicro: string; purchasable: boolean; enabled: boolean;
}
const MB = 1024 * 1024;
const plans = ref<PlanVersion[]>([]);
const open = ref(false);
const form = ref<Record<string, unknown>>({});

async function load(): Promise<void> {
  plans.value = (await run(() => api.get<PlanVersion[]>("/plans"))) ?? [];
}
onMounted(load);

function edit(p: PlanVersion | null): void {
  form.value = p ? {
    planId: p.planId, code: p.planCode, name: p.planName, levelRank: p.levelRank, badgeColor: p.badgeColor, priceYuan: p.priceMinor / 100,
    currency: p.currency, periodDays: p.periodDays, creatorLimit: p.creatorLimit, assetImageLimit: p.assetImageLimit,
    assetVideoLimit: p.assetVideoLimit, assetAudioLimit: p.assetAudioLimit, assetTextLimit: p.assetTextLimit,
    maxImageMb: p.maxImageBytes / MB, maxVideoMb: p.maxVideoBytes / MB, maxAudioMb: p.maxAudioBytes / MB,
    maxVideoSeconds: p.maxVideoSeconds, maxAudioSeconds: p.maxAudioSeconds, storageGb: p.storageBytes / MB / 1024,
    workRetentionDays: p.workRetentionDays ?? 7, workPermanent: p.workPermanent, recoveryDays: p.recoveryDays,
    cycleGrantPoints: Number(p.cycleGrantMicro) / 1_000_000, purchasable: p.purchasable,
  } : { planId: null, code: "", name: "", levelRank: 10, badgeColor: "#c98a12", priceYuan: 0, currency: "CNY", periodDays: 30,
    creatorLimit: 10, assetImageLimit: 200, assetVideoLimit: 50, assetAudioLimit: 50, assetTextLimit: 200, maxImageMb: 20,
    maxVideoMb: 500, maxAudioMb: 50, maxVideoSeconds: 300, maxAudioSeconds: 600, storageGb: 10, workRetentionDays: 30,
    workPermanent: false, recoveryDays: 30, cycleGrantPoints: 1000, purchasable: true };
  open.value = true;
}

async function save(): Promise<void> {
  const f = form.value as Record<string, number | string | boolean | null>;
  const reason = await askReason(f.planId ? `发布「${f.name}」新版本` : "新建套餐");
  if (!reason) return;
  const body = { planId: f.planId, code: f.code, name: f.name, levelRank: f.levelRank, badgeColor: f.badgeColor,
    priceMinor: Math.round(Number(f.priceYuan) * 100), currency: f.currency, periodDays: f.periodDays, creatorLimit: f.creatorLimit,
    assetImageLimit: f.assetImageLimit, assetVideoLimit: f.assetVideoLimit, assetAudioLimit: f.assetAudioLimit, assetTextLimit: f.assetTextLimit,
    maxImageBytes: Math.round(Number(f.maxImageMb) * MB), maxVideoBytes: Math.round(Number(f.maxVideoMb) * MB), maxAudioBytes: Math.round(Number(f.maxAudioMb) * MB),
    maxVideoSeconds: f.maxVideoSeconds, maxAudioSeconds: f.maxAudioSeconds, storageBytes: Math.round(Number(f.storageGb) * 1024 * MB),
    workRetentionDays: f.workPermanent ? null : f.workRetentionDays, workPermanent: f.workPermanent, recoveryDays: f.recoveryDays,
    cycleGrantPoints: Math.round(Number(f.cycleGrantPoints)), purchasable: f.purchasable, reason };
  if (await run(() => api.post("/plans", body), "已发布新版本")) { open.value = false; void load(); }
}

async function toggle(p: PlanVersion): Promise<void> {
  const reason = await askReason(p.enabled ? `停售 ${p.planName} v${p.versionNo}` : `启用 ${p.planName} v${p.versionNo}`);
  if (!reason) return;
  if (await run(() => api.post(`/plan-versions/${p.id}/enabled`, { enabled: !p.enabled, reason }), "已更新") !== null) void load();
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>会员套餐</h2><el-button type="primary" @click="edit(null)">新建套餐</el-button></div>
    <el-table :data="plans" border>
      <el-table-column label="套餐" min-width="140"><template #default="{ row }">{{ row.planName }} <span class="muted">v{{ row.versionNo }}</span>
        <el-tag v-if="row.isBase" size="small" class="dev-tag">基础</el-tag></template></el-table-column>
      <el-table-column label="价格" width="130"><template #default="{ row }">{{ money(row.priceMinor, row.currency) }} / {{ row.periodDays }} 天</template></el-table-column>
      <el-table-column label="博主" width="70" prop="creatorLimit" />
      <el-table-column label="存储" width="90"><template #default="{ row }">{{ bytes(row.storageBytes) }}</template></el-table-column>
      <el-table-column label="作品保留" width="140"><template #default="{ row }">{{ row.workPermanent ? "永久" : `${row.workRetentionDays} 天` }}＋{{ row.recoveryDays }} 天恢复</template></el-table-column>
      <el-table-column label="周期赠送" width="110"><template #default="{ row }">{{ points(row.cycleGrantMicro, 0) }}</template></el-table-column>
      <el-table-column label="可购买" width="80"><template #default="{ row }">{{ row.purchasable ? "是" : "否" }}</template></el-table-column>
      <el-table-column label="状态" width="80"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? "启用" : "停用" }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="170"><template #default="{ row }">
        <el-button link type="primary" @click="edit(row)">发布新版本</el-button>
        <el-button v-if="!row.isBase" link :type="row.enabled ? 'danger' : 'success'" @click="toggle(row)">{{ row.enabled ? "停用" : "启用" }}</el-button></template></el-table-column>
    </el-table>
    <el-dialog v-model="open" :title="form.planId ? '发布套餐新版本' : '新建套餐'" width="720px">
      <el-form label-width="120px" size="small">
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="代码"><el-input v-model="form.code" :disabled="Boolean(form.planId)" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="名称"><el-input v-model="form.name" :disabled="Boolean(form.planId)" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="价格（元）"><el-input-number v-model="form.priceYuan" :min="0" :precision="2" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="周期（天）"><el-input-number v-model="form.periodDays" :min="1" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="博主数量"><el-input-number v-model="form.creatorLimit" :min="0" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="存储（GB）"><el-input-number v-model="form.storageGb" :min="0" :precision="1" /></el-form-item></el-col>
          <el-col :span="6"><el-form-item label="图片数"><el-input-number v-model="form.assetImageLimit" :min="0" controls-position="right" /></el-form-item></el-col>
          <el-col :span="6"><el-form-item label="视频数"><el-input-number v-model="form.assetVideoLimit" :min="0" controls-position="right" /></el-form-item></el-col>
          <el-col :span="6"><el-form-item label="音频数"><el-input-number v-model="form.assetAudioLimit" :min="0" controls-position="right" /></el-form-item></el-col>
          <el-col :span="6"><el-form-item label="文本数"><el-input-number v-model="form.assetTextLimit" :min="0" controls-position="right" /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="单图上限 MB"><el-input-number v-model="form.maxImageMb" :min="1" controls-position="right" /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="单视频 MB"><el-input-number v-model="form.maxVideoMb" :min="1" controls-position="right" /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="单音频 MB"><el-input-number v-model="form.maxAudioMb" :min="1" controls-position="right" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="视频时长 秒"><el-input-number v-model="form.maxVideoSeconds" :min="1" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="音频时长 秒"><el-input-number v-model="form.maxAudioSeconds" :min="1" /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="作品永久"><el-switch v-model="form.workPermanent" /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="保留天数"><el-input-number v-model="form.workRetentionDays" :min="1" :disabled="Boolean(form.workPermanent)" controls-position="right" /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="恢复天数"><el-input-number v-model="form.recoveryDays" :min="0" controls-position="right" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="周期赠送积分"><el-input-number v-model="form.cycleGrantPoints" :min="0" /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="允许购买"><el-switch v-model="form.purchasable" /></el-form-item></el-col>
        </el-row>
      </el-form>
      <template #footer><el-button @click="open = false">取消</el-button><el-button type="primary" @click="save">发布</el-button></template>
    </el-dialog>
  </div>
</template>
