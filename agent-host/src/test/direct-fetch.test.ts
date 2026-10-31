import assert from "node:assert/strict";
import { createServer } from "node:http";
import { test } from "node:test";
import { modelFetch } from "../direct-fetch.js";
import { basename, dirname, resolve } from "node:path";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { DirectTransportError } from "../transport-diagnostic.js";

test("直连按所选本机地址上传并流式读取，不使用代理变量", async context => {
  let remote = "", body = "";
  const server = createServer((req,res) => { remote = req.socket.remoteAddress ?? ""; req.on("data", b => { body += String(b); }); req.on("end", () => { res.writeHead(200,{"Content-Type":"text/event-stream"}); res.end("data: 中文\n\n"); }); });
  await new Promise<void>(resolve=>server.listen(0,"127.0.0.1",resolve));
  context.after(()=>new Promise<void>(resolve=>server.close(()=>resolve())));
  const port=(server.address() as {port:number}).port;
  const result=await modelFetch(`http://127.0.0.1:${port}/test`,{method:"POST",body:"{\"text\":\"你好\"}"},{VIMIX_MEDIA_DIRECT_BIND:"127.0.0.1",HTTPS_PROXY:"http://127.0.0.1:1"});
  assert.equal(result.status,200);assert.equal(await result.text(),"data: 中文\n\n");assert.equal(remote,"127.0.0.1");assert.equal(body,'{"text":"你好"}');
});
test("直连配置不全时不回退系统DNS和代理",async()=>{
  await assert.rejects(modelFetch("https://missing.example/test",{}, {VIMIX_MEDIA_DIRECT_BIND:"127.0.0.1"}),/缺少真实IP/);
});

test("直连拒绝不支持的正文类型，避免把调用方的请求静默改成空正文", async () => {
  await assert.rejects(modelFetch("http://127.0.0.1/unused", { method: "POST", body: new URLSearchParams({ text: "hello" }) },
    { VIMIX_MEDIA_DIRECT_BIND: "127.0.0.1" }), /请求体类型不支持/);
});

test("直连按Uint8Array的实际切片上传，不带入底层缓冲区其他字节", async context => {
  const received: Buffer[] = [];
  const server = createServer((req, res) => {
    req.on("data", chunk => received.push(chunk as Buffer));
    req.on("end", () => { res.writeHead(200); res.end("ok"); });
  });
  await new Promise<void>(done => server.listen(0, "127.0.0.1", done));
  context.after(() => new Promise<void>(done => server.close(() => done())));
  const bytes = Buffer.from("private-prefix|正文|private-tail");
  const offset = Buffer.byteLength("private-prefix|");
  const body = new Uint8Array(bytes.buffer, bytes.byteOffset + offset, Buffer.byteLength("正文"));
  const response = await modelFetch(`http://127.0.0.1:${(server.address() as { port: number }).port}/`,
    { method: "POST", body }, { VIMIX_MEDIA_DIRECT_BIND: "127.0.0.1" });
  assert.equal(await response.text(), "ok");
  assert.equal(Buffer.concat(received).toString(), "正文");
});

test("原生直连的畸形或超长响应头只拒绝本次请求，不逃逸事件回调", async context => {
  const folder = await mkdtemp(resolve(tmpdir(), "vimix-native-header-test-"));
  context.after(async () => {
    assert.equal(dirname(folder), resolve(tmpdir()));
    assert.ok(basename(folder).startsWith("vimix-native-header-test-"));
    await rm(folder, { recursive: true, force: true });
  });
  const script = resolve(folder, "fixture.py");
  for (const header of ["bad name: value", `X-Long: ${"x".repeat(70_000)}`]) {
    await writeFile(script, "import sys\n"
      + `sys.stdout.buffer.write(${JSON.stringify(`HTTP/1.1 200 OK\r\n${header}\r\n\r\nbody`)}.encode('ascii'))\n`
      + "sys.stdout.buffer.flush()\n");
    await assert.rejects(modelFetch("http://127.0.0.1/unused", {}, {
      VIMIX_MEDIA_DIRECT_BIND: "127.0.0.1", VIMIX_MEDIA_NATIVE_SCRIPT: script,
      VIMIX_PYTHON: process.platform === "win32" ? resolve("../.venv/Scripts/python.exe") : "python3",
    }), (error: unknown) => {
      assert.ok(error instanceof DirectTransportError);
      assert.match(error.message, /curl=headers/);
      return true;
    });
  }
});

test("直连在请求结束前交付SSE片段", async context => {
  let finish: (() => void) | undefined;
  const server = createServer((_req,res) => {
    res.writeHead(200,{"Content-Type":"text/event-stream"});
    res.write("data: first\n\n");
    finish=()=>res.end("data: last\n\n");
  });
  await new Promise<void>(resolve=>server.listen(0,"127.0.0.1",resolve));
  context.after(()=>new Promise<void>(resolve=>server.close(()=>resolve())));
  const port=(server.address() as {port:number}).port;
  const response=await modelFetch(`http://127.0.0.1:${port}/stream`,{}, {VIMIX_MEDIA_DIRECT_BIND:"127.0.0.1"});
  const reader=response.body!.getReader();
  const first=await reader.read(); assert.match(Buffer.from(first.value!).toString(),/data: first/);
  finish!();
  let tail="";for(;;){const next=await reader.read();if(next.done)break;tail+=Buffer.from(next.value!).toString();}
  assert.match(tail,/data: last/);
});

test("原生网卡传输同样上传完整正文并返回流", async context => {
  let received=Buffer.alloc(0);
  const server=createServer((req,res)=>{req.on("data",b=>received=Buffer.concat([received,b]));req.on("end",()=>{res.writeHead(200,{"Content-Type":"text/event-stream"});res.end("data: native\n\n");});});
  await new Promise<void>(done=>server.listen(0,"127.0.0.1",done));context.after(()=>new Promise<void>(done=>server.close(()=>done())));
  const port=(server.address() as {port:number}).port;
  const body="原生正文".repeat(12000);
  const result=await modelFetch(`http://127.0.0.1:${port}/`,{method:"POST",body},{VIMIX_MEDIA_DIRECT_BIND:"127.0.0.1",VIMIX_MEDIA_DIRECT_INTERFACE_INDEX:"1",
    VIMIX_MEDIA_NATIVE_SCRIPT:resolve("../integrations/media/direct_request.py"),
    VIMIX_PYTHON:process.platform==="win32" ? resolve("../.venv/Scripts/python.exe") : "python3"});
  assert.equal(await result.text(),"data: native\n\n");assert.ok(received.equals(Buffer.from(body)),"完整UTF-8字节必须保持一致");
});

test("原生header前失败保留固定阶段与数字，stderr原文不进入异常", async context => {
  const folder = await mkdtemp(resolve(tmpdir(), "vimix-native-diagnostic-test-"));
  context.after(async () => {
    assert.equal(dirname(folder), resolve(tmpdir()));
    assert.ok(basename(folder).startsWith("vimix-native-diagnostic-test-"));
    await rm(folder, { recursive: true, force: true });
  });
  const script = resolve(folder, "fixture.py");
  await writeFile(script, "import sys\nprint('private-secret-url-and-body', file=sys.stderr)\n"
    + "print('VIMIX_NATIVE_FAILURE {\"phase\":\"tls\",\"kind\":\"timeout\",\"attempts\":2,\"elapsedMs\":17400,\"uploadedBytes\":0,\"receivedBytes\":0}', file=sys.stderr)\n"
    + "raise SystemExit(72)\n");
  await assert.rejects(modelFetch("http://127.0.0.1/unused", { method: "POST", body: "private-request" }, {
    VIMIX_MEDIA_DIRECT_BIND: "127.0.0.1", VIMIX_MEDIA_NATIVE_SCRIPT: script,
    VIMIX_PYTHON: process.platform === "win32" ? resolve("../.venv/Scripts/python.exe") : "python3",
  }), (error: unknown) => {
    assert.ok(error instanceof DirectTransportError);
    assert.deepEqual(error.diagnostic, { transport: "native", phase: "tls", kind: "timeout", exitCode: 72,
      attempts: 2, elapsedMs: 17400, uploadedBytes: 0, receivedBytes: 0 });
    assert.match(error.message, /^直连传输未完成 curl=72 requestBytes=15 receivedBytes=0$/);
    assert.equal(JSON.stringify(error).includes("private"), false);
    return true;
  });
});
