import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { isIPv4 } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawn } from "node:child_process";
import { PassThrough, Readable } from "node:stream";

/** 物理出口与媒体上传共用curl传输；成功响应逐块交给SDK，不缓存或改写SSE。 */
export async function modelFetch(url: string, init: RequestInit, env: NodeJS.ProcessEnv = process.env): Promise<Response> {
  const bind = env.VIMIX_MEDIA_DIRECT_BIND;
  if (!bind) return fetch(url, init);
  if (!isIPv4(bind)) throw new Error("直连出口地址无效");
  const target = new URL(url);
  if (!["http:", "https:"].includes(target.protocol)) throw new Error("直连协议无效");
  const hosts: Record<string, string> = env.VIMIX_MEDIA_DIRECT_HOSTS_FILE
    ? JSON.parse(readFileSync(env.VIMIX_MEDIA_DIRECT_HOSTS_FILE, "utf8")) as Record<string, string> : {};
  const address = isIPv4(target.hostname) ? target.hostname : hosts[target.hostname];
  if (!address || !isIPv4(address) || /^198\.(18|19)\./.test(address)) throw new Error("直连域名缺少真实IP，不回退虚拟DNS");
  if (init.signal?.aborted) throw new Error("直连请求已取消");
  const body = init.body instanceof Uint8Array ? Buffer.from(init.body) : Buffer.from(typeof init.body === "string" ? init.body : "");
  const folder = mkdtempSync(join(tmpdir(), "vimix-model-direct-"));
  const payload = join(folder, "request.bin");
  if (body.length) writeFileSync(payload, body);
  const quote = (value: string): string => `"${value.replaceAll("\\", "\\\\").replaceAll('"', '\\"').replace(/[\r\n]/g, "")}"`;
  const headers = new Headers(init.headers);
  headers.set("content-length", String(body.length));
  if (body.length) headers.set("expect", "100-continue");
  const config = `url = ${quote(url)}\nrequest = ${quote(init.method ?? "GET")}\n`
    + [...headers].map(([k, v]) => `header = ${quote(`${k}: ${v}`)}\n`).join("");
  const args = ["--config", "-", "--noproxy", "*", "--interface", bind, "--http1.1", "--resolve",
    `${target.hostname}:${target.port || (target.protocol === "https:" ? "443" : "80")}:${address}`,
    "--connect-timeout", "15", "--silent", "--show-error", "--include", "--no-buffer"];
  if (env.VIMIX_MEDIA_DIRECT_TLS_MAX === "TLSv1.2") args.push("--tlsv1.2", "--tls-max", "1.2");
  if (body.length) args.push("--data-binary", `@${payload}`);
  return new Promise<Response>((resolve, reject) => {
    const native = env.VIMIX_MEDIA_NATIVE_SCRIPT;
    const child = spawn(native ? env.VIMIX_PYTHON ?? "python" : env.VIMIX_CURL ?? (process.platform === "win32" ? "curl.exe" : "curl"),
      native ? ["-I", native] : args, { windowsHide: true });
    const stream = new PassThrough();
    let prefix = Buffer.alloc(0), responded = false, ended = false, bytes = 0;
    // 诊断只含退出码与字节数，密钥、正文和签名URL不进入日志。
    const failure = (code: number | string): Error => new Error(`直连传输未完成 curl=${code} requestBytes=${body.length} receivedBytes=${bytes}`);
    const abort = (): void => { child.kill(); stream.destroy(new Error("直连请求已取消")); };
    init.signal?.addEventListener("abort", abort, { once: true });
    stream.once("close", () => { if (!ended) child.kill(); });
    stream.on("error", () => undefined);
    child.once("error", () => { stream.destroy(failure("start")); reject(failure("start")); });
    child.stderr.resume();
    child.stdout.on("data", (chunk: Buffer) => {
      bytes += chunk.length;
      if (responded) { if (!stream.write(chunk)) child.stdout.pause(); return; }
      prefix = Buffer.concat([prefix, chunk]);
      for (;;) {
        const boundary = prefix.indexOf("\r\n\r\n");
        if (boundary < 0) { if (prefix.length > 65536) { child.kill(); reject(failure("headers")); } return; }
        const lines = prefix.subarray(0, boundary).toString("latin1").split("\r\n");
        const status = Number(/^HTTP\/\S+ (\d+)/.exec(lines.shift() ?? "")?.[1]);
        prefix = prefix.subarray(boundary + 4);
        if (status >= 100 && status < 200) continue;
        if (status < 200 || status > 599 || !status || status >= 300 && status < 400) { child.kill(); reject(failure("status")); return; }
        const output = new Headers();
        for (const line of lines) { const colon = line.indexOf(":"); if (colon > 0) output.append(line.slice(0, colon), line.slice(colon + 1).trim()); }
        responded = true;
        const noBody = [204, 205, 304].includes(status);
        resolve(new Response(noBody ? null : Readable.toWeb(stream) as ReadableStream<Uint8Array>, { status, headers: output }));
        if (prefix.length && !stream.write(prefix)) child.stdout.pause();
        prefix = Buffer.alloc(0);
        if (noBody) stream.resume();
        return;
      }
    });
    stream.on("drain", () => child.stdout.resume());
    child.once("close", code => {
      ended = true;
      init.signal?.removeEventListener("abort", abort);
      if (code !== 0 || !responded) { const error = failure(code ?? "cancelled"); stream.destroy(error); reject(error); }
      else stream.end();
      rmSync(folder, { recursive: true, force: true });
    });
    child.stdin.on("error", () => undefined);
    child.stdin.end(native ? JSON.stringify({url,requestHeaders:Object.fromEntries([...headers].map(([k,v])=>[k,[v]])),
      method:init.method ?? "GET",bodyFile:body.length ? payload : null,bind,
      interfaceIndex:Number(env.VIMIX_MEDIA_DIRECT_INTERFACE_INDEX ?? 0),
      resolve:`${target.hostname}:${target.port || (target.protocol === "https:" ? "443" : "80")}:${address}`,
      tlsMax:env.VIMIX_MEDIA_DIRECT_TLS_MAX ?? "",timeoutSec:600,stream:true}) : config);
    if (init.signal?.aborted) abort();
  });
}
