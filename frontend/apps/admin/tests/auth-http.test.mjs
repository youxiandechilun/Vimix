import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { createHttpClient, setUnauthorizedHandler } = await server.ssrLoadModule("/src/http/client.ts");
const { getToken, setToken } = await server.ssrLoadModule("/src/http/token.ts");
const { ApiError, isCancelled, errorMessage } = await server.ssrLoadModule("/src/http/errors.ts");
const { parseAdminLogin, parseAdminMe } = await server.ssrLoadModule("/src/auth/contracts.ts");
const { safeReturnPath } = await server.ssrLoadModule("/src/auth/return-path.ts");

const firstToken = "a".repeat(43);
const secondToken = "b".repeat(43);
const storage = new Map();
const originalStorage = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
  getItem: (key) => storage.get(key) ?? null,
  setItem: (key, value) => storage.set(key, value),
  removeItem: (key) => storage.delete(key),
} });
after(() => {
  if (originalStorage) Object.defineProperty(globalThis, "localStorage", originalStorage);
  else Reflect.deleteProperty(globalThis, "localStorage");
});

function response(data, status = 200, code = "OK") {
  return Response.json({ code, message: code === "OK" ? "成功" : "请求未完成", data, traceId: "test-trace" }, { status });
}

function client(fetch) {
  return createHttpClient({ base: "http://127.0.0.1:18080/", fetch });
}

function pendingFetch(_url, settings) {
  return new Promise((_resolve, reject) => settings.signal.addEventListener("abort", () => {
    reject(new DOMException("aborted", "AbortError"));
  }, { once: true }));
}

test("管理员 HTTP 与认证边界", async (suite) => {
  await suite.test("解析完整信封，保留方法、令牌与请求参数", async () => {
    setToken(firstToken);
    const http = client(async (url, settings) => {
      assert.equal(url, "http://127.0.0.1:18080/api/admin/users");
      assert.equal(settings.method, "POST");
      assert.equal(settings.headers.Authorization, `Bearer ${firstToken}`);
      assert.equal(settings.body, '{"enabled":true}');
      return response({ total: 3 });
    });
    assert.deepEqual(await http.post("/users", { enabled: true }), { total: 3 });
  });

  await suite.test("缺字段、错误字段类型与无效 JSON 不进入业务层", async () => {
    for (const body of [{ code: "OK" }, { code: "OK", message: 1, data: null, traceId: "t" }]) {
      await assert.rejects(client(async () => Response.json(body)).get("/me"), { code: "BAD_RESPONSE" });
    }
    await assert.rejects(client(async () => new Response("<html>proxy</html>")).get("/me"), { code: "BAD_RESPONSE" });
    await assert.rejects(client(async () => response(null, 500)).get("/me"), { code: "SERVER_ERROR" });
  });

  await suite.test("非 JSON 401 清除失效会话且只通知一次", async () => {
    let expirations = 0;
    setUnauthorizedHandler(() => { expirations++; });
    setToken(firstToken);
    const http = client(async () => new Response("proxy unauthorized", { status: 401 }));
    await assert.rejects(http.get("/me"), { code: "UNAUTHENTICATED" });
    await assert.rejects(http.get("/me"), { code: "UNAUTHENTICATED" });
    assert.equal(getToken(), null);
    assert.equal(expirations, 1);
  });

  await suite.test("旧请求的 401 不影响之后创建的会话", async () => {
    let complete;
    let expirations = 0;
    setUnauthorizedHandler(() => { expirations++; });
    setToken(firstToken);
    const http = client(() => new Promise((resolveResponse) => { complete = resolveResponse; }));
    const pending = http.get("/me");
    setToken(secondToken);
    complete(response(null, 401, "UNAUTHENTICATED"));
    await assert.rejects(pending, { code: "UNAUTHENTICATED" });
    assert.equal(getToken(), secondToken);
    assert.equal(expirations, 0);
  });

  await suite.test("账号密码错误不触发过期处理，也不发送已有令牌", async () => {
    let expirations = 0;
    setUnauthorizedHandler(() => { expirations++; });
    setToken(firstToken);
    const http = client(async (_url, settings) => {
      assert.equal(settings.headers.Authorization, undefined);
      return response(null, 401, "LOGIN_FAILED");
    });
    await assert.rejects(http.post("/auth/login", {}), { code: "LOGIN_FAILED" });
    assert.equal(getToken(), firstToken);
    assert.equal(expirations, 0);
  });

  await suite.test("主动取消、预先取消、超时及网络故障有不同错误码", async () => {
    const controller = new AbortController();
    const pending = client(pendingFetch).get("/users", { signal: controller.signal });
    controller.abort();
    await assert.rejects(pending, (error) => isCancelled(error));
    let requests = 0;
    await assert.rejects(client(async () => { requests++; return response(null); }).get("/users", {
      signal: AbortSignal.abort(),
    }), { code: "CANCELLED" });
    assert.equal(requests, 0);
    await assert.rejects(client(pendingFetch).get("/users", { timeoutMs: 5 }), { code: "TIMEOUT" });
    await assert.rejects(client(async () => { throw new TypeError("sensitive URL"); }).get("/users"), { code: "NETWORK" });
    assert.equal(errorMessage(new Error("sensitive details")), "操作未完成，请稍后重试");
  });

  await suite.test("认证边界拒绝无效令牌、权限和管理员编号", async () => {
    const identity = { displayName: "管理员", permissions: ["users", "audit"] };
    assert.equal(parseAdminLogin({ ...identity, token: firstToken }).token, firstToken);
    assert.equal(parseAdminMe({ ...identity, adminId: 1 }).adminId, 1);
    for (const invalid of [null, { ...identity, token: "" }, { ...identity, token: firstToken, permissions: [7] }]) {
      assert.throws(() => parseAdminLogin(invalid), { code: "BAD_RESPONSE" });
    }
    for (const adminId of ["1", 0, -1, 1.5, Number.MAX_SAFE_INTEGER + 1]) {
      assert.throws(() => parseAdminMe({ ...identity, adminId }), { code: "BAD_RESPONSE" });
    }
    await assert.rejects(client(async () => response({ ...identity, adminId: "1" })).get("/me", {
      parse: parseAdminMe,
    }), { code: "BAD_RESPONSE", traceId: "test-trace" });
    assert.ok(new ApiError("TEST", "测试") instanceof Error);
  });

  await suite.test("返回路径限定于已有授权菜单，保留查询条件", () => {
    const allowedPaths = ["/users", "/audits"];
    assert.equal(safeReturnPath("/audits?page=2", allowedPaths), "/audits?page=2");
    for (const invalid of ["https://example.com", "//example.com", "/\\example.com", "/login", "/models", "/users\n", ["/audits"], undefined]) {
      assert.equal(safeReturnPath(invalid, allowedPaths), "/users");
    }
    assert.equal(safeReturnPath(undefined, ["/audits"]), "/audits");
    assert.equal(safeReturnPath("/users", []), "/forbidden");
  });

  await suite.test("浏览器存储中的无效令牌被丢弃", () => {
    storage.set("vimix.admin.token", "not-a-token");
    assert.equal(getToken(), null);
    assert.equal(storage.has("vimix.admin.token"), false);
  });

  await suite.test("存储不可用时保留本页令牌，并能正常清除", () => {
    Object.defineProperty(globalThis, "localStorage", { configurable: true, get() { throw new Error("blocked"); } });
    setToken(firstToken);
    assert.equal(getToken(), firstToken);
    setToken(null);
    assert.equal(getToken(), null);
  });
});

test("取消或超时后迟到的已缓存正文不再通过业务解析器",async()=>{
 for(const mode of ["cancel","timeout"]){
  let finish,parsed=0;const body=new Promise(resolve=>{finish=resolve;}),controller=new AbortController();
  const http=client(async()=>({ok:true,status:200,json:()=>body}));
  const pending=http.get("/me",{signal:controller.signal,timeoutMs:mode==="timeout"?5:1000,parse:value=>{parsed++;return value;}});
  if(mode==="cancel")controller.abort();else await new Promise(resolve=>setTimeout(resolve,12));
  finish({code:"OK",message:"成功",traceId:"test",data:{id:1}});
  await assert.rejects(pending,{code:mode==="cancel"?"CANCELLED":"TIMEOUT"});assert.equal(parsed,0);
 }
});
