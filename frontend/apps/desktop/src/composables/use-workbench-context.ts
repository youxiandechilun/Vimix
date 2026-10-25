import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, creatorApi, referenceApi, ruleApi } from "@/api/modules";
import type { Selection } from "@/types/content";

export interface ContextSource {
  itemType: Exclude<Selection["itemType"], "ASSET">;
  itemId: number;
  kind: string;
  name: string;
  loading: boolean;
  unavailable: boolean;
}
interface ContextOptions {
  selections: Readonly<Ref<Selection[]>>;
  ruleVersionId: Readonly<Ref<number | null>>;
  creatorId: Readonly<Ref<number | null>>;
  ownerId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
}
const labels = { REFERENCE: "参考视频", ANALYSIS: "视频文案", RULE: "创作规则", PROFILE: "人物／商品" };

/** 已选资料直接显示在输入区；只读名称，异步结果不能恢复已移除或其他账号的资料。 */
export function useWorkbenchContext(options: ContextOptions) {
  const names = ref(new Map<string, { name: string; unavailable: boolean }>());
  const chosen = computed(() => {
    const rows = options.selections.value.filter(row => row.itemType !== "ASSET");
    if (options.ruleVersionId.value && !rows.some(row => row.itemType === "RULE" && row.itemId === options.ruleVersionId.value)) {
      rows.push({ projectId: options.projectId.value ?? 0, itemType: "RULE", itemId: options.ruleVersionId.value });
    }
    return rows.filter((row, index) => rows.findIndex(other => other.itemType === row.itemType && other.itemId === row.itemId) === index);
  });
  const keyOf = (row: Selection) => `${row.itemType}:${row.itemId}`;
  const sources = computed<ContextSource[]>(() => options.ownerId.value === null ? [] : chosen.value.flatMap(row => {
    if (row.itemType === "ASSET") return [];
    const known = names.value.get(keyOf(row));
    return [{ itemType: row.itemType, itemId: row.itemId, kind: labels[row.itemType],
      name: known?.name ?? "正在读取名称…", loading: !known, unavailable: known?.unavailable ?? false }];
  }));
  let generation = 0;
  let active = true;
  let scope = "";

  async function nameOf(row: Selection, expected: number): Promise<string> {
    if (row.itemType === "REFERENCE") return (await referenceApi.get(row.itemId)).title;
    if (row.itemType === "ANALYSIS") {
      const analysis = await referenceApi.analysis(row.itemId);
      if (!active || expected !== generation) return "";
      const video = await referenceApi.get(analysis.row.referenceVideoId);
      return `${video.title} · v${analysis.row.versionNo}`;
    }
    if (row.itemType === "PROFILE") return (await assetApi.profile(row.itemId)).profile.name;
    const rules = options.creatorId.value ? await creatorApi.rules(options.creatorId.value) : await ruleApi.all();
    if (!active || expected !== generation) return "";
    const rule = rules.find(item => item.current?.id === row.itemId || item.versions.some(version => version.id === row.itemId));
    const version = rule?.versions.find(item => item.id === row.itemId) ?? (rule?.current?.id === row.itemId ? rule.current : null);
    if (rule && version) return `${rule.rule.seriesName} · v${version.versionNo}`;
    const detail = await ruleApi.version(row.itemId);
    return `已选规则 · v${detail.version.versionNo}`;
  }

  watch([chosen, options.ownerId, options.projectId, options.creatorId], async () => {
    const current = ++generation;
    const nextScope = `${options.ownerId.value}:${options.projectId.value}:${options.creatorId.value}`;
    if (nextScope !== scope) { scope = nextScope; names.value = new Map(); }
    if (options.ownerId.value === null) { names.value = new Map(); return; }
    const rows = chosen.value.filter(row => !names.value.has(keyOf(row)));
    let index = 0;
    await Promise.all(Array.from({ length: Math.min(4, rows.length) }, async () => {
      while (active && current === generation && index < rows.length) {
        const row = rows[index++];
        if (!row) return;
        let entry: { name: string; unavailable: boolean };
        try { entry = { name: (await nameOf(row, current)).trim() || "未命名资料", unavailable: false }; }
        catch { entry = { name: "资料暂不可读取", unavailable: true }; }
        if (active && current === generation) names.value = new Map(names.value).set(keyOf(row), entry);
      }
    }));
  }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { active = false; generation++; names.value = new Map(); });
  return { sources };
}
