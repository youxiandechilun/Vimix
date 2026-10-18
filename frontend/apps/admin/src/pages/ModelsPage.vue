<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { api, points, run, time } from "@/api";
import { askReason } from "@/components/ReasonDialog";

/**
 * 模型与价格：密钥只填环境变量名（值放在宿主 data\secrets\host.env，不进数据库）；
 * 价格每次新增为新版本并要求成本依据；文本按 积分／百万 token 四档费率，媒体按成功单位固定积分。
 */
interface ModelRow {
  id: number; code: string; displayName: string; kind: "TEXT" | "IMAGE" | "VIDEO"; protocol: string; provider: string;
  baseUrl: string | null; apiKeyEnv: string | null; modelId: string; acceptsImages: boolean; reasoningEfforts: string | null;
  contextWindow: number | null; maxOutputTokens: number | null; inputTypes: string | null; maxDurationSeconds: number | null;
  supportsCancel: boolean; usageMappingVersion: string | null; enabled: boolean; isDefault: boolean; isDev: boolean; updatedAt: string | null;
}
interface PriceRow { id: number; versionNo: number; rateUncachedInput: number | null; rateOutput: number | null; rateCacheRead: number | null;
  rateCacheWrite: number | null; unitPriceMicro: string | null; costEvidence: string; effectiveAt: string; enabled: boolean }
interface ModelView { model: ModelRow; prices: PriceRow[] }

const TEXT_PROTOCOLS = ["openai-completions", "openai-responses", "anthropic-messages"];
const MEDIA_PROTOCOLS: Record<string, string[]> = { IMAGE: ["ark-image", "dev-image"], VIDEO: ["ark-video", "dev-video"] };
const views = ref<ModelView[]>([]);
const kind = ref<"TEXT" | "IMAGE" | "VIDEO">("TEXT");
const editOpen = ref(false);
const form = ref<ModelRow>(blank("TEXT"));
const priceOpen = ref(false);
const priceFor = ref<ModelView | null>(null);
const price = ref({ rateUncachedInput: 0, rateOutput: 0, rateCacheRead: 0, rateCacheWrite: 0, unitPrice: 1, costEvidence: "" });
const shown = computed(() => views.value.filter((v) => v.model.kind === kind.value));

function blank(k: ModelRow["kind"]): ModelRow {
  return { id: 0, code: "", displayName: "", kind: k, protocol: k === "TEXT" ? "openai-completions" : MEDIA_PROTOCOLS[k]?.[0] ?? "", provider: "",
    baseUrl: "https://", apiKeyEnv: "", modelId: "", acceptsImages: false, reasoningEfforts: k === "TEXT" ? "low,medium,high" : null,
    contextWindow: k === "TEXT" ? 128000 : null, maxOutputTokens: k === "TEXT" ? 8192 : null, inputTypes: k === "TEXT" ? "text" : "text,image",
    maxDurationSeconds: k === "VIDEO" ? 10 : null, supportsCancel: false, usageMappingVersion: null, enabled: false, isDefault: false, isDev: false, updatedAt: null };
}

async function load(): Promise<void> {
  views.value = (await run(() => api.get<ModelView[]>("/models"))) ?? [];
}
onMounted(load);

function edit(v: ModelView | null): void {
  form.value = v ? { ...v.model } : blank(kind.value);
  editOpen.value = true;
}

async function save(): Promise<void> {
  const reason = await askReason(form.value.id ? `修改模型 ${form.value.code}` : "新增模型");
  if (!reason) return;
  const m = { ...form.value, apiKeyEnv: form.value.apiKeyEnv?.trim() || null, baseUrl: form.value.baseUrl?.trim() || null };
  if (await run(() => api.post<ModelView>("/models", { model: m, reason }), "已保存")) { editOpen.value = false; void load(); }
}

async function toggle(v: ModelView): Promise<void> {
  const reason = await askReason(v.model.enabled ? `停用 ${v.model.code}` : `启用 ${v.model.code}`, v.model.enabled ? "停用后用户偏好回到管理员默认，运行中的任务不受影响" : "启用前需已有可验证价格");
  if (!reason) return;
  if (await run(() => api.post(`/models/${v.model.id}/enabled`, { enabled: !v.model.enabled, reason }), "已更新")) void load();
}

async function setDefault(v: ModelView): Promise<void> {
  const reason = await askReason(`设为默认${kind.value === "TEXT" ? "文本" : kind.value === "IMAGE" ? "图片" : "视频"}模型`);
  if (!reason) return;
  if (await run(() => api.post(`/models/${v.model.id}/default`, { reason }), "已设为默认")) void load();
}

function openPrice(v: ModelView): void {
  priceFor.value = v;
  const last = v.prices[0];
  price.value = { rateUncachedInput: Number(last?.rateUncachedInput ?? 0), rateOutput: Number(last?.rateOutput ?? 0), rateCacheRead: Number(last?.rateCacheRead ?? 0),
    rateCacheWrite: Number(last?.rateCacheWrite ?? 0), unitPrice: last?.unitPriceMicro ? Number(last.unitPriceMicro) / 1_000_000 : 1, costEvidence: "" };
  priceOpen.value = true;
}

async function savePrice(): Promise<void> {
  const v = priceFor.value;
  if (!v) return;
  const reason = await askReason(`发布 ${v.model.code} 价格新版本`);
  if (!reason) return;
  const p = price.value;
  const body = v.model.kind === "TEXT"
    ? { rateUncachedInput: p.rateUncachedInput, rateOutput: p.rateOutput, rateCacheRead: p.rateCacheRead, rateCacheWrite: p.rateCacheWrite, costEvidence: p.costEvidence, reason }
    : { unitPricePointsDecimal: p.unitPrice, costEvidence: p.costEvidence, reason };
  if (await run(() => api.post(`/models/${v.model.id}/prices`, body), "价格已发布")) { priceOpen.value = false; void load(); }
}
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>模型与价格</h2>
      <div class="toolbar"><el-radio-group v-model="kind"><el-radio-button value="TEXT">文本</el-radio-button><el-radio-button value="IMAGE">图片</el-radio-button><el-radio-button value="VIDEO">视频</el-radio-button></el-radio-group>
        <el-button type="primary" @click="edit(null)">新增模型</el-button></div></div>
    <el-alert type="info" :closable="false" show-icon style="margin-bottom: 12px"
              title="密钥只填写环境变量名；值保存在 agent-host 的 data\secrets\host.env（文本）或后端环境变量（媒体），不进入数据库与日志。" />
    <el-table :data="shown" border>
      <el-table-column label="模型" min-width="200"><template #default="{ row }"><b>{{ row.model.displayName }}</b> <span class="muted mono">{{ row.model.code }}</span>
        <el-tag v-if="row.model.isDev" size="small" type="warning" class="dev-tag">开发模拟</el-tag><el-tag v-if="row.model.isDefault" size="small" class="dev-tag">默认</el-tag></template></el-table-column>
      <el-table-column label="协议／供应商" min-width="180"><template #default="{ row }"><span class="mono">{{ row.model.protocol }}</span><div class="muted">{{ row.model.provider }} · {{ row.model.modelId }}</div></template></el-table-column>
      <el-table-column label="密钥变量" width="170"><template #default="{ row }"><span class="mono">{{ row.model.apiKeyEnv ?? "—" }}</span></template></el-table-column>
      <el-table-column label="当前价格" min-width="210"><template #default="{ row }">
        <template v-if="row.prices[0]"><span v-if="row.model.kind === 'TEXT'">输入 {{ row.prices[0].rateUncachedInput }} · 输出 {{ row.prices[0].rateOutput }} · 缓存读 {{ row.prices[0].rateCacheRead }} · 写 {{ row.prices[0].rateCacheWrite }}<span class="muted"> /百万</span></span>
          <span v-else>{{ points(row.prices[0].unitPriceMicro) }} 积分/{{ row.model.kind === "IMAGE" ? "张" : "条" }}</span> <span class="muted">v{{ row.prices[0].versionNo }}</span></template>
        <el-tag v-else type="danger" size="small">未配置价格</el-tag></template></el-table-column>
      <el-table-column label="状态" width="80"><template #default="{ row }"><el-tag :type="row.model.enabled ? 'success' : 'info'" size="small">{{ row.model.enabled ? "启用" : "停用" }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="260"><template #default="{ row }">
        <el-button link type="primary" @click="edit(row)">编辑</el-button>
        <el-button link type="primary" @click="openPrice(row)">价格</el-button>
        <el-button link :type="row.model.enabled ? 'danger' : 'success'" @click="toggle(row)">{{ row.model.enabled ? "停用" : "启用" }}</el-button>
        <el-button v-if="!row.model.isDefault" link :disabled="!row.model.enabled" @click="setDefault(row)">设为默认</el-button></template></el-table-column>
    </el-table>

    <el-dialog v-model="editOpen" :title="form.id ? '编辑模型' : '新增模型'" width="680px">
      <el-form label-width="120px" size="small">
        <el-form-item label="类型"><el-radio-group v-model="form.kind" :disabled="form.id !== 0"><el-radio value="TEXT">文本</el-radio><el-radio value="IMAGE">图片</el-radio><el-radio value="VIDEO">视频</el-radio></el-radio-group></el-form-item>
        <el-form-item label="模型代码"><el-input v-model="form.code" :disabled="form.id !== 0" placeholder="小写，例如 deepseek-chat" /></el-form-item>
        <el-form-item label="显示名称"><el-input v-model="form.displayName" /></el-form-item>
        <el-form-item label="协议"><el-select v-model="form.protocol" filterable allow-create style="width: 100%">
          <el-option v-for="p in form.kind === 'TEXT' ? TEXT_PROTOCOLS : MEDIA_PROTOCOLS[form.kind] ?? []" :key="p" :value="p" :label="p" /></el-select></el-form-item>
        <el-form-item label="供应商"><el-input v-model="form.provider" placeholder="例如 deepseek / volcengine-ark / openai" /></el-form-item>
        <el-form-item label="服务地址"><el-input v-model="form.baseUrl" placeholder="https://…/v1" /></el-form-item>
        <el-form-item label="密钥环境变量"><el-input v-model="form.apiKeyEnv" placeholder="例如 DEEPSEEK_API_KEY（只填变量名）" /></el-form-item>
        <el-form-item label="上游模型 ID"><el-input v-model="form.modelId" /></el-form-item>
        <template v-if="form.kind === 'TEXT'">
          <el-form-item label="思考强度"><el-input v-model="form.reasoningEfforts" placeholder="逗号分隔：low,medium,high；不支持则留空" /></el-form-item>
          <el-form-item label="上下文窗口"><el-input-number v-model="form.contextWindow" :min="1024" :step="1024" /></el-form-item>
          <el-form-item label="最大输出"><el-input-number v-model="form.maxOutputTokens" :min="256" :step="256" /></el-form-item>
          <el-form-item label="接受图片"><el-switch v-model="form.acceptsImages" /></el-form-item>
        </template>
        <template v-else>
          <el-form-item label="输入类型"><el-input v-model="form.inputTypes" placeholder="text,image,video" /></el-form-item>
          <el-form-item v-if="form.kind === 'VIDEO'" label="最长时长(秒)"><el-input-number v-model="form.maxDurationSeconds" :min="1" /></el-form-item>
          <el-form-item label="支持取消"><el-switch v-model="form.supportsCancel" /></el-form-item>
        </template>
      </el-form>
      <template #footer><el-button @click="editOpen = false">取消</el-button><el-button type="primary" @click="save">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="priceOpen" :title="`价格新版本 · ${priceFor?.model.code ?? ''}`" width="560px">
      <el-form label-width="150px" size="small">
        <template v-if="priceFor?.model.kind === 'TEXT'">
          <el-form-item label="未缓存输入 /百万"><el-input-number v-model="price.rateUncachedInput" :min="0" :precision="6" /></el-form-item>
          <el-form-item label="输出 /百万"><el-input-number v-model="price.rateOutput" :min="0" :precision="6" /></el-form-item>
          <el-form-item label="缓存读取 /百万"><el-input-number v-model="price.rateCacheRead" :min="0" :precision="6" /></el-form-item>
          <el-form-item label="缓存写入 /百万"><el-input-number v-model="price.rateCacheWrite" :min="0" :precision="6" /></el-form-item>
        </template>
        <el-form-item v-else :label="`每成功${priceFor?.model.kind === 'IMAGE' ? '张' : '条'}积分`"><el-input-number v-model="price.unitPrice" :min="0.000001" :precision="6" /></el-form-item>
        <el-form-item label="成本依据"><el-input v-model="price.costEvidence" type="textarea" :rows="3" placeholder="真实成本测试记录：供应商价目、测试请求与实测 usage 等" /></el-form-item>
      </el-form>
      <h4>历史版本</h4>
      <el-table :data="priceFor?.prices ?? []" size="small" border max-height="200">
        <el-table-column prop="versionNo" label="版本" width="60" />
        <el-table-column label="价格"><template #default="{ row }">{{ row.unitPriceMicro ? points(row.unitPriceMicro) + " 积分" : `${row.rateUncachedInput} / ${row.rateOutput} / ${row.rateCacheRead} / ${row.rateCacheWrite}` }}</template></el-table-column>
        <el-table-column label="生效" width="160"><template #default="{ row }">{{ time(row.effectiveAt) }}</template></el-table-column>
      </el-table>
      <template #footer><el-button @click="priceOpen = false">取消</el-button><el-button type="primary" :disabled="!price.costEvidence.trim()" @click="savePrice">发布价格</el-button></template>
    </el-dialog>
  </div>
</template>
