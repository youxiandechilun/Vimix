<script setup lang="ts">
import { computed } from "vue";
import { blankModel, kindLabels, protocols } from "../types";
import type { ModelKind, ModelRow } from "../types";
import { applyProtocolCapabilities, protocolLabels } from '../protocol-capabilities';
const model = defineModel<ModelRow>({ required: true });
defineProps<{ locked?: boolean }>();
const allowedProtocols = computed(() => protocols[model.value.kind].filter(value => !value.startsWith('dev-')));
const inputTypes = computed({ get: () => model.value.inputTypes?.split(',') ?? [], set: (value: string[]) => { model.value.inputTypes = value.join(','); } });
const reasoning = computed({ get: () => model.value.reasoningEfforts?.split(',') ?? [], set: (value: string[]) => { model.value.reasoningEfforts = value.join(',') || null; } });
const reasoningOptions = [{ value: 'none', label: '关闭思考' }, { value: 'minimal', label: '最少思考' }, { value: 'low', label: '轻度思考' }, { value: 'medium', label: '标准思考' }, { value: 'high', label: '深度思考' }, { value: 'xhigh', label: '更深思考' }, { value: 'max', label: '最大思考' }];
function changeProtocol(protocol: string): void { model.value = applyProtocolCapabilities({ ...model.value, protocol }); }
function changeKind(kind: ModelKind): void {
  const current = model.value;
  model.value = { ...blankModel(kind), displayName: current.displayName, modelId: current.modelId,
    inputTypes: kind === 'TEXT' ? 'text' : kind === 'TRANSCRIPTION' ? 'audio' : null, maxDurationSeconds: null, enabled: current.enabled };
}
</script>
<template>
  <div class="form-grid">
    <el-form-item label="模型类型"><el-select :model-value="model.kind" :disabled="locked" @change="changeKind"><el-option v-for="(label, kind) in kindLabels" :key="kind" :value="kind" :label="label" /></el-select></el-form-item>
    <el-form-item label="调用协议"><el-select :model-value="model.protocol" :disabled="locked" @change="changeProtocol"><el-option v-for="protocol in allowedProtocols" :key="protocol" :value="protocol" :label="protocolLabels[protocol] ?? protocol" /></el-select></el-form-item>
    <template v-if="model.kind === 'TEXT'">
      <el-form-item label="上下文窗口（Token）"><el-input-number v-model="model.contextWindow" :disabled="locked" :min="512" :max="10000000" :precision="0" placeholder="按服务商实际能力填写" /></el-form-item>
      <el-form-item label="最大输出（Token）"><el-input-number v-model="model.maxOutputTokens" :disabled="locked" :min="64" :max="1000000" :precision="0" placeholder="按服务商实际能力填写" /></el-form-item>
      <el-form-item label="允许识别图片"><el-switch v-model="model.acceptsImages" :disabled="locked" /></el-form-item>
      <el-form-item label="支持的思考参数"><el-select v-model="reasoning" :disabled="locked" multiple clearable placeholder="留空使用服务商默认"><el-option v-for="option in reasoningOptions" :key="option.value" :value="option.value" :label="`${option.label}（${option.value}）`" /></el-select></el-form-item>
    </template>
    <el-form-item v-else-if="model.kind === 'TRANSCRIPTION'" label="最长音频时长（秒）"><el-input-number v-model="model.maxDurationSeconds" :disabled="locked" :min="1" :max="900" :precision="0" /></el-form-item>
    <template v-else>
      <el-form-item label="可接收的内容"><el-select v-model="inputTypes" multiple :disabled="locked || model.protocol === 'yuanai-video'"><el-option value="text" label="文字" /><el-option value="image" label="图片" /><el-option value="video" label="视频" /><el-option value="audio" label="音频" /></el-select></el-form-item>
      <el-form-item v-if="model.kind === 'VIDEO'" label="最长视频时长（秒）"><el-input-number v-model="model.maxDurationSeconds" :min="1" :precision="0" :disabled="locked || model.protocol === 'yuanai-video'" /></el-form-item>
      <el-form-item label="允许取消生成"><el-switch v-model="model.supportsCancel" :disabled="locked || model.protocol === 'yuanai-video'" /></el-form-item>
      <p v-if="model.protocol === 'yuanai-video'" class="form-hint form-field-wide">按 YuanAI 上游接口生成，支持文生视频和图生视频，时长 1—6 秒，分辨率固定为 480p。未接入视频输入或取消任务。</p>
    </template>
  </div>
</template>
