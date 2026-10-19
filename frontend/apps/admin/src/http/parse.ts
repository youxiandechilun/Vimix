import { ApiError } from "./errors";

export type Parser<T> = (value: unknown) => T;
export const invalid = (): never => { throw new ApiError("BAD_RESPONSE", "服务返回的数据不完整或格式异常，请刷新后重试"); };
export const text: Parser<string> = (value) => typeof value === "string" ? value : invalid();
export const flag: Parser<boolean> = (value) => typeof value === "boolean" ? value : invalid();
export const numeric: Parser<number> = (value) => typeof value === "number" && Number.isFinite(value) ? value : invalid();
export const integer: Parser<number> = (value) => {
  const result = numeric(value);
  return Number.isSafeInteger(result) ? result : invalid();
};
export const micro: Parser<string> = (value) => {
  if (typeof value === "string" && /^-?\d+$/.test(value)) return value;
  if (typeof value === "number" && Number.isSafeInteger(value)) return String(value);
  return invalid();
};
export const parseVoid: Parser<void> = (value) => value === null ? undefined : invalid();
export function nullable<T>(parse: Parser<T>): Parser<T | null> {
  return (value) => value === null ? null : parse(value);
}
export function array<T>(parse: Parser<T>): Parser<T[]> {
  return (value) => Array.isArray(value) ? value.map((item: unknown) => parse(item)) : invalid();
}
export function oneOf<const T extends string>(...values: T[]): Parser<T> {
  return (value) => {
    const match = values.find((item) => item === value);
    return match === undefined ? invalid() : match;
  };
}
export function shape<T extends object>(fields: { [K in keyof T]-?: Parser<T[K]> }): Parser<T> {
  return (value) => {
    if (typeof value !== "object" || value === null || Array.isArray(value)) return invalid();
    // 仅返回按完整字段映射逐一解析后新建的对象；不把外部对象直接断言为业务模型。
    const result = {} as T;
    for (const key in fields) result[key] = fields[key](key in value ? Reflect.get(value, key) : undefined);
    return result;
  };
}
