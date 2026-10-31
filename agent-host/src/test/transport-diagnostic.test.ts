import assert from "node:assert/strict";
import { test } from "node:test";
import { DirectTransportError, directDiagnostic, parseNativeDiagnostic, transportDiagnostic } from "../transport-diagnostic.js";

test("原生stderr只接受固定阶段种类和数值，任何附带私密字段或任意文本不进入诊断", () => {
  const safe = { phase: "tls", kind: "timeout", attempts: 2, elapsedMs: 17400, uploadedBytes: 0, receivedBytes: 0 };
  const value = parseNativeDiagnostic("private-url-and-key\nVIMIX_NATIVE_FAILURE "
    + JSON.stringify({ ...safe, error: "private-error", url: "https://private-url" }) + "\n");
  assert.deepEqual(value, safe);
  assert.equal(JSON.stringify(value).includes("private"), false);
  for (const invalid of [{ phase: "private-url" }, { kind: "private-secret" }, { attempts: 3 }, { elapsedMs: -1 },
    { uploadedBytes: "123-private" }, { receivedBytes: Number.MAX_SAFE_INTEGER + 1 }]) {
    assert.equal(parseNativeDiagnostic("VIMIX_NATIVE_FAILURE " + JSON.stringify({ ...safe, ...invalid })), null);
  }
  assert.equal(parseNativeDiagnostic("native request failed private-traceback"), null);
  assert.equal(parseNativeDiagnostic("VIMIX_NATIVE_FAILURE broken-json-secret"), null);
  assert.equal(parseNativeDiagnostic("x".repeat(4096) + "\nVIMIX_NATIVE_FAILURE " + JSON.stringify(safe)), null);
});

test("Node fetch只将白名单cause.code映射为固定类别，不使用异常文字或任意code", () => {
  const error = new TypeError("fetch failed https://private-url", { cause: Object.assign(new Error("private-secret"),
    { code: "UND_ERR_CONNECT_TIMEOUT" }) });
  assert.deepEqual(transportDiagnostic(error, "response-headers"), { transport: "fetch", phase: "connect", kind: "timeout",
    exitCode: null, attempts: null, elapsedMs: null, uploadedBytes: null, receivedBytes: null });
  const unknown = transportDiagnostic({ message: "private-secret", cause: { code: "private-code" } }, "response-body");
  assert.equal(unknown.kind, "unknown");
  assert.equal(unknown.phase, "response-body");
  assert.equal(transportDiagnostic({ code: "__proto__" }, "response-headers").kind, "unknown");
  assert.equal(JSON.stringify(unknown).includes("private"), false);
  assert.equal(transportDiagnostic({ cause: { code: "ECONNRESET" } }, "response-body").kind, "connection-reset");
  assert.equal(transportDiagnostic({ cause: { code: "UNABLE_TO_VERIFY_LEAF_SIGNATURE" } }, "response-headers").phase, "tls");
});

test("curl退出码与原生阶段分开归类，不把笼统connect错误冒充connection-refused", () => {
  assert.equal(directDiagnostic("curl", 7, null).kind, "socket");
  assert.equal(directDiagnostic("curl", 28, null).kind, "timeout");
  assert.equal(directDiagnostic("native", 72, null).kind, "unknown");
  const diagnostic = directDiagnostic("native", 72, { phase: "connect", kind: "connection-refused", attempts: 2,
    elapsedMs: 123, uploadedBytes: 0, receivedBytes: 0 });
  const error = new DirectTransportError("固定错误", diagnostic);
  assert.deepEqual(transportDiagnostic(error, "response-headers"), diagnostic);
  assert.deepEqual(transportDiagnostic(new Error("private-reader-error", { cause: error }), "response-body"), diagnostic);
});
