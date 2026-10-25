import { onScopeDispose, ref, watch, type Ref } from "vue";

interface CanvasEntryOptions {
  projectId: Readonly<Ref<number | null>>;
  ownerId: Readonly<Ref<number | null>>;
  path: Readonly<Ref<string>>;
  blocked: Readonly<Ref<boolean>>;
  token: () => string | null;
  ensureProject: () => Promise<number>;
  openCreatedProject: (id: number, current: () => boolean) => Promise<boolean>;
  isAtProject: (id: number) => boolean;
  navigate: (id: number) => Promise<unknown>;
  onError: (cause: unknown) => void;
}

/** 新建会话后交接到该会话的画布；旧页面、账号或凭据的迟到请求不能导航。 */
export function useWorkbenchCanvasEntry(options: CanvasEntryOptions) {
  const busy = ref(false);
  let generation = 0;
  let active = true;
  watch([options.path, options.ownerId], () => { generation++; busy.value = false; }, { flush: "sync" });
  onScopeDispose(() => { active = false; generation++; busy.value = false; });

  async function open(): Promise<void> {
    if (busy.value || options.blocked.value) return;
    const expected = generation;
    const ownerId = options.ownerId.value;
    const path = options.path.value;
    const token = options.token();
    const sameOwner = () => ownerId !== null && options.ownerId.value === ownerId && options.token() === token;
    const current = () => active && generation === expected && sameOwner() && options.path.value === path;
    const isNew = options.projectId.value === null;
    busy.value = true;
    try {
      const id = await options.ensureProject();
      if (!current()) return;
      if (isNew) {
        // openCreatedProject 在替换前核对 current。替换会卸载本实例；此后只接受明确交接的项目路径。
        if (!await options.openCreatedProject(id, current) || !sameOwner() || !options.isAtProject(id)) return;
      } else if (!current()) return;
      await options.navigate(id);
    } catch (cause) {
      if (current()) options.onError(cause);
    } finally {
      if (generation === expected) busy.value = false;
    }
  }

  return { busy, open };
}
