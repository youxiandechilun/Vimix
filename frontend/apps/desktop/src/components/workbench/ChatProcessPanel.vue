<script setup lang="ts">
import { computed, ref, useId } from "vue";
import type { ChatProcess, ChatProcessActivity } from "@/types/chat-process";

const props = defineProps<{ process: ChatProcess; running: boolean; startedAt?: string; nowMs?: number }>();
// A user's collapse/expand choice belongs to this message and survives every delta and terminal update.
const expanded = ref(props.running);
const showAll = ref(false);
const regionId = useId();
const saved = computed(() => props.process.draft?.shots.filter(shot => shot.state === "SAVED") ?? []);
const writing = computed(() => props.process.draft?.shots.filter(shot => shot.state === "WRITING") ?? []);
const preview = computed(() => showAll.value ? saved.value : saved.value.slice(-6));
const heading = computed(() => props.process.draft ? "方案生成过程" : "生成过程");
const summary = computed(() => {
  const draft = props.process.draft;
  if (!draft) return (props.process.activities.findLast(activity => activity.status === "RUNNING") ?? props.process.activities.at(-1))?.label
    || (props.running ? "正在处理本轮请求" : "查看本轮执行记录");
  const duration = `${seconds(draft.durationSec)}${draft.targetDurationSec !== null ? ` / ${seconds(draft.targetDurationSec)}` : ""} 秒`;
  return `${draft.complete ? `完整方案已保存 · ${draft.savedShots} 镜` : `已保存 ${draft.savedShots} 镜`} · ${duration}`;
});
const activityLabel = { RUNNING: "进行中", DONE: "已完成", FAILED: "失败" };
const taskElapsed = computed(() => {
  const started = Date.parse(props.startedAt ?? "");
  return Number.isFinite(started) && typeof props.nowMs === "number" && Number.isFinite(props.nowMs)
    ? Math.max(0, props.nowMs - started) : null;
});
function activityTime(activity: ChatProcessActivity, index: number): string {
  if (props.running && activity.status === "RUNNING" && taskElapsed.value !== null)
    return `已用${elapsed(Math.max(0, taskElapsed.value - activity.elapsedMs))}`;
  if (["本轮已完成", "本轮未完成", "本轮已停止"].includes(activity.label))
    return `第${elapsed(activity.elapsedMs)}结束`;
  const next = props.process.activities.slice(index + 1).find(item => item.elapsedMs >= activity.elapsedMs);
  if (activity.status !== "RUNNING" && next) {
    const duration = next.elapsedMs - activity.elapsedMs;
    return `耗时${duration < 1000 ? "不足1秒" : elapsed(duration)}`;
  }
  return `开始于第${elapsed(activity.elapsedMs)}`;
}
function seconds(value: number): string { return Number(value.toFixed(3)).toString(); }
function elapsed(value: number): string {
  const total = Math.floor(value / 1000);
  if (total >= 3600) return `${Math.floor(total / 3600)}小时${Math.floor(total / 60) % 60}分${String(total % 60).padStart(2, "0")}秒`;
  return total >= 60 ? `${Math.floor(total / 60)}分${String(total % 60).padStart(2, "0")}秒` : `${total}秒`;
}
</script>

<template>
  <section class="chat-process" :aria-label="heading" data-chat-process>
    <button type="button" class="process-toggle" :aria-expanded="expanded" :aria-controls="regionId" @click="expanded = !expanded">
      <span class="process-heading"><span class="chevron" aria-hidden="true">{{ expanded ? '▾' : '▸' }}</span>{{ heading }}</span>
      <span class="process-summary">{{ summary }}</span>
      <span class="process-state">{{ running ? '进行中' : '本轮已结束' }}</span>
    </button>
    <div v-if="expanded" :id="regionId" class="process-body">
      <ol v-if="process.activities.length" class="activity-timeline" aria-label="执行阶段">
        <li v-for="(activity, index) in process.activities" :key="activity.id" :data-activity="activity.id" :class="activity.status.toLowerCase()">
          <span class="stage-dot" aria-hidden="true">{{ activity.status === 'DONE' ? '✓' : activity.status === 'FAILED' ? '!' : '·' }}</span>
          <span class="stage-label">{{ activity.label }}</span>
          <span class="stage-status">{{ activityLabel[activity.status] }}</span>
          <span class="stage-time" aria-live="off" :title="running && activity.status === 'RUNNING' ? '当前阶段持续时间，每秒更新' : '阶段耗时或相对本轮开始的时间点'">{{ activityTime(activity, index) }}</span>
        </li>
      </ol>
      <div v-if="process.draft" class="draft-preview">
        <div class="draft-heading"><strong>{{ process.draft.title || '分镜草稿' }}</strong>
          <span class="saved-progress" role="status" aria-live="polite">{{ summary }}</span></div>
        <p v-if="!process.draft.complete" class="draft-note">{{ running ? '分镜仍在编写，已保存部分可先预览。' : '本轮保留了部分分镜，尚未保存为完整方案。' }}</p>
        <div v-if="saved.length" class="shot-section">
          <div class="shot-section-heading"><h4>已保存镜头</h4><span v-if="saved.length > 6 && !showAll">预览最近 6 / {{ saved.length }} 镜</span></div>
          <div class="shots">
            <article v-for="shot in preview" :key="shot.shotNo" v-memo="[shot]" class="process-shot saved" :data-shot-no="shot.shotNo" data-shot-state="SAVED">
              <header><strong>镜头 {{ shot.shotNo }}</strong><span>{{ shot.durationSec === null ? '时长待补充' : `${seconds(shot.durationSec)} 秒` }}</span><span class="shot-state">已保存</span></header>
              <dl><dt>画面</dt><dd>{{ shot.visual || '待补充' }}</dd><dt>动作</dt><dd>{{ shot.action || '未单独填写' }}</dd>
                <dt>原句</dt><dd>{{ shot.copy || '无口播原句' }}</dd><dt>字幕</dt><dd>{{ shot.subtitle || '无字幕' }}</dd>
                <dt>声音</dt><dd>{{ shot.audioNote || '未单独填写' }}</dd></dl>
            </article>
          </div>
          <button v-if="saved.length > 6" type="button" class="preview-toggle link-btn" :aria-expanded="showAll" @click="showAll = !showAll">{{ showAll ? '只看最近 6 镜' : `展开全部 ${saved.length} 个已保存镜头` }}</button>
        </div>
        <div v-if="writing.length" class="shot-section writing-section">
          <div class="shot-section-heading"><h4>{{ running ? '正在编写的分镜' : '未完成的分镜草稿' }}</h4><span>未保存</span></div>
          <div class="shots">
            <article v-for="shot in writing" :key="shot.shotNo" v-memo="[shot, running]" class="process-shot writing" :data-shot-no="shot.shotNo" data-shot-state="WRITING">
              <header><strong>镜头 {{ shot.shotNo }}</strong><span>{{ shot.durationSec === null ? '时长待补充' : `${seconds(shot.durationSec)} 秒` }}</span><span class="shot-state">{{ running ? '编写中 · 未保存' : '未保存' }}</span></header>
              <dl><dt>画面</dt><dd>{{ shot.visual || (running ? '正在整理画面…' : '未写完') }}</dd><dt>动作</dt><dd>{{ shot.action || '待补充' }}</dd>
                <dt>原句</dt><dd>{{ shot.copy || '待补充' }}</dd><dt>字幕</dt><dd>{{ shot.subtitle || '待补充' }}</dd>
                <dt>声音</dt><dd>{{ shot.audioNote || '待补充' }}</dd></dl>
            </article>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.chat-process { border: 1px solid var(--border); border-radius: 12px; overflow: hidden; min-width: 0; background: var(--surface); }
.process-toggle { width: 100%; display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; padding: 12px 16px; text-align: left; background: transparent; border: 0; color: var(--text); cursor: pointer; }
.process-toggle:focus-visible, .preview-toggle:focus-visible { outline: 2px solid var(--primary); outline-offset: -3px; }
.process-heading { display: inline-flex; align-items: center; gap: 8px; font-size: 13px; font-weight: 600; }
.chevron { width: 12px; color: var(--muted); }
.process-summary { flex: 1; color: var(--muted); font-size: 12px; }
.process-state { color: var(--muted); font-size: 11px; white-space: nowrap; }
.process-body { padding: 0 16px 16px; }
.activity-timeline { list-style: none; margin: 0; padding: 4px 0 12px; display: flex; flex-direction: column; gap: 9px; }
.activity-timeline li { display: flex; align-items: center; gap: 9px; font-size: 12px; line-height: 1.5; }
.stage-dot { display: grid; place-items: center; width: 18px; height: 18px; border: 1px solid var(--border); border-radius: 50%; color: var(--muted); flex: none; }
.stage-label { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.stage-status, .stage-time { color: var(--muted); white-space: nowrap; }
.activity-timeline .failed .stage-status, .activity-timeline .failed .stage-dot { color: var(--danger); }
.activity-timeline .running .stage-label { font-weight: 600; }
.draft-preview { border-top: 1px solid var(--border); padding-top: 12px; }
.draft-heading { display: flex; align-items: baseline; flex-wrap: wrap; gap: 6px 12px; font-size: 13px; }
.saved-progress, .draft-note { color: var(--muted); font-size: 12px; line-height: 1.6; }
.draft-note { margin: 6px 0 0; }
.shot-section { margin-top: 12px; }
.shot-section-heading { display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.shot-section-heading h4 { margin: 0; font-size: 12px; font-weight: 600; }
.shot-section-heading > span { color: var(--muted); font-size: 11px; }
.shots { display: flex; flex-direction: column; gap: 8px; }
.process-shot { min-width: 0; padding: 10px 12px; border: 1px solid var(--border); border-radius: 8px; }
.process-shot.writing { border-style: dashed; background: var(--surface-muted); }
.process-shot header { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 10px; margin-bottom: 8px; font-size: 12px; }
.process-shot header > span { color: var(--muted); font-size: 11px; }
.shot-state { margin-left: auto; }
.process-shot dl { display: grid; grid-template-columns: 32px minmax(0, 1fr); gap: 5px 10px; margin: 0; font-size: 12px; line-height: 1.65; }
.process-shot dt { color: var(--muted); }
.process-shot dd { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.preview-toggle { display: block; margin-top: 10px; font-size: 12px; }
@container conversation (max-width: 640px) {
  .process-toggle { padding: 10px 12px; gap: 6px 10px; }
  .process-summary { flex-basis: calc(100% - 24px); order: 3; padding-left: 20px; }
  .process-state { margin-left: auto; }
  .process-body { padding: 0 12px 12px; }
  .process-shot { padding: 9px; }
  .stage-time { font-size: 11px; }
}
@media (prefers-reduced-motion: reduce) { .chat-process *, .chat-process *::before { animation: none !important; transition: none !important; } }
</style>
