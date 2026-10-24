/** SDK 的持久事件只用于受控进度展示，不参与运行结果与账单判断。 */
export interface RecoveryEvent {
  readonly type: string;
  readonly seq: number | null;
  readonly data: Record<string, unknown>;
}

export interface RecoveryEventSource {
  eventCursor(runId: string): number;
  replay(runId: string, after?: number, limit?: number, until?: number, maxBytes?: number): readonly RecoveryEvent[];
}

const REASONS = new Set(["network", "timeout", "stream_interrupted"]);

export function recoveryProgressText(event: Pick<RecoveryEvent, "type" | "data">): string | null {
  if (event.type !== "model.recovery.scheduled" && event.type !== "model.recovery.completed") return null;
  const { step, attempt, maxRetries, delayMs, reason } = event.data;
  if (!integer(step, 1, 1000) || !integer(attempt, 1, 20) || !integer(maxRetries, 1, 20)
    || attempt > maxRetries || !integer(delayMs, 0, 300_000) || typeof reason !== "string" || !REASONS.has(reason)) return null;
  return event.type === "model.recovery.scheduled"
    ? `模型连接暂时中断，正在自动重连（第 ${attempt}/${maxRetries} 次）`
    : `模型连接已恢复，继续执行（已自动重连 ${attempt} 次）`;
}

function integer(value: unknown, minimum: number, maximum: number): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= minimum && value <= maximum;
}

/**
 * 使用公开 replay/cursor 接口读取有界批次，覆盖 submit 到 wait 之间已经发生的事件。
 * 回调失败不影响主运行；stop 必须在终态投递前等待，防止较晚的进度覆盖终态。
 */
export function followRecoveryProgress(
  source: RecoveryEventSource,
  runId: string,
  report: (text: string, signal: AbortSignal) => Promise<void>,
  options: { pollMs?: number; reportTimeoutMs?: number } = {},
): { stop(): Promise<void> } {
  let cursor = 0;
  let stopped = false;
  let completion: Promise<void> | undefined;
  let pending = Promise.resolve();
  const reportTimeoutMs = options.reportTimeoutMs ?? 5_000;

  function scan(): void {
    try {
      const until = source.eventCursor(runId);
      for (let page = 0; page < 4 && cursor < until; page++) {
        const events = source.replay(runId, cursor, 64, until, 256 * 1024);
        if (!events.length) { cursor = until; break; }
        let advanced = false;
        for (const event of events) {
          if (!integer(event.seq, cursor + 1, until)) continue;
          cursor = event.seq;
          advanced = true;
          const text = recoveryProgressText(event);
          if (text) pending = pending.then(() => boundedReport(text));
        }
        if (!advanced) break;
      }
    } catch { /* 展示订阅不改变 SDK 原运行、计费或取消结果。 */ }
  }

  async function boundedReport(text: string): Promise<void> {
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const deadline = new Promise<void>(resolve => {
      timer = setTimeout(() => { controller.abort(); resolve(); }, reportTimeoutMs);
    });
    try {
      await Promise.race([Promise.resolve().then(() => report(text, controller.signal)), deadline]);
    } catch { /* 无法展示进度时继续执行原任务。 */ }
    finally { if (timer) clearTimeout(timer); }
  }

  scan();
  const timer = setInterval(() => { if (!stopped) scan(); }, options.pollMs ?? 500);
  timer.unref();
  return {
    stop(): Promise<void> {
      if (!completion) {
        stopped = true;
        clearInterval(timer);
        scan();
        completion = pending;
      }
      return completion;
    },
  };
}
