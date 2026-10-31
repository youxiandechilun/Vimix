<script setup lang="ts">
import { ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { useUploads } from "@/stores/uploads";
import { fileSize, dateTime } from "@/utils/format";
import type { AssetDetail } from "@/types/content";

/** 上传弹窗与队列共用后台上传状态；关闭弹窗后上传继续。 */
defineProps<{ open: boolean }>();
const emit = defineEmits<{ close: []; uploaded: [assets: AssetDetail[]] }>();
const uploads = useUploads();
const input = ref<HTMLInputElement | null>(null);
const over = ref(false);

async function add(files: FileList | null): Promise<void> {
  if (!files) return;
  const results = await Promise.all([...files].map((f) => uploads.enqueue(f)));
  const uploaded = results.filter((r): r is AssetDetail => Boolean(r));
  if (uploaded.length) emit("uploaded", uploaded);
}
function onDrop(e: DragEvent): void {
  over.value = false;
  void add(e.dataTransfer?.files ?? null);
}
</script>

<template>
  <ModalDialog :open="open" title="上传素材" :width="680" @close="emit('close')">
    <div class="up">
    <button type="button" class="drop" :class="{ over }" @click="input?.click()" @dragover.prevent="over = true" @dragleave="over = false" @drop.prevent="onDrop">
      <VIcon name="upload" :size="42" :stroke="1.6" />
      <strong>点击或拖拽文件到此处上传</strong>
      <span class="muted">支持 JPEG／PNG／WebP、MP4／MOV、MP3／WAV／M4A</span>
    </button>
    <input ref="input" type="file" multiple class="sr-only" accept="image/jpeg,image/png,image/webp,video/mp4,video/quicktime,audio/mpeg,audio/wav,audio/mp4"
           @change="add(($event.target as HTMLInputElement).files); ($event.target as HTMLInputElement).value = ''" />
    <h3 v-if="uploads.items.length">上传队列 <span class="muted">{{ uploads.items.length }}</span></h3>
    <div v-if="uploads.items.length" class="queue" aria-live="polite">
      <div v-for="u in uploads.items" :key="u.id" class="item">
        <span class="icon"><VIcon :name="u.type === 'VIDEO' ? 'video' : u.type === 'AUDIO' ? 'audio' : 'image'" :size="22" /></span>
        <div class="grow">
          <div class="ellipsis name">{{ u.name }}</div>
          <div class="muted small">{{ fileSize(u.size) }} · {{ dateTime(u.startedAt) }}</div>
          <div v-if="u.status === 'queued'" class="muted small">等待上传</div>
          <div v-else-if="u.status === 'uploading'" class="prog"><span :style="{ width: u.progress + '%' }" /><em>{{ u.progress }}%</em></div>
          <div v-else-if="u.status === 'done'" class="ok"><VIcon name="check-circle" :size="15" />上传完成</div>
          <div v-else-if="u.status === 'failed'" class="fail"><VIcon name="alert" :size="15" />{{ u.error }}</div>
          <div v-else class="muted small">已取消</div>
        </div>
        <div class="ops">
          <button v-if="u.status === 'uploading' || u.status === 'queued'" type="button" class="link-btn muted" @click="uploads.cancel(u.id)">取消</button>
          <button v-if="u.file && (u.status === 'failed' || u.status === 'cancelled')" type="button" class="link-btn" @click="uploads.retry(u.id).then((r) => r && emit('uploaded', [r]))">重试</button>
        </div>
      </div>
    </div>
    </div>
    <template #footer><span class="footer-note muted">关闭弹窗后，上传会继续进行。</span><button type="button" class="btn" @click="emit('close')">完成</button></template>
  </ModalDialog>
</template>

<style scoped>
.up { display: flex; flex-direction: column; gap: 16px; padding: 8px 0 4px; }
.drop { display: flex; flex-direction: column; align-items: center; gap: 12px; padding: 40px 20px; border: 1.5px dashed var(--border-strong); border-radius: 12px; background: var(--surface-soft); color: var(--primary-text); text-align: center; }
.drop.over { border-color: var(--accent); background: var(--primary-soft); }
.drop strong { color: var(--text); font-size: 16px; }
h3 { margin: 8px 0 0; font-size: 14px; } h3 span { font-weight: 400; margin-left: 6px; }
.queue { display: flex; flex-direction: column; }
.item { display: flex; gap: 12px; padding: 12px 0; border-bottom: 1px solid var(--border); }
.icon { width: 44px; height: 44px; border-radius: 10px; background: var(--surface-muted); display: grid; place-items: center; color: var(--muted); flex: none; }
.name { font-weight: 600; }
.small { font-size: 12.5px; }
.prog { position: relative; height: 6px; background: var(--surface-muted); border-radius: 4px; margin-top: 10px; }
.prog span { display: block; height: 100%; background: var(--primary); border-radius: 4px; }
.prog em { position: absolute; right: 0; top: -20px; font-style: normal; font-size: 12px; color: var(--muted); }
.ok { color: var(--primary-text); display: flex; gap: 4px; align-items: center; margin-top: 6px; font-size: 13px; }
.fail { color: var(--danger); display: flex; gap: 4px; align-items: center; margin-top: 6px; font-size: 13px; }
.ops { display: flex; flex-direction: column; justify-content: flex-end; }
.footer-note { flex: 1; align-self: center; font-size: 12px; }
</style>
