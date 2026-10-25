<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import { ruleApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import ModalDialog from "@/components/common/ModalDialog.vue";
import type { RuleView } from "@/types/content";

const props = defineProps<{ rule: RuleView | null }>();
const emit = defineEmits<{ close: []; saved: [rule: RuleView] }>();
const name = ref("");
const error = ref("");
const saving = ref(false);
let generation = 0;
watch(() => props.rule?.rule.id, () => {
  generation++; saving.value = false;
  name.value = props.rule?.rule.seriesName ?? ""; error.value = "";
}, { immediate: true });
onBeforeUnmount(() => { generation++; });
function close(): void { if (!saving.value) emit("close"); }
async function save(): Promise<void> {
  if (!props.rule || saving.value) return;
  const target = props.rule;
  const request = generation;
  const trimmed = name.value.trim();
  if (!trimmed || trimmed.length > 64) { error.value = "请输入 1—64 个字的规则名称"; return; }
  if (trimmed === target.rule.seriesName) { emit("close"); return; }
  saving.value = true; error.value = "";
  const isCurrent = () => request === generation && props.rule?.rule.id === target.rule.id;
  try {
    const saved = await ruleApi.rename(target.rule.id, trimmed);
    if (isCurrent()) emit("saved", saved);
  } catch (cause) { if (isCurrent()) error.value = errorMessage(cause); }
  finally { if (isCurrent()) saving.value = false; }
}
</script>

<template>
  <ModalDialog :open="Boolean(rule)" title="重命名规则" :width="420" @close="close">
    <form class="rename-form" :aria-busy="saving" @submit.prevent="save">
      <label for="rule-name">规则名称</label>
      <input id="rule-name" v-model="name" class="input" maxlength="64" autocomplete="off" :disabled="saving" :aria-invalid="Boolean(error)" :aria-describedby="error ? 'rule-name-error' : undefined" />
      <p v-if="error" id="rule-name-error" class="rename-error" role="alert">{{ error }}</p>
    </form>
    <template #footer><button type="button" class="btn" :disabled="saving" @click="close">取消</button><button type="button" class="btn primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存' }}</button></template>
  </ModalDialog>
</template>

<style scoped>
.rename-form { display: grid; gap: 8px; padding-top: 8px; }
.rename-form label { font-size: 13px; }
.rename-error { margin: 0; color: var(--danger); font-size: 12px; line-height: 1.7; }
</style>
