import { ref, watch, type Ref } from "vue";

interface ContextItem { itemType: string; itemId: number }
interface Options { ownerId: Readonly<Ref<number | null>>; projectId: Readonly<Ref<number | null>> }
const memory = new Map<string, string[]>();
const itemKey = (type: string, id: number) => `${type}:${id}`;
const storageKey = (owner: number, project: number) => `vimix.workbench.sent-context.v1.${owner}.${project}`;

function read(key: string): string[] {
  if (memory.has(key)) return memory.get(key)!;
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(key) ?? "[]");
    return Array.isArray(parsed) ? parsed.filter((item): item is string => typeof item === "string" && /^(ASSET|PROFILE|RULE|REFERENCE|ANALYSIS):[1-9]\d*$/.test(item)).slice(0, 5000) : [];
  } catch { return []; }
}
function write(key: string, values: string[]): void {
  memory.set(key, values);
  try { localStorage.setItem(key, JSON.stringify(values)); } catch { /* 本机存储不可用时，切换页面仍使用内存状态。 */ }
}

export function forgetProjectContext(owner: number, project: number): void {
  const key = storageKey(owner, project);
  memory.delete(key);
  try { localStorage.removeItem(key); } catch { /* 清掉当前进程的旧资料状态。 */ }
}

/** 输入框只展示待发送资料；项目选用本身保留，避免清空正在运行任务的输入。 */
export function useWorkbenchPendingContext(options: Options) {
  const consumed = ref(new Set<string>());
  let epoch = 0;
  const revisions = new Map<string, number>();
  watch([options.ownerId, options.projectId], ([owner, project]) => {
    epoch++;
    revisions.clear();
    consumed.value = new Set(owner !== null && project !== null ? read(storageKey(owner, project)) : []);
  }, { immediate: true, flush: "sync" });

  function pending(type: string, id: number): boolean { return !consumed.value.has(itemKey(type, id)); }
  function include(type: string, id: number): void {
    const key = itemKey(type, id);
    revisions.set(key, (revisions.get(key) ?? 0) + 1);
    const next = new Set(consumed.value);
    next.delete(key);
    consumed.value = next;
    const owner = options.ownerId.value, project = options.projectId.value;
    if (owner !== null && project !== null) write(storageKey(owner, project), [...next]);
  }
  function dismiss(type: string, id: number): void {
    const key = itemKey(type, id);
    revisions.set(key, (revisions.get(key) ?? 0) + 1);
    const next = new Set(consumed.value); next.add(key); consumed.value = next;
    const owner = options.ownerId.value, project = options.projectId.value;
    if (owner !== null && project !== null) write(storageKey(owner, project), [...next]);
  }
  function capture(items: ContextItem[]) {
    return { owner: options.ownerId.value, project: options.projectId.value, epoch,
      entries: items.filter(item => pending(item.itemType, item.itemId)).map(item => {
        const key = itemKey(item.itemType, item.itemId);
        return { key, revision: revisions.get(key) ?? 0 };
      }) };
  }
  function complete(snapshot: ReturnType<typeof capture>, targetProject: number): void {
    if (snapshot.epoch !== epoch || snapshot.owner === null || snapshot.owner !== options.ownerId.value
      || snapshot.project !== options.projectId.value) return;
    const next = new Set(consumed.value);
    for (const { key, revision } of snapshot.entries) if ((revisions.get(key) ?? 0) === revision) next.add(key);
    consumed.value = next;
    write(storageKey(snapshot.owner, targetProject), [...next]);
  }
  return { pending, include, dismiss, capture, complete };
}
