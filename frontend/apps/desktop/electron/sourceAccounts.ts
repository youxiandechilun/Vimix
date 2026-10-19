import { BrowserWindow, dialog, ipcMain, session, type WebContents } from "electron";

type Account = { id: number; label: string; status: string; verificationUrl: string | null };
type ConnectOptions = { accountId?: number; label?: string; mode?: "login" | "verify"; method?: "scan" | "password" };
const loginWindows = new Map<string, BrowserWindow>();

export function officialLoginUrl(value: string): boolean {
  try {
    const url = new URL(value);
    return url.protocol === "https:" && !url.username && !url.password && (!url.port || url.port === "443")
      && ["douyin.com", "bytedance.com", "byteacct.com", "snssdk.com", "zijieapi.com"].some(d => url.hostname === d || url.hostname.endsWith("." + d));
  } catch { return false; }
}

/** 原站窗口处理密码、扫码与验证；凭据只从 Chromium 会话直接交给本机后端。 */
export function registerSourceAccountIpc(apiBase: string): void {
  async function api<T>(token: string, path: string, method = "GET", body?: unknown): Promise<T> {
    const response = await fetch(apiBase + "/api/v1" + path, { method,
      headers: { Authorization: `Bearer ${token}`, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
      body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(60_000) });
    const data = await response.json() as { code: string; message: string; data: T };
    if (!response.ok || data.code !== "OK") throw new Error(data.message || "会话交接失败");
    return data.data;
  }

  ipcMain.handle("source:connect", async (event, token: unknown, raw: unknown) => {
    if (typeof token !== "string" || !token) return { ok: false, message: "请先登录 Vimix" };
    const options = raw && typeof raw === "object" ? raw as ConnectOptions : {};
    let login: BrowserWindow | undefined;
    let key: string | undefined;
    try {
      const me = await api<{ id: number }>(token, "/me");
      const account = options.accountId
        ? await api<Account>(token, `/source-accounts/${Number(options.accountId)}`)
        : await api<Account>(token, "/source-accounts", "POST", { label: options.label || "抖音账号" });
      key = `${me.id}:${account.id}`;
      const open = loginWindows.get(key);
      if (open && !open.isDestroyed()) { open.show(); open.focus(); return { ok: false, accountId: account.id, message: "这个账号的官方登录窗口已打开" }; }
      const loginSession = session.fromPartition(`persist:vimix-douyin-${me.id}-${account.id}`);
      const parent = BrowserWindow.fromWebContents(event.sender) ?? undefined;
      login = new BrowserWindow({ width: 1100, height: 820, minWidth: 760, minHeight: 640, parent, modal: false,
        title: `${account.label} · 在抖音官方页面${options.mode === "verify" ? "完成验证" : options.method === "password" ? "选择账号密码登录" : "扫码登录"}后关闭窗口`,
        autoHideMenuBar: true,
        webPreferences: { session: loginSession, contextIsolation: true, nodeIntegration: false, sandbox: true },
      });
      loginWindows.set(key, login);
      const loginWindow = login;
      const title = login.getTitle();
      login.webContents.on("page-title-updated", e => { e.preventDefault(); loginWindow.setTitle(title); });
      loginSession.setPermissionRequestHandler(async (contents, permission, callback) => {
        if (permission !== "media" || !officialLoginUrl(contents.getURL())) { callback(false); return; }
        const choice = await dialog.showMessageBox(loginWindow, { type: "question", title: "抖音官方验证", message: "允许抖音官方验证页面使用摄像头或麦克风？", buttons: ["允许本次使用", "取消"], defaultId: 1, cancelId: 1 });
        callback(choice.response === 0);
      });
      let verificationUrl: string | null = null;
      let latestUrl = "https://www.douyin.com/";
      let verificationWrite: Promise<unknown> = Promise.resolve();
      const track = (url: string) => {
        latestUrl = url;
        if (!officialLoginUrl(url) || url === verificationUrl) return;
        const target = new URL(url);
        if (!target.hostname.startsWith("verify.") && !/verify|captcha|face[_-]?(?:check|auth)|identity[_-]?(?:check|auth)/i.test(target.pathname)) return;
        verificationUrl = url;
        verificationWrite = verificationWrite.then(() => api(token, `/source-accounts/${account.id}/verification`, "POST", { url })).catch(() => undefined);
      };
      const secureContents = (contents: WebContents) => {
        contents.on("will-navigate", (e, url) => { if (!officialLoginUrl(url)) e.preventDefault(); });
        contents.on("did-navigate", (_e, url) => track(url));
        contents.on("did-navigate-in-page", (_e, url) => track(url));
        contents.setWindowOpenHandler(({ url }) => {
          if (officialLoginUrl(url)) void loginWindow.loadURL(url).catch(() => undefined);
          return { action: "deny" };
        });
      };
      secureContents(login.webContents);
      const userAgent = login.webContents.getUserAgent();
      const closed = new Promise<void>(resolve => loginWindow.once("closed", () => resolve()));
      const initial = options.mode === "verify" && account.verificationUrl && officialLoginUrl(account.verificationUrl)
        ? account.verificationUrl : "https://www.douyin.com/";
      await login.loadURL(initial);
      await closed;
      await verificationWrite;
      if (verificationUrl && latestUrl === verificationUrl) {
        return { ok: false, accountId: account.id, needsVerification: true, message: "官方页面仍要求验证，账号已暂停；可从账号列表继续验证" };
      }
      const cookies = (await loginSession.cookies.get({})).filter(c => c.domain === "douyin.com" || c.domain?.endsWith(".douyin.com"));
      if (!cookies.some(c => (c.name === "sessionid" || c.name === "sessionid_ss") && c.value && (c.session || c.expirationDate === undefined || c.expirationDate > Date.now() / 1000))) {
        return { ok: false, accountId: account.id, message: "未检测到登录会话，请在官方登录框扫码，或切换到账号密码登录后再关闭窗口" };
      }
      await api(token, `/source-accounts/${account.id}/session`, "POST", { cookie: cookies.map(c => `${c.name}=${c.value}`).join("; "), userAgent });
      await loginSession.cookies.flushStore();
      return { ok: true, accountId: account.id };
    } catch (error) {
      if (login && !login.isDestroyed()) login.close();
      return { ok: false, message: error instanceof Error ? error.message : "无法打开抖音登录窗口" };
    } finally {
      if (key && loginWindows.get(key) === login) loginWindows.delete(key);
    }
  });

  ipcMain.handle("source:disconnect", async (_event, token: unknown, accountId: unknown) => {
    if (typeof token !== "string" || !Number.isSafeInteger(accountId) || Number(accountId) <= 0) return { ok: false, message: "账号参数无效" };
    try {
      const me = await api<{ id: number }>(token, "/me");
      await api<Account>(token, `/source-accounts/${accountId}`);
      const key = `${me.id}:${accountId}`;
      if (loginWindows.has(key)) return { ok: false, message: "请先关闭这个账号的登录窗口" };
      await api(token, `/source-accounts/${accountId}`, "DELETE");
      await session.fromPartition(`persist:vimix-douyin-${me.id}-${accountId}`).clearStorageData();
      return { ok: true };
    } catch (error) { return { ok: false, message: error instanceof Error ? error.message : "移除账号失败" }; }
  });
}
