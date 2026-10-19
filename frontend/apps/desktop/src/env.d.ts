/// <reference types="vite/client" />

declare module "*.vue" {
  import type { DefineComponent } from "vue";
  const component: DefineComponent<Record<string, never>, Record<string, never>, unknown>;
  export default component;
}

interface VimixDesktopApi {
  minimize(): Promise<void>;
  toggleMaximize(): Promise<boolean>;
  close(): Promise<void>;
  config(): Promise<{ apiBase: string; platform: string; version: string }>;
  download(url: string, fileName: string, directory?: string | null): Promise<{ ok: boolean; path?: string; message?: string }>;
  reveal(target: string): Promise<void>;
  openExternal(url: string): Promise<boolean>;
  chooseDirectory(current?: string | null): Promise<string | null>;
  defaultDownloadDir(): Promise<string>;
  cacheSize(): Promise<number>;
  clearCache(): Promise<number>;
  connectDouyin(userToken: string, options?: { accountId?: number; label?: string; mode?: "login" | "verify"; method?: "scan" | "password" }): Promise<{ ok: boolean; message?: string; accountId?: number; needsVerification?: boolean }>;
  disconnectDouyin(userToken: string, accountId: number): Promise<{ ok: boolean; message?: string }>;
  onWindowState(listener: (state: { maximized: boolean }) => void): void;
}

interface Window {
  vimixDesktop?: VimixDesktopApi;
}
