<script setup lang="ts">
import { ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import type { Creator, Project, RepeatConfig } from "@/types/content";
import { points } from "@/utils/format";

/** UI-26：重复任务配置。“按此配置直接出片”默认关闭，仅由用户主动开启；超上限、缺素材或能力变化时暂停。 */
const props = defineProps<{ open: boolean; project: Project | null; creator: Creator | null; ruleName: string | null; assetNames: string[] }>();
const emit = defineEmits<{ close: []; saved: [config: RepeatConfig] }>();
const toast = useToast();
const enabled = ref(false);
const maxPoints = ref(200);
const pauseAsset = ref(true);
const pauseCapability = ref(true);
const busy = ref(false);

watch(() => props.open, async (open) => {
  if (!open || !props.project) return;
  const current = await workbenchApi.repeatConfig(props.project.id).catch(() => null);
  enabled.value = current?.enabled ?? false;
  maxPoints.value = current ? Number(current.maxMicro) / 1_000_000 : 200;
  pauseAsset.value = current?.pauseOnMissingAsset ?? true;
  pauseCapability.value = current?.pauseOnCapabilityChange ?? true;
});

async function save(): Promise<void> {
  if (!props.project) return;
  busy.value = true;
  try {
    const config = await workbenchApi.saveRepeatConfig(props.project.id, { enabled: enabled.value, planVersionId: null,
      imageModelId: null, videoModelId: null, maxPoints: maxPoints.value, pauseOnMissingAsset: pauseAsset.value,
      pauseOnCapabilityChange: pauseCapability.value });
    toast.success(enabled.value ? "已保存配置，并开启直接出片" : "已保存配置（默认先确认方案）");
    emit("saved", config);
    emit("close");
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <ModalDialog :open="open" title="重复任务配置" :width="640" @close="emit('close')">
    <div class="form">
      <label>配置名称</label><div class="value">{{ project?.title ?? "—" }}</div>
      <label>当前博主</label>
      <div class="value row"><UserAvatar v-if="creator" :src="creator.avatarUrl" :name="creator.nickname" :size="34" />{{ creator?.nickname ?? "未选择博主" }}</div>
      <label>创作规则</label><div class="value row"><VIcon name="text" />{{ ruleName ?? "未选用规则" }}</div>
      <label>使用素材</label><div class="value">{{ assetNames.length ? assetNames.join("、") : "未选择素材" }}</div>
      <label>生成模型</label><div class="value muted">使用你在设置中选择的图片／视频默认模型</div>
      <label for="direct">按此配置直接出片</label>
      <div class="value row">
        <button id="direct" type="button" role="switch" class="switch" :aria-checked="enabled" @click="enabled = !enabled"><span /></button>
        <span class="muted">默认先确认方案；仅由你主动开启</span>
      </div>
    </div>
    <div class="budget">
      <div class="row"><strong>本次积分上限：</strong>
        <input v-model.number="maxPoints" class="input num" type="number" min="1" max="100000" aria-label="积分上限" /> 积分
        <span class="muted">（约 {{ points(maxPoints * 1_000_000) }}）</span></div>
      <p><VIcon name="info" :size="15" /> 上限用于方案保存后的自动出片；Agent 对话按每轮授权单独计费。</p>
      <label class="check"><input v-model="pauseAsset" type="checkbox" /> 缺少素材时暂停</label>
      <label class="check"><input v-model="pauseCapability" type="checkbox" /> 模型能力或价格变化时暂停</label>
      <p><VIcon name="info" :size="15" /> 积分不足或超出上限时暂停，并在原会话说明原因。</p>
    </div>
    <template #footer>
      <button type="button" class="btn lg" @click="emit('close')">取消</button>
      <button type="button" class="btn primary lg" :disabled="busy" @click="save">保存配置</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.form { display: grid; grid-template-columns: 130px 1fr; gap: 12px 14px; align-items: center; }
.form label { font-weight: 600; color: var(--text-2); }
.value { min-height: 48px; padding: 10px 14px; border: 1px solid var(--border); border-radius: 10px; display: flex; align-items: center; gap: 10px; }
.switch { width: 46px; height: 26px; border-radius: 999px; border: 0; background: var(--switch-track); position: relative; padding: 0; flex: none; }
.switch span { position: absolute; top: 3px; left: 3px; width: 20px; height: 20px; border-radius: 50%; background: var(--switch-thumb); transition: left .15s; }
.switch[aria-checked="true"] { background: var(--primary); }
.switch[aria-checked="true"] span { left: 23px; background: var(--on-primary); }
.budget { margin-top: 16px; padding: 14px 16px; background: var(--primary-soft); border-radius: 12px; }
.budget p { display: flex; align-items: center; gap: 6px; margin: 8px 0 0; color: var(--text-2); font-size: 13.5px; }
.num { width: 110px; height: 36px; }
.check { display: flex; align-items: center; gap: 8px; margin-top: 8px; font-size: 14px; }
.check input { accent-color: var(--primary); }
</style>
