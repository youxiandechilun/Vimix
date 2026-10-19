<script setup lang="ts">
import { computed, ref, useId, watch } from "vue";
import type { InputInstance } from "element-plus";
import { paginationState, parsePageJump } from "./pagination-state";
import { usePaginationCorrection } from "./use-pagination-correction";

const props = withDefaults(defineProps<{
  currentPage: number;
  total: number;
  pageSize: number;
  disabled?: boolean;
}>(), { disabled: false });
const emit = defineEmits<{
  "update:currentPage": [page: number];
  "update:pageSize": [pageSize: number];
  "current-change": [page: number];
  "size-change": [pageSize: number];
}>();
const pageSizes = [10, 20, 50, 100] as const;
const state = computed(() => paginationState(props.total, props.pageSize, props.currentPage));
const inactive = computed(() => props.disabled || state.value.totalPages === 0);
const totalText = computed(() => (Number.isSafeInteger(props.total) && props.total >= 0 ? props.total : 0).toLocaleString("zh-CN"));
const inputId = `pagination-jump-${useId()}`;
const inputRef = ref<InputInstance>();
const jumpInput = ref(String(state.value.currentPage));
const jumpError = ref("");

function changePage(page: number): void {
  jumpError.value = "";
  emit("update:currentPage", page);
  emit("current-change", page);
}

usePaginationCorrection(() => props, changePage);

watch(() => [props.currentPage, state.value.totalPages] as const, () => {
  jumpInput.value = String(state.value.currentPage);
  jumpError.value = "";
});

function navigate(page: number): void {
  if (inactive.value || !Number.isSafeInteger(page) || page < 1 || page > state.value.totalPages || page === props.currentPage) return;
  changePage(page);
}

function changePageSize(value: unknown): void {
  if (props.disabled || typeof value !== "number" || !pageSizes.some((size) => size === value) || value === props.pageSize) return;
  jumpError.value = "";
  // 先同步两项父状态，再由单独事件重新查询，避免第一页和条数分别触发请求。
  emit("update:currentPage", 1);
  emit("update:pageSize", value);
  emit("size-change", value);
}

function jump(): void {
  if (inactive.value) return;
  const result = parsePageJump(jumpInput.value, state.value.totalPages);
  if (!result.valid) {
    jumpError.value = result.message;
    inputRef.value?.focus();
    return;
  }
  jumpError.value = "";
  navigate(result.page);
}
</script>

<template>
  <nav class="admin-pagination" aria-label="表格分页" :aria-busy="disabled">
    <span class="pagination-total">共 {{ totalText }} 条</span>
    <el-select class="pagination-size" :model-value="pageSize" :disabled="disabled" aria-label="每页显示条数" @change="changePageSize">
      <el-option v-for="size in pageSizes" :key="size" :value="size" :label="`${size} 条/页`" />
    </el-select>
    <div class="pagination-navigation">
      <div class="pagination-edge">
        <el-button :disabled="inactive || !state.hasPrevious" @click="navigate(1)">首页</el-button>
        <el-button :disabled="inactive || !state.hasPrevious" @click="navigate(Math.max(1, state.currentPage - 1))">上一页</el-button>
      </div>
      <el-pagination class="pagination-numbers" background layout="pager" :current-page="state.currentPage" :total="total"
        :page-size="pageSize" :pager-count="5" :disabled="inactive" @update:current-page="navigate" />
      <div class="pagination-edge">
        <el-button :disabled="inactive || !state.hasNext" @click="navigate(state.currentPage + 1)">下一页</el-button>
        <el-button :disabled="inactive || !state.hasNext" @click="navigate(state.totalPages)">尾页</el-button>
      </div>
    </div>
    <form class="pagination-jump" @submit.prevent="jump">
      <label :for="inputId">前往</label>
      <el-input :id="inputId" ref="inputRef" v-model="jumpInput" class="pagination-page-input" inputmode="numeric" autocomplete="off"
        aria-label="跳转页码" :aria-invalid="Boolean(jumpError)" :aria-describedby="jumpError ? `${inputId}-error` : undefined"
        :disabled="inactive" @input="jumpError = ''" />
      <span>页</span>
      <el-button native-type="submit" :disabled="inactive">跳转</el-button>
    </form>
    <p v-if="jumpError" :id="`${inputId}-error`" class="pagination-error" role="alert">{{ jumpError }}</p>
  </nav>
</template>

<style scoped>
.admin-pagination { display: flex; align-items: center; justify-content: center; flex-wrap: wrap; gap: 12px 16px; width: 100%; min-width: 0; color: var(--el-text-color-regular); font-size: 14px; }
.pagination-total { white-space: nowrap; }
.pagination-size { width: 120px; flex-shrink: 0; }
.pagination-navigation, .pagination-edge, .pagination-jump { display: flex; align-items: center; justify-content: center; gap: 8px; min-width: 0; }
.pagination-navigation { flex-wrap: wrap; max-width: 100%; }
.pagination-edge, .pagination-jump { flex-shrink: 0; }
.pagination-edge :deep(.el-button + .el-button) { margin-inline-start: 0; }
.pagination-edge :deep(.el-button), .pagination-jump :deep(.el-button) { min-height: 32px; padding-inline: 12px; }
.pagination-numbers { max-width: 100%; padding: 0; }
.pagination-numbers :deep(.el-pager) { display: flex; flex-wrap: wrap; justify-content: center; gap: 4px; }
.pagination-numbers :deep(.el-pager li) { min-width: 32px; height: 32px; margin: 0; line-height: 32px; }
.pagination-numbers :deep(.el-pager li.is-active) { background: var(--el-color-primary); color: #fff; }
.pagination-page-input { width: 64px; }
.pagination-page-input :deep(.el-input__inner) { text-align: center; }
.pagination-error { flex-basis: 100%; margin: 0; color: var(--el-color-danger); text-align: center; overflow-wrap: anywhere; }
@media (max-width: 760px) {
  .pagination-navigation { flex-basis: 100%; }
}
@media (max-width: 560px) {
  .admin-pagination { gap: 12px; }
  .pagination-navigation { column-gap: 8px; row-gap: 10px; }
  .pagination-jump { flex-basis: 100%; }
  .pagination-edge :deep(.el-button), .pagination-jump :deep(.el-button) { min-height: 36px; }
}
</style>
