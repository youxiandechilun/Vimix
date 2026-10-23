<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { modelApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import type { KindPreference, ModelKind, ModelOption } from "@/types/api";
import { points } from "@/utils/format";

/**
 * UI-23：图片、视频、语音转写默认模型各自单选，留空跟随管理员默认；单价来自后台价格版本。
 * 文本模型在工作台底部控件中选择，不在此处配置。
 */
const toast = useToast();
const prefs = ref<KindPreference[]>([]);
const draft = ref<Record<string, number | null>>({});
const openKind = ref<ModelKind | null>(null);
const saving = ref(false);
const saved = ref(false);
const KINDS: { kind: ModelKind; label: string; icon: string; unit: string; note: string }[] = [
  { kind: "IMAGE", label: "图片生成模型", icon: "image", unit: "张", note: "图片按成功张数扣积分，单价由后台配置。" },
  { kind: "VIDEO", label: "视频生成模型", icon: "play", unit: "条", note: "视频按成功条数扣积分。" },
  { kind: "TRANSCRIPTION", label: "语音转写模型", icon: "audio", unit: "次成功转写", note: "将音频或视频中的语音转成文字，再交给文本模型。云端转写按每次成功处理扣积分，文本分析另计；未配置云端转写时尝试本机 Whisper，不收转写积分。" },
];

async function load(): Promise<void> {
  prefs.value = (await modelApi.preferences()).filter((p) => p.kind !== "TEXT");
  draft.value = Object.fromEntries(prefs.value.map((p) => [p.kind, p.status === "DEFAULT" ? null : p.selectedModelId]));
}
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
const close = () => { openKind.value = null; };
onMounted(() => document.addEventListener("click", close));
onBeforeUnmount(() => document.removeEventListener("click", close));

function pref(kind: ModelKind): KindPreference | undefined {
  return prefs.value.find((p) => p.kind === kind);
}
function adminDefault(kind: ModelKind): ModelOption | undefined {
  return pref(kind)?.options.find((o) => o.isDefault);
}
function price(o: ModelOption | undefined, unit: string): string {
  if (!o) return "";
  return o.priceReady && o.unitPriceMicro ? `${points(o.unitPriceMicro)} 积分 / ${unit} · 以提交时确认为准` : "价格未配置，暂不可用";
}
function label(kind: ModelKind): string {
  const id = draft.value[kind];
  if (id === null || id === undefined) return "使用管理员默认";
  return pref(kind)?.options.find((o) => o.id === id)?.displayName ?? "原模型已不可用，请重新选择";
}
function choose(kind: ModelKind, id: number | null): void {
  draft.value = { ...draft.value, [kind]: id };
  openKind.value = null;
  saved.value = false;
}
const dirty = computed(() => prefs.value.some((p) => (p.status === "DEFAULT" ? null : p.selectedModelId) !== draft.value[p.kind]));

async function save(): Promise<void> {
  saving.value = true;
  try {
    for (const p of prefs.value) {
      const next = draft.value[p.kind] ?? null;
      if ((p.status === "DEFAULT" ? null : p.selectedModelId) !== next) await modelApi.update(p.kind, next, null);
    }
    await load();
    saved.value = true;
    toast.success("模型设置已保存");
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <div>
    <h2 class="t">媒体模型</h2><p class="sub">选择图片生成、视频生成和语音转写的默认模型。留空时跟随管理员默认。</p>
    <div class="box card">
      <div v-for="k in KINDS" :key="k.kind" class="row">
        <span class="ic"><VIcon :name="k.icon" :size="22" /></span><strong class="lb">{{ k.label }}</strong>
        <div class="col">
          <div class="dd" @click.stop>
            <button type="button" class="sel" :class="{ open: openKind === k.kind }" :aria-expanded="openKind === k.kind" aria-haspopup="listbox"
                    @click="openKind = openKind === k.kind ? null : k.kind"><span>{{ label(k.kind) }}</span><VIcon name="chevron-down" /></button>
            <ul v-if="openKind === k.kind" class="opts card" role="listbox" :aria-label="k.label">
              <li role="option" :aria-selected="draft[k.kind] === null" :class="{ on: draft[k.kind] === null }" @click="choose(k.kind, null)">
                <VIcon v-if="draft[k.kind] === null" name="check" :stroke="3" /><span class="grow">使用管理员默认（当前：{{ adminDefault(k.kind)?.displayName ?? "未配置" }}）</span>
                <small>{{ price(adminDefault(k.kind), k.unit) }}</small></li>
              <li v-for="o in pref(k.kind)?.options ?? []" :key="o.id" role="option" :aria-selected="draft[k.kind] === o.id"
                  :class="{ on: draft[k.kind] === o.id, dis: !o.priceReady }" @click="o.priceReady && choose(k.kind, o.id)">
                <VIcon v-if="draft[k.kind] === o.id" name="check" :stroke="3" /><span class="grow">{{ o.displayName }}<span v-if="o.isDev" class="tag dev">开发模拟</span></span>
                <small>{{ price(o, k.unit) }}</small></li>
            </ul>
          </div>
          <p class="muted">当前生效：{{ pref(k.kind)?.effective?.displayName ?? "暂无可用模型" }}<template v-if="pref(k.kind)?.status === 'UNAVAILABLE'">（原选择已不可用，请重新选择并保存）</template></p>
          <p class="muted">{{ k.note }}</p>
        </div>
      </div>
    </div>
    <div class="save"><button type="button" class="btn primary lg big" :disabled="!dirty || saving" @click="save">保存设置</button>
      <span class="muted"><VIcon name="info" :size="22" /><span>工作台底部的模型选择用于文本与方案对话。<br />文本按输入、输出及缓存用量扣积分。</span></span>
      <span v-if="saved" class="ok"><VIcon name="check-circle" />已保存</span></div>
  </div>
</template>

<style scoped>
.t { margin: 0; font-size: 32px; }
.sub { margin: 8px 0 24px; color: var(--primary-text); opacity: .8; font-size: 17px; }
.box { padding: 6px 20px; box-shadow: none; }
.row { display: grid; grid-template-columns: 56px 190px 1fr; align-items: start; gap: 14px; padding: 24px 0; border-bottom: 1px solid var(--border); }
.row:last-child { border: 0; }
.ic { width: 56px; height: 56px; border-radius: 50%; background: #f1f4f2; display: grid; place-items: center; }
.lb { font-size: 19px; padding-top: 14px; }
.col p { margin: 12px 0 0; }
.dd { position: relative; width: 412px; }
.sel { width: 100%; height: 56px; display: flex; align-items: center; justify-content: space-between; padding: 0 18px; border: 1px solid var(--border); border-radius: 8px; background: #fff; font-size: 16px; }
.sel.open { border-color: var(--accent); box-shadow: 0 0 0 1px var(--accent); }
.opts { position: absolute; top: 62px; left: 0; width: 700px; z-index: 10; list-style: none; margin: 0; padding: 8px; }
.opts li { display: flex; align-items: center; gap: 10px; height: 52px; padding: 0 20px; border-radius: 8px; cursor: pointer; font-size: 16px; }
.opts li .grow { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.opts small { flex: none; }
.opts li:hover { background: var(--bg-mint); }
.opts li.on { background: var(--primary-soft); color: var(--primary-text); }
.opts li.dis { opacity: .5; cursor: not-allowed; }
.opts small { color: var(--muted); font-size: 14px; }
.opts .tag { margin-left: 8px; }
.save { display: flex; align-items: center; gap: 34px; margin-top: 34px; padding-top: 22px; border-top: 1px solid var(--border); }
.big { width: 200px; height: 58px; font-size: 18px; }
.save > span { display: inline-flex; gap: 12px; align-items: center; line-height: 1.6; }
.ok { color: var(--primary-text); display: inline-flex; gap: 8px; align-items: center; }
</style>
