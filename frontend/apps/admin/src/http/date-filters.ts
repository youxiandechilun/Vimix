import { ApiError } from "./errors";

/** 日历日期以原字符串传给服务端，不经过浏览器时区或 UTC 时间点转换。 */
export type DateRange = [string, string];
export interface DateFilters { startDate?: string; endDate?: string }

function validCalendarDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const year = Number(value.slice(0, 4));
  const month = Number(value.slice(5, 7));
  const day = Number(value.slice(8, 10));
  if (year < 1000 || month < 1 || month > 12 || day < 1) return false;
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
  const maxDays = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1];
  return maxDays !== undefined && day <= maxDays;
}

export function dateRangeFilters(range: DateRange | null | undefined): DateFilters {
  if (!range) return {};
  const [startDate, endDate] = range;
  if (!validCalendarDate(startDate) || !validCalendarDate(endDate)) {
    throw new ApiError("BAD_REQUEST", "请选择有效的开始日期和结束日期");
  }
  if (endDate === "9999-12-31") throw new ApiError("BAD_REQUEST", "结束日期需早于 9999 年 12 月 31 日");
  if (startDate > endDate) throw new ApiError("BAD_REQUEST", "开始日期不能晚于结束日期");
  return { startDate, endDate };
}
