import { defineStore } from "pinia";
import { ref } from "vue";

/** 界面偏好与离开保护：右辅助栏开关、积分不足弹窗上下文、未保存编辑检查。 */
export interface ShortfallContext {
  requiredMicro: string;
  availableMicro: string;
  shortfallMicro: string;
  returnTo: string;
  retry: (() => void) | null;
  /** 主动购买（设置页“购买积分”）：不展示差额，仅选包购买 */
  purchaseOnly?: boolean;
}

function readBool(key: string, fallback: boolean): boolean {
  try {
    const value = localStorage.getItem(key);
    return value === null ? fallback : value === "1";
  } catch {
    return fallback;
  }
}

export const useUi = defineStore("ui", () => {
  const sidePanelOpen = ref(readBool("vimix.sidePanel", true));
  const shortfall = ref<ShortfallContext | null>(null);
  const leaveGuards = new Set<() => boolean>();

  function toggleSidePanel(): void {
    sidePanelOpen.value = !sidePanelOpen.value;
    try {
      localStorage.setItem("vimix.sidePanel", sidePanelOpen.value ? "1" : "0");
    } catch {
      // 偏好写入失败不影响使用
    }
  }

  /** 返回 true 表示存在未保存编辑。 */
  function registerGuard(guard: () => boolean): () => void {
    leaveGuards.add(guard);
    return () => leaveGuards.delete(guard);
  }

  function hasUnsaved(): boolean {
    return [...leaveGuards].some((g) => g());
  }

  return { sidePanelOpen, shortfall, toggleSidePanel, registerGuard, hasUnsaved };
});
