import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { accountApi } from "@/api/modules";
import { getToken, setToken } from "@/api/http";
import type { Profile, UserSetting } from "@/types/api";
import { useLibrary } from "./library";
import { useUploads } from "./uploads";
import { setDisplayZone } from "@/utils/format";

/** 身份上下文：令牌、资料与显示时区；权限与会员状态以服务端返回为准。 */
export const useSession = defineStore("session", () => {
  const library = useLibrary();
  const uploads = useUploads();
  let loadVersion = 0;
  const token = ref<string | null>(getToken());
  const profile = ref<Profile | null>(null);
  const settings = ref<UserSetting | null>(null);
  const loading = ref(false);
  const loggedIn = computed(() => Boolean(token.value));

  async function load(): Promise<void> {
    const expected = token.value, version = ++loadVersion;
    if (!expected) { loading.value = false; return; }
    const current = () => version === loadVersion && expected === token.value && expected === getToken();
    loading.value = true;
    try {
      const [p, s] = await Promise.all([accountApi.profile(), accountApi.settings()]);
      if (!current()) return;
      profile.value = p; settings.value = s;
      setDisplayZone(s.displayTimezone ?? p.displayTimezone);
    } catch (cause) { if (current()) throw cause; }
    finally { if (version === loadVersion) loading.value = false; }
  }

  async function signIn(newToken: string): Promise<void> {
    loadVersion++;
    if (token.value !== newToken) {
      profile.value = null; settings.value = null; library.reset(); uploads.reset(); setDisplayZone(null);
    }
    setToken(newToken); token.value = newToken;
    await load();
  }

  function clear(): void {
    loadVersion++; setToken(null); token.value = null;
    profile.value = null; settings.value = null; loading.value = false;
    library.reset(); uploads.reset(); setDisplayZone(null);
  }

  async function signOut(): Promise<void> {
    const expected = token.value;
    try { await accountApi.logout(); }
    finally { if (token.value === expected && getToken() === expected) clear(); }
  }

  return { token, profile, settings, loading, loggedIn, load, signIn, signOut, clear };
});
