<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, money, points, run } from "@/api";
import { askReason } from "@/components/ReasonDialog";

/** 积分包：修改价格或积分数即发布新版本；已下单订单按下单时版本入账。 */
interface PackageRow { id: number; packageId: number; code: string; name: string; versionNo: number; priceMinor: number; currency: string; creditMicro: string; enabled: boolean }
const rows = ref<PackageRow[]>([]);
const open = ref(false);
const form = ref({ packageId: null as number | null, code: "", name: "", priceYuan: 10, currency: "CNY", points: 500 });

async function load(): Promise<void> {
  rows.value = (await run(() => api.get<PackageRow[]>("/packages"))) ?? [];
}
onMounted(load);

function edit(p: PackageRow | null): void {
  form.value = p ? { packageId: p.packageId, code: p.code, name: p.name, priceYuan: p.priceMinor / 100, currency: p.currency, points: Number(p.creditMicro) / 1_000_000 }
    : { packageId: null, code: "", name: "", priceYuan: 10, currency: "CNY", points: 500 };
  open.value = true;
}

async function save(): Promise<void> {
  const reason = await askReason(form.value.packageId ? "发布积分包新版本" : "新建积分包");
  if (!reason) return;
  const f = form.value;
  const ok = await run(() => api.post<PackageRow[]>("/packages", { packageId: f.packageId, code: f.code, name: f.name,
    priceMinor: Math.round(f.priceYuan * 100), currency: f.currency, points: Math.round(f.points), reason }), "已发布");
  if (ok) { rows.value = ok; open.value = false; }
}

async function toggle(p: PackageRow): Promise<void> {
  const reason = await askReason(p.enabled ? `停售 ${p.name}` : `启用 ${p.name}`);
  if (!reason) return;
  if (await run(() => api.post(`/package-versions/${p.id}/enabled`, { enabled: !p.enabled, reason }), "已更新") !== null) void load();
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>积分包</h2><el-button type="primary" @click="edit(null)">新建积分包</el-button></div>
    <el-table :data="rows" border>
      <el-table-column label="积分包" min-width="160"><template #default="{ row }">{{ row.name }} <span class="muted">{{ row.code }} · v{{ row.versionNo }}</span></template></el-table-column>
      <el-table-column label="价格" width="120"><template #default="{ row }">{{ money(row.priceMinor, row.currency) }}</template></el-table-column>
      <el-table-column label="积分" width="120"><template #default="{ row }">{{ points(row.creditMicro, 0) }}</template></el-table-column>
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? "在售" : "停售" }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="180"><template #default="{ row }">
        <el-button link type="primary" @click="edit(row)">发布新版本</el-button>
        <el-button link :type="row.enabled ? 'danger' : 'success'" @click="toggle(row)">{{ row.enabled ? "停售" : "启用" }}</el-button></template></el-table-column>
    </el-table>
    <el-dialog v-model="open" title="积分包" width="460px">
      <el-form label-width="96px">
        <el-form-item label="代码"><el-input v-model="form.code" :disabled="form.packageId !== null" /></el-form-item>
        <el-form-item label="名称"><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="价格（元）"><el-input-number v-model="form.priceYuan" :min="0.01" :precision="2" /></el-form-item>
        <el-form-item label="积分数"><el-input-number v-model="form.points" :min="1" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="open = false">取消</el-button><el-button type="primary" @click="save">发布</el-button></template>
    </el-dialog>
  </div>
</template>
