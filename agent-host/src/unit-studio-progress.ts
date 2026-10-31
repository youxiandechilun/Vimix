import type { UpstreamTiming } from "./stream-guard.js";

/** Fixed public connection states only; bytes are transport activity, never claimed screenplay/shot content. */
export function followStudioProgress(read: () => UpstreamTiming,
  report: (text: string, signal: AbortSignal) => Promise<void>,
  options: { pollMs?: number; reportTimeoutMs?: number } = {}): { stop(): Promise<void> } {
  let stopped = false, last = "", pending = Promise.resolve(), completion: Promise<void> | undefined;
  function scan(): void {
    try {
      const timing = read(), request = timing.requests.at(-1);
      const phase = request?.outcome === "interrupted" || request?.outcome === "downstream-closed" || request?.outcome === "upstream-error" || request?.outcome === "http-error"
        ? "interrupted" : request?.responseStatus === 200 && request.receivedBytes > 0 ? "receiving"
          : request?.responseStatus === 200 ? "connected" : "connecting";
      const identity = `${request?.sequence ?? 0}:${phase}`;
      if (identity === last || request?.outcome === "completed") return;
      last = identity;
      const text = ({ connecting: "正在连接模型", connected: "模型已连接，等待返回创作结果",
        receiving: "正在接收模型响应，等待完整创作结果", interrupted: "模型响应中断，正在核实原请求" })[phase];
      pending = pending.then(async () => {
        // A new state supersedes queued, unsent progress. Do not make old
        // connection text overwrite a newer retry or response state.
        if (identity !== last) return;
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), options.reportTimeoutMs ?? 5000);
        try { await Promise.race([report(text, controller.signal), new Promise<void>(resolve => controller.signal.addEventListener("abort", () => resolve(), { once: true }))]); }
        catch { /* Display failures do not change the original model request. */ }
        finally { clearTimeout(timer); }
      });
    } catch { /* Numeric timing reads must not change execution. */ }
  }
  scan();
  const timer = setInterval(() => { if (!stopped) scan(); }, options.pollMs ?? 500); timer.unref();
  return { stop(): Promise<void> {
    if (!completion) { stopped = true; clearInterval(timer); scan(); completion = pending; }
    return completion;
  } };
}
