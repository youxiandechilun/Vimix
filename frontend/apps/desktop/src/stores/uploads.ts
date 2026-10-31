import { defineStore } from "pinia";
import { onScopeDispose, ref } from "vue";
import { apiBaseUrl, getToken } from "@/api/http";
import type { ApiEnvelope } from "@/types/api";
import type { AssetDetail, AssetType } from "@/types/content";

/** 上传队列：关闭面板后继续，切换账号时取消并释放本机文件。 */
export interface UploadItem {
  id: number;
  file: File | null;
  name: string;
  size: number;
  type: AssetType;
  status: "queued" | "uploading" | "done" | "failed" | "cancelled";
  progress: number;
  error: string | null;
  assetId: number | null;
  startedAt: string;
}

const CONCURRENT_UPLOADS = 3;
const HISTORY_LIMIT = 30;
const UPLOAD_TIMEOUT_MS = 30 * 60_000;

interface UploadJob {
  id: number;
  token: string | null;
  xhr: XMLHttpRequest | null;
  promise: Promise<AssetDetail | null>;
  resolve: (result: AssetDetail | null) => void;
}

export function detectType(file: File): AssetType | null {
  if (file.type.startsWith("image/")) return "IMAGE";
  if (file.type.startsWith("video/")) return "VIDEO";
  if (file.type.startsWith("audio/")) return "AUDIO";
  return null;
}

export const useUploads = defineStore("uploads", () => {
  const items = ref<UploadItem[]>([]);
  const jobs = new Map<number, UploadJob>();
  let seq = 0;
  let pumping = false;

  function prune(): void {
    let history = 0;
    // 进行中和排队中的文件始终可见、可取消，不占历史记录额度。
    items.value = items.value.filter(item => jobs.has(item.id) || ++history <= HISTORY_LIMIT);
  }

  function update(id: number, patch: Partial<UploadItem>): void {
    const item = items.value.find(value => value.id === id);
    if (item) Object.assign(item, patch);
  }

  function finish(job: UploadJob, status: UploadItem["status"], error: string | null = null, result: AssetDetail | null = null): void {
    if (jobs.get(job.id) !== job) return;
    jobs.delete(job.id);
    if (job.xhr) {
      job.xhr.onload = job.xhr.onerror = job.xhr.onabort = job.xhr.ontimeout = null;
      job.xhr.upload.onprogress = null;
    }
    if (job.token !== getToken()) { status = "cancelled"; error = null; result = null; }
    update(job.id, { status, error, ...(result ? { progress: 100, assetId: result.asset.id, file: null } : {}) });
    job.resolve(result);
    prune();
    pump();
  }

  function send(job: UploadJob): void {
    const item = items.value.find(value => value.id === job.id);
    if (!item?.file || job.token !== getToken()) { finish(job, "cancelled"); return; }
    update(job.id, { status: "uploading" });
    try {
      const xhr = new XMLHttpRequest();
      job.xhr = xhr;
      const form = new FormData();
      form.append("file", item.file);
      xhr.open("POST", `${apiBaseUrl()}/api/v1/assets/upload?type=${item.type}`);
      xhr.timeout = UPLOAD_TIMEOUT_MS;
      if (job.token) xhr.setRequestHeader("Authorization", `Bearer ${job.token}`);
      xhr.upload.onprogress = event => {
        if (jobs.get(job.id) === job && event.lengthComputable && event.total > 0)
          update(job.id, { progress: Math.min(100, Math.round(event.loaded / event.total * 100)) });
      };
      xhr.onload = () => {
        let body: ApiEnvelope<AssetDetail> | null = null;
        try { body = JSON.parse(xhr.responseText) as ApiEnvelope<AssetDetail>; } catch { /* 下方统一处理无效响应。 */ }
        if (body?.code !== "OK") {
          finish(job, "failed", typeof body?.message === "string" && body.message ? body.message : "服务返回了无法识别的响应");
        } else if (xhr.status < 200 || xhr.status >= 300) {
          finish(job, "failed", `上传失败（HTTP ${xhr.status}）`);
        } else if (!Number.isSafeInteger(body.data?.asset?.id) || body.data.asset.id <= 0) {
          finish(job, "failed", "服务返回的数据不完整");
        } else finish(job, "done", null, body.data);
      };
      xhr.onerror = () => finish(job, "failed", "网络中断，上传失败");
      xhr.ontimeout = () => finish(job, "failed", "上传超时，请先在素材库核实文件是否已保存");
      xhr.onabort = () => finish(job, "cancelled");
      xhr.send(form);
    } catch {
      finish(job, "failed", "无法启动上传，请稍后重试");
    }
  }

  function pump(): void {
    if (pumping) return;
    pumping = true;
    try {
      let active = [...jobs.values()].filter(value => value.xhr !== null).length;
      for (const job of jobs.values()) {
        if (active >= CONCURRENT_UPLOADS) break;
        if (!job.xhr) {
          send(job);
          if (jobs.get(job.id) === job && job.xhr) active++;
        }
      }
    } finally { pumping = false; }
  }

  function start(item: UploadItem): Promise<AssetDetail | null> {
    const current = jobs.get(item.id);
    if (current) return current.promise;
    let resolve!: UploadJob["resolve"];
    const promise = new Promise<AssetDetail | null>(yes => { resolve = yes; });
    const job: UploadJob = { id: item.id, token: getToken(), xhr: null, promise, resolve };
    jobs.set(item.id, job);
    update(item.id, { status: "queued", progress: 0, error: null });
    prune();
    pump();
    return promise;
  }

  function enqueue(file: File, type?: AssetType): Promise<AssetDetail | null> {
    const detected = type ?? detectType(file);
    const item: UploadItem = { id: ++seq, file, name: file.name, size: file.size, type: detected ?? "IMAGE",
      status: detected ? "queued" : "failed", progress: 0, assetId: null,
      error: detected ? null : "格式不受支持（图片 JPEG／PNG／WebP，视频 MP4／MOV，音频 MP3／WAV／M4A）", startedAt: new Date().toISOString() };
    items.value.unshift(item);
    if (detected) return start(item);
    item.file = null;
    prune();
    return Promise.resolve(null);
  }

  function cancel(id: number): void {
    const job = jobs.get(id);
    if (!job) return;
    const xhr = job.xhr;
    if (xhr) { xhr.onabort = null; xhr.abort(); }
    finish(job, "cancelled");
  }

  function retry(id: number): Promise<AssetDetail | null> {
    const current = jobs.get(id);
    if (current) return current.promise;
    const item = items.value.find(value => value.id === id);
    if (!item?.file || (item.status !== "failed" && item.status !== "cancelled")) return Promise.resolve(null);
    return start(item);
  }

  function reset(): void {
    const pending = [...jobs.values()];
    jobs.clear();
    items.value = [];
    for (const job of pending) {
      if (job.xhr) {
        job.xhr.onload = job.xhr.onerror = job.xhr.onabort = job.xhr.ontimeout = null;
        job.xhr.upload.onprogress = null;
        job.xhr.abort();
      }
      job.resolve(null);
    }
  }

  onScopeDispose(reset);
  return { items, enqueue, cancel, retry, reset };
});
