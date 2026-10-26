<script setup lang="ts">
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import type { Creator, Project } from "@/types/content";

/** 展示当前资料与一次确认自动成片流程，不建立跨方案的持续收费授权。 */
defineProps<{ open: boolean; project: Project | null; creator: Creator | null; ruleName: string | null; assetNames: string[] }>();
const emit = defineEmits<{ close: [] }>();
</script>

<template>
  <ModalDialog :open="open" title="创作流程与当前资料" :width="640" @close="emit('close')">
    <dl class="context">
      <dt>当前项目</dt><dd>{{ project?.title ?? "—" }}</dd>
      <dt>当前博主</dt><dd><UserAvatar v-if="creator" :src="creator.avatarUrl" :name="creator.nickname" :size="30" />{{ creator?.nickname ?? "未选择博主" }}</dd>
      <dt>创作规则</dt><dd>{{ ruleName ?? "未选用规则" }}</dd>
      <dt>使用素材</dt><dd>{{ assetNames.length ? assetNames.join("、") : "未选择素材" }}</dd>
      <dt>生成模型</dt><dd>使用你在设置中选择的图片／视频默认模型</dd>
    </dl>
    <ol class="flow">
      <li><VIcon name="file" :size="18" /><div><strong>说出创作想法</strong><p>一句话也能开始，或详细描述每秒画面与口播。系统先整理可编辑方案，按顺序展示各段时间、画面、提示词和字幕。</p></div></li>
      <li><VIcon name="image" :size="18" /><div><strong>先审阅，再确认模型与费用</strong><p>在对话、方案编辑页或画布核对同一方案，可改横屏 16:9／竖屏 9:16。满意后点击“生成完整视频”，一次确认模型与总积分。</p></div></li>
      <li><VIcon name="video" :size="18" /><div><strong>自动生成并拼接</strong><p>生成首帧后依次生成视频；连续模式以上一段末帧续接下一段。全部片段完成后自动拼接，在本对话查看并保存成片。</p></div></li>
    </ol>
    <template #footer><button type="button" class="btn primary" @click="emit('close')">知道了</button></template>
  </ModalDialog>
</template>

<style scoped>
.context { display: grid; grid-template-columns: 90px minmax(0, 1fr); gap: 14px 16px; margin-block: 12px 22px; font-size: 14px; }
dt { color: var(--muted); }
dd { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin: 0; min-width: 0; overflow-wrap: anywhere; }
.flow { list-style: none; padding: 0; margin: 0; border-top: 1px solid var(--border); }
.flow li { display: flex; align-items: flex-start; gap: 12px; padding-block: 16px; border-bottom: 1px solid var(--border); }
.flow li > svg { flex: none; margin-top: 2px; color: var(--primary-text); }
.flow strong { font-size: 14px; }
.flow p { margin: 6px 0 0; color: var(--text-2); font-size: 13px; line-height: 1.7; }
@media (max-width: 560px) { .context { grid-template-columns: 1fr; gap: 6px; } dd { margin-bottom: 8px; } }
</style>
