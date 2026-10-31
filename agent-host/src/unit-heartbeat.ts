/** Liveness only: no progress text, model requests, or accounting changes. */
export function followUnitHeartbeat(report: (signal: AbortSignal) => Promise<void>,
  options: { intervalMs?: number; timeoutMs?: number } = {}): { stop(): Promise<void> } {
  let stopped = false, pending: Promise<void> | undefined, controller: AbortController | undefined;
  const timer = setInterval(() => {
    if (stopped || pending) return;
    const pulse = new AbortController();
    controller = pulse;
    let release!: () => void;
    const aborted = new Promise<void>(resolve => { release = resolve; });
    pulse.signal.addEventListener("abort", release, { once: true });
    const deadline = setTimeout(() => pulse.abort(), options.timeoutMs ?? 5_000);
    pending = Promise.race([Promise.resolve().then(() => report(pulse.signal)).catch(() => undefined), aborted])
      .finally(() => {
        clearTimeout(deadline); pulse.signal.removeEventListener("abort", release);
        if (controller === pulse) controller = undefined;
        pending = undefined;
      });
  }, options.intervalMs ?? 30_000);
  timer.unref();
  return { stop(): Promise<void> {
    stopped = true; clearInterval(timer); controller?.abort();
    return pending ?? Promise.resolve();
  } };
}
