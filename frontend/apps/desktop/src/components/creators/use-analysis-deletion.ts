import { onDeactivated, onScopeDispose, ref, watch, type Ref } from "vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";

export interface AnalysisDeleteTarget {
  videoId: number;
  title: string;
  version?: { id: number; number: number };
}

/** 确认对象固定为打开时的版本；路由、账号变化或离开页面后，迟到结果不影响新页面。 */
export function useAnalysisDeletion(scopeKey: Ref<string>, onDeleted: (target: AnalysisDeleteTarget) => void) {
  const target = ref<AnalysisDeleteTarget | null>(null);
  const busy = ref(false);
  const error = ref<string | null>(null);
  let generation = 0;
  let disposed = false;

  function reset(): void { generation++; target.value = null; busy.value = false; error.value = null; }
  function open(value: AnalysisDeleteTarget): void {
    if (busy.value || disposed) return;
    reset();
    target.value = { ...value, ...(value.version ? { version: { ...value.version } } : {}) };
  }
  function close(): void { if (!busy.value) reset(); }
  async function confirm(): Promise<void> {
    if (!target.value || busy.value || disposed) return;
    const current = ++generation;
    const context = scopeKey.value;
    const selected = target.value;
    const active = () => !disposed && generation === current && context === scopeKey.value;
    busy.value = true;
    error.value = null;
    try {
      if (selected.version) await referenceApi.deleteAnalysis(selected.version.id);
      else await referenceApi.deleteAnalyses(selected.videoId);
    } catch (cause) {
      if (active()) { error.value = errorMessage(cause); busy.value = false; }
      return;
    }
    if (!active()) return;
    reset();
    onDeleted(selected);
  }
  watch(scopeKey, reset, { flush: "sync" });
  onDeactivated(reset);
  onScopeDispose(() => { disposed = true; reset(); });
  return { target, busy, error, open, close, confirm };
}
