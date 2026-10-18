import { ref, watch, type Ref } from "vue";
import { referenceApi } from "@/api/modules";

/** 参考视频指定时刻的预览帧（服务端抽帧并签名）；媒体未获取时为空，调用方显示占位。 */
export function useFrames(referenceId: Ref<number | null | undefined>, times: Ref<number[]>) {
  const urls = ref<Record<number, string>>({});
  watch([referenceId, times], async ([id, at]) => {
    urls.value = {};
    if (!id || !at.length) return;
    try {
      const frames = await referenceApi.frames(id, at);
      urls.value = Object.fromEntries(frames.map((f) => [f.atMs, f.url]));
    } catch {
      urls.value = {};
    }
  }, { immediate: true });
  /** 按秒取帧地址（与请求时同样四舍五入到毫秒）。 */
  function at(sec: number | null | undefined): string | null {
    return urls.value[Math.max(0, Math.round((sec ?? 0) * 1000))] ?? null;
  }
  return { at };
}
