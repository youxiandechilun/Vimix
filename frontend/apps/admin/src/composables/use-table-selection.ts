import { computed, shallowRef, watch } from "vue";
import type { TableInstance } from "element-plus";

/** 选择范围仅限当前表格；查询、翻页或刷新替换数据时清空选择。 */
export function useTableSelection<T>(rows: () => readonly T[]) {
  const tableRef = shallowRef<TableInstance>();
  const selectedRows = shallowRef<readonly T[]>([]);
  const selectedCount = computed(() => selectedRows.value.length);

  function onSelectionChange(next: T[]): void { selectedRows.value = next; }
  function clearSelection(): void {
    selectedRows.value = [];
    tableRef.value?.clearSelection();
  }

  watch(rows, clearSelection, { flush: "post" });
  return { tableRef, selectedCount, onSelectionChange, clearSelection };
}
