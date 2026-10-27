/**
 * Client queue rules observed in laoma 0.1.219.
 * main.js SHA256 188a9d2d3ac0ee2367e20b63e51b84c6c6d4a07d0c558c315b41e29bd8a510a0.
 * Gp / SC: readable main 30700 / 30722. eA: 18667. Identity po: shared 5728.
 * These functions submit no request by themselves: callers provide frozen, authorized work.
 */
export interface ClientQueueOptions<T> {
  concurrency: number;
  maximum?: number;
  isStopped(): boolean;
  run(item: T): Promise<unknown>;
}

/** Gp: stop claiming on first error, wait for in-flight workers, then rethrow. */
export async function runClientQueue<T>(items: readonly T[], options: ClientQueueOptions<T>): Promise<void> {
  const maximum = Math.max(1, Math.min(100, Math.trunc(options.maximum ?? 6) || 6));
  const concurrency = Math.max(1, Math.min(maximum, Math.trunc(options.concurrency) || 1));
  let next = 0, failed = false;
  async function worker() {
    while (!failed && !options.isStopped() && next < items.length) {
      const item = items[next++]!;
      try { await options.run(item); }
      catch (error) { failed = true; throw error; }
    }
  }
  const rejected = (await Promise.allSettled(Array.from({ length: Math.min(concurrency, items.length) }, worker)))
    .find((result): result is PromiseRejectedResult => result.status === "rejected");
  if (rejected) throw rejected.reason;
}

/** eA: callers for the same current operation share the exact Promise. */
export function deduplicateClientOperation<K, V>(operations: Map<K, Promise<V>>, key: K, operation: () => Promise<V>): Promise<V> {
  const running = operations.get(key);
  if (running) return running;
  const request = Promise.resolve().then(operation);
  operations.set(key, request);
  request.finally(() => { if (operations.get(key) === request) operations.delete(key); }).catch(() => {});
  return request;
}

export interface IdentityQueueItem { id: string; identityId?: string; name: string; imageUrl?: string }
export interface IdentityQueueOptions<T extends IdentityQueueItem> {
  operations: Map<string, Promise<string>>;
  getItems(): readonly T[];
  generate(item: T, identity?: T): Promise<string>;
  onWaiting?(id: string, name: string): void;
}
/** po: a look waits only for its actual parent, and shared parents generate once. */
export function generateClientIdentity<T extends IdentityQueueItem>(id: string, options: IdentityQueueOptions<T>): Promise<string> {
  const running = options.operations.get(id);
  if (running) return running;
  const request = Promise.resolve().then(async () => {
    const item = options.getItems().find(value => value.id === id);
    if (!item) throw Error("角色已删除，未提交生成");
    let identity: T | undefined;
    if (item.identityId) {
      identity = options.getItems().find(value => value.id === item.identityId);
      if (!identity || identity.identityId || identity.id === item.id) throw Error("主角色关联无效，请重新提取或修正造型关联");
      const parent = options.operations.get(identity.id);
      if (parent || !identity.imageUrl) {
        options.onWaiting?.(id, identity.name);
        const imageUrl = await (parent ?? generateClientIdentity(identity.id, options));
        identity = { ...identity, imageUrl };
      }
      if (!identity.imageUrl) throw Error("主角色图片尚未完成，未提交换装生成");
      const current = options.getItems().find(value => value.id === id);
      if (!current || current.identityId !== identity.id) throw Error("造型关联已修改，未使用过期主角色生成");
      return options.generate(current, identity);
    }
    return options.generate(item);
  });
  options.operations.set(id, request);
  request.finally(() => { if (options.operations.get(id) === request) options.operations.delete(id); }).catch(() => {});
  return request;
}

export interface CapacityResponse {
  status: number;
  headers?: { get(name: string): string | null };
  json(): Promise<Record<string, unknown>>;
}
export interface VideoCapacityOptions<R extends CapacityResponse> {
  isStopped(): boolean;
  send(): Promise<R>;
  sleep?(milliseconds: number): Promise<unknown>;
  onWaiting?(message: string): void;
}
/** SC: only the two video capacity replies are retryable queue waits. */
export async function sendClientVideoRequest<R extends CapacityResponse>(options: VideoCapacityOptions<R>): Promise<{ response: R; payload: Record<string, unknown> } | null> {
  const sleep = options.sleep ?? (milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds)));
  while (!options.isStopped()) {
    const response = await options.send(), payload = await response.json().catch(() => ({} as Record<string, unknown>));
    if (response.status !== 429 || !["video_user_capacity", "video_global_capacity"].includes(String(payload.code ?? ""))) return { response, payload };
    options.onWaiting?.(payload.code === "video_user_capacity" ? "50条生成额度已满，排队等待…" : "生成队列繁忙，排队等待…");
    const retryAfter = Number(response.headers?.get("retry-after"));
    let remaining = Number.isFinite(retryAfter) && retryAfter > 0 ? Math.min(60, Math.max(1, retryAfter)) * 1000 : 10_000;
    while (remaining > 0 && !options.isStopped()) { const part = Math.min(remaining, 500); await sleep(part); remaining -= part; }
  }
  return null;
}

/** ov's image capacity wait differs from video: fixed 2 seconds and 144 waits. */
export async function sendClientImageRequest<R extends CapacityResponse>(options: {
  send(): Promise<R>;
  stillCurrent(): boolean;
  sleep?(milliseconds: number): Promise<unknown>;
  onWaiting?(): void;
}): Promise<{ response: R; payload: Record<string, unknown> }> {
  const sleep = options.sleep ?? (milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds)));
  for (let attempt = 0; ; attempt++) {
    if (!options.stillCurrent()) throw Error("原任务已归档或已有新任务，已停止旧排队请求；不会继续提交");
    const response = await options.send(), payload = await response.json().catch(() => ({} as Record<string, unknown>));
    if (response.status !== 429 || payload.code !== "concurrency_limit" || payload.taskId) return { response, payload };
    if (attempt === 0) options.onWaiting?.();
    if (attempt >= 144) throw Error("图片仍在排队，再次点击可继续原请求；尚未提交模型，不会重复扣费");
    await sleep(2000);
  }
}

export function clientVideoConcurrency(input: { concurrency: number; carryTail: boolean; referenceMode: "all" | "first" | "first_last" | "text"; intervalMs?: number }): number {
  return input.carryTail && input.referenceMode !== "text" && input.referenceMode !== "first_last" || input.intervalMs
    ? 1 : Math.max(1, Math.min(50, Math.trunc(input.concurrency) || 1));
}
