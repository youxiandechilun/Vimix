import { defineStore } from "pinia";
import { ref } from "vue";
import { ApiError, apiBaseUrl, getToken } from "@/api/http";
import type { ApiEnvelope } from "@/types/api";
import type { AssetDetail, AssetType } from "@/types/content";

/** 上传队列：显示进度、失败原因，可取消与重试；最终类型与规格以服务端校验为准。 */
export interface UploadItem {
  id: number;
  file: File;
  type: AssetType;
  status: "uploading" | "done" | "failed" | "cancelled";
  progress: number;
  error: string | null;
  assetId: number | null;
  startedAt: string;
}

export function detectType(file: File): AssetType | null {
  if (file.type.startsWith("image/")) return "IMAGE";
  if (file.type.startsWith("video/")) return "VIDEO";
  if (file.type.startsWith("audio/")) return "AUDIO";
  return null;
}

export const useUploads = defineStore("uploads", () => {
  const items = ref<UploadItem[]>([]);
  const requests = new Map<number, XMLHttpRequest>();
  let seq = 0;

  function start(item: UploadItem): Promise<AssetDetail | null> {
    return new Promise((resolve) => {
      const xhr = new XMLHttpRequest();
      requests.set(item.id, xhr);
      const form = new FormData();
      form.append("file", item.file);
      xhr.open("POST", `${apiBaseUrl()}/api/v1/assets/upload?type=${item.type}`);
      const token = getToken();
      if (token) xhr.setRequestHeader("Authorization", `Bearer ${token}`);
      xhr.upload.onprogress = (e) => { if (e.lengthComputable) update(item.id, { progress: Math.round((e.loaded / e.total) * 100) }); };
      xhr.onload = () => {
        requests.delete(item.id);
        try {
          const body = JSON.parse(xhr.responseText) as ApiEnvelope<AssetDetail>;
          if (body.code === "OK") {
            update(item.id, { status: "done", progress: 100, assetId: body.data.asset.id });
            resolve(body.data);
          } else {
            update(item.id, { status: "failed", error: new ApiError(body.code, body.message, xhr.status, body.data, body.traceId).message });
            resolve(null);
          }
        } catch {
          update(item.id, { status: "failed", error: "服务返回了无法识别的响应" });
          resolve(null);
        }
      };
      xhr.onerror = () => { requests.delete(item.id); update(item.id, { status: "failed", error: "网络中断，上传失败" }); resolve(null); };
      xhr.onabort = () => { requests.delete(item.id); update(item.id, { status: "cancelled", error: null }); resolve(null); };
      xhr.send(form);
    });
  }

  function update(id: number, patch: Partial<UploadItem>): void {
    items.value = items.value.map((i) => (i.id === id ? { ...i, ...patch } : i));
  }

  function enqueue(file: File, type?: AssetType): Promise<AssetDetail | null> {
    const detected = type ?? detectType(file);
    const item: UploadItem = { id: ++seq, file, type: detected ?? "IMAGE", status: "uploading", progress: 0, assetId: null,
      error: detected ? null : "格式不受支持（图片 JPEG／PNG／WebP，视频 MP4／MOV，音频 MP3／WAV／M4A）", startedAt: new Date().toISOString() };
    if (!detected) item.status = "failed";
    items.value = [item, ...items.value].slice(0, 30);
    return detected ? start(item) : Promise.resolve(null);
  }

  function cancel(id: number): void {
    requests.get(id)?.abort();
  }

  function retry(id: number): Promise<AssetDetail | null> {
    const item = items.value.find((i) => i.id === id);
    if (!item) return Promise.resolve(null);
    update(id, { status: "uploading", progress: 0, error: null });
    return start({ ...item, status: "uploading" });
  }

  return { items, enqueue, cancel, retry };
});
