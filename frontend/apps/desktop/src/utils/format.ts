/** 公共格式化：积分（microPoint 字符串）、时间（默认 Asia/Shanghai，可由用户设置覆盖）、大小与时长。 */
let displayZone = "Asia/Shanghai";

export function setDisplayZone(zone: string | null | undefined): void {
  displayZone = zone || "Asia/Shanghai";
}

export function zoneLabel(): string {
  return displayZone === "Asia/Shanghai" ? "北京时间" : displayZone;
}

/** 显示用：保留两位小数，不参与结算。 */
export function points(micro: string | number | null | undefined, digits = 2): string {
  if (micro === null || micro === undefined || micro === "") return "—";
  const value = typeof micro === "number" ? micro : Number(micro);
  if (!Number.isFinite(value)) return "—";
  const p = value / 1_000_000;
  return p.toLocaleString("zh-CN", { minimumFractionDigits: 0, maximumFractionDigits: digits });
}

export function money(minor: number, currency: string): string {
  const symbol = currency === "CNY" ? "¥" : currency + " ";
  return symbol + (minor / 100).toFixed(2);
}

function parts(iso: string): Record<string, string> {
  const formatter = new Intl.DateTimeFormat("zh-CN", {
    timeZone: displayZone, year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hour12: false,
  });
  const result: Record<string, string> = {};
  for (const p of formatter.formatToParts(new Date(iso))) result[p.type] = p.value;
  return result;
}

export function dateTime(iso: string | null | undefined): string {
  if (!iso) return "—";
  const p = parts(iso);
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}`;
}

export function dateOnly(iso: string | null | undefined): string {
  if (!iso) return "—";
  const p = parts(iso);
  return `${p.year}-${p.month}-${p.day}`;
}

export function chatTime(iso: string): string {
  const p = parts(iso);
  const today = parts(new Date().toISOString());
  const sameDay = p.year === today.year && p.month === today.month && p.day === today.day;
  return sameDay ? `今天 ${p.hour}:${p.minute}` : `${p.month}-${p.day} ${p.hour}:${p.minute}`;
}

export function duration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return "--:--";
  const total = Math.round(ms / 1000);
  const m = Math.floor(total / 60);
  const s = total % 60;
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
}

export function fileSize(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined) return "—";
  if (bytes < 1024) return `${bytes} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let value = bytes / 1024;
  let i = 0;
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024;
    i++;
  }
  return `${value.toFixed(value >= 100 ? 0 : 1)} ${units[i]}`;
}

export function count(value: number | null | undefined): string {
  if (value === null || value === undefined) return "未获取";
  if (value >= 10_000) return `${(value / 10_000).toFixed(value >= 100_000 ? 0 : 1)}万`;
  return String(value);
}

export function remaining(iso: string | null | undefined): string {
  if (!iso) return "永久";
  const diff = new Date(iso).getTime() - Date.now();
  if (diff <= 0) return "已到期";
  const hours = Math.floor(diff / 3_600_000);
  if (hours < 24) return `${hours} 小时后`;
  return `${Math.floor(hours / 24)} 天后`;
}
