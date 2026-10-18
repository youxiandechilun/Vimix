<script setup lang="ts">
import { ref } from "vue";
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

async function loadReplies(fetch: boolean): Promise<void> {
  busy.value = true;
  error.value = null;
  try {
    const result = fetch ? await referenceApi.fetchComments(props.videoId, props.comment.sourceCommentId)
      : await referenceApi.comments(props.videoId, props.comment.sourceCommentId, false, "time");
    const listed = fetch ? await referenceApi.comments(props.videoId, props.comment.sourceCommentId, false, "time") : result;
    replies.value = listed.list;
    hasMore.value = listed.coverage.hasMore;
    if (!fetch && !listed.list.length) await loadReplies(true);
  } catch (e) {
    error.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="c">
    <UserAvatar :name="comment.authorName ?? '?'" :size="50" />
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
        <div v-for="r in replies" :key="r.id" class="r"><UserAvatar :name="r.authorName ?? '?'" :size="34" />
          <div class="grow"><div class="row"><strong>{{ r.authorName ?? "未知用户" }}</strong><span v-if="r.isCreatorReply" class="tag">博主</span></div>
            <p>{{ r.content }}</p><div class="meta"><span class="muted">{{ dateOnly(r.commentedAt) }}</span><span class="grow" /><span class="muted"><VIcon name="heart" :size="14" /> {{ r.likeCount ?? "—" }}</span></div></div></div>
        <button v-if="hasMore" type="button" class="link-btn" :disabled="busy" @click="loadReplies(true)">展开更多回复 <VIcon name="chevron-down" :size="15" /></button>
        <span v-else-if="replies.length" class="muted small">已获取全部可见回复</span>
      </div>
      <p v-if="error" class="err">{{ error }}</p>
    </div>
  </div>
</template>

<style scoped>
.c { display: flex; gap: 14px; padding: 14px 0; border-bottom: 1px solid var(--border); }
p { margin: 6px 0; line-height: 1.6; font-size: 15px; color: var(--text-2); }
.meta { display: flex; align-items: center; gap: 14px; font-size: 13.5px; }
.meta span { display: inline-flex; align-items: center; gap: 3px; }
.replies { margin-top: 10px; padding-left: 12px; border-left: 2px solid var(--border); }
.r { display: flex; gap: 10px; padding: 8px 0; }
.small { font-size: 12.5px; }
.err { color: var(--danger); font-size: 13px; }
</style>
