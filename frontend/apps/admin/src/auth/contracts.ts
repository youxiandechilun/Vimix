import { ApiError } from "../http/errors";

export interface AdminMe {
  adminId: number;
  displayName: string;
  permissions: string[];
}

export interface AdminLogin {
  token: string;
  displayName: string;
  permissions: string[];
}

function isIdentity(value: unknown): value is Pick<AdminMe, "displayName" | "permissions"> {
  return typeof value === "object" && value !== null
    && "displayName" in value && typeof value.displayName === "string" && value.displayName.trim().length > 0
    && "permissions" in value && Array.isArray(value.permissions)
    && value.permissions.every((permission: unknown) => typeof permission === "string" && permission.trim().length > 0);
}

export function parseAdminMe(value: unknown): AdminMe {
  if (!isIdentity(value) || !("adminId" in value) || typeof value.adminId !== "number"
    || !Number.isSafeInteger(value.adminId) || value.adminId <= 0) {
    throw new ApiError("BAD_RESPONSE", "管理员会话信息不完整，请重新登录");
  }
  return { adminId: value.adminId, displayName: value.displayName, permissions: [...value.permissions] };
}

export function parseAdminLogin(value: unknown): AdminLogin {
  if (!isIdentity(value) || !("token" in value) || typeof value.token !== "string"
    || !/^[A-Za-z0-9_-]{43}$/.test(value.token)) {
    throw new ApiError("BAD_RESPONSE", "管理员登录信息不完整，请重试");
  }
  return { token: value.token, displayName: value.displayName, permissions: [...value.permissions] };
}
