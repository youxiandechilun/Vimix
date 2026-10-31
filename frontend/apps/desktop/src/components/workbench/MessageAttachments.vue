<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { assetApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import type { MessageAttachment } from "@/types/content";

const props = defineProps<{ attachments: MessageAttachment[] }>();
const openTextId = ref<number | null>(null), loadingId = ref<number | null>(null);
const text = ref(""), error = ref("");
let active = true, revision = 0;
onBeforeUnmount(() => { active = false; revision++; });
watch(() => props.attachments.map(item => item.id).join(","), () => {
  revision++; openTextId.value = null; loadingId.value = null; text.value = ""; error.value = "";
});
const safeUrl = (value: string | null): string | undefined => value && (/^https?:\/\//i.test(value) || /^\/(?!\/)/.test(value)) ? value : undefined;
const imageUrl = (item: MessageAttachment) => safeUrl(item.thumbnailUrl) || safeUrl(item.url);
const icon = (item: MessageAttachment) => item.assetType === "VIDEO" ? "video" : item.assetType === "AUDIO" ? "audio" : item.assetType === "IMAGE" ? "image" : "text";

async function readText(item: MessageAttachment): Promise<void> {
  if (loadingId.value !== null) return;
  if (openTextId.value === item.id) { revision++; openTextId.value = null; text.value = ""; error.value = ""; return; }
  const token = getToken(), expected = ++revision;
  loadingId.value = item.id; openTextId.value = item.id; text.value = ""; error.value = "";
  const current = () => active && expected === revision && token === getToken() && props.attachments.some(value => value.id === item.id);
  try {
    const detail = await assetApi.get(item.id);
    if (!current()) return;
    if (detail.asset.id !== item.id || detail.asset.assetType !== "TEXT" || detail.textContent === null)
      throw Error("文本附件暂不可读取");
    text.value = detail.textContent;
  } catch (cause) { if (current()) error.value = errorMessage(cause); }
  finally { if (current()) loadingId.value = null; }
}
</script>

<template>
  <div v-if="attachments.length" class="message-attachments" role="group" aria-label="本条消息附件">
    <template v-for="item in attachments" :key="item.id">
      <a v-if="item.assetType==='IMAGE' && imageUrl(item)" class="message-image" :href="safeUrl(item.url) || imageUrl(item)" target="_blank" rel="noopener noreferrer" :aria-label="`查看图片 ${item.name}`">
        <img :src="imageUrl(item)" :alt="item.name" loading="lazy" /><span :title="item.name">{{ item.name }}</span>
      </a>
      <button v-else-if="item.assetType==='TEXT'" type="button" class="message-file" :aria-expanded="openTextId===item.id" :disabled="loadingId!==null" @click="readText(item)">
        <VIcon name="text" :size="23" /><span><strong>{{ item.name }}</strong><small>{{ loadingId===item.id ? '正在读取…' : openTextId===item.id ? '收起文本' : '文本文件 · 点击查看' }}</small></span>
      </button>
      <a v-else-if="safeUrl(item.url)" class="message-file" :href="safeUrl(item.url)" target="_blank" rel="noopener noreferrer">
        <VIcon :name="icon(item)" :size="23" /><span><strong>{{ item.name }}</strong><small>{{ item.assetType==='VIDEO' ? '视频附件' : item.assetType==='AUDIO' ? '音频附件' : '图片附件' }}</small></span>
      </a>
      <span v-else class="message-file unavailable"><VIcon :name="icon(item)" :size="23" /><span><strong>{{ item.name }}</strong><small>附件暂不可读取</small></span></span>
    </template>
    <div v-if="openTextId!==null" class="text-preview">
      <p v-if="error" role="alert">{{ error }}</p><pre v-else-if="text">{{ text }}</pre>
    </div>
  </div>
</template>

<style scoped>
.message-attachments{display:flex;justify-content:flex-end;flex-wrap:wrap;gap:10px;max-width:100%;margin-bottom:10px}
.message-image{display:flex;flex-direction:column;gap:5px;max-width:160px;text-decoration:none;color:var(--muted)}
.message-image img{display:block;width:160px;height:150px;max-width:100%;object-fit:contain;border:1px solid var(--border);border-radius:14px;background:var(--surface-soft)}
.message-image span{font-size:11px;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.message-file{display:flex;align-items:center;gap:11px;max-width:min(300px,100%);min-width:160px;padding:12px 14px;border:1px solid var(--border);border-radius:13px;background:var(--surface);color:var(--text);text-decoration:none;text-align:left}
.message-file>svg{flex:none}.message-file>span{min-width:0}.message-file strong{display:block;font-size:13px;font-weight:500;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.message-file small{display:block;margin-top:5px;color:var(--muted);font-size:11px}.unavailable{color:var(--muted)}
.text-preview{flex-basis:100%;max-width:100%;text-align:left}.text-preview pre{white-space:pre-wrap;overflow-wrap:anywhere;max-height:280px;overflow:auto;background:var(--surface-soft);border:1px solid var(--border);border-radius:10px;padding:12px;font-size:12px;line-height:1.8}.text-preview p{color:var(--danger);font-size:12px}
</style>
