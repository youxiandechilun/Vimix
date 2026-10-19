import { ref, type Ref } from "vue";

/** 提交标题后回到第一页；页码改变时由列表已有的分页监听发起查询。 */
export function useTitleSearch(page: Ref<number>, reload: () => void) {
  const draft = ref("");
  const keyword = ref("");

  function search(): void {
    keyword.value = draft.value.trim();
    if (page.value !== 1) page.value = 1;
    else reload();
  }

  function reset(): void { draft.value = ""; search(); }
  return { draft, keyword, search, reset };
}
