<script setup lang="ts">
import { computed, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { Creator } from "@/types/content";

const props = defineProps<{ open: boolean; creators: Creator[]; hiddenCreatorIds: number[]; loading: boolean }>();
const emit = defineEmits<{ close: []; change: [id: number, visible: boolean]; all: [visible: boolean] }>();
const keyword = ref("");
const hidden = computed(() => new Set(props.hiddenCreatorIds));
const visibleCount = computed(() => props.creators.filter((c) => !hidden.value.has(c.id)).length);
const filtered = computed(() => {
  const query = keyword.value.trim().toLocaleLowerCase();
  return props.creators.filter((c) => !query || c.nickname.toLocaleLowerCase().includes(query));
});
watch(() => props.open, (open) => { if (open) keyword.value = ""; });

function change(id: number, event: Event): void {
  emit("change", id, (event.target as HTMLInputElement).checked);
}
</script>

<template>
  <ModalDialog :open="open" title="选择显示的博主" :width="440" @close="emit('close')">
    <p class="intro muted">勾选要在工作台侧栏显示的博主。</p>
    <label class="search">
      <VIcon name="search" :size="17" />
      <input v-model="keyword" placeholder="搜索博主昵称" aria-label="搜索要显示的博主" />
    </label>
    <div class="toolbar">
      <span class="muted" role="status">已显示 {{ visibleCount }} / {{ creators.length }}</span>
      <div class="row">
        <button type="button" class="btn ghost sm" :disabled="loading || !creators.length || visibleCount === creators.length" @click="emit('all', true)">全部显示</button>
        <button type="button" class="btn ghost sm" :disabled="loading || !visibleCount" @click="emit('all', false)">全部隐藏</button>
      </div>
    </div>
    <div class="choices">
      <p v-if="loading" class="placeholder muted" role="status">正在加载博主…</p>
      <p v-else-if="!creators.length" class="placeholder muted">还没有博主，可通过侧栏的“＋”添加。</p>
      <p v-else-if="!filtered.length" class="placeholder muted">没有找到匹配的博主</p>
      <label v-for="c in filtered" :key="c.id" class="choice" :class="{ selected: !hidden.has(c.id) }">
        <input type="checkbox" :checked="!hidden.has(c.id)" :aria-label="`显示 ${c.nickname}`" @change="change(c.id, $event)" />
        <UserAvatar :src="c.avatarUrl" :name="c.nickname" :size="36" />
        <span class="grow ellipsis" :title="c.nickname">{{ c.nickname }}</span>
        <span class="state" :class="{ muted: hidden.has(c.id) }">{{ hidden.has(c.id) ? '已隐藏' : '显示中' }}</span>
      </label>
    </div>
    <template #footer><button type="button" class="btn primary" @click="emit('close')">完成</button></template>
  </ModalDialog>
</template>

<style scoped>
.intro { margin: 0 0 14px; line-height: 1.6; }
.search { display: flex; align-items: center; gap: 8px; height: 40px; padding: 0 12px; border: 1px solid var(--border); border-radius: 8px; color: var(--muted); }
.search:focus-within { border-color: var(--accent); }
.search input { width: 100%; min-width: 0; border: 0; outline: none; background: none; font-size: 14px; }
.toolbar { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; margin: 10px 0 6px; font-size: 13px; }
.toolbar .row { gap: 0; }
.choices { display: flex; flex-direction: column; gap: 6px; max-height: min(360px, 42vh); overflow-y: auto; padding: 2px; }
.choice { display: flex; align-items: center; gap: 10px; min-height: 60px; flex: none; padding: 10px; border-radius: 10px; cursor: pointer; }
.choice:hover { background: var(--surface-soft); }
.choice.selected { background: var(--bg-mint); }
.choice input { width: 16px; height: 16px; flex: none; margin: 0 2px 0 0; accent-color: var(--primary); }
.choice .grow { font-weight: 600; }
.state { flex: none; font-size: 12px; color: var(--primary-text); }
.state.muted { color: var(--muted); }
.placeholder { margin: 0; padding: 24px 8px; text-align: center; line-height: 1.6; }
</style>
