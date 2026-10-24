import { createRenderer, h, KeepAlive, nextTick, ref } from "vue";

/** 为包含 Vue 生命周期的组合式函数提供组件 setup 环境，不依赖浏览器 DOM。 */
export function mountComposable(context, setup) {
  return mountComposableHost(context, setup).state;
}

export function mountComposableHost(context, setup, cached = false) {
  const renderer = createRenderer({
    patchProp() {}, insert() {}, remove() {}, setText() {}, setElementText() {}, setScopeId() {},
    createElement: () => ({}), createText: () => ({}), createComment: () => ({}),
    parentNode: () => null, nextSibling: () => null,
  });
  const shown = ref(true);
  let state;
  const component = { setup() { state = setup(); return () => null; } };
  const app = renderer.createApp(cached
    ? { setup: () => () => h(KeepAlive, null, { default: () => shown.value ? h(component) : null }) }
    : component);
  app.mount({});
  let mounted = true;
  const unmount = () => { if (mounted) { mounted = false; app.unmount(); } };
  context.after(unmount);
  return { state, unmount, deactivate: async () => { shown.value = false; await nextTick(); },
    activate: async () => { shown.value = true; await nextTick(); } };
}
