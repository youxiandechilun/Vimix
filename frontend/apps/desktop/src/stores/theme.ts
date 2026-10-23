import { defineStore } from "pinia";
import { computed, ref } from "vue";

export type AppTheme = "light" | "dark";
const STORAGE_KEY = "vimix.theme";

/** 只接受已知偏好；首次启动与旧版本均使用白色主题。 */
export function readTheme(): AppTheme {
  try {
    return localStorage.getItem(STORAGE_KEY) === "dark" ? "dark" : "light";
  } catch {
    return "light";
  }
}

/** 在 API 初始化和 Vue 挂载前应用，避免先展示错误主题的页面。 */
export function applyTheme(theme: AppTheme): void {
  document.documentElement.dataset.theme = theme;
}

export const useTheme = defineStore("theme", () => {
  const theme = ref<AppTheme>(readTheme());
  const isDark = computed(() => theme.value === "dark");

  function setDark(enabled: boolean): boolean {
    theme.value = enabled ? "dark" : "light";
    applyTheme(theme.value);
    try {
      localStorage.setItem(STORAGE_KEY, theme.value);
      return true;
    } catch {
      // 存储受限时当前窗口仍可切换，由设置页提示未保存。
      return false;
    }
  }

  return { theme, isDark, setDark };
});
