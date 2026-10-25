import type { DiscoveryInput, DiscoveryResult } from './catalog/catalog';

export interface ModelDiscoveryState { fetching: boolean; result: DiscoveryResult | null; error: string }
type Discover = (input: DiscoveryInput, signal: AbortSignal) => Promise<DiscoveryResult>;
interface ModelIdDiscovery {
  invalidate: () => void;
  dispose: () => void;
  fetch: (input: DiscoveryInput) => Promise<void>;
  fetchAfterValidation: (validate: () => Promise<boolean>, input: () => DiscoveryInput) => Promise<void>;
}

/** 每次输入变化或关闭都会取消旧请求；即使上游忽略取消，也不能覆盖最新结果。 */
export function createModelIdDiscovery(discover: Discover, changed: (state: ModelDiscoveryState) => void,
  failureMessage: (cause: unknown) => string | null): ModelIdDiscovery {
  let request: AbortController | null = null;
  let revision = 0;
  let isDisposed = false;
  function invalidate(): void {
    revision++;
    request?.abort();
    request = null;
    changed({ fetching: false, result: null, error: '' });
  }
  function dispose(): void { if (!isDisposed) { isDisposed = true; invalidate(); } }
  async function fetchAfterValidation(validate: () => Promise<boolean>, input: () => DiscoveryInput): Promise<void> {
    if (isDisposed) return;
    const current = revision;
    const isValid = await validate();
    if (!isValid || isDisposed || current !== revision) return;
    await fetch(input());
  }
  async function fetch(input: DiscoveryInput): Promise<void> {
    if (isDisposed) return;
    invalidate();
    const current = revision;
    const active = new AbortController();
    request = active;
    changed({ fetching: true, result: null, error: '' });
    try {
      const result = await discover(input, active.signal);
      if (current === revision) changed({ fetching: false, result, error: '' });
    } catch (cause: unknown) {
      if (current === revision) changed({ fetching: false, result: null, error: failureMessage(cause) ?? '' });
    } finally { if (current === revision) request = null; }
  }
  return { invalidate, dispose, fetch, fetchAfterValidation };
}
