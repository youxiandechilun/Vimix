import { ref } from "vue";
import { errorMessage } from "@/http/errors";

export interface PasswordResetErrors {
  newPassword: string | null;
  confirmPassword: string | null;
  reason: string | null;
}

export function validatePasswordReset(newPassword: string, confirmPassword: string, reason: string): PasswordResetErrors {
  const passwordInvalid = newPassword.length < 8 || newPassword.length > 64 || !/[A-Za-z]/.test(newPassword) || !/\d/.test(newPassword);
  const passwordTooLong = new TextEncoder().encode(newPassword).length > 72;
  const trimmedReason = reason.trim();
  return {
    newPassword: passwordInvalid ? "密码需 8—64 位，且同时包含字母和数字" : passwordTooLong ? "密码内容过长，请减少非英文字符" : null,
    confirmPassword: !confirmPassword ? "请再次输入新密码" : confirmPassword !== newPassword ? "两次输入的新密码不一致" : null,
    reason: !trimmedReason ? "请填写操作原因" : trimmedReason.length > 500 ? "操作原因最多 500 个字" : null,
  };
}

/** 密码只在当前弹窗的内存中保留；失败可重试，成功或销毁即清空。 */
export function createPasswordResetAction(resetPassword: (newPassword: string, reason: string) => Promise<void>) {
  const newPassword = ref("");
  const confirmPassword = ref("");
  const reason = ref("");
  const errors = ref<PasswordResetErrors>({ newPassword: null, confirmPassword: null, reason: null });
  const failure = ref<string | null>(null);
  const busy = ref(false);
  const completed = ref(false);
  let disposed = false;

  function clearDraft(): void {
    newPassword.value = "";
    confirmPassword.value = "";
    reason.value = "";
    errors.value = { newPassword: null, confirmPassword: null, reason: null };
    failure.value = null;
  }

  function dispose(): void {
    disposed = true;
    clearDraft();
  }

  async function submit(): Promise<boolean> {
    if (busy.value || completed.value || disposed) return false;
    errors.value = validatePasswordReset(newPassword.value, confirmPassword.value, reason.value);
    if (Object.values(errors.value).some(Boolean)) return false;
    const submittedPassword = newPassword.value;
    const submittedReason = reason.value.trim();
    busy.value = true;
    failure.value = null;
    try {
      await resetPassword(submittedPassword, submittedReason);
      if (disposed) return false;
      completed.value = true;
      clearDraft();
      return true;
    } catch (cause: unknown) {
      if (!disposed) failure.value = errorMessage(cause);
      return false;
    } finally { busy.value = false; }
  }

  return { newPassword, confirmPassword, reason, errors, failure, busy, completed, submit, clearDraft, dispose };
}
