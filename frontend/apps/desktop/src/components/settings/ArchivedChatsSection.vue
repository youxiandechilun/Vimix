<script setup lang="ts">
import { computed } from "vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import VIcon from "@/components/common/VIcon.vue";
import { useArchivedChats } from "@/composables/use-archived-chats";
import { usePageSize } from "@/composables/usePageSize";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { dateTime } from "@/utils/format";

const session = useSession();
const library = useLibrary();
const toast = useToast();
const pageSize = usePageSize("vimix.archived-chats.pageSize");
const { chats, page, total, loading, resolved, error, busyIds, load, restore } = useArchivedChats({
  ownerId: computed(() => session.profile?.id ?? null),
  pageSize,
  refreshLibrary: library.refresh,
  notify: (message, failed) => failed ? toast.error(message) : toast.success(message),
});
</script>

<template>
  <div class="archived-chats">
    <div class="heading"><h2>已归档聊天</h2><button type="button" class="btn ghost sm" :disabled="loading || busyIds.length > 0" @click="load"><VIcon name="refresh" :size="16" />刷新</button></div>
    <div v-if="error" class="load-error" role="alert"><span>{{ error }}</span><button type="button" class="btn sm" :disabled="loading" @click="load">重试</button></div>
    <div class="chat-list" :aria-busy="loading">
      <div v-if="loading && !resolved" class="loading-state" role="status"><div v-for="row in 3" :key="row" class="skeleton" />正在读取已归档聊天…</div>
      <div v-else-if="resolved && !chats.length" class="empty"><VIcon name="archive" :size="30" /><span>暂无已归档聊天</span></div>
      <ul v-else-if="chats.length" class="archived-list">
        <li v-for="chat in chats" :key="chat.id" class="archived-row">
          <span class="chat-symbol"><VIcon name="message" :size="20" /></span>
          <div class="chat-detail"><h3>{{ chat.title }}</h3><div class="chat-meta"><span>{{ library.creator(chat.creatorId)?.nickname ?? '未选博主' }}</span><span>{{ chat.mode === 'REFERENCE' ? '参考视频复刻' : '同风格创作' }}</span><time :datetime="chat.archivedAt">归档于 {{ dateTime(chat.archivedAt) }}</time></div></div>
          <button type="button" class="btn sm restore" :disabled="loading || busyIds.includes(chat.id)" :aria-label="`恢复聊天：${chat.title}`" @click="restore(chat)"><VIcon name="refresh" :size="15" />{{ busyIds.includes(chat.id) ? '恢复中…' : '恢复' }}</button>
        </li>
      </ul>
    </div>
    <CollectionPagination v-if="resolved && total > 0" v-model="page" v-model:page-size="pageSize" :total="total" :loading="loading || busyIds.length > 0" label="已归档聊天分页" />
  </div>
</template>

<style scoped>
.archived-chats { display: flex; flex-direction: column; gap: 18px; }
.heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
h2 { margin: 0; font-size: 20px; font-weight: 600; }
.chat-list { min-width: 0; flex: 1; }
.archived-list { margin: 0; padding: 0; list-style: none; }
.archived-row { min-height: 90px; display: flex; align-items: center; gap: 14px; padding: 18px 0; border-bottom: 1px solid var(--border); }
.archived-row:first-child { padding-top: 8px; }
.archived-row:last-child { border-bottom: 0; }
.chat-symbol { flex: none; color: var(--muted); }
.chat-detail { min-width: 0; flex: 1; }
h3 { margin: 0 0 7px; color: var(--text); font-size: 15px; font-weight: 500; overflow-wrap: anywhere; }
.chat-meta { display: flex; flex-wrap: wrap; gap: 5px 14px; color: var(--muted); font-size: 12px; line-height: 1.6; }
.restore { flex: none; }
.load-error { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 12px 14px; border-radius: 8px; background: var(--danger-soft); color: var(--danger); }
.loading-state { display: flex; flex-direction: column; gap: 12px; padding: 10px 0; color: var(--muted); }
.skeleton { width: 100%; height: 60px; }
@media (max-width: 640px) { .archived-row { align-items: flex-start; gap: 10px; } .chat-symbol { margin-top: 2px; } .chat-meta { flex-direction: column; gap: 2px; } .restore { margin-top: 0; } }
</style>
