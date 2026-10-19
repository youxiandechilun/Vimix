export interface AdminDialogHandle {
  /** 淡出后执行 completion；未提供时发出 closed，让父组件安全销毁表单。 */
  close: (completion?: () => void) => Promise<void>;
}
