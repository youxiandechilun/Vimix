import assert from "node:assert/strict";
import { test } from "node:test";
import { createServer } from "node:http";
import { mkdtemp, mkdir, readFile, readdir, rm, stat, writeFile } from "node:fs/promises";
import path from "node:path";
import os from "node:os";
import { gzipSync } from "node:zlib";
import ts from "typescript";

const sourcePath = path.resolve(import.meta.dirname, "../electron/projectExport.ts");
const compiled = ts.transpileModule(await readFile(sourcePath, "utf8"), { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext } }).outputText;
const { exportProjectArchive, projectArchiveName, projectArchiveUrl, registerProjectExportIpc } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString("base64")}`);

/** A standard uncompressed ZIP containing project.json, with real local/central records and CRC32. */
function zipFixture(content = Buffer.from('{"projectId":8,"title":"测试项目"}')) {
  const name = Buffer.from("project.json"); let crc = 0xffffffff;
  for (const byte of content) { crc ^= byte; for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0); }
  crc = (crc ^ 0xffffffff) >>> 0;
  const local = Buffer.alloc(30); local.writeUInt32LE(0x04034b50); local.writeUInt16LE(20, 4);
  local.writeUInt32LE(crc, 14); local.writeUInt32LE(content.length, 18); local.writeUInt32LE(content.length, 22); local.writeUInt16LE(name.length, 26);
  const central = Buffer.alloc(46); central.writeUInt32LE(0x02014b50); central.writeUInt16LE(20, 4); central.writeUInt16LE(20, 6);
  central.writeUInt32LE(crc, 16); central.writeUInt32LE(content.length, 20); central.writeUInt32LE(content.length, 24); central.writeUInt16LE(name.length, 28);
  const end = Buffer.alloc(22); end.writeUInt32LE(0x06054b50); end.writeUInt16LE(1, 8); end.writeUInt16LE(1, 10);
  end.writeUInt32LE(central.length + name.length, 12); end.writeUInt32LE(local.length + name.length + content.length, 16);
  return Buffer.concat([local, name, content, central, name, end]);
}

async function temporary(context) {
  const directory = await mkdtemp(path.join(os.tmpdir(), "vimix-project-export-"));
  context.after(async () => {
    const resolved = path.resolve(directory), prefix = path.join(path.resolve(os.tmpdir()), "vimix-project-export-");
    assert.ok(resolved.startsWith(prefix), "only this test's verified temporary directory may be removed");
    await rm(resolved, { recursive: true, force: true });
  });
  return directory;
}
async function localServer(context, respond) {
  const requests = [], server = createServer((request, response) => { requests.push({ method: request.method, url: request.url, headers: { ...request.headers } }); respond(request, response); });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  context.after(() => { server.closeAllConnections(); return new Promise(resolve => server.close(resolve)); });
  return { origin: `http://127.0.0.1:${server.address().port}`, requests };
}
const options = (origin, directory, extra = {}) => ({ apiBase: origin, projectId: 8, userToken: "opaque-test-session", fileName: "测试项目.zip", defaultDirectory: directory, ...extra });

test("项目导出只GET当前后端固定项目路由，Bearer放请求头并完整保存真实ZIP字节", async context => {
  const directory = await temporary(context), zip = zipFixture();
  const backend = await localServer(context, (_request, response) => { response.writeHead(200, { "Content-Type": "application/zip", "Content-Length": zip.length }); response.end(zip); });
  const result = await exportProjectArchive(options(backend.origin + "/gateway/", directory));
  assert.equal(result.ok, true, result.message); assert.deepEqual(await readFile(result.path), zip);
  assert.equal(backend.requests.length, 1); assert.equal(backend.requests[0].method, "GET");
  assert.equal(backend.requests[0].url, "/gateway/api/v1/projects/8/studio/export");
  assert.equal(backend.requests[0].headers.authorization, "Bearer opaque-test-session");
  assert.equal(backend.requests[0].headers.accept, "application/zip"); assert.equal(backend.requests[0].url.includes("opaque-test-session"), false);
  assert.equal(path.dirname(result.path), directory); assert.deepEqual(await readdir(directory), ["测试项目.zip"]);
});

test("大型分块ZIP通过可读流写盘，从不调用arrayBuffer、blob、text或json缓冲整个响应", async context => {
  const directory = await temporary(context), zip = zipFixture(Buffer.alloc(2 * 1024 * 1024, 0x78)); let chunks = 0, buffered = 0;
  const backend = await localServer(context, (_request, response) => {
    response.writeHead(200, { "Content-Type": "Application/Zip; charset=binary" });
    let offset = 0;
    const send = () => {
      if (offset === zip.length) { response.end(); return; }
      const end = Math.min(zip.length, offset + (offset < 4 ? 1 : 16 * 1024)); chunks++;
      const keepWriting = response.write(zip.subarray(offset, end)); offset = end;
      if (keepWriting) setImmediate(send); else response.once("drain", send);
    };
    send();
  });
  const fetcher = async (...args) => {
    const response = await fetch(...args);
    for (const method of ["arrayBuffer", "blob", "text", "json"]) response[method] = async () => { buffered++; throw Error("body buffering is forbidden"); };
    return response;
  };
  const result = await exportProjectArchive(options(backend.origin, directory, { fetcher }));
  assert.equal(result.ok, true, result.message); assert.ok(chunks > 100); assert.equal(buffered, 0);
  assert.equal((await stat(result.path)).size, zip.length); assert.deepEqual(await readFile(result.path), zip);
  assert.equal((await readdir(directory)).some(name => name.endsWith(".partial")), false);
});

test("并发导出同名项目保留已有备份，分别分配新文件名且无覆盖或临时文件残留", async context => {
  const directory = await temporary(context), zip = zipFixture(); await writeFile(path.join(directory, "项目.zip"), "用户原有文件");
  const backend = await localServer(context, (_request, response) => { response.writeHead(200, { "Content-Type": "application/zip" }); response.end(zip); });
  const results = await Promise.all(Array.from({ length: 4 }, () => exportProjectArchive(options(backend.origin, directory, { fileName: "项目.zip" }))));
  assert.equal(results.every(result => result.ok), true); assert.equal(new Set(results.map(result => result.path)).size, 4);
  assert.equal(await readFile(path.join(directory, "项目.zip"), "utf8"), "用户原有文件");
  for (const result of results) assert.deepEqual(await readFile(result.path), zip);
  const names = await readdir(directory); assert.equal(names.length, 5); assert.equal(names.some(name => name.endsWith(".partial")), false);
});

test("代理额外压缩HTTP响应时仍保存解码后的ZIP，不将压缩传输长度误当文件长度", async context => {
  const directory = await temporary(context), zip = zipFixture(Buffer.alloc(1024, 0x78)), compressed = gzipSync(zip);
  const backend = await localServer(context, (_request, response) => {
    response.writeHead(200, { "Content-Type": "application/zip", "Content-Encoding": "gzip", "Content-Length": compressed.length }); response.end(compressed);
  });
  const result = await exportProjectArchive(options(backend.origin, directory));
  assert.equal(result.ok, true, result.message); assert.deepEqual(await readFile(result.path), zip);
  assert.equal(backend.requests[0].headers["accept-encoding"], "identity");
});

test("网络中断只清理本次partial和空占位，不删除或覆盖其他备份", async context => {
  const directory = await temporary(context), zip = zipFixture(); await writeFile(path.join(directory, "测试项目.zip"), "原备份"); await writeFile(path.join(directory, "keep.txt"), "保留");
  const backend = await localServer(context, (_request, response) => {
    response.writeHead(200, { "Content-Type": "application/zip", "Content-Length": zip.length }); response.flushHeaders(); response.write(zip.subarray(0, 20));
    setTimeout(() => response.destroy(), 20);
  });
  const result = await exportProjectArchive(options(backend.origin, directory));
  assert.equal(result.ok, false); assert.equal(result.path, undefined); assert.deepEqual((await readdir(directory)).sort(), ["keep.txt", "测试项目.zip"].sort());
  assert.equal(await readFile(path.join(directory, "测试项目.zip"), "utf8"), "原备份");
});

test("非ZIP响应、伪ZIP字节和HTTP拒绝均不会留下可见错误备份", async context => {
  const directory = await temporary(context); let mode = "json";
  const backend = await localServer(context, (_request, response) => {
    if (mode === "denied") { response.writeHead(401, { "Content-Type": "application/json" }); response.end('{"message":"unauthorized"}'); return; }
    response.writeHead(200, { "Content-Type": mode === "json" ? "application/json" : "application/zip" }); response.end('{"error":"not a ZIP"}');
  });
  for (const next of ["json", "pretend", "denied"]) {
    mode = next; const result = await exportProjectArchive(options(backend.origin, directory));
    assert.equal(result.ok, false); assert.deepEqual(await readdir(directory), []); assert.equal(JSON.stringify(result).includes("opaque-test-session"), false);
    if (next === "denied") assert.match(result.message, /401/);
  }
});

test("后端跨源重定向被拒绝，绝不向另一地址发起请求或泄漏Bearer", async context => {
  const directory = await temporary(context), zip = zipFixture();
  const other = await localServer(context, (_request, response) => { response.writeHead(200, { "Content-Type": "application/zip" }); response.end(zip); });
  const backend = await localServer(context, (_request, response) => { response.writeHead(302, { Location: other.origin + "/outside.zip" }); response.end(); });
  const result = await exportProjectArchive(options(backend.origin, directory));
  assert.equal(result.ok, false); assert.match(result.message, /302/); assert.equal(other.requests.length, 0); assert.deepEqual(await readdir(directory), []);
});

test("只接受正整数项目和合法会话，不接受URL项目号或相对输出目录", async context => {
  const directory = await temporary(context); let requests = 0;
  const fetcher = async () => { requests++; throw Error("must not request"); };
  for (const projectId of [0, -1, 1.5, "https://outside.invalid/archive.zip", "8", Number.MAX_SAFE_INTEGER + 1, null])
    assert.equal((await exportProjectArchive(options("http://127.0.0.1:18080", directory, { projectId, fetcher }))).ok, false);
  for (const userToken of ["", "line\r\nbreak", null])
    assert.equal((await exportProjectArchive(options("http://127.0.0.1:18080", directory, { userToken, fetcher }))).ok, false);
  assert.equal((await exportProjectArchive(options("http://127.0.0.1:18080", directory, { directory: "relative/path", fetcher }))).ok, false);
  assert.equal(requests, 0); assert.deepEqual(await readdir(directory), []);
  assert.throws(() => projectArchiveUrl("https://outside.invalid/?secret=value", 8));
});

test("中文和空格目录可用，文件名只作为安全单个ZIP名称且Windows保留设备名被改写", async context => {
  const rootDirectory = await temporary(context), directory = path.join(rootDirectory, "用户 下载", "项目备份"), zip = zipFixture();
  const backend = await localServer(context, (_request, response) => { response.writeHead(200, { "Content-Type": "application/zip" }); response.end(zip); });
  const result = await exportProjectArchive(options(backend.origin, rootDirectory, { directory, fileName: "../..\\项目:一?.ZIP" }));
  assert.equal(result.ok, true, result.message); assert.equal(path.dirname(result.path), directory);
  assert.equal(/[\\/:*?"<>|]/.test(path.basename(result.path)), false); assert.equal(path.extname(result.path), ".zip");
  assert.equal(projectArchiveName("CON.zip"), "Vimix_CON.zip"); assert.equal(projectArchiveName("NUL"), "Vimix_NUL.zip");
  assert.equal(projectArchiveName("..."), "创作项目.zip"); assert.equal(projectArchiveName("project.ZIP"), "project.zip");
});

test("无法创建目标目录时返回失败，已有同名目录文件内容保持完整", async context => {
  const directory = await temporary(context), target = path.join(directory, "not-a-directory"), zip = zipFixture(); await writeFile(target, "原目录文件");
  const backend = await localServer(context, (_request, response) => { response.writeHead(200, { "Content-Type": "application/zip" }); response.end(zip); });
  const result = await exportProjectArchive(options(backend.origin, directory, { directory: target }));
  assert.equal(result.ok, false); assert.equal(await readFile(target, "utf8"), "原目录文件"); assert.deepEqual(await readdir(directory), ["not-a-directory"]);
});

test("IPC只注册固定项目导出接口，调用自身不弹对话框或启动任何生成", async context => {
  const directory = await temporary(context), zip = zipFixture(), handlers = new Map();
  const backend = await localServer(context, (_request, response) => { response.writeHead(200, { "Content-Type": "application/zip" }); response.end(zip); });
  registerProjectExportIpc({ handle: (channel, handler) => handlers.set(channel, handler) }, backend.origin, () => directory);
  assert.deepEqual([...handlers.keys()], ["project:export"]); assert.equal(backend.requests.length, 0);
  const result = await handlers.get("project:export")({}, 8, "opaque-test-session", "来自IPC.zip", null);
  assert.equal(result.ok, true, result.message); assert.equal(path.basename(result.path), "来自IPC.zip"); assert.deepEqual(await readFile(result.path), zip);
  assert.equal(backend.requests.length, 1); assert.equal(backend.requests.every(request => request.method === "GET" && request.url === "/api/v1/projects/8/studio/export"), true);
});
