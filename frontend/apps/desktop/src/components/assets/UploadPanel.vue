<script setup lang="ts">
import { ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { useUploads } from "@/stores/uploads";
import { fileSize, dateTime } from "@/utils/format";

/** UI-16 右侧：点击或拖拽上传、上传队列（进度、完成、失败重试／取消）、删除前提示。 */
const emit = defineEmits<{ close: []; uploaded: [] }>();
const uploads = useUploads();
const input = ref<HTMLInputElement | null>(null);
const over = ref(false);

async function add(files: FileList | null): Promise<void> {
  if (!files) return;
  const results = await Promise.all([...files].map((f) => uploads.enqueue(f)));
  if (results.some(Boolean)) emit("uploaded");
}
function onDrop(e: DragEvent): void {
  over.value = false;
  void add(e.dataTransfer?.files ?? null);
}
</script>

<template>
  <aside class="up card" aria-label="上传素材">
    <div class="h"><h2>上传素材</h2><button type="button" class="x" aria-label="关闭上传" @click="emit('close')"><VIcon name="close" /></button></div>
    <button type="button" class="drop" :class="{ over }" @click="input?.click()" @dragover.prevent="over = true" @dragleave="over = false" @drop.prevent="onDrop">
      <VIcon name="upload" :size="42" :stroke="1.6" />
      <strong>点击或拖拽文件到此处上传</strong>
      <span class="muted">支持 JPEG／PNG／WebP、MP4／MOV、MP3／WAV／M4A</span>
      <small class="muted">上传要求以当前账号权益为准；上传不扣积分</small>
    </button>
    <input ref="input" type="file" multiple class="sr-only" accept="image/jpeg,image/png,image/webp,video/mp4,video/quicktime,audio/mpeg,audio/wav,audio/mp4"
           @change="add(($event.target as HTMLInputElement).files); ($event.target as HTMLInputElement).value = ''" />
    <h3>上传队列（{{ uploads.items.length }}）</h3>
    <div class="queue">
      <div v-if="!uploads.items.length" class="muted small">暂无上传任务</div>
      <div v-for="u in uploads.items" :key="u.id" class="item">
        <span class="icon"><VIcon :name="u.type === 'VIDEO' ? 'video' : u.type === 'AUDIO' ? 'audio' : 'image'" :size="22" /></span>
        <div class="grow">
          <div class="ellipsis name">{{ u.file.name }}</div>
          <div class="muted small">{{ fileSize(u.file.size) }} · {{ dateTime(u.startedAt) }}</div>
          <div v-if="u.status === 'uploading'" class="prog"><span :style="{ width: u.progress + '%' }" /><em>{{ u.progress }}%</em></div>
          <div v-else-if="u.status === 'done'" class="ok"><VIcon name="check-circle" :size="15" />上传完成</div>
          <div v-else-if="u.status === 'failed'" class="fail"><VIcon name="alert" :size="15" />{{ u.error }}</div>
          <div v-else class="muted small">已取消</div>
        </div>
        <div class="ops">
          <button v-if="u.status === 'uploading'" type="button" class="link-btn muted" @click="uploads.cancel(u.id)">取消</button>
          <button v-if="u.status === 'failed' || u.status === 'cancelled'" type="button" class="link-btn" @click="uploads.retry(u.id).then((r) => r && emit('uploaded'))">重试</button>
        </div>
      </div>
    </div>
    <div class="tip"><VIcon name="info" /><div><strong>删除前请检查关联项目</strong><p class="muted">若该素材已被项目或镜头使用，删除后相关方案需要重新选择素材；系统会在删除前列出影响。</p></div></div>
  </aside>
</template>

<style scoped>
.up { width: 384px; flex: none; margin: 52px 12px 12px 0; padding: 18px; display: flex; flex-direction: column; gap: 12px; box-shadow: none; overflow: auto; }
.h { display: flex; justify-content: space-between; align-items: center; }
.h h2 { margin: 0; font-size: 22px; }
.x { border: 0; background: none; }
.drop { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 28px 16px; border: 1.5px dashed var(--border-strong); border-radius: 12px; background: var(--surface-soft); color: var(--primary); }
.drop.over { border-color: var(--accent); background: var(--primary-soft); }
.drop strong { color: var(--text); font-size: 16px; }
h3 { margin: 8px 0 0; font-size: 16px; }
.queue { display: flex; flex-direction: column; }
.item { display: flex; gap: 12px; padding: 12px 0; border-bottom: 1px solid var(--border); }
.icon { width: 64px; height: 64px; border-radius: 10px; background: #eef2ef; display: grid; place-items: center; color: var(--muted); flex: none; }
.name { font-weight: 600; }
.small { font-size: 12.5px; }
.prog { position: relative; height: 6px; background: #e5ebe7; border-radius: 4px; margin-top: 10px; }
.prog span { display: block; height: 100%; background: var(--primary); border-radius: 4px; }
.prog em { position: absolute; right: 0; top: -20px; font-style: normal; font-size: 12px; color: var(--muted); }
.ok { color: var(--primary-text); display: flex; gap: 4px; align-items: center; margin-top: 6px; font-size: 13px; }
.fail { color: var(--danger); display: flex; gap: 4px; align-items: center; margin-top: 6px; font-size: 13px; }
.ops { display: flex; flex-direction: column; justify-content: flex-end; }
.tip { display: flex; gap: 10px; padding: 14px; background: var(--surface-soft); border-radius: 12px; margin-top: auto; }
.tip p { margin: 4px 0 0; font-size: 13px; }
</style>
