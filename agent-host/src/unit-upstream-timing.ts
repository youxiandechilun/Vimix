import type { UpstreamTiming } from "./stream-guard.js";

/** 仅观察既有传输快照；不参与请求、重试、取消或 SDK 事件处理。 */
export function followUpstreamTiming(read: () => UpstreamTiming, trace: (value: string) => void): { stop(): void } {
  let stopped = false;
  const timer = setInterval(() => {
    if (stopped) return;
    try {
      const timing = read();
      const requests = timing.requests.map(request => {
        const requestAgeMs = Math.max(0, timing.snapshotAfterRegisterMs - request.startedAfterRegisterMs);
        return { ...request, requestAgeMs,
          sinceLastByteMs: request.lastByteMs === null ? null : Math.max(0, requestAgeMs - request.lastByteMs) };
      });
      trace(`upstream-timing-live:${JSON.stringify({ ...timing, requests })}`);
    } catch { /* 诊断读取或日志失败不能改变模型、工具、计费或结果。 */ }
  }, 30_000);
  timer.unref();
  return { stop(): void { if (stopped) return; stopped = true; clearInterval(timer); } };
}
