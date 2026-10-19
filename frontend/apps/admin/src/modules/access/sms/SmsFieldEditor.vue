<script setup lang="ts">
import { smsSources, smsValueLabels } from "./sms-template";
import type { SmsField } from "./sms-template";

const parameterNames = [
  { value: "mobile", label: "接收手机号（格式一）" }, { value: "phone", label: "接收手机号（格式二）" },
  { value: "code", label: "验证码" }, { value: "content", label: "短信正文" },
  { value: "signName", label: "短信签名（格式一）" }, { value: "sender", label: "短信签名（格式二）" },
  { value: "apiKey", label: "服务凭据（格式一）" }, { value: "secret", label: "服务凭据（格式二）" },
  { value: "templateId", label: "短信模板编号" }, { value: "templateCode", label: "短信模板名称" },
];
const headerNames = [{ value: "Authorization", label: "访问授权" }, { value: "X-API-Key", label: "接口密钥" }, { value: "X-Token", label: "访问令牌" }];
const props = defineProps<{ fields: SmsField[]; headers?: boolean; disabled?: boolean }>();
const emit = defineEmits<{ change: [fields: SmsField[]] }>();
function choices(item: SmsField): { value: string; label: string }[] {
  const options = props.headers ? headerNames : parameterNames;
  return options.some((option) => option.value === item.name) ? options : [...options, { value: item.name, label: props.headers ? "当前自定义验证方式" : "当前自定义参数" }];
}
function update(index: number, patch: Partial<SmsField>): void {
  emit("change", props.fields.map((item, current) => current === index ? { ...item, ...patch } : item));
}
function nextOption(): { value: string; label: string } | undefined {
  return (props.headers ? headerNames : parameterNames).find((item) => !props.fields.some((current) => current.name.toLowerCase() === item.value.toLowerCase()));
}
function add(): void {
  const option = nextOption();
  if (option) emit("change", [...props.fields, { name: option.value, source: props.headers ? option.value === "Authorization" ? "bearerSecret" : "secret" : "constant", constant: "" }]);
}
function updateSource(index: number, value: unknown): void {
  const source = smsSources.find((item) => item === value);
  if (source) update(index, { source });
}
</script>

<template>
  <div>
    <p v-if="fields.length === 0" class="form-hint">{{ headers ? '未附加请求头。需要鉴权时可添加服务凭据。' : '尚未添加发送参数。请按短信服务商的要求添加。' }}</p>
    <div v-for="(item, index) in fields" :key="index" class="form-grid">
      <el-form-item :label="headers ? `验证方式 ${index + 1}` : `参数用途 ${index + 1}`">
        <el-select :model-value="item.name" :disabled="disabled" placeholder="选择用途" @update:model-value="update(index, { name: String($event) })"><el-option v-for="option in choices(item)" :key="option.value" :value="option.value" :label="option.label" /></el-select>
      </el-form-item>
      <el-form-item :label="headers ? '请求头内容' : '参数内容'"><el-select :model-value="item.source" :disabled="disabled" @update:model-value="updateSource(index, $event)"><el-option v-for="(label, value) in smsValueLabels" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item v-if="item.source === 'constant'" label="固定文字" class="form-field-wide"><el-input :model-value="item.constant" :disabled="disabled" placeholder="填写固定发送的文字" @update:model-value="update(index, { constant: String($event) })" /></el-form-item>
      <div class="form-field-wide"><el-button link type="danger" :disabled="disabled" @click="emit('change', fields.filter((_, current) => current !== index))">移除{{ headers ? '请求头' : '参数' }} {{ index + 1 }}</el-button></div>
    </div>
    <el-button plain :disabled="disabled || !nextOption()" @click="add">{{ headers ? '添加访问验证' : '添加发送参数' }}</el-button>
  </div>
</template>
