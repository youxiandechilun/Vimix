<script setup lang="ts">
import type { ModelKind } from '../types';
import { unitPriceLabels } from '../types';
import type { ImportPriceDraft } from './import-pricing';
defineProps<{ kind: ModelKind; enabled: boolean; retained?: boolean }>();
const price = defineModel<ImportPriceDraft>({ required: true });
</script>

<template>
  <div>
    <el-form-item label="独立价格"><el-checkbox v-model="price.configured">为这个模型配置价格</el-checkbox></el-form-item>
    <template v-if="price.configured">
      <div v-if="kind === 'TEXT'" class="form-grid">
        <el-form-item label="文字输入（积分／百万 Token）"><el-input-number v-model="price.rateUncachedInput" :min="0" :precision="12" placeholder="填写输入价格" /></el-form-item>
        <el-form-item label="文字输出（积分／百万 Token）"><el-input-number v-model="price.rateOutput" :min="0" :precision="12" placeholder="填写输出价格" /></el-form-item>
        <el-form-item label="缓存读取（积分／百万 Token）"><el-input-number v-model="price.rateCacheRead" :min="0" :precision="12" placeholder="填写缓存读取价格" /></el-form-item>
        <el-form-item label="缓存写入（积分／百万 Token）"><el-input-number v-model="price.rateCacheWrite" :min="0" :precision="12" placeholder="填写缓存写入价格" /></el-form-item>
      </div>
      <el-form-item v-else :label="unitPriceLabels[kind]"><el-input-number v-model="price.unitPrice" :min="0.000001" :precision="6" placeholder="填写单位积分" /></el-form-item>
      <el-form-item label="成本说明"><el-input v-model="price.costEvidence" type="textarea" :rows="2" maxlength="500" placeholder="填写服务商价目、测试用量或其他成本记录" /></el-form-item>
    </template>
    <p v-else-if="retained" class="form-hint" role="status">保留这个模型当前的有效价格；勾选后可发布独立价格。</p>
    <p v-else-if="enabled" class="form-hint" role="status">启用前需要填写这个模型的独立价格。</p>
  </div>
</template>
