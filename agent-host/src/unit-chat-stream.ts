import type { FoundationEvent, Kernel } from "@local/agent-foundation";
import type { ChatStreamSnapshot } from "./contracts.js";
import { ChatStreamState } from "./chat-stream-state.js";

/** 仅使用 SDK 发布声明中公开的 Store 事件、游标及回放成员。 */
type EventSource = Pick<Kernel["store"], "events" | "eventCursor" | "replay">;

export interface UnitChatStream {
  stop(): Promise<void>;
  cancel(): void;
}

/** 展示传输独立于模型执行：单在途请求，后续变化合并为最新完整快照。 */
export function followChatStream(source: EventSource, runId: string,
  report: (snapshot: ChatStreamSnapshot, signal: AbortSignal) => Promise<void>,
  options: { mergeMs?: number; reportTimeoutMs?: number; stopTimeoutMs?: number; secrets?: readonly string[] } = {},
): UnitChatStream {
  const state = new ChatStreamState(options.secrets);
  const lifetime = new AbortController();
  let accepting = true;
  let cancelled = false;
  let cursor = 0;
  let sequence = 0;
  let dirty = false;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let draining: Promise<void> | undefined;
  let completion: Promise<void> | undefined;

  async function boundedReport(snapshot: ChatStreamSnapshot): Promise<void> {
    const controller = new AbortController();
    let timeout: ReturnType<typeof setTimeout> | undefined;
    let abort: (() => void) | undefined;
    const stopped = new Promise<void>(resolve => {
      abort = () => { controller.abort(); resolve(); };
      lifetime.signal.addEventListener("abort", abort, { once: true });
      timeout = setTimeout(abort, options.reportTimeoutMs ?? 5_000);
      if (lifetime.signal.aborted) abort();
    });
    try {
      await Promise.race([Promise.resolve().then(() => report(snapshot, controller.signal)), stopped]);
    } catch { /* 正文展示故障不改变 SDK 运行、工具执行或账单。 */ }
    finally {
      if (timeout) clearTimeout(timeout);
      if (abort) lifetime.signal.removeEventListener("abort", abort);
    }
  }

  function drain(): Promise<void> {
    if (draining) return draining;
    draining = (async () => {
      while (dirty && !cancelled) {
        dirty = false;
        await boundedReport(state.snapshot(++sequence));
      }
    })().finally(() => { draining = undefined; if (dirty && accepting) schedule(); });
    return draining;
  }

  function schedule(): void {
    if (timer || draining || cancelled) return;
    timer = setTimeout(() => { timer = undefined; void drain(); }, options.mergeMs ?? 100);
    timer.unref();
  }

  function receive(event: FoundationEvent): void {
    if (!accepting || event.runId !== runId) return;
    try {
      if (event.seq !== null) {
        if (event.seq <= cursor) return;
        cursor = event.seq;
      }
      if (!state.apply(event)) return;
      dirty = true;
      schedule();
    } catch { /* 订阅者不得把展示异常传播给 SDK 发布事件的调用栈。 */ }
  }

  function detach(): void {
    accepting = false;
    source.events.off(runId, receive);
    if (timer) clearTimeout(timer);
    timer = undefined;
  }

  source.events.on(runId, receive);
  // 先订阅再回放，覆盖 submit 返回前的持久事件；瞬态 delta 在 live 频道接收。
  try {
    const watermark = source.eventCursor(runId);
    let after = 0;
    for (let page = 0; page < 64 && after < watermark; page++) {
      const events = source.replay(runId, after, 128, watermark, 512 * 1024);
      if (!events.length) break;
      for (const event of events) { receive(event); if (event.seq !== null) after = event.seq; }
    }
  } catch { /* 实时频道仍可继续；持久事件读取失败不能影响原运行。 */ }

  return {
    cancel(): void {
      detach();
      cancelled = true;
      dirty = false;
      lifetime.abort();
      state.clear();
    },
    stop(): Promise<void> {
      if (!completion) {
        detach();
        completion = (async () => {
          const deadline = setTimeout(() => { cancelled = true; dirty = false; lifetime.abort(); }, options.stopTimeoutMs ?? 5_000);
          try { await drain(); }
          finally { clearTimeout(deadline); lifetime.abort(); state.clear(); }
        })();
      }
      return completion;
    },
  };
}
