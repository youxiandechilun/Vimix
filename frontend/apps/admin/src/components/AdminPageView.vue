<script setup lang="ts">
import { ref } from "vue";
import type { RouteLocationNormalizedLoaded } from "vue-router";

const props = withDefaults(defineProps<{ topLevel?: boolean }>(), { topLevel: false });
const stage = ref<HTMLElement>();
const retainedHeight = ref<string>();
function viewKey(route: RouteLocationNormalizedLoaded): string {
  // 顶层仅在登录页和后台外壳间切换；子页以路径为键，查询参数不会重建页面。
  return props.topLevel ? route.matched[0]?.path ?? route.path : route.path;
}
function retainHeight(): void {
  if (stage.value) retainedHeight.value = `${stage.value.getBoundingClientRect().height}px`;
}
function releaseHeight(): void { retainedHeight.value = undefined; }
</script>

<template>
  <div ref="stage" class="admin-view-stage" :style="{ minHeight: retainedHeight }">
    <RouterView v-slot="{ Component, route }">
      <Transition name="admin-fade" mode="out-in" appear @before-leave="retainHeight" @after-enter="releaseHeight">
        <component :is="Component" :key="viewKey(route)" />
      </Transition>
    </RouterView>
  </div>
</template>
