<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import BrandMark from "@/components/common/BrandMark.vue";
import AuthHero from "./AuthHero.vue";

/**
 * 登录／注册／找回密码使用同一张 1586×992 画布。窗口改变时整体等比缩放，
 * 标题、图片、表单及页脚始终保持相对位置，长表单只在卡片区滚动。
 */
const STAGE_WIDTH = 1586;
const STAGE_HEIGHT = 992;
const viewport = ref<HTMLElement | null>(null);
const scale = ref(1);
const ready = ref(false);
const frameStyle = computed(() => ({ width: `${STAGE_WIDTH * scale.value}px`, height: `${STAGE_HEIGHT * scale.value}px` }));
const stageStyle = computed(() => ({ transform: `scale(${scale.value})` }));
let observer: ResizeObserver | null = null;

onMounted(() => {
  const element = viewport.value;
  if (!element) return;
  const fit = (): void => {
    if (!element.clientWidth || !element.clientHeight) return;
    scale.value = Math.min(element.clientWidth / STAGE_WIDTH, element.clientHeight / STAGE_HEIGHT);
    ready.value = true;
  };
  fit();
  observer = new ResizeObserver(fit);
  observer.observe(element);
});
onBeforeUnmount(() => observer?.disconnect());
</script>

<template>
  <div ref="viewport" class="auth">
    <div class="auth-frame" :class="{ ready }" :style="frameStyle">
      <div class="auth-stage" :style="stageStyle">
        <div class="brand-slot drag"><BrandMark /></div>
        <div class="auth-columns">
          <AuthHero />
          <div class="slot">
            <RouterView v-slot="{ Component, route }">
              <Transition name="auth-card" mode="out-in" appear><component :is="Component" :key="route.path" /></Transition>
            </RouterView>
          </div>
        </div>
        <div class="legal muted"><span>用户协议</span><span>|</span><span>隐私政策</span></div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.auth { position: relative; height: 100%; display: grid; place-items: center; overflow: hidden;
  background: radial-gradient(1200px 700px at 80% 0%, #e3f5ea 0%, transparent 60%), linear-gradient(160deg, #f7fcf9 0%, #eef8f2 100%); }
.auth-frame { position: relative; visibility: hidden; }
.auth-frame.ready { visibility: visible; }
.auth-stage { --auth-title-top: 194px; --auth-card-padding-top: 64px;
  position: relative; width: 1586px; height: 992px; transform-origin: top left; }
.brand-slot { position: absolute; top: 28px; left: 30px; right: 0; height: 60px; }
.auth-columns { position: absolute; left: 130px; top: var(--auth-title-top); display: grid; grid-template-columns: 700px 556px; gap: 86px; align-items: stretch; }
.slot { min-height: 0; max-height: calc(992px - var(--auth-title-top) - 92px); overflow: auto; isolation: isolate; display: flex; flex-direction: column; }
.slot :deep(.panel) { flex: 1; display: flex; flex-direction: column; }
.legal { position: absolute; bottom: 28px; left: 0; right: 0; display: flex; justify-content: center; gap: 22px; font-size: 15px; pointer-events: none; }
.auth-card-enter-active, .auth-card-leave-active { transition: opacity 160ms ease; }
.auth-card-enter-from, .auth-card-leave-to { opacity: 0; }
@media (prefers-reduced-motion: reduce) { .auth-card-enter-active, .auth-card-leave-active { transition: none; } }
</style>
