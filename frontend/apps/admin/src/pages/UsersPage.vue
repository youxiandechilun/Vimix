<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, bytes, points, query, run, time, type PageResult } from "@/api";
import { askReason } from "@/components/ReasonDialog";
import { useAdmin } from "@/session";

interface UserSummary { id: number; accountName: string | null; nickname: string; email: string | null; phone: string | null; status: string; isDev: boolean; createdAt: string }
interface Batch { id: number; sourceType: string; sourceRef: string; totalMicro: string; usedMicro: string; reservedMicro: string; creditedAt: string; isDev: boolean }
interface UserDetail {
  user: UserSummary;
  membership: { plan: { planName: string; levelRank: number }; entitlement: { endsAt: string } | null; queued: { startsAt: string } | null };
  credits: { balanceMicro: string; reservedMicro: string; availableMicro: string; grantRemainingMicro: string; purchaseRemainingMicro: string; batches: Batch[] };
  usage: { creators: number; creatorLimit: number; images: number; imageLimit: number; videos: number; videoLimit: number; storageBytes: number; storageLimit: number };
}

const admin = useAdmin();
const keyword = ref("");
const page = ref(1);
const data = ref<PageResult<UserSummary> | null>(null);
const detail = ref<UserDetail | null>(null);
const drawer = ref(false);
const grantPoints = ref(100);

async function load(): Promise<void> {
  data.value = await run(() => api.get<PageResult<UserSummary>>(`/users${query({ keyword: keyword.value, page: page.value, pageSize: 20 })}`));
}
onMounted(load);

async function open(id: number): Promise<void> {
  detail.value = await run(() => api.get<UserDetail>(`/users/${id}`));
  drawer.value = detail.value !== null;
}

async function setStatus(status: "ACTIVE" | "DISABLED"): Promise<void> {
  if (!detail.value) return;
  const reason = await askReason(status === "DISABLED" ? "停用账号" : "恢复账号");
  if (!reason) return;
  const next = await run(() => api.post<UserDetail>(`/users/${detail.value!.user.id}/status`, { status, reason }), "已更新");
  if (next) { detail.value = next; void load(); }
}

async function grant(): Promise<void> {
  if (!detail.value) return;
  const reason = await askReason(`补偿 ${grantPoints.value} 积分`, "补偿积分作为独立批次入账，请填写依据（工单号、事故说明等）");
  if (!reason) return;
  const next = await run(() => api.post<UserDetail>(`/users/${detail.value!.user.id}/credits`, { points: grantPoints.value, reason }), "已入账");
  if (next) detail.value = next;
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>用户</h2>
      <div class="toolbar"><el-input v-model="keyword" placeholder="账号名、昵称、邮箱或手机号" clearable style="width: 280px" @keyup.enter="page = 1; load()" />
        <el-button type="primary" @click="page = 1; load()">搜索</el-button></div></div>
    <el-table :data="data?.list ?? []" border @row-click="(r: UserSummary) => open(r.id)">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="账号" min-width="140"><template #default="{ row }">{{ row.accountName ?? "—" }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
      <el-table-column prop="nickname" label="昵称" min-width="120" />
      <el-table-column label="邮箱" min-width="160"><template #default="{ row }">{{ row.email ?? "—" }}</template></el-table-column>
      <el-table-column label="手机" width="130"><template #default="{ row }">{{ row.phone ?? "—" }}</template></el-table-column>
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'" size="small">{{ row.status === "ACTIVE" ? "正常" : "停用" }}</el-tag></template></el-table-column>
      <el-table-column label="注册时间" width="170"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
    </el-table>
    <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="20" @current-change="load" /></div>

    <el-drawer v-model="drawer" :title="detail ? `用户 #${detail.user.id} · ${detail.user.nickname}` : ''" size="560px">
      <template v-if="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="会员">{{ detail.membership.plan.planName }}</el-descriptions-item>
          <el-descriptions-item label="到期">{{ detail.membership.entitlement ? time(detail.membership.entitlement.endsAt) : "长期" }}</el-descriptions-item>
          <el-descriptions-item label="余额">{{ points(detail.credits.balanceMicro) }}</el-descriptions-item>
          <el-descriptions-item label="可用">{{ points(detail.credits.availableMicro) }}</el-descriptions-item>
          <el-descriptions-item label="预留中">{{ points(detail.credits.reservedMicro) }}</el-descriptions-item>
          <el-descriptions-item label="赠送／购买剩余">{{ points(detail.credits.grantRemainingMicro) }} / {{ points(detail.credits.purchaseRemainingMicro) }}</el-descriptions-item>
          <el-descriptions-item label="博主">{{ detail.usage.creators }} / {{ detail.usage.creatorLimit }}</el-descriptions-item>
          <el-descriptions-item label="存储">{{ bytes(detail.usage.storageBytes) }} / {{ bytes(detail.usage.storageLimit) }}</el-descriptions-item>
        </el-descriptions>
        <h4>积分批次</h4>
        <el-table :data="detail.credits.batches" size="small" border>
          <el-table-column prop="id" label="批次" width="60" />
          <el-table-column prop="sourceType" label="来源" width="100" />
          <el-table-column label="总额" width="90"><template #default="{ row }">{{ points(row.totalMicro, 2) }}</template></el-table-column>
          <el-table-column label="已用" width="90"><template #default="{ row }">{{ points(row.usedMicro, 2) }}</template></el-table-column>
          <el-table-column label="预留" width="90"><template #default="{ row }">{{ points(row.reservedMicro, 2) }}</template></el-table-column>
          <el-table-column label="入账"><template #default="{ row }">{{ time(row.creditedAt) }}</template></el-table-column>
        </el-table>
        <h4>操作</h4>
        <div class="toolbar">
          <el-button v-if="detail.user.status === 'ACTIVE'" type="danger" plain :disabled="!admin.can('users')" @click="setStatus('DISABLED')">停用账号</el-button>
          <el-button v-else type="success" plain :disabled="!admin.can('users')" @click="setStatus('ACTIVE')">恢复账号</el-button>
          <el-input-number v-model="grantPoints" :min="1" :max="1000000" />
          <el-button type="primary" plain :disabled="!admin.can('credits')" @click="grant">补偿积分</el-button>
        </div>
      </template>
    </el-drawer>
  </div>
</template>
