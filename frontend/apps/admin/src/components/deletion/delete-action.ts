import { ref } from "vue";
import { errorMessage } from "@/http/errors";

export function deleteReasonError(reason: string): string | null {
  const trimmed = reason.trim();
  if (trimmed.length < 2) return "请填写至少 2 个字的删除原因";
  if (trimmed.length > 500) return "删除原因最多 500 个字";
  return null;
}

/** 同一次确认只提交一次；失败保留服务端说明，允许原地重试。 */
export function createDeleteAction(remove: (reason: string) => Promise<void>, options: { requireReason?: boolean } = {}) {
  const reason = ref("");
  const validationError = ref<string | null>(null);
  const failure = ref<string | null>(null);
  const busy = ref(false);
  const completed = ref(false);

  async function submit(): Promise<boolean> {
    if (busy.value || completed.value) return false;
    validationError.value = options.requireReason === false ? null : deleteReasonError(reason.value);
    if (validationError.value) return false;
    busy.value = true;
    failure.value = null;
    try {
      await remove(reason.value.trim());
      completed.value = true;
      return true;
    } catch (cause: unknown) {
      failure.value = errorMessage(cause);
      return false;
    } finally { busy.value = false; }
  }

  return { reason, validationError, failure, busy, completed, submit };
}
