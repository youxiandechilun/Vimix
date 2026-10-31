<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import { assetApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import VIcon from "@/components/common/VIcon.vue";
import type { Asset } from "@/types/content";

const props = defineProps<{ modelValue: number[]; disabled?: boolean; max?: number }>();
const emit = defineEmits<{ "update:modelValue": [ids: number[]] }>();
const images = ref<Asset[]>([]), keyword = ref(""), page = ref(1), total = ref(0), loading = ref(false), error = ref("");
let revision = 0;
async function load(): Promise<void> {
  const version = ++revision, token = getToken(); loading.value = true; error.value = "";
  try { const result = await assetApi.list("IMAGE", keyword.value.trim(), page.value, 12);
    if (version === revision && token === getToken()) { images.value = result.list; total.value = result.total; }
  } catch (cause) { if (version === revision && token === getToken()) error.value = errorMessage(cause); }
  finally { if (version === revision) loading.value = false; }
}
function toggle(id: number): void {
  if (props.disabled) return;
  if (props.modelValue.includes(id)) emit("update:modelValue", props.modelValue.filter(value => value !== id));
  else if (props.max === 1) emit("update:modelValue", [id]);
  else if (props.modelValue.length < (props.max ?? 7)) emit("update:modelValue", [...props.modelValue, id]);
}
function search(): void { if (page.value !== 1) page.value = 1; else void load(); }
watch(page, () => { void load(); }, { immediate: true });
onBeforeUnmount(() => { revision++; });
</script>

<template>
  <section class="studio-reference-picker" aria-label="参考图片素材库"><form @submit.prevent="search"><VIcon name="search" :size="17" /><input v-model="keyword" aria-label="搜索参考图片" placeholder="搜索素材名称" /><button type="submit" class="btn sm" :disabled="loading">搜索</button></form><div class="selection-summary"><span>已选 {{ modelValue.length }} / {{ max ?? 7 }} 张，点击图片可选择或移除</span><button v-if="modelValue.length" type="button" :disabled="disabled" @click="emit('update:modelValue', [])">清空选择</button></div><div v-if="loading" class="loading" role="status">正在读取图片素材…</div><div v-else-if="images.length" class="image-grid"><button v-for="image in images" :key="image.id" type="button" :class="{ chosen: modelValue.includes(image.id) }" :aria-pressed="modelValue.includes(image.id)" :disabled="disabled || max !== 1 && !modelValue.includes(image.id) && modelValue.length >= (max ?? 7)" @click="toggle(image.id)"><span class="asset-image"><img loading="lazy" decoding="async" v-if="image.url" :src="image.url" :alt="image.name" /><VIcon v-else name="image" :size="25" /><span v-if="modelValue.includes(image.id)" class="check"><VIcon name="check" :size="13" /></span></span><strong>{{ image.name }}</strong></button></div><p v-else-if="!error" class="empty">{{ keyword ? '没有找到匹配的图片。' : '素材库还没有图片，可以先上传参考图。' }}</p><p v-if="error" class="error" role="alert">{{ error }}<button type="button" @click="load">重试</button></p><footer v-if="total > 12"><button type="button" class="btn sm" :disabled="loading || page <= 1" @click="page--">上一页</button><span>{{ page }} / {{ Math.ceil(total / 12) }}</span><button type="button" class="btn sm" :disabled="loading || page * 12 >= total" @click="page++">下一页</button></footer></section>
</template>

<style scoped>
form { display: flex; align-items: center; gap: 9px; border: 1px solid var(--border); border-radius: 9px; padding: 6px 8px 6px 12px; }form > svg { color: var(--muted); }input { flex: 1; min-width: 0; border: 0; background: none; outline: 0; font: inherit; font-size: 14px; color: var(--text); }.selection-summary { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin: 16px 0; font-size: 12px; color: var(--muted); }.selection-summary button, .error button { background: none; border: 0; color: var(--text-2); font-size: inherit; cursor: pointer; padding: 0; }.selection-summary button:hover, .error button:hover { text-decoration: underline; }.image-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 13px; }.image-grid > button { min-width: 0; padding: 0; border: 0; background: none; color: var(--text-2); text-align: left; }.asset-image { position: relative; display: grid; place-items: center; aspect-ratio: 1; border: 1px solid var(--border); border-radius: 9px; padding: 6px; overflow: hidden; }.asset-image img { width: 100%; height: 100%; object-fit: contain; }.chosen .asset-image { border-color: var(--text); outline: 1px solid var(--text); }.asset-image .check { position: absolute; right: 7px; bottom: 7px; display: grid; place-items: center; background: var(--primary); color: var(--on-primary); width: 20px; height: 20px; border-radius: 50%; }.image-grid strong { display: block; margin-top: 8px; font-size: 12px; font-weight: 400; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }.loading, .empty { text-align: center; margin: 45px 0; color: var(--muted); font-size: 14px; }.error { color: var(--danger); font-size: 13px; }.error button { margin-left: 9px; }footer { display: flex; align-items: center; justify-content: center; gap: 12px; margin-top: 20px; font-size: 12px; color: var(--muted); }@media(max-width: 600px) { .image-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); } }
</style>
