<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import BrandMark from "@/components/common/BrandMark.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import PlanCard from "./PlanCard.vue";
import TaskCard from "./TaskCard.vue";
import MessageAttachments from "./MessageAttachments.vue";
import ChatProcessPanel from "./ChatProcessPanel.vue";
import OutlineCard from "./OutlineCard.vue";
import ImageDesignCard from "@/components/creation/ImageDesignCard.vue";
import type { ImageDesign } from "@/types/creative";
import type { CandidateView, MessageView, QuickOutline, TaskView } from "@/types/content";
import type { TaskRecoveryFeedback } from "@/composables/use-task-result-recovery";
import { chatTime } from "@/utils/format";
import { mediaBlockingTask, planBlockingTask } from "@/utils/generation-guard";
import { latestPlanRecovery } from "@/utils/plan-recovery";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";

/** 用户消息靠右、Agent 回复靠左；执行状态与错误不冒充已完成回复。 */
const props = defineProps<{ messages: MessageView[]; userName: string; userAvatar: string | null; latestPlanId: number | null;
  focusMessageId: number | null; focusRequestKey?: number; candidateBusyIds?: number[]; bottomClearance?: number; designs?: ImageDesign[];
  recoveryBusyIds?: number[]; recoveryFeedback?: Record<number, TaskRecoveryFeedback>; planPreparationBusy?: boolean;
  outlinePreparingId?: number | null; outlineErrorId?: number | null; outlineError?: string }>();
const emit = defineEmits<{
  openPlan: [planId: number]; confirmPlan: [planId: number]; cancelTask: [task: TaskView];
  save: [c: CandidateView]; discard: [c: CandidateView]; select: [c: CandidateView, selected: boolean];
  discardRest: [task: TaskView]; compose: []; adjust: []; openWork: [workId: number];
  restore: [c: CandidateView]; restoreAll: [cs: CandidateView[]]; modify: [c: CandidateView]; optimize: [c: CandidateView];
  chooseImage: [c: CandidateView]; continueVideo: [task: TaskView];
  resumeGeneration: [task: TaskView]; repairPlan: [task: TaskView]; recoverResults: [task: TaskView]; repairChanged: []; viewTask: [taskId: number];
  reference: [c: CandidateView]; addAudio: [c: CandidateView]; referenceText: [message: MessageView];
  editDesign: [design: ImageDesign];
  referenceDesign: [design: ImageDesign];
  preparePlan: [resume?: boolean];
  prepareVideo: [outline: QuickOutline];
  refreshTasks: []; continueChat: [messageId: number];
}>();
const scroller = ref<HTMLElement | null>(null);
const content = ref<HTMLElement | null>(null);
// 恢复入口只依赖任务的结构化失败；普通文本回复不会冒充已保存方案。
const planRecovery = computed(() => latestPlanRecovery(props.messages));
const outlineRecovery = computed(() => {
  const saved = props.messages.findLastIndex(message => message.kind === "OUTLINE" && message.outline);
  return props.messages.findLast((message, index) => index > saved && message.role === "AGENT" && message.kind === "TEXT" && message.status === "FAILED"
    && message.chatTask?.steps?.some(step => step.stepType === "PLAN_OUTLINE" && step.errorCode === "OUTLINE_NOT_SAVED"));
});
const planPreparationBlocked = computed(() => !!planBlockingTask(props.messages));
function generationTask(planId: number): TaskView | null {
  return mediaBlockingTask(props.messages, planId) ?? props.messages.findLast(message => message.task?.planVersionId === planId)?.task ?? null;
}
let following = true;
let focusedId: number | null = null;
let frame: number | null = null;
let observer: ResizeObserver | null = null;
let active = true;
const waitClock = ref(Date.now());
let waitTimer: ReturnType<typeof setInterval> | undefined;
watch(() => props.messages.some(message => message.kind === "TEXT" && message.status === "RUNNING"), running => {
  if (waitTimer) clearInterval(waitTimer);
  waitTimer = undefined;
  waitClock.value = Date.now();
  if (running) waitTimer = setInterval(() => { waitClock.value = Date.now(); }, 1000);
}, { immediate: true });
function elapsedWait(message: MessageView): string {
  const started = Date.parse(message.createdAt);
  if (!Number.isFinite(started)) return "";
  const seconds = Math.max(0, Math.floor((waitClock.value - started) / 1000));
  return "已等待 " + (seconds >= 3600 ? `${Math.floor(seconds / 3600)}小时${Math.floor(seconds / 60) % 60}分${seconds % 60}秒`
    : seconds >= 60 ? `${Math.floor(seconds / 60)}分${String(seconds % 60).padStart(2, "0")}秒` : `${seconds}秒`);
}

function onScroll(): void {
  const element = scroller.value;
  if (element) following = element.scrollHeight - element.scrollTop - element.clientHeight <= 96;
}

function follow(): void {
  if (!active || frame !== null) return;
  frame = requestAnimationFrame(() => {
    frame = null;
    const element = scroller.value;
    if (!element) return;
    if (props.focusMessageId !== null && props.focusMessageId !== focusedId) {
      const target = element.querySelector(`[data-mid="${props.focusMessageId}"]`);
      if (target) { focusedId = props.focusMessageId; following = false; target.scrollIntoView({ block: "center" }); return; }
    }
    // 空会话停在欢迎区；资料避让空间只供手动滚动，不作为自动跟随目标。
    if (following) element.scrollTo({ top: props.messages.length ? element.scrollHeight : 0, behavior: "auto" });
  });
}

watch(() => props.messages[0]?.id, () => { following = true; focusedId = null; }, { flush: "sync" });
watch(() => props.focusRequestKey, () => { focusedId = null; }, { flush: "sync" });
watch([() => props.messages, () => props.focusMessageId, () => props.focusRequestKey], async () => { await nextTick(); follow(); }, { immediate: true, flush: "post" });
onMounted(() => {
  observer = new ResizeObserver(follow);
  if (content.value) observer.observe(content.value);
  follow();
});
onBeforeUnmount(() => { active = false; observer?.disconnect(); if (frame !== null) cancelAnimationFrame(frame); if (waitTimer) clearInterval(waitTimer); });

function workId(m: MessageView): number | null {
  const match = /作品ID：(\d+)/.exec(m.content);
  return match ? Number(match[1]) : null;
}
function designFor(planId: number): ImageDesign | undefined { return props.designs?.find(design => design.planVersionId === planId); }
</script>

<template>
  <div ref="scroller" class="list" role="log" aria-live="polite" aria-label="创作对话" @scroll.passive="onScroll">
    <div ref="content" class="message-shell">
    <ContentTransition :view-key="messages.length ? 'thread' : 'empty'" fill class="message-motion">
    <slot name="top" />
    <template v-for="m in messages" :key="m.id">
      <div v-if="m.role === 'USER'" class="row user" :data-mid="m.id">
        <div class="col-end">
          <MessageAttachments v-if="m.attachments?.length" :attachments="m.attachments" />
          <div v-if="m.content" class="bubble user-bubble">{{ m.content }}</div>
          <time class="time">{{ chatTime(m.createdAt) }}</time>
        </div>
        <UserAvatar class="user-avatar" :src="userAvatar" :name="userName" :size="48" />
      </div>
      <div v-else class="row agent" :data-mid="m.id" :class="{ focused: focusMessageId === m.id }">
        <span class="agent-avatar"><BrandMark compact class="mark-only" /></span>
        <div class="col-start">
          <div v-if="m.kind !== 'OUTLINE' && (m.kind !== 'TEXT' || m.content || !m.process)" class="line">
            <div v-if="m.kind === 'TEXT'" class="bubble agent-bubble" :class="{ failed: m.status === 'FAILED' && !interruptedTask(m.chatTask) }">
              <template v-if="m.status === 'RUNNING' && !m.content">
                <span class="running-state"><span class="typing" aria-hidden="true"><i /><i /><i /></span>
                  <span class="muted">{{ m.chatTask?.progressText || "正在思考…" }}</span></span>
              </template>
              <template v-else-if="m.chatTask && interruptedTask(m.chatTask)"><span role="status">{{ interruptionTitle(m.chatTask) }}</span><details class="interruption-detail"><summary>查看原因与已收到内容</summary><p>{{ m.content || m.chatTask.errorMessage }}</p></details></template>
              <template v-else>{{ m.content }}</template>
            </div>
            <div v-else-if="m.kind === 'NOTICE'" class="bubble agent-bubble notice">
              <template v-if="workId(m)">已保存到作品库。可以继续对话，或去作品库查看大尺寸内容。</template>
              <template v-else><VIcon name="info" :size="16" />{{ m.content }}</template>
            </div>
            <div v-else class="bubble agent-bubble">{{ m.content }}</div>
            <time class="time">{{ chatTime(m.createdAt) }}</time>
          </div>
          <div v-if="m.kind === 'TEXT' && m.status === 'RUNNING' && m.content && !m.process" class="stream-progress" role="status"><span class="typing" aria-hidden="true"><i /><i /><i /></span>{{ m.chatTask?.progressText || "正在生成回复…" }}</div>
          <div v-if="m.kind === 'TEXT' && m.status === 'RUNNING'" class="chat-wait-state"><span>{{ elapsedWait(m) }}</span><button v-if="m.chatTask" type="button" class="link-btn" @click="emit('viewTask', m.chatTask.id)">查看任务</button></div>
          <ChatProcessPanel v-if="m.kind === 'TEXT' && m.process" :process="m.process" :running="m.status === 'RUNNING'" :started-at="m.createdAt" :now-ms="waitClock" />
          <TaskRecoveryAction v-if="m.kind === 'TEXT' && m.chatTask" :task-id="m.chatTask.id" :status="m.chatTask.status" retry-label="继续编辑这次请求"
            @refreshed="emit('refreshTasks')" @retry="emit('continueChat', m.id)" />
          <div v-if="m.kind === 'TEXT' && m.chatTask?.isDev && m.status !== 'RUNNING'" class="dev-note"><span class="tag dev">开发模拟模型</span>非真实模型回复</div>
          <template v-if="m.id === planRecovery?.messageId">
            <p v-if="m.chatTask?.errorMessage" class="plan-save-error" role="alert">{{ m.chatTask.errorMessage }}</p>
            <p class="plan-resume-note">{{ planRecovery.description }}</p>
            <button type="button" class="message-reference link-btn" :disabled="planPreparationBusy || planPreparationBlocked" @click="emit('preparePlan', true)"><VIcon name="wand" :size="14" />{{ planRecovery.buttonLabel }}</button>
          </template>
          <template v-if="m.id === outlineRecovery?.id"><p class="plan-resume-note">总体方案未保存，可沿用当前替换设定重新准备。</p><button type="button" class="message-reference link-btn" :disabled="planPreparationBusy || planPreparationBlocked" @click="emit('preparePlan', false)">重新生成方案</button></template>
          <button v-if="m.kind === 'TEXT' && m.status !== 'RUNNING' && m.status !== 'FAILED' && m.content" type="button" class="message-reference link-btn" @click="emit('referenceText', m)"><VIcon name="message" :size="14" />引用这段文案</button>
          <OutlineCard v-if="m.kind === 'OUTLINE' && m.outline" :outline="m.outline" :preparing="outlinePreparingId === m.outline.id"
            :error="outlineErrorId === m.outline.id ? outlineError : undefined" :blocked="planPreparationBusy || planPreparationBlocked"
            @generate="outline => emit('prepareVideo', outline)" @view-task="id => emit('viewTask', id)" />
          <ImageDesignCard v-if="m.kind === 'PLAN' && m.plan && designFor(m.plan.id)" :design="designFor(m.plan.id)!" @edit="emit('editDesign', designFor(m.plan.id)!)" @generate="emit('confirmPlan', m.plan.id)" @reference="emit('referenceDesign', designFor(m.plan.id)!)" />
          <PlanCard v-else-if="m.kind === 'PLAN' && m.plan" :plan="m.plan" :latest="m.plan.id === latestPlanId || ['IMAGE', 'POSTER', 'PRODUCT_IMAGE'].includes(m.plan.outputKind ?? '')"
                    :generation-task="generationTask(m.plan.id)" @view-task="id => emit('viewTask', id)"
                    @open="['IMAGE', 'POSTER', 'PRODUCT_IMAGE'].includes(m.plan.outputKind ?? '') ? emit('confirmPlan', m.plan.id) : emit('openPlan', m.plan.id)" @confirm="emit('confirmPlan', m.plan.id)" />
          <TaskCard v-if="m.task" :task="m.task" :candidate-busy-ids="candidateBusyIds" @cancel="emit('cancelTask', m.task)"
                    :recovery-busy="recoveryBusyIds?.includes(m.task.id)" :recovery-feedback="recoveryFeedback?.[m.task.id]" @recover="emit('recoverResults', m.task)"
                    @resume="emit('resumeGeneration', m.task)" @adjust-plan="emit('repairPlan', m.task)" @repair-changed="emit('repairChanged')" @open-plan="id => emit('openPlan', id)" @view-task="id => emit('viewTask', id)"
                    @save="(c) => emit('save', c)" @discard="(c) => emit('discard', c)" @select="(c, v) => emit('select', c, v)"
                    @discard-rest="emit('discardRest', m.task)" @compose="emit('compose')" @adjust="emit('adjust')"
                    @restore="c => emit('restore', c)" @restore-all="cs => emit('restoreAll', cs)"
                    @modify="c => emit('modify', c)" @optimize="c => emit('optimize', c)"
                    @choose-image="c => emit('chooseImage', c)" @continue-video="emit('continueVideo', m.task)" @reference="c => emit('reference', c)" @add-audio="c => emit('addAudio', c)" />
          <button v-if="m.kind === 'NOTICE' && workId(m)" type="button" class="work-link card" @click="emit('openWork', workId(m)!)">
            <VIcon name="play" :size="22" /><span class="grow">{{ m.content.split("（")[0] }}</span>
            <span class="link-btn">查看作品库 <VIcon name="arrow-right" :size="16" /></span>
          </button>
        </div>
      </div>
    </template>
    <slot name="empty" v-if="!messages.length" />
    </ContentTransition>
    </div>
    <div v-if="bottomClearance" class="scroll-tail" :style="{ height: `${bottomClearance + 8}px` }" aria-hidden="true" />
  </div>
</template>

<style scoped>
.list { flex: 1; min-height: 0; overflow: auto; padding-block: 24px 16px; display: flex; flex-direction: column; }
/* 尾部空间只扩展可滚动范围，不参与欢迎区居中，也不触发消息自动跟随。 */
.message-shell { width: 100%; max-width: var(--conversation-width, 1016px); margin-inline: auto; padding-inline: var(--conversation-gutter, 28px); display: flex; flex: none; min-height: 100%; flex-direction: column; min-width: 0; }
.scroll-tail { flex: none; }
.message-motion { width: 100%; }
.message-motion :deep(.content-transition-view) { gap: 22px; }
.row { display: flex; gap: 14px; }
.row.agent { align-items: flex-start; }
.row.user { justify-content: flex-end; }
.col-end { display: flex; flex-direction: column; align-items: flex-end; gap: 6px; max-width: 70%; }
.col-start { display: flex; flex-direction: column; gap: 10px; flex: 1; min-width: 0; }
.line { display: flex; align-items: flex-end; gap: 12px; min-width: 0; }
.bubble { padding: 14px 18px; border-radius: 12px; font-size: 16px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.user-bubble { background: var(--primary-soft); }
.agent-bubble { background: var(--surface-muted); min-width: 0; flex: 1; }
.agent-bubble.failed { background: var(--danger-soft); color: var(--danger); }
.interruption-detail{font-size:12px;color:var(--muted);margin-top:8px}.interruption-detail summary{cursor:pointer}.interruption-detail p{white-space:pre-wrap;line-height:1.7}
.notice { background: var(--surface-muted); }
.time { font-size: 13px; color: var(--faint); white-space: nowrap; }
.agent-avatar { width: 48px; height: 48px; border-radius: 50%; border: 1px solid var(--border); background: var(--surface); display: grid; place-items: center; flex: none; overflow: hidden; }
.mark-only :deep(.words) { display: none; }
.mark-only :deep(.mark) { width: 28px; height: 28px; }
.focused .agent-bubble { box-shadow: 0 0 0 2px var(--accent); }
.typing { display: inline-flex; gap: 4px; }
.running-state, .stream-progress { display: inline-flex; align-items: center; gap: 8px; }
.stream-progress { font-size: 12px; color: var(--muted); padding-inline: 18px; }
.chat-wait-state { display: flex; align-items: center; gap: 12px; padding: 6px 18px 0; color: var(--muted); font-size: 11px; }
.chat-wait-state .link-btn { font-size: 11px; }
.typing i { width: 6px; height: 6px; border-radius: 50%; background: var(--primary); opacity: .4; animation: blink 1.2s infinite; }
.typing i:nth-child(2) { animation-delay: .2s; }
.typing i:nth-child(3) { animation-delay: .4s; }
@keyframes blink { 50% { opacity: 1; } }
.dev-note { display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--muted); margin-top: -4px; }
.message-reference { align-self: flex-start; font-size: 12px; color: var(--muted); }
.plan-save-error { margin: 0; padding-inline: 18px; font-size: 13px; line-height: 1.6; color: var(--danger); }
.plan-resume-note { margin: 0; padding-inline: 18px; color: var(--muted); font-size: 12px; line-height: 1.7; }
.work-link { display: flex; align-items: center; gap: 14px; padding: 16px 20px; max-width: 610px; border-radius: 12px; box-shadow: none; text-align: left; font-size: 15px; font-weight: 600; }
@container conversation (max-width: 640px) {
  .list { padding-block: 16px 12px; }
  .message-motion :deep(.content-transition-view) { gap: 16px; }
  .row { gap: 8px; }
  .col-end { min-width: 0; max-width: calc(100% - 40px); }
  .agent-avatar { width: 32px; height: 32px; }
  .user-avatar { width: 32px !important; height: 32px !important; font-size: 14px !important; }
  .mark-only :deep(.mark) { width: 22px; height: 22px; }
  .line { align-items: flex-start; flex-direction: column; gap: 4px; }
  .bubble { padding: 12px; font-size: 15px; }
  .agent-bubble { width: 100%; flex: none; }
  .time { font-size: 12px; }
  .stream-progress, .chat-wait-state { padding-inline: 12px; }
  .dev-note { flex-wrap: wrap; line-height: 1.6; }
  .work-link { flex-wrap: wrap; gap: 8px; padding: 12px; }
  .work-link .link-btn { flex-basis: 100%; }
  .col-start :deep(.task .bar) { flex-wrap: wrap; gap: 8px; padding: 12px; }
  .col-start :deep(.task .bar > .ring) { width: 32px; height: 32px; }
  .col-start :deep(.task .bar > .grow) { flex-basis: calc(100% - 40px); }
  .col-start :deep(.task .headline) { flex-wrap: wrap; line-height: 1.6; }
  .col-start :deep(.task .bar > .link-btn) { margin-inline-start: auto; }
}
</style>
