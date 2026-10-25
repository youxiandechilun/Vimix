<script setup lang="ts">
import { onMounted, watch } from 'vue';
import { ApiError, getToken } from '@/api';
import { useAdmin } from '@/session';
import PageState from '@/components/PageState.vue';
import { useResource } from '@/composables/use-resource';
import { useTableViewport } from '@/composables/use-table-viewport';
import { getLocalModels } from './api';
import type { LocalModel } from './api';

defineProps<{ disabled: boolean }>();
const emit = defineEmits<{ open: [model: LocalModel] }>();
const admin = useAdmin();
const { isNarrow } = useTableViewport();
const { data, loading, error, reload } = useResource(async signal => {
  const token = getToken();
  const models = await getLocalModels(signal);
  if (token !== getToken()) throw new ApiError('CANCELLED', '账号已切换');
  return models;
});
watch(() => admin.token, () => { data.value = null; if (admin.token) void reload(); }, { flush: 'sync' });
onMounted(reload);
</script>

<template>
  <section class="local-models" aria-labelledby="local-models-title">
    <div class="local-heading"><h3 id="local-models-title">本机模型</h3><el-button :loading="loading" :disabled="disabled" @click="reload">刷新本机配置</el-button></div>
    <PageState :loading="loading" :error="error" :empty="data !== null && data.length === 0" empty-text="服务端未提供本机模型配置" @retry="reload">
      <el-table :data="data ?? []" border row-key="id">
        <el-table-column prop="displayName" label="模型" min-width="180" />
        <el-table-column label="执行方式" min-width="160"><template #default><el-tag type="info">本机按需启动</el-tag></template></el-table-column>
        <el-table-column label="URL / API Key" min-width="150"><template #default>无需配置</template></el-table-column>
        <el-table-column label="积分" min-width="150"><template #default>本机转写不扣积分</template></el-table-column>
        <el-table-column label="可用性" min-width="130"><template #default><el-tag type="warning">未检测</el-tag></template></el-table-column>
        <el-table-column label="操作" width="130" :fixed="isNarrow ? false : 'right'" align="center"><template #default="{ row }"><el-button link type="primary" :disabled="disabled || loading" @click="emit('open', row)">模型列表</el-button></template></el-table-column>
      </el-table>
    </PageState>
  </section>
</template>

<style scoped>
.local-models { margin-top: 28px; }
.local-heading { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 16px; }
.local-heading h3 { margin: 0; font-size: 16px; font-weight: 500; }
</style>
