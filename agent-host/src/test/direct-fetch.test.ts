import assert from "node:assert/strict";
import { createServer } from "node:http";
import { test } from "node:test";
import { modelFetch } from "../direct-fetch.js";
import { resolve } from "node:path";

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
