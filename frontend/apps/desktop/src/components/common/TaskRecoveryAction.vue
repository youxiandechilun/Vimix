<script setup lang="ts">
import { onScopeDispose, ref, watch } from "vue";
import { errorMessage, getToken } from "@/api/http";
import { taskRecoveryApi, type TaskRecoveryState } from "@/api/task-recovery";
import { transientRequestFailure } from "@/utils/request-recovery";

const props = defineProps<{ taskId: number; status: string; disabled?: boolean; retryLabel?: string }>();
const emit = defineEmits<{ refreshed: []; retry: [] }>();
const busy = ref(false), message = ref(""), failed = ref(false), state = ref<TaskRecoveryState | null>(null);
let version = 0, controller: AbortController | null = null, active = true;
watch(() => [props.taskId, props.status], () => {
  version++; controller?.abort(); busy.value = false; message.value = ""; failed.value = false; state.value = null;
});
onScopeDispose(() => { active = false; version++; controller?.abort(); });
async function check(stopWaiting = false): Promise<void> {
  if (busy.value || props.disabled || stopWaiting && !state.value?.canStopWaiting) return;
  const expected = ++version, id = props.taskId, token = getToken();
  const current = () => active && version === expected && id === props.taskId && token === getToken();
  controller?.abort(); const request = new AbortController(); controller = request;
  busy.value = true; failed.value = false; message.value = stopWaiting ? "正在结束原任务等待…" : "正在核实原任务…";
  try {
    let result = await (stopWaiting ? taskRecoveryApi.stopWaiting(id, request.signal) : taskRecoveryApi.check(id, request.signal));
    if (!current()) return;
    if (result.canRecover && !stopWaiting) {
      result = await taskRecoveryApi.recover(id, request.signal);
      if (!current()) return;
    }
    state.value = result; message.value = result.message;
    emit("refreshed");
  } catch (cause) {
    if (!current() || request.signal.aborted) return;
    failed.value = !transientRequestFailure(cause);
    message.value = failed.value ? errorMessage(cause) : "暂时无法连接，请稍后再次核实；未提交新的模型请求。";
  } finally { if (current()) busy.value = false; }
}
</script>
<template>
  <div v-if="['FAILED','UNKNOWN','PARTIAL'].includes(status)" class="task-recovery-action">
    <button type="button" class="link-btn" :disabled="busy || disabled" @click="check()">{{ busy ? '正在核实…' : '核实原任务' }}</button>
    <button v-if="state?.canStopWaiting" type="button" class="link-btn" :disabled="busy || disabled" @click="check(true)">结束等待</button>
    <button v-if="state?.canRetry && retryLabel" type="button" class="link-btn" :disabled="busy || disabled" @click="emit('retry')">{{ retryLabel }}</button>
    <p v-if="message" :role="failed ? 'alert' : 'status'" :class="{ failed }">{{ message }}</p>
    <p v-if="state?.canStopWaiting">结束后原任务不再回填，原费用记录继续保留待核。</p>
  </div>
</template>
<style scoped>
.task-recovery-action{display:flex;align-items:center;flex-wrap:wrap;gap:6px 12px;font-size:12px;min-width:0}.link-btn{font-size:12px}.task-recovery-action p{flex-basis:100%;margin:0;color:var(--muted);line-height:1.7;overflow-wrap:anywhere}.task-recovery-action p.failed{color:var(--danger)}
</style>
