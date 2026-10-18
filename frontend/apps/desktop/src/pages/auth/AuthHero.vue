<script setup lang="ts">
import BrandMark from "@/components/common/BrandMark.vue";
import hero1 from "@/assets/hero-1.jpg";
import hero2 from "@/assets/hero-2.jpg";
import hero3 from "@/assets/hero-3.jpg";
</script>

<template>
  <div class="hero">
    <div class="brand-slot drag"><BrandMark /></div>
    <div class="copy">
      <h1>从参考，<br /><em>到你的下一条作品</em></h1>
      <p>用 AI 将灵感快速转化为高质量的视频内容，<br />让好创意更快被看见。</p>
    </div>
    <div class="cards" aria-hidden="true">
      <img :src="hero1" class="c1" alt="" />
      <img :src="hero2" class="c2" alt="" />
      <img :src="hero3" class="c3" alt="" />
    </div>
  </div>
</template>

<style scoped>
.hero { position: relative; flex: 1; min-width: 560px; padding: 0 0 0 130px; }
.brand-slot { position: absolute; top: 28px; left: 30px; right: 0; height: 60px; }
.copy { padding-top: 186px; }
h1 { margin: 0; font-size: 56px; line-height: 1.25; font-weight: 800; letter-spacing: 1px; }
h1 em { font-style: normal; color: var(--primary); }
p { margin: 22px 0 0; font-size: 21px; line-height: 1.6; color: var(--text-2); }
.cards { position: relative; margin-top: 40px; height: 400px; perspective: 1400px; }
.cards img { position: absolute; object-fit: cover; border-radius: 14px; box-shadow: 0 18px 40px rgba(23, 35, 29, 0.14); }
.c1 { left: 0; top: 28px; width: 204px; height: 346px; transform: rotateY(18deg); transform-origin: right center; }
.c2 { left: 218px; top: 0; width: 264px; height: 392px; }
.c3 { left: 496px; top: 28px; width: 196px; height: 330px; transform: rotateY(-18deg); transform-origin: left center; }
</style>
