import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { accountApi } from "@/api/modules";
import { getToken, setToken } from "@/api/http";
import type { Profile, UserSetting } from "@/types/api";
import { setDisplayZone } from "@/utils/format";

/** 身份上下文：令牌、资料与显示时区；权限与会员状态以服务端返回为准。 */
export const useSession = defineStore("session", () => {
  const token = ref<string | null>(getToken());
  const profile = ref<Profile | null>(null);
  const settings = ref<UserSetting | null>(null);
  const loading = ref(false);
  const loggedIn = computed(() => Boolean(token.value));

  async function load(): Promise<void> {
    if (!token.value) return;
    loading.value = true;
    try {
      const [p, s] = await Promise.all([accountApi.profile(), accountApi.settings()]);
      profile.value = p;
      settings.value = s;
      setDisplayZone(s.displayTimezone ?? p.displayTimezone);
    } finally {
      loading.value = false;
    }
  }

  async function signIn(newToken: string): Promise<void> {
    setToken(newToken);
    token.value = newToken;
    await load();
  }

  function clear(): void {
    setToken(null);
    token.value = null;
    profile.value = null;
    settings.value = null;
  }

  async function signOut(): Promise<void> {
    try {
      await accountApi.logout();
    } finally {
      clear();
    }
  }

  return { token, profile, settings, loading, loggedIn, load, signIn, signOut, clear };
});
