<script setup lang="ts">
import { computed, ref } from "vue";
import { ElMessageBox } from "element-plus";
import SmsFieldEditor from "./SmsFieldEditor.vue";
import { defaultSmsFields, readSmsTemplate, smsBody, smsGatewayBase, smsGatewayUrl, smsHeaders, validateSmsFields } from "./sms-template";
import type { SmsField } from "./sms-template";

const props = defineProps<{ method: string; contentType: string; body: string; headers: string; url: string; disabled?: boolean }>();
const emit = defineEmits<{ "update:method": [value: string]; "update:contentType": [value: string]; "update:body": [value: string]; "update:headers": [value: string]; "update:url": [value: string]; replaced: [] }>();
const initial = readSmsTemplate(props.method, props.contentType, props.body, props.headers, props.url);
const locked = ref(!initial.supported);
const fields = ref<SmsField[]>(initial.fields);
const headers = ref<SmsField[]>(initial.headers);
const queryFields = ref<SmsField[]>(initial.queryFields);
const fieldError = computed(() => validateSmsFields(fields.value));
const headerError = computed(() => validateSmsFields(headers.value, true));
const queryError = computed(() => validateSmsFields(queryFields.value));
function updateFields(value: SmsField[]): void { fields.value = value; emit("update:body", smsBody(value, props.contentType)); }
function updateHeaders(value: SmsField[]): void { headers.value = value; emit("update:headers", smsHeaders(value)); }
function updateQuery(value: SmsField[]): void { queryFields.value = value; emit("update:url", smsGatewayUrl(props.url, value)); }
function updateFormat(value: string): void { emit("update:contentType", value); emit("update:body", smsBody(fields.value, value)); }
async function replace(): Promise<void> {
  try { await ElMessageBox.confirm("原有自定义发送模板和请求头将替换为标准参数，动态地址参数也会清除。短信签名、服务凭据和成功标识将保留。", "替换当前连接设置", { confirmButtonText: "替换为标准参数", cancelButtonText: "保留当前配置", type: "warning" }); }
  catch { return; }
  fields.value = defaultSmsFields(); headers.value = []; queryFields.value = []; locked.value = false;
  emit("update:method", "POST"); emit("update:contentType", "JSON"); emit("update:body", smsBody(fields.value, "JSON")); emit("update:headers", "");
  const base = smsGatewayBase(props.url);
  emit("update:url", /[{}]/.test(base) ? "" : base);
  emit("replaced");
}
defineExpose({ validate: (): boolean => locked.value || (props.method === "GET" || props.contentType === "NONE" || !fieldError.value) && !headerError.value && !queryError.value });
</script>

<template>
  <template v-if="locked">
    <el-alert title="当前自定义连接配置已保留" type="info" :closable="false" show-icon description="现有模板包含嵌套数据、混合文字或其他自定义规则。为避免改变发送行为，这些内容保持只读；仍可修改短信签名、服务凭据和成功标识。" />
    <el-button :disabled="disabled" @click="replace">替换为标准参数</el-button>
  </template>
  <template v-else>
    <div class="form-grid">
      <el-form-item label="发送方式"><el-select :model-value="method" :disabled="disabled" @update:model-value="emit('update:method', String($event))"><el-option value="POST" label="提交发送" /><el-option value="GET" label="地址请求发送" /></el-select></el-form-item>
      <el-form-item label="参数格式"><el-select :model-value="contentType" :disabled="disabled" @update:model-value="updateFormat(String($event))"><el-option value="JSON" label="结构化参数" /><el-option value="FORM" label="表单参数" /><el-option value="NONE" label="无需请求内容" /></el-select></el-form-item>
    </div>
    <h4>地址参数</h4><SmsFieldEditor :fields="queryFields" :disabled="disabled" @change="updateQuery" /><el-text v-if="queryError" type="danger" tag="p" role="alert">{{ queryError }}</el-text>
    <div v-if="method !== 'GET' && contentType !== 'NONE'">
    <h4>发送参数</h4><p class="form-hint">通过中文用途选择发送格式和内容。新的自定义连接需由维护人员预先配置，已有自定义参数会原样保留。</p>
      <el-button v-if="fields.length === 0" plain :disabled="disabled" @click="updateFields(defaultSmsFields())">使用手机号、验证码和签名参数</el-button>
      <SmsFieldEditor :fields="fields" :disabled="disabled" @change="updateFields" /><el-text v-if="fieldError" type="danger" tag="p" role="alert">{{ fieldError }}</el-text>
    </div>
    <h4>访问验证</h4><SmsFieldEditor :fields="headers" headers :disabled="disabled" @change="updateHeaders" /><el-text v-if="headerError" type="danger" tag="p" role="alert">{{ headerError }}</el-text>
  </template>
</template>
