/** 配置模块的传输边界。解析失败时拒绝整份资源，避免用默认值覆盖异常数据。 */
function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
export function record(value: unknown): Record<string, unknown> {
  if (!isRecord(value)) throw new Error("配置响应应为对象");
  return value;
}
export function array<T>(value: unknown, parse: (item: unknown) => T): T[] {
  if (!Array.isArray(value)) throw new Error("配置响应应为列表");
  return value.map(parse);
}
export function text(value: unknown): string {
  if (typeof value !== "string") throw new Error("配置文本字段无效");
  return value;
}
export function boolean(value: unknown): boolean {
  if (typeof value !== "boolean") throw new Error("配置布尔字段无效");
  return value;
}
export function numeric(value: unknown, min = 0): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value < min) throw new Error("配置数值无效");
  return value;
}
export function integer(value: unknown, min = 0, max = Number.MAX_SAFE_INTEGER): number {
  const number = numeric(value, min);
  if (!Number.isSafeInteger(number) || number > max) throw new Error("配置整数无效");
  return number;
}
export function nullable<T>(value: unknown, parse: (item: unknown) => T): T | null {
  return value === null ? null : parse(value);
}
export function member<T extends string>(value: unknown, choices: readonly T[]): T {
  const match = choices.find((choice) => choice === value);
  if (match === undefined) throw new Error("配置状态或类型不在支持范围内");
  return match;
}
export function instant(value: unknown): string {
  const date = text(value);
  if (!/^\d{4}-\d{2}-\d{2}T/.test(date) || !Number.isFinite(Date.parse(date))) throw new Error("配置时间无效");
  return date;
}
export function micro(value: unknown): string {
  if (typeof value === "number") return String(integer(value));
  const number = text(value);
  if (!/^\d+$/.test(number) || BigInt(number) > 9_223_372_036_854_775_807n) throw new Error("积分值无效");
  return number;
}
