import assert from "node:assert/strict";
import { test } from "node:test";
import { mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import path from "node:path";
import os from "node:os";
import ts from "typescript";

const source = await readFile(path.resolve(import.meta.dirname, "../electron/fileDownload.ts"), "utf8");
const compiled = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext } }).outputText;
const { downloadFile, downloadName } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString("base64")}`);

async function temporary(context) {
  const directory = await mkdtemp(path.join(os.tmpdir(), "vimix-file-download-"));
  context.after(async () => {
    assert.ok(path.resolve(directory).startsWith(path.join(path.resolve(os.tmpdir()), "vimix-file-download-")));
    await rm(directory, { recursive: true, force: true });
  });
  return directory;
}
const options = (directory, extra = {}) => ({ apiBase: "http://127.0.0.1:18080", url: "http://127.0.0.1:18080/api/v1/public/files/9?signature=fixture",
  fileName: "video.mp4", directory, defaultDirectory: directory, ...extra });

test("大视频流式写盘，不对整个响应执行arrayBuffer/blob/text/json", async context => {
  const directory = await temporary(context), bytes = Buffer.alloc(4 * 1024 * 1024, 42);
  let offset = 0, request;
  const fetcher = async (url, init) => {
    request = { url, init };
    const response = new Response(new ReadableStream({ pull(controller) {
      if (offset === bytes.length) { controller.close(); return; }
      const end = Math.min(offset + 32 * 1024, bytes.length);
      controller.enqueue(bytes.subarray(offset, end)); offset = end;
    } }), { headers: { "content-length": String(bytes.length) } });
    for (const method of ["arrayBuffer", "blob", "text", "json"]) response[method] = () => { throw Error("whole response buffering forbidden"); };
    return response;
  };
  const result = await downloadFile(options(directory, { fetcher }));
  assert.equal(result.ok, true, result.message);
  assert.deepEqual(await readFile(result.path), bytes);
  assert.equal(request.init.redirect, "manual");
  assert.ok(request.init.signal instanceof AbortSignal);
});

test("并发同名下载原子分配独立文件，保留已有文件", async context => {
  const directory = await temporary(context);
  await writeFile(path.join(directory, "video.mp4"), "existing");
  const results = await Promise.all(Array.from({ length: 8 }, (_, index) => downloadFile(options(directory, {
    fetcher: async () => new Response(`download-${index}`),
  }))));
  assert.ok(results.every(result => result.ok));
  assert.equal(new Set(results.map(result => result.path)).size, 8);
  assert.equal(await readFile(path.join(directory, "video.mp4"), "utf8"), "existing");
  for (const [index, result] of results.entries()) assert.equal(await readFile(result.path, "utf8"), `download-${index}`);
});

test("中断或长度不符清理本次残片，不改变已有文件", async context => {
  const directory = await temporary(context);
  await writeFile(path.join(directory, "video.mp4"), "existing");
  const truncated = await downloadFile(options(directory, { fetcher: async () => new Response("short", { headers: { "content-length": "1000" } }) }));
  assert.equal(truncated.ok, false);
  let read = false;
  const interrupted = await downloadFile(options(directory, { fetcher: async () => new Response(new ReadableStream({ pull(controller) {
    if (read) controller.error(Error("connection closed"));
    else { read = true; controller.enqueue(new Uint8Array([1, 2, 3])); }
  } })) }));
  assert.equal(interrupted.ok, false);
  assert.deepEqual(await readdir(directory), ["video.mp4"]);
  assert.equal(await readFile(path.join(directory, "video.mp4"), "utf8"), "existing");
});

test("路径规范化后的非文件路由、外站与无效目录在联网前拒绝，重定向不跟随", async context => {
  const directory = await temporary(context);
  let requests = 0;
  const fetcher = async () => { requests++; return new Response(null, { status: 302, headers: { location: "https://external.invalid/" } }); };
  for (const url of ["https://external.invalid/api/v1/public/files/9", "http://127.0.0.1:18080/api/v1/public/files/../admin",
    "http://name@127.0.0.1:18080/api/v1/public/files/9", "http://127.0.0.1:18080/api/v1/public/files/"]) {
    assert.equal((await downloadFile(options(directory, { url, fetcher }))).ok, false);
  }
  assert.equal((await downloadFile(options(directory, { directory: "relative-folder", fetcher }))).ok, false);
  assert.equal(requests, 0);
  assert.match((await downloadFile(options(directory, { fetcher }))).message, /302/);
  assert.equal(requests, 1);
  assert.deepEqual(await readdir(directory), []);
});

test("下载文件名清理Windows设备名、控制符和尾部点空格", () => {
  assert.equal(downloadName("CON.mp4"), "Vimix_CON.mp4");
  assert.equal(downloadName(".."), "vimix-file");
  assert.equal(downloadName("name\0.mp4. "), "name_.mp4");
});
