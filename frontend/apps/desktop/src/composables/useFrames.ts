import { computed, onScopeDispose, shallowRef, watch, type Ref } from "vue";
import { referenceApi } from "@/api/modules";

type FrameStatus = "loading" | "ready" | "failed" | "empty";
interface FrameState { url: string | null; status: FrameStatus; attempt: number }
export interface FramePreview {
  url: string | null;
  status: FrameStatus;
  retryDisabled: boolean;
  loaded: () => void;
  failed: () => void;
  retry: () => void;
}

const BATCH_SIZE = 40;
const milliseconds = (seconds: number): number => Math.round(seconds * 1000);

/** 按时间签名所有预览帧；单批不超过服务端限制，实际图片加载结果由缩略图回传。 */
export function useFrames(referenceId: Ref<number | null | undefined>, times: Ref<number[]>) {
  const states = shallowRef<Record<number, FrameState>>({});
  const signing = shallowRef(false);
  const normalizedTimes = computed(() => [...new Set(times.value.filter(t => Number.isFinite(t) && t >= 0)
    .map(milliseconds).filter(Number.isSafeInteger))]);
  const failedCount = computed(() => Object.values(states.value).filter(frame => frame.status === "failed").length);
  let generation = 0;
  let attempt = 0;
  let controller: AbortController | null = null;

  onScopeDispose(() => { generation++; controller?.abort(); });

  async function load(id: number, requested: number[], retrying = false): Promise<void> {
    const current = generation;
    const currentAttempt = ++attempt;
    const active = new AbortController();
    controller = active;
    signing.value = true;
    states.value = { ...states.value, ...Object.fromEntries(requested.map(atMs =>
      [atMs, { url: null, status: "loading", attempt: currentAttempt } satisfies FrameState])) };
    try {
      for (let start = 0; start < requested.length; start += BATCH_SIZE) {
        if (current !== generation || active.signal.aborted) return;
        const batch = requested.slice(start, start + BATCH_SIZE);
        const signed = new Map<number, string>();
        try {
          const frames = await referenceApi.frames(id, batch.map(atMs => atMs / 1000), active.signal);
          if (current !== generation || active.signal.aborted) return;
          for (const frame of frames) {
            if (batch.includes(frame.atMs) && frame.url) {
              // 同一秒重新签名可能返回相同地址；仅重试时区分缓存，签名参数保持原值。
              const url = new URL(frame.url);
              if (retrying) url.searchParams.set("previewAttempt", String(currentAttempt));
              signed.set(frame.atMs, url.toString());
            }
          }
        } catch {
          if (current !== generation || active.signal.aborted) return;
          // 此批失败不影响其他批次；未返回的时刻也进入可重试状态。
        }
        states.value = { ...states.value, ...Object.fromEntries(batch.map(atMs => {
          const url = signed.get(atMs) ?? null;
          return [atMs, { url, status: url ? "loading" : "failed", attempt: currentAttempt } satisfies FrameState];
        })) };
      }
    } finally {
      if (current === generation) signing.value = false;
    }
  }

  watch([referenceId, () => normalizedTimes.value.join(",")], ([id]) => {
    generation++;
    controller?.abort();
    states.value = {};
    signing.value = false;
    if (id && normalizedTimes.value.length) void load(id, normalizedTimes.value);
  }, { immediate: true, flush: "sync" });

  async function retry(sec?: number): Promise<void> {
    const id = referenceId.value;
    if (!id || signing.value) return;
    const requested = Object.entries(states.value).filter(([atMs, state]) => state.status === "failed"
      && (sec === undefined || Number(atMs) === milliseconds(sec))).map(([atMs]) => Number(atMs));
    if (requested.length) await load(id, requested, true);
  }

  function preview(sec: number | null | undefined): FramePreview {
    const atMs = sec == null ? NaN : milliseconds(sec);
    const frame = states.value[atMs];
    const current = generation;
    function report(status: "ready" | "failed"): void {
      const latest = states.value[atMs];
      if (!frame || current !== generation || latest?.attempt !== frame.attempt || latest.url !== frame.url) return;
      states.value = { ...states.value, [atMs]: { ...latest, status } };
    }
    return { url: frame?.url ?? null, status: frame?.status ?? "empty", retryDisabled: signing.value,
      loaded: () => report("ready"), failed: () => report("failed"), retry: () => { void retry(sec ?? undefined); } };
  }

  function at(sec: number | null | undefined): string | null {
    return sec == null ? null : states.value[milliseconds(sec)]?.url ?? null;
  }
  return { at, preview, signing, failedCount, retry };
}
