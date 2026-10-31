import { randomUUID } from "node:crypto";
import { mkdir, open, stat, unlink, type FileHandle } from "node:fs/promises";
import path from "node:path";
import { Readable, Transform, type TransformCallback } from "node:stream";
import { pipeline } from "node:stream/promises";

const BUFFER_SIZE = 64 * 1024;
interface DownloadOptions {
  apiBase: string;
  url: unknown;
  fileName: unknown;
  directory: unknown;
  defaultDirectory: string;
  fetcher?: typeof fetch;
}

export function downloadName(value: unknown): string {
  let name = (typeof value === "string" ? value : "vimix-file")
    .replace(/[\\/:*?"<>|\x00-\x1f\x7f]/g, "_").slice(0, 120).replace(/[. ]+$/g, "").trim() || "vimix-file";
  if (/^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)/i.test(name)) name = "Vimix_" + name;
  return name;
}

async function createUniqueFile(directory: string, name: string): Promise<{ target: string; handle: FileHandle }> {
  const extension = path.extname(name), base = name.slice(0, name.length - extension.length);
  for (let index = 0; ; index++) {
    const suffix = index === 0 ? "" : index < 1000 ? ` (${index})` : `-${randomUUID()}`;
    const target = path.join(directory, `${base}${suffix}${extension}`);
    try { return { target, handle: await open(target, "wx") }; }
    catch (cause) { if ((cause as NodeJS.ErrnoException).code !== "EEXIST") throw cause; }
  }
}

class DownloadStream extends Transform {
  private bytes = 0n;
  constructor(private expectedLength: bigint | null) { super({ highWaterMark: BUFFER_SIZE }); }
  override _transform(value: Buffer, _encoding: BufferEncoding, callback: TransformCallback): void {
    this.bytes += BigInt(value.byteLength);
    callback(null, value);
  }
  override _flush(callback: TransformCallback): void {
    callback(this.expectedLength !== null && this.bytes !== this.expectedLength ? Error("incomplete download") : undefined);
  }
}

/** 签名文件流式下载：限制来源，原子选择文件名，失败只清理本次创建的文件。 */
export async function downloadFile(options: DownloadOptions): Promise<{ ok: boolean; path?: string; message?: string }> {
  let endpoint: URL, directory: string;
  try {
    if (typeof options.url !== "string") throw Error("invalid URL");
    const base = new URL(options.apiBase);
    endpoint = new URL(options.url);
    const prefix = base.pathname.replace(/\/+$/, "") + "/api/v1/public/files/";
    if (!["http:", "https:"].includes(base.protocol) || endpoint.origin !== base.origin || endpoint.username || endpoint.password
      || endpoint.hash || !endpoint.pathname.startsWith(prefix) || endpoint.pathname.length === prefix.length) throw Error("invalid URL");
    if (options.directory !== null && options.directory !== undefined && typeof options.directory !== "string") throw Error("invalid directory");
    const chosen = typeof options.directory === "string" && options.directory.trim() ? options.directory : options.defaultDirectory;
    if (!path.isAbsolute(chosen) || chosen.includes("\0")) throw Error("invalid directory");
    directory = path.resolve(chosen);
  } catch { return { ok: false, message: "下载地址或目录无效" }; }

  let response: Response | undefined, file: Awaited<ReturnType<typeof createUniqueFile>> | undefined;
  let identity: Awaited<ReturnType<FileHandle["stat"]>> | undefined, completed = false;
  try {
    const signal = AbortSignal.timeout(30 * 60_000);
    response = await (options.fetcher ?? fetch)(endpoint, { redirect: "manual", headers: { "Accept-Encoding": "identity" }, signal });
    if (!response.ok) return { ok: false, message: `下载失败（HTTP ${response.status}）` };
    if (!response.body) throw Error("missing response body");
    const length = response.headers.get("content-length"), encoding = response.headers.get("content-encoding")?.trim().toLowerCase();
    if (length !== null && !/^\d+$/.test(length)) throw Error("invalid content length");
    const expectedLength = length === null || encoding && encoding !== "identity" ? null : BigInt(length);
    await mkdir(directory, { recursive: true });
    file = await createUniqueFile(directory, downloadName(options.fileName));
    identity = await file.handle.stat();
    await pipeline(Readable.fromWeb(response.body as Parameters<typeof Readable.fromWeb>[0], { highWaterMark: BUFFER_SIZE }),
      new DownloadStream(expectedLength), file.handle.createWriteStream({ highWaterMark: BUFFER_SIZE }), { signal });
    completed = true;
    return { ok: true, path: file.target };
  } catch { return { ok: false, message: "下载失败，请检查网络、目录权限或磁盘空间" }; }
  finally {
    if (response?.body && !response.body.locked) await response.body.cancel().catch(() => {});
    await file?.handle.close().catch(() => {});
    if (!completed && file && identity) {
      try {
        const current = await stat(file.target);
        if (current.dev === identity.dev && current.ino === identity.ino && current.birthtimeMs === identity.birthtimeMs) await unlink(file.target);
      } catch { /* 不删除其他请求或用户替换的文件。 */ }
    }
  }
}
