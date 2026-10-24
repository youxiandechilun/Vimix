<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { PAGE_SIZES } from "@/composables/usePageSize";

const props = withDefaults(defineProps<{
  modelValue: number;
  pageSize: number;
  total: number;
  loading?: boolean;
  label?: string;
}>(), { loading: false, label: "列表分页" });
const emit = defineEmits<{
  "update:modelValue": [page: number];
  "update:pageSize": [size: number];
}>();

const pageCount = computed(() => Math.max(1, Math.ceil(props.total / props.pageSize)));
const current = computed(() => Math.min(pageCount.value, Math.max(1, props.modelValue)));
const jumpPage = ref(String(current.value));
watch([current, pageCount], () => { jumpPage.value = String(current.value); });

// 保留首尾页与当前位置，页数较多时只显示一段连续页码。
const pages = computed(() => {
  const last = pageCount.value;
  if (last <= 7) return Array.from({ length: last }, (_, index) => index + 1);
  const start = current.value <= 4 ? 2 : current.value >= last - 3 ? last - 4 : current.value - 1;
  const end = current.value <= 4 ? 5 : current.value >= last - 3 ? last - 1 : current.value + 1;
  const result: (number | "before" | "after")[] = [1];
  if (start > 2) result.push("before");
  for (let page = start; page <= end; page++) result.push(page);
  if (end < last - 1) result.push("after");
  result.push(last);
  return result;
});

function go(page: number): void {
  if (props.loading || props.total === 0) return;
  const target = Math.min(pageCount.value, Math.max(1, page));
  jumpPage.value = String(target);
  if (target !== props.modelValue) emit("update:modelValue", target);
}

function jump(): void {
  const text = jumpPage.value.trim();
  if (!/^\d+$/.test(text)) { jumpPage.value = String(current.value); return; }
  go(Number(text));
}

function resize(event: Event): void {
  if (props.loading) return;
  const size = Number((event.target as HTMLSelectElement).value);
  if (PAGE_SIZES.some(option => option === size) && size !== props.pageSize) emit("update:pageSize", size);
}
</script>

<template>
  <nav class="collection-pagination" :aria-label="label" :aria-busy="loading">
    <div class="pagination-content">
    <div class="page-summary">
      <span class="total">共 {{ total.toLocaleString('zh-CN') }} 条</span>
      <label class="page-size"><span>每页条数</span>
        <select :value="pageSize" :aria-label="`${label}每页条数`" :disabled="loading" @change="resize">
          <option v-for="size in PAGE_SIZES" :key="size" :value="size">{{ size }} 条／页</option>
        </select>
      </label>
    </div>
    <div class="page-controls">
      <button type="button" class="page-button" :disabled="loading || current <= 1 || !total" @click="go(1)">首页</button>
      <button type="button" class="page-button" :disabled="loading || current <= 1 || !total" @click="go(current - 1)">上一页</button>
      <div class="page-numbers">
        <template v-for="item in pages" :key="item">
          <button v-if="typeof item === 'number'" type="button" class="page-button number" :class="{ active: item === current }"
                  :aria-label="`第 ${item} 页`" :aria-current="item === current ? 'page' : undefined" :disabled="loading || !total" @click="go(item)">{{ item }}</button>
          <span v-else class="page-gap" aria-hidden="true">…</span>
        </template>
      </div>
      <button type="button" class="page-button" :disabled="loading || current >= pageCount || !total" @click="go(current + 1)">下一页</button>
      <button type="button" class="page-button" :disabled="loading || current >= pageCount || !total" @click="go(pageCount)">尾页</button>
    </div>
    <form class="page-jump" @submit.prevent="jump">
      <label><span>前往</span><input v-model="jumpPage" type="text" inputmode="numeric" maxlength="8" autocomplete="off" aria-label="跳转页码" :disabled="loading || !total" /><span>页</span></label>
      <button type="submit" class="page-button" :disabled="loading || !total">跳转</button>
    </form>
    </div>
  </nav>
</template>

<style scoped>
.collection-pagination { flex: none; min-width: 0; padding-top: 12px; border-top: 1px solid var(--border); color: var(--text-2); font-size: 12px; font-variant-numeric: tabular-nums; container-type: inline-size; }
.pagination-content { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 10px 16px; }
.page-summary { display: flex; align-items: center; justify-content: center; flex: 0 0 100%; gap: 12px; }
.total { color: var(--muted); white-space: nowrap; }
.page-size { display: inline-flex; align-items: center; gap: 6px; white-space: nowrap; }
.page-size select, .page-jump input { height: 30px; border: 1px solid var(--border); border-radius: 7px; background: var(--surface); color: var(--text-2); font: inherit; }
.page-size select { width: 102px; padding: 0 8px; cursor: pointer; }
.page-controls { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 4px; }
.page-numbers { display: flex; align-items: center; gap: 4px; }
.page-button { display: inline-flex; align-items: center; justify-content: center; flex: none; height: 30px; padding: 0 9px; border: 1px solid var(--border); border-radius: 7px; background: var(--surface); color: var(--text-2); font: inherit; white-space: nowrap; transition: background .15s, border-color .15s, color .15s; }
.page-button:hover:not(:disabled) { background: var(--bg-mint); border-color: var(--border-strong); color: var(--primary-text); }
.page-button.number { min-width: 30px; padding: 0 5px; }
.page-button.active, .page-button.active:hover:not(:disabled) { border-color: var(--primary); background: var(--primary); color: var(--on-primary); font-weight: 600; }
.page-button:disabled, .page-size select:disabled, .page-jump input:disabled { opacity: .45; cursor: not-allowed; }
.page-gap { width: 24px; text-align: center; color: var(--muted); }
.page-jump, .page-jump label { display: inline-flex; align-items: center; gap: 6px; }
.page-jump { margin: 0; flex: none; }
.page-jump input { width: 44px; padding: 0 4px; text-align: center; }
@container (max-width: 840px) {
  .page-controls { flex-basis: 100%; }
  .page-jump { justify-content: center; }
}
@container (max-width: 480px) {
  .page-numbers { order: 1; flex-basis: 100%; justify-content: center; }
  .pagination-content { column-gap: 8px; }
  .page-summary { gap: 8px; }
  .page-size select { width: 94px; }
}
</style>
