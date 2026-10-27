import { randomUUID } from "node:crypto";
import { open, mkdir, rename, stat, unlink, type FileHandle } from "node:fs/promises";
import type { Stats } from "node:fs";
import path from "node:path";
import { Readable, Transform, type TransformCallback } from "node:stream";
import { pipeline } from "node:stream/promises";

const BUFFER_SIZE = 64 * 1024;
export interface ProjectExportResult { ok: boolean; path?: string; message?: string }
export interface ProjectExportOptions {
  apiBase: string; projectId: unknown; userToken: unknown; fileName: unknown;
  directory?: unknown; defaultDirectory: string;
  /** Tests substitute a streaming response; IPC never accepts a fetcher or an arbitrary URL. */
  fetcher?: typeof fetch;
}

/** The renderer can select an owned project, never a remote download endpoint. */
export function projectArchiveUrl(apiBase: string, projectId: unknown): URL {
  if (typeof projectId !== "number" || !Number.isSafeInteger(projectId) || projectId <= 0) throw Error("invalid project");
  const endpoint = new URL(apiBase);
  if (!["http:", "https:"].includes(endpoint.protocol) || endpoint.username || endpoint.password || endpoint.search || endpoint.hash) throw Error("invalid API base");
  endpoint.pathname = endpoint.pathname.replace(/\/+$/, "") + `/api/v1/projects/${projectId}/studio/export`;
  return endpoint;
}

export function projectArchiveName(value: unknown): string {
  let name = typeof value === "string" ? value : "创作项目";
  name = name.replace(/[\\/:*?"<>|\x00-\x1f\x7f]/g, "_").replace(/[. ]+$/g, "").trim();
  name = name.replace(/\.zip$/i, "").slice(0, 110).replace(/[. ]+$/g, "") || "创作项目";
  if (/^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\.|$)/i.test(name)) name = "Vimix_" + name;
  return name + ".zip";
}

function sameFile(current: Stats, created: Stats): boolean {
  return current.dev === created.dev && current.ino === created.ino && current.birthtimeMs === created.birthtimeMs;
}
async function reservePath(directory: string, name: string): Promise<{ target: string; identity: Stats }> {
  const extension = path.extname(name), base = name.slice(0, -extension.length);
  for (let index = 0; index < 1000; index++) {
    const target = path.join(directory, index === 0 ? name : `${base} (${index})${extension}`);
    try {
      const handle = await open(target, "wx");
      try { return { target, identity: await handle.stat() }; } finally { await handle.close(); }
    } catch (cause) { if ((cause as NodeJS.ErrnoException).code !== "EEXIST") throw cause; }
  }
  const target = path.join(directory, `${base}-${randomUUID()}${extension}`), handle = await open(target, "wx");
  try { return { target, identity: await handle.stat() }; } finally { await handle.close(); }
}

/** Retains at most the four-byte ZIP header and propagates 64 KiB chunks with backpressure. */
class ZipStream extends Transform {
  private header = Buffer.alloc(0);
  private checked = false;
  bytes = 0n;
  constructor(private expectedLength: bigint | null) { super({ highWaterMark: BUFFER_SIZE }); }
  override _transform(value: Buffer | Uint8Array, _encoding: BufferEncoding, callback: TransformCallback): void {
    let chunk = Buffer.isBuffer(value) ? value : Buffer.from(value);
    this.bytes += BigInt(chunk.byteLength);
    if (!this.checked) {
      const needed = Math.min(4 - this.header.length, chunk.length);
      this.header = Buffer.concat([this.header, chunk.subarray(0, needed)]);
      chunk = chunk.subarray(needed);
      if (this.header.length < 4) { callback(); return; }
      if (!this.header.equals(Buffer.from([0x50, 0x4b, 0x03, 0x04])) && !this.header.equals(Buffer.from([0x50, 0x4b, 0x05, 0x06]))) {
        callback(Error("invalid ZIP stream")); return;
      }
      this.checked = true; this.push(this.header); this.header = Buffer.alloc(0);
    }
    for (let offset = 0; offset < chunk.length; offset += BUFFER_SIZE) this.push(chunk.subarray(offset, offset + BUFFER_SIZE));
    callback();
  }
  override _flush(callback: TransformCallback): void {
    callback(!this.checked || this.expectedLength !== null && this.bytes !== this.expectedLength ? Error("incomplete ZIP stream") : undefined);
  }
}

/** Streams an authenticated project ZIP to a unique file; it never starts generation or loads the whole body. */
export async function exportProjectArchive(options: ProjectExportOptions): Promise<ProjectExportResult> {
  let endpoint: URL, directory: string;
  try {
    endpoint = projectArchiveUrl(options.apiBase, options.projectId);
    if (typeof options.userToken !== "string" || !options.userToken || options.userToken.length > 8192 || /[\s\x00-\x1f\x7f]/.test(options.userToken)) throw Error("invalid token");
    if (options.directory !== undefined && options.directory !== null && typeof options.directory !== "string") throw Error("invalid directory");
    const chosen = typeof options.directory === "string" && options.directory.trim() ? options.directory : options.defaultDirectory;
    if (!path.isAbsolute(chosen) || chosen.includes("\0")) throw Error("invalid directory");
    directory = path.resolve(chosen);
  } catch { return { ok: false, message: "项目导出参数无效，请重新选择项目和下载目录" }; }
  let reservation: Awaited<ReturnType<typeof reservePath>> | undefined, partial: string | undefined;
  let partialHandle: FileHandle | undefined, partialIdentity: Stats | undefined;
  let response: Response | undefined, completed = false;
  try {
    response = await (options.fetcher ?? fetch)(endpoint, { method: "GET", headers: { Authorization: `Bearer ${options.userToken}`, Accept: "application/zip", "Accept-Encoding": "identity" }, redirect: "manual" });
    if (!response.ok) return { ok: false, message: `项目导出失败（HTTP ${response.status}）` };
    if (response.headers.get("content-type")?.split(";", 1)[0]?.trim().toLowerCase() !== "application/zip" || !response.body)
      return { ok: false, message: "项目导出未返回有效ZIP文件，请稍后重试" };
    const rawLength = response.headers.get("content-length");
    if (rawLength !== null && !/^\d+$/.test(rawLength)) throw Error("invalid content length");
    // Fetch decodes HTTP compression; Content-Length then describes wire bytes, not the ZIP stream.
    const encoding = response.headers.get("content-encoding")?.trim().toLowerCase();
    const expectedLength = rawLength === null || encoding && encoding !== "identity" ? null : BigInt(rawLength);
    await mkdir(directory, { recursive: true });
    reservation = await reservePath(directory, projectArchiveName(options.fileName));
    partial = path.join(directory, `.${path.basename(reservation.target)}.${randomUUID()}.partial`);
    partialHandle = await open(partial, "wx"); partialIdentity = await partialHandle.stat();
    const output = partialHandle.createWriteStream({ highWaterMark: BUFFER_SIZE, autoClose: true });
    await pipeline(Readable.fromWeb(response.body as Parameters<typeof Readable.fromWeb>[0], { highWaterMark: BUFFER_SIZE }),
      new ZipStream(expectedLength), output);
    const reserved = await stat(reservation.target);
    if (!sameFile(reserved, reservation.identity) || reserved.size !== 0 || reserved.mtimeMs !== reservation.identity.mtimeMs) throw Error("reserved name changed");
    await rename(partial, reservation.target); completed = true;
    return { ok: true, path: reservation.target };
  } catch { return { ok: false, message: "项目导出失败，请检查网络、目录权限或磁盘空间" }; }
  finally {
    if (response?.body && !response.body.locked) await response.body.cancel().catch(() => {});
    await partialHandle?.close().catch(() => {});
    if (!completed && partial && partialIdentity) {
      try { if (sameFile(await stat(partial), partialIdentity)) await unlink(partial); } catch { /* Only this request's temporary file is eligible for cleanup. */ }
    }
    if (!completed && reservation) {
      try { const file = await stat(reservation.target); if (sameFile(file, reservation.identity) && file.size === 0) await unlink(reservation.target); } catch { /* Never remove another file. */ }
    }
  }
}

interface ProjectExportIpc { handle(channel: string, listener: (event: unknown, projectId: unknown, userToken: unknown, fileName: unknown, directory: unknown) => Promise<ProjectExportResult>): unknown }
export function registerProjectExportIpc(ipc: ProjectExportIpc, apiBase: string, defaultDirectory: () => string): void {
  ipc.handle("project:export", (_event, projectId, userToken, fileName, directory) => exportProjectArchive({ apiBase, projectId, userToken, fileName, directory, defaultDirectory: defaultDirectory() }));
}
