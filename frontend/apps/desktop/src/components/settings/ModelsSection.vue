<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { modelApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import type { KindPreference, ModelKind, ModelOption } from "@/types/api";
import { points } from "@/utils/format";

type Selection = number | "LOCAL" | null;
const toast = useToast();
const prefs = ref<KindPreference[]>([]);
const draft = ref<Partial<Record<ModelKind, Selection>>>({});
const saving = ref(false);
const loading = ref(true);
const saved = ref(false);
const KINDS: { kind: ModelKind; label: string; icon: string; unit: string; note: string }[] = [
  { kind: "IMAGE", label: "图片生成", icon: "image", unit: "张", note: "生成图片时使用此模型，按成功张数扣积分。" },
  { kind: "VIDEO", label: "视频生成", icon: "play", unit: "条", note: "生成视频时使用此模型，按成功条数扣积分。" },
  { kind: "TRANSCRIPTION", label: "语音转写", icon: "audio", unit: "次成功转写", note: "将音频中的语音转成文字，再交给文本模型。可选择云端模型或本机 Whisper；文本分析另计。" },
  { kind: "SPEECH", label: "口播配音", icon: "audio", unit: "段成功配音", note: "将确认后的文案生成配音，按成功交付的配音段数计费；生成前确认费用，试听后可插入项目口播音轨。" },
];
function selection(pref: KindPreference): Selection {
  return pref.status === "LOCAL" ? "LOCAL" : pref.selectedModelId;
}
async function load(preserveDraft = false): Promise<void> {
  const next = (await modelApi.preferences()).filter(p => p.kind !== "TEXT");
  draft.value = Object.fromEntries(next.map(p => {
    const previous = prefs.value.find(old => old.kind === p.kind);
    const edited = preserveDraft && previous && selection(previous) !== draft.value[p.kind];
    return [p.kind, edited ? draft.value[p.kind] : selection(p)];
  }));
  prefs.value = next;
}
onMounted(async () => {
  try { await load(); } catch (cause) { toast.error(errorMessage(cause)); } finally { loading.value = false; }
});
useReturnRefresh(async () => {
  if (saving.value) return;
  try { await load(true); } catch (cause) { toast.error(errorMessage(cause)); }
});
function pref(kind: ModelKind): KindPreference | undefined { return prefs.value.find(p => p.kind === kind); }
function price(model: ModelOption, unit: string): string {
  return model.priceReady && model.unitPriceMicro != null ? `${points(model.unitPriceMicro)} 积分 / ${unit}` : "价格未配置，暂不可用";
}
function change(kind: ModelKind, event: Event): void {
  const value = (event.target as HTMLSelectElement).value;
  draft.value = { ...draft.value, [kind]: value === "LOCAL" ? "LOCAL" : value ? Number(value) : null };
  saved.value = false;
}
function current(pref: KindPreference | undefined): string {
  if (pref?.status === "LOCAL") return "本机 Whisper · 不扣转写积分";
  if (pref?.status === "UNAVAILABLE") return "原模型已删除或停用，请重新选择并保存";
  return pref?.effective?.displayName ?? "尚未选择";
}
const dirty = computed(() => prefs.value.some(p => selection(p) !== draft.value[p.kind]));
async function save(): Promise<void> {
  saving.value = true;
  try {
    for (const p of prefs.value) {
      const next = draft.value[p.kind] ?? null;
      if (selection(p) !== next) await modelApi.update(p.kind, next === "LOCAL" ? null : next, null);
    }
    await load();
    saved.value = true;
    toast.success("模型设置已保存");
  } catch (cause) { toast.error(errorMessage(cause)); } finally { saving.value = false; }
}
</script>

<template>
  <div>
    <h2 class="t">默认模型</h2>
    <p class="sub">为图片、视频、转写和配音选择默认模型。文本模型在对话输入框中选择。</p>
    <p v-if="loading" class="muted" role="status">正在读取模型…</p>
    <div v-else class="box card">
      <div v-for="k in KINDS" :key="k.kind" class="model-row">
        <span class="ic"><VIcon :name="k.icon" :size="22" /></span>
        <label class="lb" :for="`model-${k.kind}`">{{ k.label }}</label>
        <div class="col">
          <select :id="`model-${k.kind}`" class="sel" :value="draft[k.kind] ?? ''" :disabled="saving" @change="change(k.kind, $event)">
            <option value="" disabled>请选择默认模型</option>
            <option v-if="pref(k.kind)?.status === 'UNAVAILABLE'" :value="pref(k.kind)?.selectedModelId" disabled>原模型已不可用，请重新选择</option>
            <option v-if="k.kind === 'TRANSCRIPTION'" value="LOCAL">本机 Whisper · 不扣转写积分</option>
            <option v-for="o in pref(k.kind)?.options ?? []" :key="o.id" :value="o.id" :disabled="!o.priceReady">
              {{ o.displayName }}{{ o.isDev ? '（开发模拟）' : '' }} · {{ price(o, k.unit) }}
            </option>
          </select>
          <p v-if="!(pref(k.kind)?.options.length) && k.kind !== 'TRANSCRIPTION'" class="muted">暂无已启用模型，请联系管理员配置。</p>
          <p class="muted">当前选择：{{ current(pref(k.kind)) }}</p>
          <p class="muted">{{ k.note }}</p>
        </div>
      </div>
    </div>
    <div class="save">
      <button type="button" class="btn primary lg" :disabled="!dirty || saving" @click="save">{{ saving ? '保存中…' : '保存设置' }}</button>
      <span v-if="saved" class="ok" role="status"><VIcon name="check-circle" />已保存</span>
    </div>
  </div>
</template>

<style scoped>
.t { margin: 0; font-size: 28px; }
.sub { margin: 8px 0 24px; color: var(--muted); line-height: 1.7; }
.box { padding: 6px 20px; box-shadow: none; }
.model-row { display: grid; grid-template-columns: 48px 120px minmax(0, 1fr); align-items: start; gap: 16px; padding: 24px 0; border-bottom: 1px solid var(--border); }
.model-row:last-child { border: 0; }
.ic { width: 48px; height: 48px; border-radius: 12px; background: var(--surface-soft); display: grid; place-items: center; }
.lb { font-size: 16px; font-weight: 600; padding-top: 14px; }
.col p { margin: 10px 0 0; line-height: 1.7; }
.sel { width: 100%; min-height: 48px; padding: 0 12px; border: 1px solid var(--border); border-radius: 8px; background: var(--surface); font-size: 14px; }
.save { display: flex; align-items: center; gap: 20px; margin-top: 24px; }
.ok { color: var(--primary-text); display: inline-flex; gap: 8px; align-items: center; }
@media (max-width: 900px) { .model-row { grid-template-columns: 40px minmax(0, 1fr); } .col { grid-column: 1 / -1; } }
</style>
