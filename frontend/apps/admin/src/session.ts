import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { api, ApiError, getToken, setToken } from "./api";
import type { RequestOptions } from "./api";
import { parseAdminLogin, parseAdminMe } from "./auth/contracts";
import type { AdminMe } from "./auth/contracts";
import { parseVoid } from "./http/parse";

export type { AdminMe } from "./auth/contracts";

/** 管理员会话：令牌存于 localStorage，服务端会话 7 天有效；权限码来自服务端。 */
export const useAdmin = defineStore("admin", () => {
  const me = ref<AdminMe | null>(null);
  const token = ref<string | null>(getToken());
  const loggedIn = computed(() => Boolean(token.value));

  async function load(options: Pick<RequestOptions, "signal"> = {}): Promise<void> {
    const requestToken = token.value;
    if (!requestToken) return;
    const profile = await api.get("/me", { ...options, parse: parseAdminMe });
    if (token.value !== requestToken || getToken() !== requestToken) throw new ApiError("CANCELLED", "会话已变化");
    me.value = profile;
  }

  async function login(username: string, password: string, options: Pick<RequestOptions, "signal"> = {}): Promise<void> {
    if (!username.trim() || !password) throw new ApiError("BAD_REQUEST", "请填写管理员账号和密码");
    const result = await api.post("/auth/login", { username: username.trim(), password }, { ...options, parse: parseAdminLogin });
    setToken(result.token);
    token.value = result.token;
    try {
      await load(options);
    } catch (error: unknown) {
      if (token.value === result.token) clear();
      throw error;
    }
  }

  function clear(): void {
    setToken(null);
    token.value = null;
    me.value = null;
  }

  /** 返回令牌是否变化；只同步当前页面身份，不改写其他标签页保存的令牌。 */
  function synchronizeToken(): boolean {
    const nextToken = getToken();
    if (nextToken === token.value) return false;
    token.value = nextToken;
    me.value = null;
    return true;
  }

  async function logout(): Promise<void> {
    const requestToken = token.value;
    try {
      if (requestToken) await api.post("/auth/logout", {}, { parse: parseVoid });
    } finally {
      if (token.value === requestToken) clear();
    }
  }

  function can(permission: string): boolean {
    // 首页只要求登录；各统计分区仍由服务端按原有业务权限逐项过滤。
    if (permission === "dashboard") return me.value !== null;
    return me.value?.permissions.includes(permission) ?? false;
  }

  return { me, token, loggedIn, load, login, logout, clear, synchronizeToken, can };
});
