/** 账号与密码规则（与后端校验一致，前端仅作提前提示）。 */
export function passwordRule(value: string): string | null {
  if (value.length < 8 || value.length > 64 || !/[A-Za-z]/.test(value) || !/\d/.test(value)) return "密码需 8—64 位，且同时包含字母和数字";
  return null;
}

export const ACCOUNT_PATTERN = /^[A-Za-z][A-Za-z0-9_]{3,31}$/;
