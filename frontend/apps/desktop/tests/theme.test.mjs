import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia } from "pinia";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { readTheme, applyTheme, useTheme } = await server.ssrLoadModule("/src/stores/theme.ts");

function setEnvironment(context, storage) {
  const root = { dataset: {} };
  for (const [name, value] of Object.entries({ localStorage: storage, document: { documentElement: root } })) {
    const previous = Object.getOwnPropertyDescriptor(globalThis, name);
    Object.defineProperty(globalThis, name, { configurable: true, value });
    context.after(() => {
      if (previous) Object.defineProperty(globalThis, name, previous);
      else delete globalThis[name];
    });
  }
  return root;
}

test("首次启动和无效偏好使用白色主题，已保存的深色在页面挂载前生效", (context) => {
  let saved = null;
  const root = setEnvironment(context, { getItem: () => saved });
  assert.equal(readTheme(), "light");
  saved = "system";
  assert.equal(readTheme(), "light");
  saved = "dark";
  applyTheme(readTheme());
  assert.equal(root.dataset.theme, "dark");
});

test("开关立即更新页面，重新创建客户端状态时保留选择", (context) => {
  const saved = new Map();
  const root = setEnvironment(context, { getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value) });
  const theme = useTheme(createPinia());
  assert.equal(theme.isDark, false);
  assert.equal(theme.setDark(true), true);
  assert.equal(theme.isDark, true);
  assert.equal(root.dataset.theme, "dark");
  const reopened = useTheme(createPinia());
  assert.equal(reopened.isDark, true);
  assert.equal(reopened.setDark(false), true);
  assert.equal(root.dataset.theme, "light");
  assert.equal(useTheme(createPinia()).isDark, false);
});

test("本地存储受限仍可切换当前主题，同时向调用方报告未持久化", (context) => {
  const root = setEnvironment(context, {
    getItem: () => { throw new Error("storage denied"); },
    setItem: () => { throw new Error("storage denied"); },
  });
  const theme = useTheme(createPinia());
  assert.equal(theme.isDark, false);
  assert.equal(theme.setDark(true), false);
  assert.equal(theme.isDark, true);
  assert.equal(root.dataset.theme, "dark");
});
