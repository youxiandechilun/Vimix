<script setup lang="ts">
import AuthHero from "./AuthHero.vue";
import PageTransition from "@/components/common/PageTransition.vue";

/**
 * 登录／注册／找回密码共用外壳：左侧主视觉只渲染一次、位置固定；右侧卡片位固定，
 * 子页面在同一位置淡入切换，避免切换时整体布局跳动。
 */
</script>

<template>
  <div class="auth">
    <AuthHero />
    <div class="slot">
      <RouterView v-slot="{ Component, route }">
        <PageTransition appear><component :is="Component" :key="route.path" /></PageTransition>
      </RouterView>
    </div>
    <div class="legal muted"><span>用户协议</span><span>|</span><span>隐私政策</span></div>
  </div>
</template>

<style scoped>
.auth { position: relative; height: 100%; display: flex; align-items: flex-start; overflow: hidden;
  background: radial-gradient(1200px 700px at 80% 0%, #e3f5ea 0%, transparent 60%), linear-gradient(160deg, #f7fcf9 0%, #eef8f2 100%); }
.slot { position: relative; width: 556px; flex: none; margin: 130px 114px 0 0; isolation: isolate; }
.legal { position: absolute; bottom: 28px; left: 0; right: 0; display: flex; justify-content: center; gap: 22px; font-size: 15px; pointer-events: none; }
</style>
