import assert from "node:assert/strict";
import { test } from "node:test";
import { loadConfig } from "../config.js";

const defaults = {
  VIMIX_ENV: "local",
  VIMIX_INTERNAL_TOKEN: "config-test-token",
  VIMIX_AGENT_HOST_PORT: "18090",
  VIMIX_BACKEND_URL: "http://127.0.0.1:18080",
};

function withConfig(values: Partial<typeof defaults>, check: () => void): void {
  const before = Object.fromEntries(Object.keys(defaults).map(key => [key, process.env[key]]));
  Object.assign(process.env, defaults, values);
  try { check(); }
  finally {
    for (const [key, value] of Object.entries(before)) {
      if (value === undefined) delete process.env[key]; else process.env[key] = value;
    }
  }
}

test("空令牌和格式错误的配置在监听或接收工作单元前失败", () => {
  for (const VIMIX_INTERNAL_TOKEN of ["", " ", "token\n", "token\rbroken"]) {
    withConfig({ VIMIX_ENV: "production", VIMIX_INTERNAL_TOKEN }, () => assert.throws(loadConfig, /VIMIX_INTERNAL_TOKEN/));
  }
  withConfig({ VIMIX_ENV: "production", VIMIX_INTERNAL_TOKEN: "local-default" }, () => assert.throws(loadConfig, /VIMIX_INTERNAL_TOKEN/));
  for (const VIMIX_AGENT_HOST_PORT of ["", "invalid", "0", "-1", "65536", "18090.5", "Infinity"]) {
    withConfig({ VIMIX_AGENT_HOST_PORT }, () => assert.throws(loadConfig, /VIMIX_AGENT_HOST_PORT/));
  }
  for (const VIMIX_BACKEND_URL of ["invalid", "file:///tmp/backend", "https://user:password@example.test", "http://localhost/?token=secret", "http://localhost/#fragment"]) {
    withConfig({ VIMIX_BACKEND_URL }, () => assert.throws(loadConfig, /VIMIX_BACKEND_URL/));
  }
});

test("后端地址保留合法路径前缀并规范尾斜线，避免回调出现双斜线路径", () => {
  withConfig({ VIMIX_ENV: "production", VIMIX_BACKEND_URL: "https://backend.test/prefix/" }, () => {
    const config = loadConfig();
    assert.equal(config.backendUrl, "https://backend.test/prefix");
    assert.equal(config.port, 18090);
    assert.equal(config.internalToken, "config-test-token");
  });
});
