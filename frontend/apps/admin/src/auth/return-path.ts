/** 返回路由只接受当前管理员可访问的已有路径，保留其筛选参数。 */
export function safeReturnPath(value: unknown, allowedPaths: readonly string[]): string {
  const fallback = allowedPaths[0] ?? "/forbidden";
  if (typeof value !== "string" || value.length > 2048 || !value.startsWith("/")
    || value.startsWith("//") || /[\\\u0000-\u0020]/.test(value)) return fallback;
  const pathname = value.split(/[?#]/, 1)[0];
  return pathname && allowedPaths.includes(pathname) ? value : fallback;
}
