import { onMounted, onScopeDispose, ref } from 'vue';

/** 窄屏表格整体横向滑动，避免固定操作列遮住主体内容。 */
export function useTableViewport() {
  const isNarrow = ref(false);
  let viewport: MediaQueryList | null = null;
  const update = (): void => { isNarrow.value = viewport?.matches ?? false; };
  onMounted(() => {
    viewport = window.matchMedia('(max-width: 560px)');
    update();
    viewport.addEventListener('change', update);
  });
  onScopeDispose(() => { viewport?.removeEventListener('change', update); });
  return { isNarrow };
}
