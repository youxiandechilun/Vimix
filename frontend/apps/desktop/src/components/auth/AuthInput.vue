<script setup lang="ts">
import { ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";

/** 带图标的认证输入框；密码类型可切换显示。 */
const props = withDefaults(defineProps<{ modelValue: string; icon: string; placeholder: string; type?: string; label: string;
  autocomplete?: string; hint?: string; error?: string | null }>(), { type: "text", autocomplete: "off", hint: "", error: null });
const emit = defineEmits<{ "update:modelValue": [value: string] }>();
const reveal = ref(false);
const id = `f-${Math.random().toString(36).slice(2, 9)}`;
</script>

<template>
  <div class="wrap">
    <label :for="id" class="sr-only">{{ label }}</label>
    <div class="box" :class="{ invalid: error }">
      <VIcon :name="icon" :size="20" />
      <input :id="id" :type="type === 'password' && !reveal ? 'password' : type === 'password' ? 'text' : type"
             :value="props.modelValue" :placeholder="placeholder" :autocomplete="autocomplete"
             :aria-invalid="Boolean(error)" @input="emit('update:modelValue', ($event.target as HTMLInputElement).value)" />
      <button v-if="type === 'password'" type="button" class="eye" :aria-label="reveal ? '隐藏密码' : '显示密码'" @click="reveal = !reveal">
        <VIcon :name="reveal ? 'eye' : 'eye-off'" :size="20" />
      </button>
      <slot name="suffix" />
    </div>
    <div v-if="error" class="err" role="alert">{{ error }}</div>
    <div v-else-if="hint" class="hint">{{ hint }}</div>
  </div>
</template>

<style scoped>
.wrap { display: flex; flex-direction: column; gap: 6px; }
.box { display: flex; align-items: center; gap: 12px; height: 56px; padding: 0 16px 0 20px; border: 1px solid var(--border);
  border-radius: 10px; background: var(--surface); color: var(--text-2); transition: border-color .15s, box-shadow .15s; }
.box:focus-within { border-color: var(--accent); box-shadow: 0 0 0 3px var(--focus-ring); }
.box.invalid { border-color: var(--danger); }
input { flex: 1; min-width: 0; border: 0; outline: none; background: transparent; font-size: 16px; color: var(--text); }
input::placeholder { color: var(--faint); }
.eye { border: 0; background: none; color: var(--muted); display: grid; place-items: center; padding: 4px; }
.err { color: var(--danger); font-size: 13px; }
.hint { color: var(--muted); font-size: 13px; }
</style>
