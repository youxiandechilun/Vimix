import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { api, getToken, setToken } from "./api";

/** 管理员会话：令牌存于 localStorage，服务端会话 7 天有效；权限码来自服务端。 */
export interface AdminMe {
  adminId: number;
  displayName: string;
  permissions: string[];
}

export const useAdmin = defineStore("admin", () => {
  const me = ref<AdminMe | null>(null);
  const token = ref<string | null>(getToken());
  const loggedIn = computed(() => Boolean(token.value));

  async function load(): Promise<void> {
    if (!token.value) return;
    me.value = await api.get<AdminMe>("/me");
  }

  async function login(username: string, password: string): Promise<void> {
    const result = await api.post<{ token: string; displayName: string; permissions: string[] }>("/auth/login", { username, password });
    setToken(result.token);
    token.value = result.token;
    await load();
  }

  function clear(): void {
    setToken(null);
    token.value = null;
    me.value = null;
  }

  async function logout(): Promise<void> {
    try {
      await api.post("/auth/logout");
    } finally {
      clear();
    }
  }

  function can(permission: string): boolean {
    return me.value?.permissions.includes(permission) ?? false;
  }

  return { me, token, loggedIn, load, login, logout, clear, can };
});
