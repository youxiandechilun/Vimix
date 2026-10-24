import { defineStore } from "pinia";
import { ref } from "vue";

export type ToastKind = "success" | "error" | "info";

export interface Toast {
  id: number;
  kind: ToastKind;
  text: string;
}

/** 轻提示：操作结果与可理解的错误说明。 */
export const useToast = defineStore("toast", () => {
  const items = ref<Toast[]>([]);
  let seq = 0;

  function show(text: string, kind: ToastKind = "info"): void {
    if (items.value.some((item) => item.kind === kind && item.text === text)) return;
    const id = ++seq;
    items.value.push({ id, kind, text });
    setTimeout(() => {
      items.value = items.value.filter((t) => t.id !== id);
    }, kind === "error" ? 5200 : 3200);
  }

  return {
    items,
    show,
    success: (text: string) => show(text, "success"),
    error: (text: string) => show(text, "error"),
  };
});
