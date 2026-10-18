<script setup lang="ts">
import { ref } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage, newKey } from "@/api/http";
import { useShortfall } from "@/composables/useShortfall";
import { useToast } from "@/stores/toast";
import type { ReferenceVideo } from "@/types/content";

/** 主动发起视频分析前确认：每条按本轮授权上限预占、按实际 token 结算；需要支持看图的文本模型。 */
const props = defineProps<{ open: boolean; videos: ReferenceVideo[] }>();
const emit = defineEmits<{ close: []; started: [] }>();
const toast = useToast();
const handleShortfall = useShortfall();
const maxPoints = ref(30);
const busy = ref(false);

async function start(): Promise<void> {
  busy.value = true;
  let ok = 0;
  try {
    for (const v of props.videos) {
      await referenceApi.startAnalysis(v.id, newKey(), maxPoints.value);
      ok++;
    }
    toast.success(`已开始分析 ${ok} 条视频，完成后状态会更新`);
    emit("started");
    emit("close");
  } catch (e) {
    if (!handleShortfall(e, "/references")) toast.error(`${ok ? `已开始 ${ok} 条；` : ""}${errorMessage(e)}`);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <ModalDialog :open="open" title="分析选中视频" :width="540" @close="emit('close')">
    <p>将对 <strong>{{ videos.length }}</strong> 条参考视频发起分析：先获取媒体（不扣积分），再抽取镜头证据并由支持看图的文本模型整理。</p>
    <div class="row budget">每条本轮授权上限
      <input v-model.number="maxPoints" class="input num" type="number" min="1" max="500" aria-label="每条积分上限" /> 积分，
      合计最多 {{ maxPoints * videos.length }} 积分</div>
    <ul class="facts">
      <li>按实际 usage 结算，未用完的预占会释放；失败但已消耗的 token 仍按实际计费。</li>
      <li>当前未接入转写与音频解释工具，口播与音乐会标为“未分析”，不凭画面推断。</li>
      <li>浏览、收录与整理不会触发分析或扣积分。</li>
    </ul>
    <template #footer>
      <button type="button" class="btn" @click="emit('close')">取消</button>
      <button type="button" class="btn primary" :disabled="busy || !videos.length" @click="start"><VIcon name="wand" :size="16" />{{ busy ? "提交中…" : "确认并开始分析" }}</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.budget { margin: 12px 0; padding: 12px 14px; background: var(--primary-soft); border-radius: 10px; flex-wrap: wrap; }
.num { width: 90px; height: 34px; }
.facts { padding-left: 18px; color: var(--text-2); font-size: 13.5px; line-height: 1.8; margin: 0; }
</style>
