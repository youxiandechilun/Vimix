<script setup lang="ts">
import { ref, watch } from 'vue';
import AdminDialog from '@/components/AdminDialog.vue';
import PageState from '@/components/PageState.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import { useAdmin } from '@/session';
import CatalogImportDialog from '../catalog/CatalogImportDialog.vue';
import type { ModelConnection, ModelKind } from '../types';
import ProviderFormDialog from './ProviderFormDialog.vue';
import { useModelProviderActions } from './use-model-provider-actions';

defineProps<{ kind: ModelKind; disabled?: boolean }>();
const emit = defineEmits<{ changed: [] }>();
const admin = useAdmin();
const { dialog, providers, selectedId, selected, loading, error, closing, openCreate, openPicker, reload,
  choose, createFromPicker, closePicker, providerSaved, dismiss } = useModelProviderActions();
const pickerRef = ref<AdminDialogHandle>();
watch(() => admin.token, dismiss, { flush: 'sync' });

async function closeSelection(completion?: () => void): Promise<void> {
  if (pickerRef.value) await pickerRef.value.close(completion);
  else completion?.();
}
function savedProvider(provider: ModelConnection, discover: boolean): void {
  if (providerSaved(provider, discover)) emit('changed');
}
function changed(): void { dismiss(); emit('changed'); }
</script>

<template>
  <div class="model-provider-actions">
    <el-button :disabled="disabled || dialog !== null" @click="openPicker">获取模型</el-button>
    <el-button type="primary" :disabled="disabled || dialog !== null" @click="openCreate">新增供应商</el-button>
  </div>
  <AdminDialog v-if="dialog?.kind === 'select'" ref="pickerRef" title="选择供应商" width="min(560px, calc(100vw - 32px))"
               :before-close="() => closePicker(closeSelection)" :close-on-click-modal="false" @closed="dismiss">
    <PageState :loading="loading" :error="error" :empty="providers !== null && providers.length === 0" empty-text="暂无供应商，请先新增供应商" @retry="reload">
      <el-form label-position="top" :disabled="loading || closing || Boolean(error)">
        <el-form-item label="供应商"><el-select v-model="selectedId" filterable placeholder="选择已保存的供应商" style="width: 100%">
          <el-option v-for="provider in providers ?? []" :key="provider.id" :value="provider.id" :label="provider.displayName" />
        </el-select></el-form-item>
        <div v-if="selected" class="selected-provider"><p>{{ selected.baseUrl }}</p><span>已保存 {{ selected.modelCount }} 个模型</span><el-tag :type="selected.hasApiKey ? 'success' : 'warning'" size="small">{{ selected.hasApiKey ? 'API Key 已配置' : 'API Key 未配置' }}</el-tag></div>
        <p v-if="selected && !selected.hasApiKey" class="form-hint">请先编辑配置，填写该供应商的 API Key。</p>
      </el-form>
    </PageState>
    <template #footer>
      <el-button :disabled="closing" @click="closePicker(closeSelection)">取消</el-button>
      <el-button :disabled="closing" @click="createFromPicker(closeSelection)">新增供应商</el-button>
      <el-button :disabled="!selected || loading || closing || Boolean(error)" @click="choose(true, closeSelection)">编辑配置</el-button>
      <el-button type="primary" :disabled="!selected?.hasApiKey || loading || closing || Boolean(error)" @click="choose(false, closeSelection)">获取模型</el-button>
    </template>
  </AdminDialog>
  <ProviderFormDialog v-else-if="dialog?.kind === 'form'" :initial="dialog.provider" @close="changed" @saved="savedProvider" />
  <CatalogImportDialog v-else-if="dialog?.kind === 'catalog'" :provider="dialog.provider" :kind="kind" @close="changed" @saved="changed" />
</template>

<style scoped>
.model-provider-actions { display: inline-flex; align-items: center; }
.selected-provider { color: var(--el-text-color-secondary); font-size: 13px; }
.selected-provider p { margin: 0 0 10px; overflow-wrap: anywhere; }
.selected-provider span + .el-tag { margin-left: 12px; }
</style>
