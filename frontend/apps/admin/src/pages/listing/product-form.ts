type ProductKind = "plan" | "package";

/** 创建草稿时生成一次，后续校验、审计确认与失败重试沿用该编号。 */
export function createProductCode(kind: ProductKind): string {
  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16));
  let entropy = 0n;
  for (const byte of bytes) entropy = (entropy << 8n) | BigInt(byte);
  // 128 位随机数转为 25 位三十六进制，连同前缀不超过数据库的 32 字符限制。
  return `${kind === "plan" ? "plan_" : "pkg_"}${entropy.toString(36).padStart(25, "0")}`;
}

const currencies: Readonly<Record<string, string>> = { CNY: "人民币", USD: "美元", EUR: "欧元", HKD: "港币", JPY: "日元", GBP: "英镑" };
export function productCurrencyName(currency: string): string { return currencies[currency] ?? "当前结算币种"; }

export const planColors = [
  { label: "金色", value: "#c98a12" }, { label: "蓝色", value: "#2d63b8" },
  { label: "绿色", value: "#26744c" }, { label: "紫色", value: "#7556a6" }, { label: "灰色", value: "#68717d" },
] as const;
export const planPeriods = [
  { label: "一周（7 天）", value: 7 }, { label: "一个月（30 天）", value: 30 },
  { label: "一个季度（90 天）", value: 90 }, { label: "半年（180 天）", value: 180 }, { label: "一年（365 天）", value: 365 },
] as const;
