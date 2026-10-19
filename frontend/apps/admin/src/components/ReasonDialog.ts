import { ElMessageBox } from "element-plus";

/** 关键操作统一要求填写原因（写入审计）；取消返回 null。 */
export async function askReason(title: string, hint = "请填写操作原因（写入审计日志）"): Promise<string | null> {
  try {
    const { value } = await ElMessageBox.prompt(hint, title, {
      customClass: "admin-message-box", modalClass: "admin-message-box-overlay",
      confirmButtonText: "确认", cancelButtonText: "取消", inputType: "textarea",
      inputValidator: (v: string) => (v && v.trim().length >= 2) || "原因至少 2 个字",
    });
    return value.trim();
  } catch {
    return null;
  }
}
