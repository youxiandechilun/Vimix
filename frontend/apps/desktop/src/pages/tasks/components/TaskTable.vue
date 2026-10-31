<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import { dateTime } from "@/utils/format";
import type { UserTaskView } from "../task-api";
import { TASK_STATUSES, TASK_TYPES, canRetryTask, isActiveTask, taskProgressCount, taskProgressPercent, taskResultLink, tokenCount } from "../task-display";
import { canDeleteTask, taskDeleteReason } from "../use-task-delete";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";

defineProps<{ tasks: UserTaskView[]; selected: Set<number>; loading: boolean; busy: boolean; emptyText: string }>();
const emit = defineEmits<{ toggle: [id: number]; toggleAll: []; retry: [task: UserTaskView]; cancel: [task: UserTaskView]; remove: [task: UserTaskView]; activity: [id: number]; refresh: [] }>();
</script>

<template>
  <div class="table-wrap">
    <table aria-label="我的任务">
      <thead><tr>
        <th class="select-cell"><input type="checkbox" aria-label="选择当前页全部任务" :checked="tasks.length > 0 && tasks.every(task => selected.has(task.id))"
          :indeterminate="selected.size > 0 && !tasks.every(task => selected.has(task.id))" :disabled="!tasks.length || busy" @change="emit('toggleAll')" /></th>
        <th class="name-cell">任务</th><th class="type-cell">类型</th><th class="creator-cell">博主</th><th class="status-cell">状态</th><th class="progress-cell">进度</th>
        <th class="token-cell">Token<span class="th-sub">输入 / 输出</span></th><th class="time-cell">提交时间</th><th class="action-cell">操作</th>
      </tr></thead>
      <tbody>
        <tr v-for="task in tasks" :key="task.id" :class="{ selected: selected.has(task.id) }">
          <td class="select-cell"><input type="checkbox" :aria-label="`选择任务：${task.title || task.id}`" :checked="selected.has(task.id)" :disabled="busy" @change="emit('toggle', task.id)" /></td>
          <td class="name-cell"><strong class="task-title" :title="task.title">{{ task.title || TASK_TYPES[task.taskType] || "其他任务" }}</strong><span class="task-id">#{{ task.id }}</span></td>
          <td class="type-cell"><span class="type-tag">{{ TASK_TYPES[task.taskType] || `其他任务（${task.taskType}）` }}</span></td>
          <td class="creator-cell"><RouterLink v-if="task.creatorId !== null" :to="`/creators/${task.creatorId}`" :title="task.creatorName || undefined">{{ task.creatorName || `博主 #${task.creatorId}` }}</RouterLink><span v-else>{{ task.creatorName || "—" }}</span></td>
          <td class="status-cell"><span class="tag" :class="{ info: isActiveTask(task) || task.status === 'SUCCEEDED' || interruptedTask(task), danger: task.status === 'FAILED' && !interruptedTask(task), warn: ['PARTIAL', 'UNKNOWN'].includes(task.status) }">{{ interruptedTask(task) && task.status === 'FAILED' ? '暂时中断' : TASK_STATUSES[task.status] || `其他状态（${task.status}）` }}</span></td>
          <td class="progress-cell">
            <div v-if="taskProgressPercent(task) !== null" class="progress-track" :class="{ failed: task.status === 'FAILED' }" role="progressbar"
              :aria-label="`${task.title}步骤进度`" :aria-valuenow="task.progressDone ?? undefined" :aria-valuemin="0" :aria-valuemax="task.progressTotal ?? undefined">
              <span :style="{ width: taskProgressPercent(task) + '%' }" />
            </div>
            <div class="progress-summary"><span class="stage" :title="task.progressText">{{ task.progressText || TASK_STATUSES[task.status] || task.status }}</span>
              <span v-if="taskProgressCount(task)" class="count">{{ task.progressDone }} / {{ task.progressTotal }}</span></div>
            <span v-if="task.errorMessage" :class="interruptedTask(task) ? 'interrupted-note' : 'task-error'" :title="task.errorMessage">{{ interruptedTask(task) ? interruptionTitle(task) : task.errorMessage }}</span>
          </td>
          <td class="token-cell">{{ tokenCount(task.inputTokens) }} / {{ tokenCount(task.outputTokens) }}</td>
          <td class="time-cell"><time :datetime="task.createdAt">{{ dateTime(task.createdAt) }}</time><span v-if="task.updatedAt !== task.createdAt" class="updated">更新 {{ dateTime(task.updatedAt) }}</span></td>
          <td class="action-cell"><div class="actions">
            <TaskRecoveryAction v-if="['CHAT','STUDIO','ANALYSIS','DISTILL'].includes(task.taskType)" :task-id="task.id" :status="task.status" :disabled="busy"
              :retry-label="canRetryTask(task) ? '重新分析' : undefined" @refreshed="emit('refresh')" @retry="emit('retry', task)" />
            <RouterLink v-if="taskResultLink(task)" :to="taskResultLink(task)?.to ?? ''" class="link-btn">{{ taskResultLink(task)?.label }}</RouterLink>
            <button v-if="canRetryTask(task)" type="button" class="link-btn" :disabled="busy" @click="emit('retry', task)"><VIcon name="refresh" :size="14" />重试</button>
            <button v-if="task.canCancel" type="button" class="link-btn" :disabled="busy" @click="emit('cancel', task)">取消</button>
            <button type="button" class="link-btn" @click="emit('activity', task.id)"><VIcon name="file" :size="14" />日志</button>
            <RouterLink v-if="task.referenceVideoId !== null" :to="`/references/${task.referenceVideoId}`" class="link-btn source-link">来源视频</RouterLink>
            <button type="button" class="link-btn delete-btn" :disabled="busy || !canDeleteTask(task)" :title="taskDeleteReason(task)" @click="emit('remove', task)"><VIcon name="trash" :size="14" />删除</button>
          </div></td>
        </tr>
        <tr v-if="!tasks.length"><td colspan="9" class="empty" role="status">{{ emptyText }}</td></tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
.table-wrap { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); }
table { width: 100%; min-width: 1150px; table-layout: fixed; border-spacing: 0; text-align: center; font-size: 13px; }
th { position: sticky; top: 0; z-index: 2; color: var(--muted); font-weight: 500; }
th, td { padding: 16px 12px; border-bottom: 1px solid var(--border); vertical-align: middle; background: var(--surface); }
th { padding-top: 13px; padding-bottom: 13px; }
tr:last-child td { border-bottom: 0; }
.select-cell { width: 42px; text-align: center; padding: 12px; }
input[type="checkbox"] { width: 15px; height: 15px; accent-color: var(--primary); vertical-align: middle; cursor: pointer; }
.name-cell { width: 238px; text-align: center; }
.task-title { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; font-weight: 500; line-height: 1.6; overflow-wrap: anywhere; color: var(--text); }
.task-id { display: block; color: var(--muted); margin-top: 4px; font-size: 11px; }
.type-cell { width: 84px; }
.type-tag { display: inline-block; color: var(--text-2); white-space: nowrap; font-size: 12px; }
.creator-cell { width: 84px; overflow-wrap: anywhere; }
.creator-cell a { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.status-cell { width: 92px; }
.tag { padding: 3px 8px; white-space: nowrap; font-size: 12px; }
.progress-cell { width: 186px; }
.progress-track { height: 4px; background: var(--border); border-radius: 4px; overflow: hidden; margin: 0 auto 8px; width: 100%; max-width: 170px; }
.progress-track > span { display: block; height: 100%; background: var(--info); border-radius: inherit; }
.progress-track.failed > span { background: var(--danger); }
.progress-summary { display: flex; justify-content: center; align-items: baseline; gap: 8px; min-width: 0; line-height: 1.6; }
.stage { color: var(--text-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.count { color: var(--muted); font-size: 11px; white-space: nowrap; flex-shrink: 0; font-variant-numeric: tabular-nums; }
.task-error { color: var(--danger); margin-top: 4px; display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; line-height: 1.6; font-size: 12px; }
.token-cell { width: 104px; font-size: 12px; font-variant-numeric: tabular-nums; white-space: nowrap; }
.th-sub { display: block; font-size: 11px; margin-top: 2px; font-weight: 400; }
.time-cell { width: 142px; color: var(--text-2); font-variant-numeric: tabular-nums; font-size: 12px; }
.updated { display: block; margin-top: 5px; font-size: 11px; color: var(--muted); }
.action-cell { width: 172px; position: sticky; right: 0; z-index: 1; border-left: 1px solid var(--border); }
th.action-cell { z-index: 3; }
.actions { display: flex; flex-wrap: wrap; justify-content: center; align-items: center; gap: 2px 12px; }
.actions .link-btn { display: inline-flex; align-items: center; justify-content: center; gap: 4px; min-height: 28px; color: var(--info); font-size: 12px; font-weight: 500; white-space: nowrap; }
.actions .source-link { color: var(--text-2); }
.actions .delete-btn { color: var(--danger); }
.actions .link-btn:hover:not(:disabled) { text-decoration: underline; text-underline-offset: 3px; }
.actions button:disabled { opacity: .45; cursor: not-allowed; }
.selected td { background: var(--primary-soft); }
.empty { display: table-cell; height: 230px; text-align: center; color: var(--muted); }
</style>
