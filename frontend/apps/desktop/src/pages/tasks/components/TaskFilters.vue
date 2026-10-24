<script setup lang="ts">
import { computed, reactive, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { TASK_STATUSES, TASK_TYPES } from "../task-display";
import { emptyTaskFilters, validDate, type TaskFilters } from "../task-filter";

const props = defineProps<{ value: TaskFilters; creators: { id: number; nickname: string }[]; creatorsLoading: boolean }>();
const emit = defineEmits<{ apply: [filters: TaskFilters] }>();
const draft = reactive<TaskFilters>({ ...props.value });
watch(() => props.value, value => Object.assign(draft, value));
const dateError = computed(() => {
  if ((draft.startDate && !validDate(draft.startDate)) || (draft.endDate && !validDate(draft.endDate))) return "请输入有效日期";
  if (draft.endDate >= "9999-12-31") return "结束日期须早于 9999 年 12 月 31 日";
  return draft.startDate && draft.endDate && draft.startDate > draft.endDate ? "结束日期不能早于开始日期" : "";
});
const missingCreator = computed(() => draft.creatorId !== null && !props.creators.some(creator => creator.id === draft.creatorId));
function apply(): void { if (!dateError.value) emit("apply", { ...draft, keyword: draft.keyword.trim() }); }
function reset(): void { Object.assign(draft, emptyTaskFilters()); emit("apply", { ...draft }); }
</script>

<template>
  <form class="task-filters" aria-label="任务筛选" @submit.prevent="apply">
    <div class="fields">
      <label class="keyword">关键词<input v-model="draft.keyword" class="input" type="search" placeholder="任务名称" maxlength="200" /></label>
      <label>任务类型<select v-model="draft.type" class="input"><option value="">全部类型</option>
        <option v-for="(label, value) in TASK_TYPES" :key="value" :value="value">{{ label }}</option>
        <option v-if="draft.type && !TASK_TYPES[draft.type]" :value="draft.type">其他任务（{{ draft.type }}）</option>
      </select></label>
      <label>状态<select v-model="draft.status" class="input"><option value="">全部状态</option>
        <option v-for="(label, value) in TASK_STATUSES" :key="value" :value="value">{{ label }}</option>
        <option v-if="draft.status && !TASK_STATUSES[draft.status]" :value="draft.status">其他状态（{{ draft.status }}）</option>
      </select></label>
      <label>博主<select v-model="draft.creatorId" class="input" :disabled="creatorsLoading"><option :value="null">{{ creatorsLoading ? "加载中…" : "全部博主" }}</option>
        <option v-for="creator in creators" :key="creator.id" :value="creator.id">{{ creator.nickname }}</option>
        <option v-if="missingCreator" :value="draft.creatorId">博主 #{{ draft.creatorId }}</option>
      </select></label>
      <div class="dates"><span>创建日期（北京时间）</span><label class="sr-only" for="task-start-date">开始日期（北京时间）</label>
        <input id="task-start-date" v-model="draft.startDate" type="date" class="input" min="1000-01-01" :max="draft.endDate || '9999-12-31'" />
        <span class="date-to">至</span><label class="sr-only" for="task-end-date">结束日期（北京时间）</label>
        <input id="task-end-date" v-model="draft.endDate" type="date" class="input" :min="draft.startDate || '1000-01-01'" max="9999-12-30" />
      </div>
    </div>
    <div class="filter-actions"><button type="submit" class="btn primary" :disabled="!!dateError"><VIcon name="search" :size="16" />查询</button>
      <button type="button" class="btn" @click="reset"><VIcon name="refresh" :size="16" />重置</button>
      <span v-if="dateError" class="date-error" role="status">{{ dateError }}</span>
    </div>
  </form>
</template>

<style scoped>
.task-filters { border: 1px solid var(--border); border-radius: 12px; padding: 18px; background: var(--surface); }
.fields { display: flex; align-items: center; flex-wrap: wrap; gap: 14px 16px; }
label, .dates { display: flex; align-items: center; gap: 10px; color: var(--text-2); font-size: 13px; white-space: nowrap; }
.input { width: 118px; height: 36px; padding: 0 10px; border-radius: 7px; font-size: 13px; }
.keyword .input { width: 166px; }
.dates { flex-wrap: wrap; gap: 8px; }
.dates .input { width: 122px; }
.date-to { color: var(--muted); }
.filter-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-top: 14px; }
.filter-actions .btn { height: 34px; font-size: 13px; }
.date-error { color: var(--danger); font-size: 13px; }
.sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
@media (max-width: 700px) { .fields > label { flex: 1 1 200px; justify-content: space-between; } .fields > label .input { width: 70%; } .dates { width: 100%; } }
</style>
