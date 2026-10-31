/** Public reply redaction is shared with the business-only draft projection. */
export function redactChatText(value: string, secrets: readonly string[], complete: boolean): string {
  let text = value;
  for (const secret of secrets) {
    if (!secret) continue;
    text = text.split(secret).join("[已隐藏]");
    if (!complete) for (let length = Math.min(secret.length - 1, text.length); length > 0; length--) {
      if (text.endsWith(secret.slice(0, length))) { text = text.slice(0, -length); break; }
    }
  }
  return text;
}

/** Only completed business strings reach this function; never reasoning, raw JSON or tool errors. */
export function publicBusinessText(value: unknown, max: number, secrets: readonly string[]): string {
  if (typeof value !== "string") return "";
  return redactChatText(value, secrets, true)
    .replace(/\b(?:Bearer|Basic)\s+[^\s<>"']+/gi, "[凭据已隐藏]")
    .replace(/\b(?:sk|key|token)[-_][A-Za-z0-9_-]{8,}\b/gi, "[凭据已隐藏]")
    .replace(/\b(?:api[_-]?key|access[_-]?token|authorization|secret|password|passwd)\s*[:=]\s*["']?[^\s,;"']+/gi, "[凭据已隐藏]")
    .replace(/data:[^\s;,]+;base64,[A-Za-z0-9+/=]+/gi, "[数据已隐藏]")
    .replace(/[A-Za-z][A-Za-z0-9+.-]{1,20}:\/\/[^\s<>"']+/g, "[链接已隐藏]")
    .replace(/\bmailto:[^\s<>"']+/gi, "[链接已隐藏]")
    .replace(/(?:[A-Za-z]:[\\/]|\\\\)[^\s<>"']+/g, "[路径已隐藏]")
    .replace(/(?:\/(?:[A-Za-z0-9_.-]+\/)+[A-Za-z0-9_.-]+)(?:\?[^\s<>"']*)?/g, "[路径已隐藏]")
    .replace(/\/(?:home|tmp|etc|var|Users|workspace|data|mnt|opt|private|internal)(?:[\\/][^\s<>"']*)?/g, "[路径已隐藏]")
    .slice(0, max).replace(/[\uD800-\uDBFF]$/, "");
}
