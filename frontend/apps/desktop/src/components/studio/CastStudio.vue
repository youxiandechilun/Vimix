<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import StudioReferencePicker from "./StudioReferencePicker.vue";
import { assetApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { compileAssetDesignPrompt, assetImageLayout, assetLayoutOptions, assetDesignAspectRatio, ASSET_IMAGE_RATIOS, type AssetImageRatio } from "@/creation/asset-design";
import { assetIsLocked, hasFinishedAssetImage, hasAssetImage } from "@/creation/asset-workflow";
import type { CreationAsset, CreationAssetKind } from "@/creation/types";
import { CATEGORY_COVERS, CHARACTER_SHEET_COVER } from "@/creation/visual-presets";

const props = withDefaults(defineProps<{
  modelValue: CreationAsset[]; visualStyle: string; identifying?: boolean; identificationEnabled?: boolean;
  generatingIds?: string[]; generatedImages?: Record<string, string>; adoptingIds?: string[];
  pipelineRunning?: boolean; pipelinePending?: boolean; pipelineStatus?: string; pipelineResumeLabel?:string; autoFill?: boolean;
}>(), { identifying: false, identificationEnabled: false, generatingIds: () => [], generatedImages: () => ({}), adoptingIds: () => [] });
const emit = defineEmits<{
  "update:modelValue": [value: CreationAsset[]]; generate: [asset: CreationAsset];
  "generate-many": [assets: CreationAsset[]]; identify: []; next: [];
  "adopt-result": [asset: CreationAsset];
  "optimize-description": [asset: CreationAsset];
  make: []; "ai-audit": []; "generate-missing": []; "pipeline-resume": []; "pipeline-stop": []; "pipeline-discard": [];
}>();
const categories = [{ id: "character", label: "角色", icon: "users" }, { id: "scene", label: "场景", icon: "image" }, { id: "prop", label: "物品", icon: "box" }] as const;
const kind = ref<CreationAssetKind>("character"), query = ref(""), selectedId = ref("");
const removeOpen = ref(false), pickerOpen = ref(false), previewOpen = ref(false), promptOpen = ref(false), checkOpen = ref(false);
const busy = ref(false), error = ref(""), localNotice = ref(""), checkedIds = ref(new Set<string>());
const auxiliaryOpen = ref(false), auxiliaryBusy = ref(false), auxiliaryDraft = ref<number[]>([]), uploadInput = ref<HTMLInputElement | null>(null);
const visualPane = ref<"reference" | "result">("reference");
const mainUploadInput = ref<HTMLInputElement | null>(null), referenceUploadInput = ref<HTMLInputElement | null>(null), unlockOpen = ref(false);
const pickerTarget = ref<"reference" | "result">("result"), previewGenerated = ref(false), manualResultChosen = ref(false);
const items = computed(() => props.modelValue.filter(a => a.kind === kind.value && (a.name + a.description).toLowerCase().includes(query.value.toLowerCase())));
const selected = computed(() => props.modelValue.find(a => a.id === selectedId.value));
const selectedLocked = computed(() => !!selected.value && assetIsLocked(selected.value));
const missingAcross = computed(() => props.modelValue.filter(asset => !hasFinishedAssetImage(asset) && !assetIsLocked(asset)));
const identities = computed(() => props.modelValue.filter(a => a.kind === "character" && !a.identityId && a.id !== selectedId.value));
const variants = computed(() => props.modelValue.filter(a => a.identityId === (selected.value?.identityId || selectedId.value)));
const checkedAssets = computed(() => items.value.filter(a => checkedIds.value.has(a.id)));
const allChecked = computed(() => !!items.value.length && items.value.every(a => checkedIds.value.has(a.id)));
const missingImages = computed(() => items.value.filter(a => !assetIsLocked(a) && !hasFinishedAssetImage(a) && !props.generatedImages[a.id]));
const generating = computed(() => !!selected.value && props.generatingIds.includes(selected.value.id));
const auxiliaryReferences = computed(() => (selected.value?.referenceAssetIds ?? []).map((id, index) => ({ id, url: selected.value?.referenceImages?.[index] || "" })));
const referenceSrc = computed(() => selected.value?.mainReferenceImageUrl || selected.value?.imageUrl || (selected.value?.kind === "character" ? CHARACTER_SHEET_COVER : selected.value ? CATEGORY_COVERS[selected.value.kind] : ""));
const ownedResultSrc = computed(() => selected.value && hasAssetImage(selected.value) && (selected.value.imageSource || selected.value.identityLocked) ? selected.value.imageUrl : "");
const preferOwnedResult = computed(() => !previewGenerated.value && (manualResultChosen.value || selectedLocked.value || selected.value?.imageSource === "UPLOAD" || selected.value?.imageSource === "LIBRARY"));
const resultSrc = computed(() => preferOwnedResult.value ? ownedResultSrc.value || "" : props.generatedImages[selectedId.value] || ownedResultSrc.value || "");
const generatedResultVisible = computed(() => !preferOwnedResult.value && !!props.generatedImages[selectedId.value]);
const resultLabel = computed(() => generatedResultVisible.value ? "本设定生成结果" : selected.value?.imageSource === "UPLOAD" ? "已上传设定图" : selected.value?.imageSource === "LIBRARY" ? "已从素材库选择" : selectedLocked.value ? "已固定设定图" : "已生成设定图");
const activeSrc = computed(() => visualPane.value === "result" ? resultSrc.value : referenceSrc.value);
const characterExample = computed(() => visualPane.value === "reference" && selected.value?.kind === "character" && !selected.value.imageUrl && !selected.value.mainReferenceImageUrl);
const exampleVisible = computed(() => visualPane.value === "reference" && !selected.value?.imageUrl && !selected.value?.mainReferenceImageUrl);
const referenceAlt = computed(() => visualPane.value === "result" ? (selected.value?.name || "") + "设定成品图" : selected.value?.imageUrl ? selected.value.name + "参考图" : characterExample.value ? "人物设定示例：头肩特写及正面、侧面、背面全身" : (categories.find(c => c.id === selected.value?.kind)?.label || "素材") + "类型示例封面");
const previewTitle = computed(() => (selected.value?.name || "素材") + " · " + (visualPane.value === "result" ? "成品图" : selected.value?.imageUrl ? "参考图" : characterExample.value ? "人物三视图示例" : "示例封面"));
const designPrompt = computed(() => { if (!selected.value) return ""; try { return compileAssetDesignPrompt(selected.value, props.modelValue, props.visualStyle); } catch (cause) { return errorMessage(cause); } });
const imageLayout=computed(()=>selected.value ? assetImageLayout(selected.value) : null);
const imageRatio=computed(()=>selected.value ? assetDesignAspectRatio(selected.value) : "1:1");
const checks = computed(() => props.modelValue.flatMap(asset => {
  const messages: string[] = [];
  if (!asset.name.trim()) messages.push("缺少名称");
  if (!asset.description.trim()) messages.push("缺少视觉描述");
  if (!asset.assetId) messages.push("尚未关联可用于生成的参考素材");
  if (props.modelValue.some(other => other.id !== asset.id && other.kind === asset.kind && other.name.trim() === asset.name.trim())) messages.push("同类型设定重名");
  if (asset.identityId && !props.modelValue.some(other => other.id === asset.identityId && other.kind === "character" && !other.identityId)) messages.push("主身份不存在或不是独立主角色");
  if (asset.identityId && !asset.lookStage?.trim()) messages.push("造型变体尚未填写阶段");
  return messages.length ? [{ asset, messages }] : [];
}));
let mounted = true, bindRevision = 0, auxiliaryRevision = 0;
const removeTargetId = ref("");
const removeTargetName = computed(() => props.modelValue.find(a => a.id === removeTargetId.value)?.name || "此设定");
watch([kind, query], () => { selectedId.value = items.value[0]?.id || ""; checkedIds.value = new Set(); }, { flush: "sync" });
watch(() => props.modelValue, list => {
  const current = list.find(a => a.id === selectedId.value);
  if (!current || current.kind !== kind.value) selectedId.value = items.value[0]?.id || "";
  checkedIds.value = new Set([...checkedIds.value].filter(id => list.some(a => a.id === id)));
}, { immediate: true });
watch(selectedId, () => {
  bindRevision++; auxiliaryRevision++; busy.value = false; auxiliaryBusy.value = false; auxiliaryOpen.value = false; auxiliaryDraft.value = []; pickerOpen.value = false; removeOpen.value = false;
  previewOpen.value = false; promptOpen.value = false; previewGenerated.value = false; manualResultChosen.value = false;
  visualPane.value = ownedResultSrc.value ? "result" : "reference"; error.value = ""; localNotice.value = "";
  unlockOpen.value = false;
}, { immediate: true });
watch(selectedLocked, locked => { if (locked) { bindRevision++; auxiliaryRevision++; busy.value = false; auxiliaryBusy.value = false; pickerOpen.value = false; auxiliaryOpen.value = false; } });
function coverFor(asset: CreationAsset): string {
  return hasFinishedAssetImage(asset) ? asset.imageUrl! : props.generatedImages[asset.id] || asset.mainReferenceImageUrl || asset.imageUrl || CATEGORY_COVERS[asset.kind];
}
function categoryCover(category: CreationAssetKind): string {
  const assets=props.modelValue.filter(asset=>asset.kind===category);
  const ready=assets.find(asset=>hasFinishedAssetImage(asset)||props.generatedImages[asset.id]);
  return ready ? coverFor(ready) : CATEGORY_COVERS[category];
}
watch([selectedId, resultSrc], () => { if (resultSrc.value) visualPane.value = "result"; }, { flush: "post", immediate:props.autoFill===true });
onBeforeUnmount(() => { mounted = false; bindRevision++; auxiliaryRevision++; });
function patch(value: Partial<CreationAsset>) {
  if (!selected.value) return;
  if (selectedLocked.value) { error.value = "设定已固定，请先解锁再编辑"; return; }
  emit("update:modelValue", props.modelValue.map(a => a.id === selectedId.value ? { ...a, ...value } : a));
}
function add() {
  if (props.modelValue.filter(a => a.kind === kind.value).length >= 100) { error.value = "每类最多 100 个素材"; return; }
  query.value = "";
  const id = crypto.randomUUID(), label = kind.value === "character" ? "人物" : kind.value === "scene" ? "场景" : "道具";
  emit("update:modelValue", [...props.modelValue, { id, kind: kind.value, name: "未命名" + label, description: "" }]); selectedId.value = id;
}
function addVariant() {
  if (!selected.value || selected.value.kind !== "character") return;
  if (props.modelValue.filter(a => a.kind === "character").length >= 100) { error.value = "每类最多 100 个素材"; return; }
  const primary = props.modelValue.find(a => a.id === (selected.value!.identityId || selected.value!.id));
  if (!primary) return;
  query.value = "";
  const id = crypto.randomUUID();
  emit("update:modelValue", [...props.modelValue, { id, kind: "character", name: primary.name + " · 新造型", description: "", identityId: primary.id, lookStage: "", voiceDescription: primary.voiceDescription }]);
  selectedId.value = id;
}
function toggleChecked(id: string) { const next = new Set(checkedIds.value); next.has(id) ? next.delete(id) : next.add(id); checkedIds.value = next; }
function toggleAll() { checkedIds.value = allChecked.value ? new Set() : new Set(items.value.map(a => a.id)); }
function generateMany(assets: CreationAsset[]) {
  const requested = assets.filter(a => !assetIsLocked(a) && !props.generatingIds.includes(a.id));
  if (!requested.length) return;
  if (requested.some(a => !a.name.trim())) { error.value = "请先为选中的设定填写名称"; return; }
  if (requested.some(asset => asset.id === selectedId.value)) { previewGenerated.value = true; visualPane.value = "result"; }
  emit("generate-many", requested);
}
function generateSelected() {
  if (!selected.value || selectedLocked.value || generating.value || !selected.value.name.trim()) return;
  error.value = "";
  previewGenerated.value = true; visualPane.value = "result"; emit("generate", selected.value);
}
function tidyDescription() {
  if (!selected.value) return;
  const value = selected.value.description.split("\n").map(line => line.trim().replace(/[ \t]+/g, " ")).filter(Boolean).join("\n");
  if (value !== selected.value.description) patch({ description: value });
  localNotice.value = "已在本地整理空白与段落，未补写人物事实或调用模型。";
}
function goToAsset(asset: CreationAsset) { query.value = ""; kind.value = asset.kind; selectedId.value = asset.id; checkOpen.value = false; }
function openPicker(target: "reference" | "result") {
  if (!selected.value || selectedLocked.value || busy.value) return;
  pickerTarget.value = target; pickerOpen.value = true;
}
async function bind(ids: number[]) {
  if (!selected.value || selectedLocked.value || busy.value) return;
  const target = pickerTarget.value;
  if (!ids[0]) { patch(target === "reference" ? { mainReferenceAssetId: undefined, mainReferenceImageUrl: undefined, ...(!selected.value.imageSource ? { assetId:undefined,imageUrl:undefined } : {}) } : { assetId: undefined, imageUrl: undefined, imageSource: undefined }); manualResultChosen.value = target === "result"; previewGenerated.value = false; pickerOpen.value = false; return; }
  const id = selectedId.value, token = getToken(), version = ++bindRevision, signature = JSON.stringify(selected.value);
  busy.value = true; error.value = "";
  const current = () => mounted && version === bindRevision && id === selectedId.value && token === getToken() && !selectedLocked.value;
  try {
    const result = await assetApi.get(ids[0]);
    if (current()) {
      if (signature !== JSON.stringify(selected.value)) throw Error("选择期间设定已变化，请重新选择图片");
      if (result.asset.id !== ids[0] || result.asset.assetType !== "IMAGE" || !result.asset.url?.trim()) throw Error("请选择可用的图片素材");
      patch(target === "reference" ? { mainReferenceAssetId:result.asset.id, mainReferenceImageUrl:result.asset.url } : { assetId:result.asset.id,imageUrl:result.asset.url,imageSource:"LIBRARY" });
      manualResultChosen.value = target === "result"; previewGenerated.value = false; visualPane.value = target; pickerOpen.value = false;
    }
  } catch (cause) { if (current()) error.value = errorMessage(cause); } finally { if (current()) busy.value = false; }
}
function openAuxiliary() { if (selectedLocked.value) return; auxiliaryDraft.value = [...(selected.value?.referenceAssetIds ?? [])]; auxiliaryOpen.value = true; }
function removeAuxiliary(index: number) {
  if (auxiliaryBusy.value || selectedLocked.value) return;
  patch({ referenceAssetIds: auxiliaryReferences.value.filter((_, i) => i !== index).map(item => item.id), referenceImages: auxiliaryReferences.value.filter((_, i) => i !== index).map(item => item.url) });
}
async function bindAuxiliary() {
  if (!selected.value || selectedLocked.value || auxiliaryBusy.value) return;
  const ids = [...auxiliaryDraft.value];
  if (ids.length > 5 || new Set(ids).size !== ids.length || ids.some(id => !Number.isSafeInteger(id) || id <= 0)) { error.value = "最多选择5张不重复的图片素材"; return; }
  const id = selectedId.value, token = getToken(), version = ++auxiliaryRevision;
  const current = () => mounted && version === auxiliaryRevision && id === selectedId.value && token === getToken();
  auxiliaryBusy.value = true; error.value = "";
  try {
    const details = await Promise.all(ids.map(assetId => assetApi.get(assetId)));
    if (!current()) return;
    if (details.some((detail, index) => detail.asset.id !== ids[index] || detail.asset.assetType !== "IMAGE" || typeof detail.asset.url !== "string" || !detail.asset.url.trim())) throw Error("辅助参考中包含不可用的图片，请重新选择");
    patch({ referenceAssetIds: ids, referenceImages: details.map(detail => detail.asset.url!) }); auxiliaryOpen.value = false;
  } catch (cause) { if (current()) error.value = errorMessage(cause); }
  finally { if (current()) auxiliaryBusy.value = false; }
}
async function uploadAuxiliary(event: Event) {
  const input = event.target as HTMLInputElement, files = [...(input.files ?? [])]; input.value = "";
  if (!selected.value || selectedLocked.value || !files.length || auxiliaryBusy.value) return;
  const existing = auxiliaryReferences.value;
  if (existing.length + files.length > 5) { error.value = "每个设定最多5张辅助参考图，请减少上传数量"; return; }
  if (files.some(file => !file.type.startsWith("image/"))) { error.value = "请选择图片文件作为辅助参考"; return; }
  const id = selectedId.value, token = getToken(), version = ++auxiliaryRevision;
  const current = () => mounted && version === auxiliaryRevision && id === selectedId.value && token === getToken();
  auxiliaryBusy.value = true; error.value = "";
  try {
    for (const file of files) {
      const detail = await assetApi.upload("IMAGE", file);
      if (!current()) return;
      if (!Number.isSafeInteger(detail.asset.id) || detail.asset.id <= 0 || detail.asset.assetType !== "IMAGE" || typeof detail.asset.url !== "string" || !detail.asset.url.trim()) throw Error("上传未返回可用的图片素材");
      if (!existing.some(item => item.id === detail.asset.id)) existing.push({ id: detail.asset.id, url: detail.asset.url });
      patch({ referenceAssetIds: existing.map(item => item.id), referenceImages: existing.map(item => item.url) });
    }
  } catch (cause) { if (current()) error.value = errorMessage(cause); }
  finally { if (current()) auxiliaryBusy.value = false; }
}
async function uploadMain(event: Event, target: "reference" | "result" = "result") {
  const input = event.target as HTMLInputElement, file = input.files?.[0]; input.value = "";
  if (!selected.value || selectedLocked.value || busy.value || !file) return;
  if (!file.type.startsWith("image/")) { error.value = "请选择图片文件作为设定图"; return; }
  const id = selectedId.value, token = getToken(), version = ++bindRevision, signature = JSON.stringify(selected.value);
  const current = () => mounted && version === bindRevision && id === selectedId.value && token === getToken() && !selectedLocked.value;
  busy.value = true; error.value = "";
  try {
    const detail = await assetApi.upload("IMAGE", file);
    if (!current()) return;
    if (signature !== JSON.stringify(selected.value)) throw Error("上传期间设定已变化，图片已保存在素材库，请重新选择");
    if (!Number.isSafeInteger(detail.asset.id) || detail.asset.id <= 0 || detail.asset.assetType !== "IMAGE" || !detail.asset.url?.trim()) throw Error("上传未返回可用图片，原设定已保留");
    patch(target === "reference" ? { mainReferenceAssetId:detail.asset.id,mainReferenceImageUrl:detail.asset.url } : { assetId: detail.asset.id, imageUrl: detail.asset.url, imageSource: "UPLOAD" }); manualResultChosen.value = target === "result"; previewGenerated.value = false; visualPane.value = target;
  } catch (cause) { if (current()) error.value = errorMessage(cause); }
  finally { if (current()) busy.value = false; }
}
function toggleLock() {
  if (!selected.value) return;
  error.value = "";
  if (selectedLocked.value) { unlockOpen.value = true; return; }
  if (!hasAssetImage(selected.value)) { error.value = `“${selected.value.name}”还没有可保护的设定图，示例封面不算成品。请先点击“创作设定图”，或上传／从素材库选择成品图。`; return; }
  patch({ identityLocked: true });
}
function unlock() {
  if (!selected.value || !selectedLocked.value) return;
  emit("update:modelValue", props.modelValue.map(asset => asset.id === selectedId.value ? { ...asset, identityLocked: false } : asset));
  unlockOpen.value = false;
}
function askRemove() {
  if (!selected.value || selectedLocked.value) return;
  if (props.modelValue.some(asset => asset.identityId === selectedId.value && assetIsLocked(asset))) { error.value = "存在已固定的造型，请先解锁造型再删除主身份"; return; }
  removeTargetId.value = selected.value.id; removeOpen.value = true;
}
function remove() {
  const id = removeTargetId.value; if (!id) return;
  if (props.modelValue.some(asset => (asset.id === id || asset.identityId === id) && assetIsLocked(asset))) { error.value = "设定或关联造型已固定，请先解锁"; removeOpen.value = false; return; }
  emit("update:modelValue", props.modelValue.filter(a => a.id !== id).map(a => a.identityId === id ? { ...a, identityId: undefined } : a)); removeOpen.value = false;
}
</script>

<template>
  <ContentTransition class="cast-layout" :view-key="`${kind}:${selectedId}:${visualPane}`" preserve fill>
  <div class="cast-studio">
    <aside class="asset-categories">
      <span class="eyebrow">故事素材</span>
      <button v-for="category in categories" :key="category.id" :class="{active:kind===category.id}" @click="kind=category.id">
        <img class="category-cover" :src="categoryCover(category.id)" alt="" aria-hidden="true" /><span>{{ category.label }}</span><small>{{ modelValue.filter(a=>a.kind===category.id).length }}</small>
      </button>
    </aside>
    <section class="asset-list">
      <div class="list-head"><div><h3>{{ categories.find(c=>c.id===kind)?.label }}列表</h3><small>{{ items.length }} / 100</small></div><button class="btn icon sm" aria-label="添加素材设定" @click="add"><VIcon name="plus" :size="16" /></button></div>
      <div class="batch-actions"><button class="btn sm" :disabled="!checkedAssets.length" @click="generateMany(checkedAssets)">批量生成<span v-if="checkedAssets.length"> {{ checkedAssets.length }}</span></button><button class="btn ghost sm" :disabled="!missingImages.length" title="生成当前列表中尚无图片的设定" @click="generateMany(missingImages)">全部未生成</button></div>
      <div class="search-wrap"><VIcon name="search" :size="15" /><input v-model="query" class="input search" aria-label="搜索设定" placeholder="搜索名称或描述…" /></div>
      <label class="select-all"><input type="checkbox" :checked="allChecked" :disabled="!items.length" aria-label="全选当前列表" @change="toggleAll" /><span>全选</span><small>已选 {{ checkedAssets.length }} / {{ items.length }}</small></label>
      <div class="asset-rows">
        <article v-for="asset in items" :key="asset.id" class="asset-row" :class="{selected:asset.id===selectedId}">
          <input type="checkbox" :checked="checkedIds.has(asset.id)" :aria-label="'选择设定 '+asset.name" @change="toggleChecked(asset.id)" />
          <button class="asset-select" @click="selectedId=asset.id"><img loading="lazy" decoding="async" :src="coverFor(asset)" :alt="asset.imageUrl ? asset.name+'参考图' : '类型示例封面'" /><div><strong>{{ asset.name || '未命名设定' }}</strong><small>{{ asset.identityId ? '造型 · '+(asset.lookStage || '待命名阶段') : asset.kind==='character' ? '主身份' : asset.description || '暂无描述' }}</small><span class="asset-status">{{ generatingIds.includes(asset.id) ? '任务处理中' : asset.identityLocked ? '设定已固定' : asset.imageSource==='UPLOAD' ? '已上传成品图' : asset.imageSource==='LIBRARY' ? '已选择成品图' : asset.imageSource==='GENERATED' ? '已生成并回填' : generatedImages[asset.id] ? '已有生成结果' : asset.imageUrl ? '已关联参考图' : '示例封面 · 待完善' }}</span></div></button>
        </article>
        <div v-if="!items.length" class="list-empty">暂无匹配设定<button class="btn ghost sm" @click="add">添加第一个设定</button></div>
      </div>
    </section>
    <section class="asset-detail">
      <div class="detail-toolbar"><div><h3>{{ categories.find(c=>c.id===kind)?.label }}设定</h3></div><div class="row"><button v-if="pipelinePending && !pipelineRunning" type="button" class="btn primary sm" :disabled="identifying" @click="emit('pipeline-resume')">{{ pipelineResumeLabel || '继续原制作' }}</button><button v-else-if="!pipelineRunning" type="button" class="btn primary sm" :disabled="identifying" @click="emit('make')"><VIcon name="sparkle" :size="15" />一键生成制作</button><button v-if="pipelineRunning" type="button" class="btn sm" @click="emit('pipeline-stop')">停止制作</button><button v-if="pipelineRunning && !identifying" type="button" class="btn sm" @click="emit('make')">补齐其他设定图</button><span v-if="!pipelineRunning" class="make-summary">角色、场景、物品 · {{ missingAcross.length }} 张待制作</span><span v-if="pipelineStatus" class="pipeline-status" role="status">{{ pipelineStatus }}</span></div></div>
      <template v-if="selected">
        <label class="compact-selector">当前设定<select class="input" v-model="selectedId" aria-label="当前素材设定"><option v-for="asset in modelValue.filter(a=>a.kind===kind)" :key="asset.id" :value="asset.id">{{ asset.name }}</option></select></label>
        <header class="detail-heading"><div><span class="eyebrow">{{ selected.kind==='character' ? 'CHARACTER DESIGN' : selected.kind==='scene' ? 'SCENE DESIGN' : 'PROP DESIGN' }}</span><h2>{{ selected.name }}</h2></div><div class="row"><span v-if="autoFill && selectedLocked && selected.imageSource==='GENERATED'" class="auto-fixed"><VIcon name="check-circle" :size="14" />已自动固定</span><button class="btn sm" :disabled="busy || auxiliaryBusy || generating || adoptingIds.includes(selected.id)" :aria-pressed="selectedLocked" :aria-describedby="error ? 'cast-setting-error' : undefined" :title="!selectedLocked && !hasAssetImage(selected) ? '先创作设定图，或上传／从素材库选择成品图，再保护设定' : undefined" @click="toggleLock">{{ selectedLocked ? autoFill ? '修改设定' : '解锁设定' : autoFill ? '保护设定（可选）' : '固定设定' }}</button><button class="btn ghost sm danger" :disabled="selectedLocked" @click="askRemove"><VIcon name="trash" :size="15" />删除</button></div></header>
        <p v-if="error" id="cast-setting-error" class="error" role="alert">{{ error }}</p>
        <div class="detail-grid" :class="{'character-layout':selected.kind==='character'}">
          <div class="asset-visual">
            <div class="visual-header"><div class="pane-tabs" role="tablist" aria-label="设定图片"><button role="tab" :aria-selected="visualPane==='reference'" @click="visualPane='reference'">参考图</button><button role="tab" :aria-selected="visualPane==='result'" @click="visualPane='result'">成品图 <span>{{ resultSrc ? '1' : '0' }}</span></button></div><span class="layout-badge">当前布局：{{ imageLayout?.label }} · {{ imageRatio }}</span></div>
            <div class="reference-frame" :style="{aspectRatio:imageRatio.replace(':',' / ')}">
              <img v-if="activeSrc" :src="activeSrc" :class="{'example-cover':exampleVisible}" :alt="referenceAlt" />
              <div v-else class="result-empty"><VIcon name="image" :size="32" /><strong>暂无成品图</strong></div>
              <div v-if="generating" class="asset-generating" role="status"><span class="asset-spinner" /><strong>正在制作{{ selected.kind==='character' ? '角色' : selected.kind==='scene' ? '场景' : '物品' }} · {{ selected.name }}</strong><span>完成后自动回填并固定</span></div>
              <span v-if="activeSrc" class="reference-label">{{ visualPane==='result' ? resultLabel : selected.imageUrl ? '主参考素材 · 用于后续生成' : '示例封面 · 未关联素材' }}</span>
            </div>
            <div class="preview-tools"><p v-if="characterExample" class="sheet-guide">头肩特写 + 正面 / 侧面 / 背面全身</p><button type="button" class="btn ghost sm" :disabled="!activeSrc" aria-haspopup="dialog" :aria-label="'放大查看'+selected.name+'参考图'" @click="previewOpen=true"><VIcon name="maximize" :size="15" />放大查看</button><button v-if="visualPane==='result' && preferOwnedResult && generatedImages[selected.id]" type="button" class="btn ghost sm" @click="previewGenerated=true">查看生成结果</button><button v-if="visualPane==='result' && generatedResultVisible && ownedResultSrc" type="button" class="btn ghost sm" @click="previewGenerated=false;manualResultChosen=true">查看当前成品图</button></div>
            <div class="reference-actions"><button class="btn sm" :disabled="busy || selectedLocked" @click="mainUploadInput?.click()"><VIcon name="upload" :size="15" />{{ busy ? '正在上传…' : '上传成品图' }}</button><input ref="mainUploadInput" type="file" accept="image/*" hidden aria-label="上传设定成品图" @change="uploadMain" /><button class="btn sm" :disabled="busy || selectedLocked" @click="openPicker('result')"><VIcon name="folder" :size="15" />从素材库选择成品图</button><button v-if="visualPane==='reference'" class="btn ghost sm" :disabled="busy || selectedLocked" @click="openPicker('reference')">选择主参考图</button><button v-if="visualPane==='reference'" type="button" class="btn ghost sm" :disabled="busy || selectedLocked" @click="referenceUploadInput?.click()">上传主参考图</button><input ref="referenceUploadInput" type="file" accept="image/*" hidden aria-label="上传设定主参考图" @change="uploadMain($event,'reference')" /><span>{{ selected.assetId ? '已关联素材 #'+selected.assetId : '尚未关联参考素材' }}</span></div>
            <div v-if="!autoFill && visualPane==='result' && generatedResultVisible" class="adopt-result"><button class="btn primary sm" :disabled="adoptingIds.includes(selected.id) || selectedLocked" @click="emit('adopt-result',selected)"><VIcon name="check-circle" :size="15" />{{ adoptingIds.includes(selected.id) ? '正在固定设定图…' : '确认并固定设定图' }}</button></div>
            <section class="auxiliary-references" aria-label="辅助参考图"><div class="auxiliary-heading"><strong>辅助参考图 <span>{{ auxiliaryReferences.length }} / 5</span></strong><span v-if="auxiliaryBusy" role="status">正在读取图片…</span></div><div v-if="auxiliaryReferences.length" class="auxiliary-images"><figure v-for="(reference,index) in auxiliaryReferences" :key="reference.id"><img :src="reference.url" :alt="selected.name+'辅助参考图 '+(index+1)" /><button class="btn icon" :aria-label="'移除辅助参考图 '+(index+1)" :disabled="auxiliaryBusy || selectedLocked" @click="removeAuxiliary(index)"><VIcon name="x" :size="11" /></button></figure></div><div class="auxiliary-actions"><button class="btn ghost sm" :disabled="auxiliaryBusy || selectedLocked" @click="openAuxiliary"><VIcon name="folder" :size="14" />选择辅助参考图</button><button class="btn ghost sm" :disabled="auxiliaryBusy || selectedLocked || auxiliaryReferences.length>=5" @click="uploadInput?.click()"><VIcon name="upload" :size="14" />上传图片</button><input ref="uploadInput" type="file" accept="image/*" multiple hidden aria-label="上传辅助参考图" @change="uploadAuxiliary" /></div></section>
            <div class="prompt-summary"><span>项目画面风格：{{ visualStyle || '未设置' }}</span><button class="link-btn" @click="promptOpen=true"><VIcon name="eye" :size="14" />查看实际生成提示词</button></div>
            <details class="visual-requirements"><summary>补充画面要求（选填）</summary><textarea class="input" rows="3" :value="selected.imagePrompt || ''" :disabled="selectedLocked || generating" maxlength="2000" aria-label="补充画面要求" @input="patch({imagePrompt:($event.target as HTMLTextAreaElement).value})" /></details>
            <div class="image-layout-controls"><label class="field"><span>布局形式</span><select class="input" :value="imageLayout?.value" :disabled="selectedLocked || generating" aria-label="设定图布局" @change="patch({layoutStyle:($event.target as HTMLSelectElement).value})"><option v-if="imageLayout?.value==='场景四视图'" value="场景四视图">场景四视图 · 1:1</option><option v-for="layout in assetLayoutOptions(selected)" :key="layout.value" :value="layout.value">{{ layout.label }}</option></select></label><label class="field"><span>画面比例</span><select class="input" :value="imageRatio" :disabled="selectedLocked || generating || !!imageLayout?.aspectRatio" aria-label="设定图画面比例" @change="patch({imageAspectRatio:($event.target as HTMLSelectElement).value as AssetImageRatio})"><option v-for="ratio in ASSET_IMAGE_RATIOS" :key="ratio" :value="ratio">{{ ratio }}</option></select></label></div>
          </div>
          <div class="detail-fields">
            <div v-if="kind==='character'" class="identity-bar"><span>{{ selected.identityId ? '同一角色的造型变体' : '独立主角色' }}</span><button class="link-btn" @click="addVariant"><VIcon name="plus" :size="14" />添加同角色造型</button></div>
            <label v-if="kind==='character'" class="field"><span>固定声线描述</span><textarea class="input" :value="selected.voiceDescription || ''" :disabled="selectedLocked" maxlength="500" rows="2" placeholder="声线、语气、语速。声音设定用于视频，不写在人物图中。" @input="patch({voiceDescription:($event.target as HTMLTextAreaElement).value})" /></label>
            <label class="field"><span>{{ kind==='character' ? '角色名称' : kind==='scene' ? '场景名称' : '物品名称' }}</span><input class="input" :value="selected.name" :disabled="selectedLocked" maxlength="100" aria-label="设定名称" @input="patch({name:($event.target as HTMLInputElement).value})" /></label>
            <label class="field"><span>{{ kind==='character' ? '角色描述' : kind==='scene' ? '空间与氛围' : '材质与特征' }}</span><textarea class="input description" :value="selected.description" :disabled="selectedLocked" maxlength="2000" aria-label="设定描述" :placeholder="kind==='character' ? '外观、发型、服饰、体型、标志性特征与人物关系…' : kind==='scene' ? '地点、空间关系、时间、光线与环境细节…' : '形状、色彩、材质与关键细节…'" @input="patch({description:($event.target as HTMLTextAreaElement).value})" /></label>
            <div class="tidy-row"><button v-if="identificationEnabled" class="btn sm" :disabled="identifying || !selected.name.trim()" @click="emit('optimize-description', selected)"><VIcon name="wand" :size="14" />AI优化描述</button><button class="btn ghost sm" :disabled="selectedLocked || !selected.description.trim()" @click="tidyDescription">本地整理描述</button></div>
            <template v-if="kind==='character'"><div class="identity-fields"><label class="field"><span>关联主身份</span><select class="input" :value="selected.identityId || ''" :disabled="selectedLocked" aria-label="关联主身份" @change="patch({identityId:($event.target as HTMLSelectElement).value || undefined})"><option value="">独立主角色</option><option v-for="identity in identities" :key="identity.id" :value="identity.id">{{ identity.name }}</option></select></label><label class="field"><span>造型阶段</span><input class="input" :value="selected.lookStage || ''" :disabled="selectedLocked" placeholder="例如：雨夜 / 工作装" maxlength="100" @input="patch({lookStage:($event.target as HTMLInputElement).value})" /></label></div><div v-if="variants.length" class="variant-list"><span>同身份造型</span><button v-for="variant in variants" :key="variant.id" :class="{active:variant.id===selectedId}" @click="selectedId=variant.id">{{ variant.lookStage || variant.name }}</button></div></template>
            <button class="btn primary generate-button" :disabled="!selected.name.trim() || selectedLocked || generating" @click="generateSelected"><VIcon name="sparkle" :size="16" />{{ generating ? '任务处理中' : '创作设定图' }}</button>
          </div>
        </div>
      </template>
      <div v-else class="detail-empty"><img class="empty-cover" :src="CATEGORY_COVERS[kind]" :alt="categories.find(c=>c.id===kind)?.label+'类型示例封面'" /><span class="example-caption">示例封面</span><h2>为故事建立视觉档案</h2><p>从剧本识别角色与场景，或手动添加设定。</p><button class="btn primary" @click="add">添加设定</button></div>
      <p v-if="error && !selected" class="error" role="alert">{{ error }}</p><p v-if="localNotice" class="local-notice" role="status">{{ localNotice }}</p>
    </section>
    <ModalDialog :open="unlockOpen" title="解锁设定" @close="unlockOpen=false"><p>解锁“{{ selected?.name }}”后可修改描述、身份和设定图，后续生成将使用修改后的内容。已经提交的任务保持原快照。</p><template #footer><button class="btn" @click="unlockOpen=false">保留固定</button><button class="btn primary" @click="unlock">解锁设定</button></template></ModalDialog>
    <ModalDialog :open="removeOpen" title="删除素材设定" @close="removeOpen=false"><p>删除“{{ removeTargetName }}”的设定与本项目关联，素材库中的原图保留。其造型变体将解除主身份关联。</p><template #footer><button class="btn" @click="removeOpen=false">取消</button><button class="btn primary" @click="remove">删除设定</button></template></ModalDialog>
    <ModalDialog :open="pickerOpen" :title="pickerTarget==='result' ? '选择设定成品图' : '选择主参考图片'" :width="700" @close="pickerOpen=false"><StudioReferencePicker :model-value="pickerTarget==='reference' ? (selected?.mainReferenceAssetId ? [selected.mainReferenceAssetId] : []) : (selected?.assetId ? [selected.assetId] : [])" :disabled="busy" :max="1" @update:model-value="bind" /></ModalDialog>
    <ModalDialog :open="auxiliaryOpen" title="选择辅助参考图" :width="700" @close="auxiliaryOpen=false"><StudioReferencePicker v-model="auxiliaryDraft" :disabled="auxiliaryBusy" :max="5" /><template #footer><button class="btn" :disabled="auxiliaryBusy" @click="auxiliaryOpen=false">取消</button><button class="btn primary" :disabled="auxiliaryBusy" @click="bindAuxiliary">{{ auxiliaryBusy ? '正在关联…' : '使用 '+auxiliaryDraft.length+' 张辅助参考图' }}</button></template></ModalDialog>
    <ModalDialog :open="previewOpen && !!selected" :title="previewTitle" :width="1120" @close="previewOpen=false"><img class="expanded-reference" :src="activeSrc" :alt="referenceAlt" /><p v-if="characterExample" class="sheet-guide expanded-guide">同一角色：头肩特写 + 正面 / 侧面 / 背面全身</p><p class="preview-caption">{{ visualPane==='result' ? resultLabel : selected?.imageUrl ? '主参考素材 · 用于后续生成' : '示例封面 · 未关联素材，仅用于展示设定形式' }}</p></ModalDialog>
    <ModalDialog :open="promptOpen" title="实际生成提示词" :width="760" @close="promptOpen=false"><textarea class="input prompt-view" :value="designPrompt" readonly rows="16" aria-label="设定完整提示词" /></ModalDialog>
    <ModalDialog :open="checkOpen" title="素材完整性校对" :width="680" @close="checkOpen=false"><p class="dialog-note">本地检查名称、描述、主身份与素材关联，不判断图片内容。未关联参考图的设定也可先以文字创作。</p><p v-if="!checks.length" class="check-success"><VIcon name="check-circle" />当前设定字段与素材关联完整。</p><button v-for="item in checks" :key="item.asset.id" class="check-row" @click="goToAsset(item.asset)"><strong>{{ item.asset.name || '未命名设定' }}</strong><span>{{ item.messages.join('；') }}</span><VIcon name="chevron-right" :size="15" /></button></ModalDialog>
  </div>
  </ContentTransition>
</template>

<style scoped>
.cast-layout{height:100%;overflow:hidden}.cast-studio{height:100%;grid-template-rows:minmax(0,1fr);display:grid;grid-template-columns:116px 252px minmax(0,1fr);min-height:0;background:var(--surface)}
.asset-categories{border-right:1px solid var(--border);padding:22px 10px;display:flex;flex-direction:column;gap:8px}.eyebrow{font-size:10px;letter-spacing:1.4px;color:var(--faint)}.asset-categories>.eyebrow{margin:0 8px 13px}.asset-categories>button{display:flex;align-items:center;gap:8px;background:none;border:1px solid transparent;border-radius:9px;padding:11px 8px;font-size:12px}.asset-categories>button.active{background:var(--primary-soft);border-color:var(--border);font-weight:550}.category-cover{width:26px;height:26px;object-fit:cover;border-radius:6px;flex:none}.asset-categories small{margin-left:auto;color:var(--faint);font-weight:400}.category-foot{margin-top:auto;padding:16px 8px;color:var(--faint)}.category-foot p{font-size:11px;line-height:1.9}
.asset-list{display:flex;flex-direction:column;min-height:0;border-right:1px solid var(--border);padding:18px 12px}.list-head{display:flex;align-items:center;justify-content:space-between;margin-bottom:16px}.list-head>div{display:flex;align-items:center;gap:8px}h3{font-size:13px;font-weight:550;margin:0}.list-head small{font-size:10px;color:var(--faint)}.batch-actions{display:flex;gap:5px}.batch-actions .btn{font-size:11px;padding:7px 9px;flex:1;justify-content:center}.batch-note{font-size:10px;line-height:1.7;color:var(--faint);margin:8px 0 17px}.search-wrap{position:relative}.search-wrap>svg{position:absolute;left:10px;top:10px;color:var(--faint)}.search{height:35px;font-size:12px;padding-left:31px}.select-all{display:flex;align-items:center;gap:7px;font-size:11px;margin:16px 3px 12px;color:var(--muted)}.select-all small{margin-left:auto;font-size:10px;color:var(--faint)}input[type=checkbox]{accent-color:var(--primary);flex:none}.asset-rows{overflow:auto;min-height:0}.asset-row{display:flex;align-items:center;gap:7px;padding:9px 8px;border:1px solid transparent;border-radius:9px;margin-bottom:7px}.asset-row.selected{background:var(--primary-soft);border-color:var(--border)}.asset-row>input{margin:0}.asset-select{min-width:0;display:flex;align-items:center;gap:9px;flex:1;text-align:left;background:none;border:0;padding:0}.asset-select>img{width:40px;height:48px;object-fit:cover;border-radius:6px;flex:none}.asset-select>div{min-width:0}.asset-select strong{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-size:12px;font-weight:500}.asset-select small,.asset-status{display:block;font-size:10px;color:var(--faint);margin-top:5px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.asset-status{font-size:9px}.list-empty{display:flex;flex-direction:column;gap:14px;align-items:center;padding:40px 5px;color:var(--faint);font-size:12px}
.asset-detail{min-width:0;overflow:auto;padding:0 25px 26px}.detail-toolbar{display:flex;align-items:center;justify-content:space-between;gap:15px;padding:21px 0;border-bottom:1px solid var(--border);margin-bottom:23px}.detail-toolbar p{font-size:11px;color:var(--faint);margin:7px 0 0}.detail-toolbar>.row{gap:7px;flex-wrap:wrap}.pipeline-status{font-size:11px;color:var(--muted)}.detail-toolbar .btn{font-size:11px}.compact-selector{display:none}.detail-heading{display:flex;justify-content:space-between;align-items:center;margin-bottom:22px}h2{font-size:20px;font-weight:550;margin:7px 0 0}.detail-grid{display:grid;grid-template-columns:minmax(230px,1fr) minmax(230px,1fr);gap:28px}.asset-visual{min-width:0}.visual-header{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:13px;flex-wrap:wrap}.pane-tabs{display:flex;gap:2px;border-bottom:1px solid var(--border)}.pane-tabs button{border:0;border-bottom:2px solid transparent;padding:7px 10px;background:none;font-size:12px;color:var(--faint)}.pane-tabs button[aria-selected=true]{color:var(--text);border-bottom-color:var(--text)}.pane-tabs span{font-size:10px;margin-left:3px}.layout-badge{font-size:10px;color:var(--muted);background:var(--primary-soft);border:1px solid var(--border);border-radius:5px;padding:5px 7px}.reference-frame{position:relative;aspect-ratio:4/3;background:var(--bg-mint);border:1px solid var(--border);border-radius:11px;display:grid;place-items:center;overflow:hidden;margin-bottom:12px}.reference-frame>img{width:100%;height:100%;min-height:0;object-fit:contain}.reference-frame>img.example-cover{object-fit:cover}.reference-label{position:absolute;bottom:10px;left:10px;background:var(--surface);padding:5px 8px;border:1px solid var(--border);border-radius:5px;font-size:10px;color:var(--muted)}.result-empty{display:flex;flex-direction:column;align-items:center;text-align:center;color:var(--faint);gap:12px;padding:26px}.result-empty strong{font-size:13px;font-weight:400}.result-empty p{font-size:11px;line-height:1.8;margin:0}.preview-tools{display:flex;align-items:center;justify-content:flex-end;flex-wrap:wrap;gap:10px;margin:0 0 12px}.sheet-guide{margin:0;font-size:11px;line-height:1.8;color:var(--muted);flex:1}.example-note{font-size:11px;line-height:1.8;color:var(--faint);margin:0 0 14px}.reference-actions{display:flex;gap:12px;align-items:center;flex-wrap:wrap}.reference-actions>span{font-size:10px;color:var(--faint)}.prompt-summary{display:flex;flex-direction:column;align-items:flex-start;gap:10px;background:var(--primary-soft);border:1px solid var(--border);border-radius:9px;padding:13px;margin-top:19px;font-size:11px;color:var(--muted)}.prompt-summary .link-btn{font-size:11px;display:flex;align-items:center;gap:5px}
.detail-fields{display:flex;flex-direction:column;gap:17px}.field{font-size:12px;color:var(--muted);gap:7px}.field .input{font-size:12px;line-height:1.8}.description{min-height:155px}.identity-bar{display:flex;justify-content:space-between;align-items:center;gap:10px;font-size:11px;color:var(--muted)}.identity-bar .link-btn{display:flex;align-items:center;gap:4px;font-size:11px}.identity-fields{display:grid;grid-template-columns:1fr 1fr;gap:14px}.variant-list{display:flex;gap:6px;flex-wrap:wrap;align-items:center}.variant-list>span{font-size:10px;color:var(--faint);margin-right:4px}.variant-list>button{font-size:10px;background:none;border:1px solid var(--border);border-radius:5px;padding:5px 7px}.variant-list>button.active{background:var(--primary-soft)}.tidy-row{display:flex;align-items:center;gap:10px;margin-top:-8px;flex-wrap:wrap}.tidy-row small{font-size:10px;color:var(--faint)}.design-note{display:flex;align-items:flex-start;gap:7px;color:var(--faint);font-size:11px;line-height:1.8}.design-note svg{flex:none;margin-top:2px}.design-note p{margin:0}.generate-button{justify-content:center;margin-top:4px}.generation-note{font-size:10px;color:var(--faint);margin:-9px 0 0;line-height:1.8}
.detail-grid.character-layout{grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:24px}.character-layout .reference-frame{aspect-ratio:2/1;grid-template-rows:minmax(0,1fr) auto}.character-layout .reference-frame>img{object-fit:contain}.character-layout .reference-label{position:static;justify-self:start;margin:0 10px 10px}.character-layout .detail-fields{display:flex;flex-direction:column;gap:17px}
.image-layout-controls{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:12px;margin-top:16px}.visual-requirements{margin-top:14px;font-size:12px;color:var(--muted)}.visual-requirements summary{cursor:pointer}.visual-requirements textarea{margin-top:10px}
.detail-empty{display:flex;flex-direction:column;align-items:center;justify-content:center;min-height:420px;color:var(--faint);padding:30px;text-align:center}.empty-cover{width:min(300px,70%);aspect-ratio:4/3;object-fit:cover;border-radius:13px;border:1px solid var(--border);margin-bottom:9px}.example-caption{font-size:10px;margin-bottom:15px}.detail-empty p{font-size:12px;margin-bottom:22px}.error{color:var(--danger);font-size:12px}.local-notice{color:var(--muted);font-size:11px;line-height:1.8}.expanded-reference{display:block;width:100%;height:auto;max-height:calc(100vh - 210px);object-fit:contain;background:var(--bg-mint);border:1px solid var(--border);border-radius:9px}.expanded-guide{margin-top:14px}.preview-caption,.dialog-note{margin:10px 0 14px;color:var(--faint);font-size:12px;line-height:1.8}.prompt-view{font-size:12px;line-height:1.9}.check-row{display:grid;grid-template-columns:110px minmax(0,1fr) 15px;gap:14px;align-items:center;width:100%;text-align:left;background:none;border:0;border-bottom:1px solid var(--border);padding:15px 0;font-size:12px}.check-row strong{font-weight:500;overflow:hidden;text-overflow:ellipsis}.check-row span{color:var(--muted);line-height:1.8}.check-success{font-size:13px;display:flex;align-items:center;gap:8px}
@media(max-width:1350px){.cast-studio{grid-template-columns:102px 215px minmax(0,1fr)}.asset-detail{padding:0 20px 24px}.detail-grid{grid-template-columns:minmax(0,1fr)}.detail-toolbar{align-items:flex-start;flex-direction:column}.batch-actions{flex-direction:column}.reference-frame{max-height:460px}}
@media(max-width:850px){.cast-studio{grid-template-columns:82px minmax(0,1fr)}.asset-list{display:none}.compact-selector{display:flex;flex-direction:column;gap:7px;font-size:12px;margin-bottom:20px}.asset-categories{padding:18px 4px}.asset-categories>.eyebrow{margin:0 5px 10px}.asset-categories>button{gap:5px;padding:10px 5px}.category-cover{width:23px;height:23px}.category-foot{display:none}.asset-detail{padding:0 16px 20px}.identity-fields{grid-template-columns:1fr}.layout-badge{font-size:9px}.reference-frame{max-height:none}.check-row{grid-template-columns:80px minmax(0,1fr) 15px}}
@media(max-width:1200px){.detail-grid.character-layout{grid-template-columns:minmax(0,1fr)}}
.adopt-result{display:flex;flex-direction:column;align-items:flex-start;gap:7px;margin-top:16px}.adopt-result>.btn{font-size:11px}.adopt-result>p{font-size:10px;line-height:1.8;color:var(--faint);margin:0}
.auxiliary-references{border-top:1px solid var(--border);margin-top:18px;padding-top:14px}.auxiliary-heading{display:flex;justify-content:space-between;align-items:center;gap:8px;font-size:11px}.auxiliary-heading strong{font-weight:500}.auxiliary-heading span{font-size:10px;color:var(--faint);font-weight:400;margin-left:5px}.auxiliary-images{display:flex;gap:8px;flex-wrap:wrap;margin-top:12px}.auxiliary-images figure{position:relative;width:56px;height:56px;margin:0;border:1px solid var(--border);border-radius:7px}.auxiliary-images img{width:100%;height:100%;object-fit:contain;border-radius:7px}.auxiliary-images .btn{position:absolute;top:-5px;right:-5px;width:18px;height:18px;min-height:18px;border-radius:50%;background:var(--surface);padding:0}.auxiliary-actions{display:flex;gap:9px;margin-top:10px;flex-wrap:wrap}.auxiliary-actions .btn{font-size:10px}.auxiliary-references>p{font-size:10px;color:var(--faint);line-height:1.8;margin:7px 0 0}
.make-summary,.auto-fixed{display:inline-flex;align-items:center;gap:6px;font-size:11px;color:var(--muted)}.asset-generating{position:absolute;inset:0;background:var(--surface);display:flex;align-items:center;justify-content:center;flex-direction:column;gap:15px;padding:24px;text-align:center}.asset-generating strong{font-size:13px;font-weight:500}.asset-generating>span:last-child{font-size:11px;color:var(--muted)}.asset-spinner{width:28px;height:28px;border:2px solid var(--border);border-top-color:var(--text);border-radius:50%;animation:asset-spin 1s linear infinite}@keyframes asset-spin{to{transform:rotate(360deg)}}@media(prefers-reduced-motion:reduce){.asset-spinner{animation:none}}
</style>
