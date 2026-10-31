<script setup lang="ts">
import { computed, ref, watch } from "vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { Creator, RuleView } from "@/types/content";

const props = defineProps<{
  creators: Creator[];
  rules: RuleView[];
  selectedRuleId: number | null;
  selectedCreatorId: number | null;
}>();
const emit = defineEmits<{
  selectCreator: [id: number];
  selectRule: [id: number];
  rename: [rule: RuleView];
  extract: [];
}>();
const expanded = ref(new Set<number>());
const groups = computed(() => {
  const grouped = new Map(props.creators.map(creator => [creator.id, { id: creator.id,
    name: creator.nickname, avatarUrl: creator.avatarUrl, rules: [] as RuleView[] }]));
  for (const rule of props.rules) {
    const sourceId = rule.rule.creatorId ?? 0;
    let group = grouped.get(sourceId);
    if (!group) {
      group = { id: sourceId, name: sourceId === 0 ? "独立参考视频" : "已移除的博主", avatarUrl: null, rules: [] };
      grouped.set(group.id, group);
    }
    group.rules.push(rule);
  }
  return [...grouped.values()];
});
watch(() => props.selectedCreatorId, id => {
  if (id !== null) expanded.value = new Set([...expanded.value, id]);
}, { immediate: true });
watch(() => props.selectedRuleId, id => {
  const creatorId = props.rules.find(rule => rule.rule.id === id)?.rule.creatorId;
  if (creatorId !== undefined) expanded.value = new Set([...expanded.value, creatorId ?? 0]);
});

function toggle(id: number): void {
  const next = new Set(expanded.value);
  if (next.has(id)) next.delete(id); else next.add(id);
  expanded.value = next;
  emit("selectCreator", id);
}

function move(event: KeyboardEvent): void {
  const target = event.currentTarget;
  if (!(target instanceof HTMLElement)) return;
  const tree = target.closest("[role=tree]");
  if (!tree) return;
  const rows = [...tree.querySelectorAll<HTMLElement>("[role=treeitem]")];
  const index = rows.indexOf(target);
  let next: HTMLElement | undefined;
  if (event.key === "ArrowDown") next = rows[index + 1];
  else if (event.key === "ArrowUp") next = rows[index - 1];
  else if (event.key === "Home") next = rows[0];
  else if (event.key === "End") next = rows.at(-1);
  else return;
  event.preventDefault();
  next?.focus();
}
function folderKey(event: KeyboardEvent, id: number): void {
  if (event.key === "ArrowRight" || event.key === "ArrowLeft") {
    event.preventDefault();
    const next = new Set(expanded.value);
    if (event.key === "ArrowRight") next.add(id); else next.delete(id);
    expanded.value = next;
  } else move(event);
}
function fileKey(event: KeyboardEvent, rule: RuleView): void {
  if (event.key === "F2") { event.preventDefault(); emit("rename", rule); }
  else if (event.key === "ArrowLeft") {
    event.preventDefault();
    const target = event.currentTarget;
    if (target instanceof HTMLElement) target.closest(".creator-group")?.querySelector<HTMLElement>(".creator-node")?.focus();
  } else move(event);
}
</script>

<template>
  <aside class="rule-tree card" aria-label="博主、参考视频与创作规则">
    <header class="tree-heading"><h2>创作规则</h2><button type="button" class="btn icon sm" aria-label="提炼新规则" title="提炼新规则" @click="emit('extract')"><VIcon name="plus" :size="16" /></button></header>
    <ul class="tree-list" role="tree" aria-label="按来源浏览创作规则">
      <li v-for="group in groups" :key="group.id" class="creator-group" role="none">
        <button type="button" class="tree-node creator-node" role="treeitem" :aria-expanded="expanded.has(group.id)" :aria-selected="selectedCreatorId === group.id" :class="{ active: selectedCreatorId === group.id }" :title="group.name" @click="toggle(group.id)" @keydown="folderKey($event, group.id)">
          <VIcon name="chevron-right" :size="13" class="expander" :class="{ expanded: expanded.has(group.id) }" />
          <VIcon v-if="group.id === 0" name="video" :size="22" /><UserAvatar v-else :src="group.avatarUrl" :name="group.name" :size="22" /><span class="node-name">{{ group.name }}</span><span class="rule-count">{{ group.rules.length }}</span>
        </button>
        <ul v-if="expanded.has(group.id)" class="rule-children" role="group" :aria-label="`${group.name}的规则`">
          <li v-for="item in group.rules" :key="item.rule.id" class="file-row" :class="{ selected: selectedRuleId === item.rule.id }" role="none">
            <button type="button" class="tree-node file-node" role="treeitem" :aria-selected="selectedRuleId === item.rule.id" :aria-current="selectedRuleId === item.rule.id ? 'page' : undefined" :title="`${item.rule.seriesName} · ${item.current ? '已采用' : '草案'}`" @click="emit('selectRule', item.rule.id)" @keydown="fileKey($event, item)">
              <VIcon name="file" :size="16" /><span class="node-name">{{ item.rule.seriesName }}</span><span class="rule-state">{{ item.current ? '已采用' : '待确认' }}</span>
            </button>
            <button type="button" class="rename-button" :aria-label="`重命名规则 ${item.rule.seriesName}`" title="重命名" @click="emit('rename', item)"><VIcon name="edit" :size="13" /></button>
          </li>
          <li v-if="!group.rules.length" class="tree-empty" role="none">暂无规则</li>
        </ul>
      </li>
    </ul>
    <p v-if="!groups.length" class="empty-tree">分析参考视频后，可在这里整理规则。</p>
  </aside>
</template>

<style scoped>
.rule-tree { min-height: 0; min-width: 0; overflow: auto; padding: 12px 8px; box-shadow: none; }
.tree-heading { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 0 8px 12px; }
.tree-heading h2 { margin: 0; font-size: 13px; font-weight: 600; }
.tree-list, .rule-children { list-style: none; padding: 0; margin: 0; }
.creator-group + .creator-group { margin-top: 4px; }
.tree-node { display: flex; align-items: center; gap: 7px; min-width: 0; border: 0; background: transparent; color: var(--text); text-align: left; font-size: 13px; border-radius: 6px; }
.creator-node { width: 100%; min-height: 38px; padding: 6px; font-weight: 500; }
.creator-node.active { color: var(--primary-text); }
.expander { color: var(--muted); transition: transform 150ms ease; }
.expander.expanded { transform: rotate(90deg); }
.node-name { flex: 1; min-width: 0; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.rule-count, .rule-state { flex: none; color: var(--muted); font-size: 11px; font-weight: 400; }
.rule-count { padding: 0 3px; }
.rule-children { margin-left: 18px; padding: 2px 0 4px 8px; border-left: 1px solid var(--border); }
.file-row { display: flex; align-items: center; min-width: 0; border-radius: 6px; }
.file-node { flex: 1; min-height: 36px; padding: 6px; }
.file-node > .v-icon { color: var(--muted); }
.file-row.selected { background: var(--primary-soft); }
.file-row.selected .file-node, .file-row.selected .file-node > .v-icon { color: var(--primary-text); }
.rename-button { display: grid; place-items: center; flex: none; width: 28px; height: 28px; margin-right: 2px; border: 0; border-radius: 5px; background: transparent; color: var(--muted); }
.creator-node:hover, .file-row:hover, .rename-button:hover { background: var(--surface-muted); }
.file-row.selected:hover { background: var(--primary-soft); }
button:focus-visible { outline: 2px solid var(--primary); outline-offset: -2px; }
.tree-empty, .empty-tree { margin: 0; padding: 8px; color: var(--muted); font-size: 12px; line-height: 1.7; }
@media (prefers-reduced-motion: reduce) { .expander { transition: none; } }
</style>
