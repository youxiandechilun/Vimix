<script setup lang="ts">
import { onBeforeUnmount, ref } from "vue";
import { errorMessage } from "@/api/http";

/** 发送验证码按钮：发送中、倒计时、失败原因；开发信箱通道明确标注。 */
const props = defineProps<{ send: () => Promise<{ resendSeconds: number; delivery: string }>; disabled?: boolean }>();
const emit = defineEmits<{ error: [message: string]; sent: [delivery: string] }>();
const sending = ref(false);
const left = ref(0);
let timer: ReturnType<typeof setInterval> | null = null;

async function click(): Promise<void> {
  if (sending.value || left.value > 0 || props.disabled) return;
  sending.value = true;
  try {
    const result = await props.send();
    emit("sent", result.delivery);
    left.value = result.resendSeconds;
    timer = setInterval(() => {
      left.value -= 1;
      if (left.value <= 0 && timer) clearInterval(timer);
    }, 1000);
  } catch (error) {
    emit("error", errorMessage(error));
  } finally {
    sending.value = false;
  }
}

onBeforeUnmount(() => {
  if (timer) clearInterval(timer);
});
</script>

<template>
  <button type="button" class="send" :disabled="sending || left > 0 || disabled" @click="click">
    {{ sending ? "发送中…" : left > 0 ? `${left} 秒后重发` : "发送验证码" }}
  </button>
</template>

<style scoped>
.send { height: 56px; min-width: 122px; padding: 0 16px; border-radius: 10px; border: 1px solid var(--accent); background: var(--primary-soft);
  color: var(--primary-text); font-weight: 600; font-size: 15px; white-space: nowrap; }
.send:disabled { border-color: var(--border); background: var(--surface-soft); color: var(--faint); cursor: not-allowed; }
</style>
