<script setup lang="ts">
import { ref, watch } from "vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { Comment } from "@/types/content";
import { dateOnly } from "@/utils/format";

/** 单条评论与回复：“查看回复”独立分页获取，不把首条预览当全部回复；作者身份无法确认时标注。 */
const props = defineProps<{ comment: Comment; videoId: number }>();
const replies = ref<Comment[] | null>(null);
const hasMore = ref<boolean | null>(null);
const busy = ref(false);
const error = ref<string | null>(null);
const visibleLimit = ref(50);
const total = ref(0);

watch(() => props.comment, () => {
  if ((props.comment.replyCount ?? 0) > 0 && !busy.value) void loadReplies(false, false);
}, { immediate: true });

async function loadReplies(fetch: boolean, fetchMissing = true, more = false): Promise<void> {
  busy.value = true;
  error.value = null;
  try {
    if (fetch && (!more || total.value <= (replies.value?.length ?? 0))) {
      await referenceApi.fetchComments(props.videoId, props.comment.sourceCommentId, hasMore.value === false);
    }
    if (more) visibleLimit.value += 50;
    const pages = await Promise.all(Array.from({ length: Math.ceil(visibleLimit.value / 50) }, (_, index) =>
      referenceApi.comments(props.videoId, props.comment.sourceCommentId, false, "time", index + 1)));
    const listed = pages[0]!;
    replies.value = pages.flatMap(p => p.list);
    total.value = listed.total;
    hasMore.value = listed.coverage.hasMore;
    if (!fetch && !listed.list.length && !fetchMissing) { replies.value = null; return; }
    if (!fetch && fetchMissing && (!listed.coverage.fetchedAt || !listed.list.length)) await loadReplies(true);
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="c">
    <UserAvatar :src="comment.avatarUrl" :name="comment.authorName ?? '?'" :size="34" />
    <div class="grow">
      <div class="row"><strong>{{ comment.authorName ?? "未知用户" }}</strong>
        <span v-if="comment.isCreatorReply" class="tag">博主</span>
        <span v-else-if="comment.isCreatorReply === null" class="tag gray" title="缺少可靠作者标识，无法确认是否博主本人">身份未知</span></div>
      <p>{{ comment.content }}</p>
      <div class="meta"><span class="muted">{{ dateOnly(comment.commentedAt) }}</span><span class="grow" />
        <span class="muted"><VIcon name="heart" :size="15" /> {{ comment.likeCount ?? "—" }}</span>
        <button v-if="(comment.replyCount ?? 0) > 0 && replies === null" type="button" class="link-btn" :disabled="busy" @click="loadReplies(false)">
          {{ busy ? "获取中…" : `查看回复（${comment.replyCount}）` }}</button></div>
      <div v-if="replies" class="replies">
        <div v-for="r in replies" :key="r.id" class="r"><UserAvatar :src="r.avatarUrl" :name="r.authorName ?? '?'" :size="26" />
          <div class="grow"><div class="row"><strong>{{ r.authorName ?? "未知用户" }}</strong><span v-if="r.isCreatorReply" class="tag">博主</span></div>
            <p>{{ r.content }}</p><div class="meta"><span class="muted">{{ dateOnly(r.commentedAt) }}</span><span class="grow" /><span class="muted"><VIcon name="heart" :size="14" /> {{ r.likeCount ?? "—" }}</span></div></div></div>
        <button v-if="total > replies.length || replies.length < (comment.replyCount ?? 0)" type="button" class="link-btn" :disabled="busy" @click="loadReplies(true, true, true)">{{ busy ? '获取中…' : hasMore === false ? '重新获取回复' : '展开更多回复' }} <VIcon name="chevron-down" :size="15" /></button>
        <span v-else-if="replies.length" class="sr-only">已显示当前可获取的回复</span>
      </div>
      <p v-if="error" class="err">{{ error }}</p>
    </div>
  </div>
</template>

<style scoped>
.c { position: relative; display: flex; gap: 10px; padding: 16px 0; border-bottom: 1px solid var(--border); }
.c:last-child { border-bottom: 0; }
.grow { min-width: 0; }
.row { flex-wrap: wrap; gap: 6px; }
strong { font-size: 13px; font-weight: 600; }
.tag { font-size: 10px; padding: 0 6px; }
p { overflow-wrap: anywhere; margin: 5px 0 7px; line-height: 1.7; font-size: 13px; color: var(--text-2); }
.meta { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 11px; }
.meta span { display: inline-flex; align-items: center; gap: 3px; }
.link-btn { font-size: 11px; }
.replies { margin-top: 10px; padding-left: 10px; border-left: 1px solid var(--border); }
.r { display: flex; gap: 8px; padding: 7px 0; }
.r strong { font-size: 12px; }
.r p { font-size: 12px; }
.err { color: var(--danger); font-size: 12px; }
</style>
