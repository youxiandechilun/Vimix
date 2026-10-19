export const TOKEN_KEY = "vimix.admin.token";
let memoryToken: string | null = null;
let storageUnavailable = false;

/** 存储被浏览器禁用时，当前页面仍能使用刚刚取得的会话令牌。 */
export function getToken(): string | null {
  if (storageUnavailable) return memoryToken;
  try {
    const storedToken = localStorage.getItem(TOKEN_KEY);
    memoryToken = storedToken && /^[A-Za-z0-9_-]{43}$/.test(storedToken) ? storedToken : null;
    if (storedToken && !memoryToken) localStorage.removeItem(TOKEN_KEY);
  } catch {
    storageUnavailable = true;
  }
  return memoryToken;
}

export function setToken(token: string | null): void {
  memoryToken = token;
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
  } catch {
    storageUnavailable = true;
  }
}
