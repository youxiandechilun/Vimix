<script setup lang="ts">
import { ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { Quote } from "@/types/content";
import { points } from "@/utils/format";

/** 提交前展示实际模型、每成功单位固定积分与数量；价格变化须重新确认；不足保留草稿。 */
const props = defineProps<{ open: boolean; planId: number | null; shotId?: number | null }>();
const emit = defineEmits<{ close: []; confirm: [quote: Quote] }>();
const quote = ref<Quote | null>(null);
const error = ref<string | null>(null);

watch(() => [props.open, props.planId, props.shotId], async () => {
  quote.value = null;
  error.value = null;
  if (!props.open || !props.planId) return;
  try {
    quote.value = props.shotId ? await workbenchApi.shotQuote(props.shotId) : await workbenchApi.quote(props.planId);
  } catch (e) {
    error.value = errorMessage(e);
  }
});
</script>

<template>
  <ModalDialog :open="open" :title="shotId ? '重做本镜头' : '确认方案并生成'" :width="600" @close="emit('close')">
    <div v-if="!quote && !error" class="skeleton" style="height: 160px" />
    <div v-if="error" class="note warn"><VIcon name="alert" />{{ error }}</div>
    <template v-if="quote">
      <table class="lines">
        <thead><tr><th>类型</th><th>实际模型</th><th>单价（积分／成功单位）</th><th>数量</th><th>小计</th></tr></thead>
        <tbody>
          <tr v-for="l in quote.lines" :key="l.kind">
            <td>{{ l.kind === "IMAGE" ? "图片" : "视频" }}</td>
            <td>{{ l.modelName }} <span v-if="l.source === 'DEFAULT'" class="tag gray">管理员默认</span></td>
            <td>{{ points(l.unitPriceMicro) }}</td>
            <td>{{ l.units }} {{ l.kind === "IMAGE" ? "张" : "条" }}</td>
            <td>{{ points(l.subtotalMicro) }}</td>
          </tr>
        </tbody>
      </table>
      <div class="total"><span>本次预占</span><strong>{{ points(quote.totalMicro) }} 积分</strong>
        <span class="muted">可用 {{ points(quote.availableMicro) }} 积分</span></div>
      <ul class="facts">
        <li>按实际成功交付的张／条结算；技术失败未交付的单位不扣积分，成功但不满意仍计费。</li>
        <li>图生视频缺少输入图时会先生成关键帧图片，单独计入图片数量。</li>
        <li>合成、导出、下载不重复扣生成积分；结果先作为临时候选，最长保留 24 小时。</li>
      </ul>
      <div v-for="b in quote.blockers" :key="b" class="note warn"><VIcon name="alert" />{{ b }}</div>
      <div v-if="quote.lines.some((l) => l.isDev)" class="note dev"><span class="tag dev">开发模拟</span>当前为本机开发模拟模型，结果不代表真实生成效果。</div>
    </template>
    <template #footer>
      <button type="button" class="btn" @click="emit('close')">返回修改</button>
      <button type="button" class="btn primary" :disabled="!quote || quote.blockers.length > 0" @click="quote && emit('confirm', quote)">
        <VIcon name="play-fill" :size="14" />确认并开始
      </button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.lines { width: 100%; border-collapse: collapse; font-size: 14px; }
.lines th { text-align: left; color: var(--muted); font-weight: 500; padding: 8px 6px; border-bottom: 1px solid var(--border); }
.lines td { padding: 10px 6px; border-bottom: 1px solid var(--border); }
.total { display: flex; align-items: baseline; gap: 12px; margin: 14px 0 8px; }
.total strong { font-size: 22px; color: var(--primary-text); }
.facts { margin: 6px 0; padding-left: 18px; color: var(--text-2); font-size: 13.5px; line-height: 1.8; }
.note { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin-top: 10px; font-size: 14px; }
.note.warn { background: var(--warning-soft); color: var(--warning); }
.note.dev { background: #f3f4ff; color: #4b55b5; }
</style>
