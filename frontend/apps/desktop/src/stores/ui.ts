import { defineStore } from "pinia";
import { ref } from "vue";

export type CanvasPlacement = "right" | "center";

/** 界面偏好与离开保护：辅助栏与画布布局、积分不足弹窗上下文、未保存编辑检查。 */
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

function readCanvasPlacement(): CanvasPlacement {
  try {
    const value = localStorage.getItem("vimix.canvasPlacement");
    return value === "center" ? "center" : "right";
  } catch {
    return "right";
  }
}

export const useUi = defineStore("ui", () => {
  const sidePanelOpen = ref(readBool("vimix.sidePanel", true));
  const canvasPlacement = ref<CanvasPlacement>(readCanvasPlacement());
  const canvasOpen = ref(false);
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

  function setCanvasPlacement(value: CanvasPlacement): void {
    canvasPlacement.value = value;
    try {
      localStorage.setItem("vimix.canvasPlacement", value);
    } catch {
      // 偏好写入失败不影响当前布局。
    }
  }

  function setCanvasOpen(value: boolean): void {
    canvasOpen.value = value;
  }

  /** 返回 true 表示存在未保存编辑。 */
  function registerGuard(guard: () => boolean): () => void {
    leaveGuards.add(guard);
    return () => leaveGuards.delete(guard);
  }

  function hasUnsaved(): boolean {
    return [...leaveGuards].some((g) => g());
  }

  return { sidePanelOpen, canvasPlacement, canvasOpen, shortfall, toggleSidePanel, setCanvasPlacement, setCanvasOpen, registerGuard, hasUnsaved };
});
