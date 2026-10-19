<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { computed, onMounted, ref } from "vue";
import { time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { getDevMailbox } from "@/modules/access/api";
import { channelLabels } from "@/modules/access/types";
import type { MessageChannel } from "@/modules/access/types";

const { data, loading, error, reload } = useResource(getDevMailbox);
const keyword = ref("");
const appliedKeyword = ref("");
const channel = ref<MessageChannel | "">("");
const appliedChannel = ref<MessageChannel | "">("");
const shown = computed(() => (data.value ?? []).filter((mail) => (!appliedChannel.value || mail.channel === appliedChannel.value) && (!appliedKeyword.value || mail.target.toLowerCase().includes(appliedKeyword.value.toLowerCase()))));
function search(): void { appliedKeyword.value = keyword.value.trim(); appliedChannel.value = channel.value; }
function reset(): void { keyword.value = ""; channel.value = ""; search(); }
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => shown.value);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>开发信箱</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-alert type="warning" :closable="false" show-icon title="仅本机开发环境可用。这里记录验证码消息，不代表真实送达；最多显示最近 50 条。" style="margin-bottom: 20px" />
    <el-form inline @submit.prevent="search">
      <el-form-item label="接收目标"><el-input v-model="keyword" clearable placeholder="邮箱或手机号" @keyup.enter="search" /></el-form-item>
      <el-form-item label="通道"><el-select v-model="channel" clearable style="width: 140px"><el-option value="EMAIL" label="邮件" /><el-option value="SMS" label="短信" /></el-select></el-form-item>
      <el-form-item><el-button type="primary" @click="search">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading" :error="error" :empty="data !== null && shown.length === 0" :empty-text="data?.length ? '最近 50 条消息中没有符合条件的记录' : '暂无开发消息，配置开发通道并发送测试后可在此查看'" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="shown" border row-key="id" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="时间" width="190"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="通道" width="90"><template #default="{ row }">{{ channelLabels[row.channel as MessageChannel] }}</template></el-table-column>
        <el-table-column prop="target" label="接收目标" min-width="220" />
        <el-table-column prop="content" label="消息内容" min-width="300" />
      </el-table>
    </PageState>
  </div>
</template>
