<script setup lang="ts">
import { nextTick, onMounted, onScopeDispose, ref } from "vue";
import type { AdminDialogHandle } from "./admin-dialog";

defineOptions({ inheritAttrs: false });
const props = defineProps<{ title: string; width?: string; beforeClose?: () => void | Promise<void> }>();
const emit = defineEmits<{ closed: [] }>();
const visible = ref(false);
let isDisposed = false;
let hasShown = false;
let closing: Promise<void> | null = null;
let resolveClosed: (() => void) | null = null;
let afterClosed: (() => void) | undefined;

onMounted(async () => {
  // 先挂载隐藏态，下一帧通过 ElDialog 自身的 Transition 进入。
  await nextTick();
  if (!isDisposed && !closing) { hasShown = true; visible.value = true; }
});
onScopeDispose(() => { isDisposed = true; resolveClosed?.(); });

function closed(): void {
  const complete = afterClosed;
  afterClosed = undefined;
  if (!isDisposed) {
    if (complete) complete();
    else emit("closed");
  }
  resolveClosed?.();
  resolveClosed = null;
}
function close(completion?: () => void): Promise<void> {
  if (closing) return closing;
  afterClosed = completion;
  closing = new Promise<void>((resolve) => { resolveClosed = resolve; });
  visible.value = false;
  if (!hasShown) void nextTick(closed);
  return closing;
}
async function requestClose(): Promise<void> {
  if (props.beforeClose) await props.beforeClose();
  else await close();
}
defineExpose<AdminDialogHandle>({ close });
</script>

<template>
  <el-dialog v-bind="$attrs" v-model="visible" align-center :title="title" :width="width" :before-close="requestClose" :transition="{ name: 'admin-fade', duration: { enter: 180, leave: 120 } }" @closed="closed">
    <slot />
    <template v-if="$slots.footer" #footer><slot name="footer" /></template>
  </el-dialog>
</template>
