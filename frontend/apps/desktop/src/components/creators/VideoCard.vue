<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import type { CollectionLayout } from "@/composables/useCollectionLayout";
import type { ReferenceVideo } from "@/types/content";
import { count, dateOnly, dateTime, duration } from "@/utils/format";

/** 博主作品与参考视频共用的内容卡；三种排列保留相同信息、选择与操作。 */
withDefaults(defineProps<{ video: ReferenceVideo; selected: boolean; layout: CollectionLayout; avatarUrl?: string | null }>(), { avatarUrl: null });
const emit = defineEmits<{ open: []; toggle: []; recreate: []; report: []; deleteReport: [] }>();
const STATUS: Record<string, string> = { DONE: "已分析", RUNNING: "分析中", FAILED: "分析失败", PARTIAL: "部分分析", NONE: "未分析" };
</script>

<template>
  <article class="vc" :class="[layout, { selected }]" :data-video-id="video.id" role="link" tabindex="0" :aria-label="`查看 ${video.title} 的视频与评论`"
           @click="emit('open')" @keydown.enter.self="emit('open')" @keydown.space.self.prevent="emit('open')">
    <button type="button" class="sel" :class="{ on: selected }" role="checkbox" :aria-checked="selected" :aria-label="`选择 ${video.title}`" @click.stop="emit('toggle')">
      <VIcon v-if="selected" name="check" :size="14" :stroke="3" /></button>
    <div class="cover">
      <img v-if="video.coverUrl" :src="video.coverUrl" alt="" loading="lazy" decoding="async" />
      <VIcon v-else name="video" :size="28" class="cover-placeholder" />
      <span v-if="video.durationMs !== null" class="dur">{{ duration(video.durationMs) }}</span>
    </div>
    <div class="card-body">
      <h3 class="t" :title="video.title">{{ video.title }}</h3>
      <div class="byline">
        <UserAvatar :src="avatarUrl" :name="video.sourceAuthorName ?? '作者未知'" :size="20" />
        <span class="author ellipsis" :title="`${video.sourceAuthorName ?? '作者未知'} · ${video.creatorId ? '已在博主库' : '未加入博主库'}`">{{ video.sourceAuthorName ?? "作者未知" }}</span>
        <span class="dy" :title="video.creatorId ? '抖音 · 博主目录' : '抖音 · 单视频收录'">抖</span>
        <span class="st" :class="video.analysisStatus"><VIcon :name="video.analysisStatus === 'DONE' ? 'check-circle' : video.analysisStatus === 'FAILED' ? 'alert' : 'clock'" :size="12" />{{ STATUS[video.analysisStatus] }}</span>
      </div>
      <div class="meta">
        <time :datetime="video.publishedAt ?? undefined" :title="video.publishedAt ? `发布于 ${dateTime(video.publishedAt)}` : '发布时间未获取'">{{ dateOnly(video.publishedAt) }}</time>
        <span class="metric" :title="`点赞${video.metricsFetchedAt ? ` · 获取于 ${dateTime(video.metricsFetchedAt)}` : ' · 尚未获取'}`"><VIcon name="heart" :size="13" />{{ count(video.likeCount) }}</span>
        <span class="metric" :title="`评论${video.metricsFetchedAt ? ` · 获取于 ${dateTime(video.metricsFetchedAt)}` : ' · 尚未获取'}`"><VIcon name="message" :size="13" />{{ count(video.commentCount) }}</span>
        <button type="button" class="recreate" :aria-label="`复刻 ${video.title}`" @click.stop="emit('recreate')"><VIcon name="layers" :size="13" />复刻</button>
      </div>
      <div v-if="['DONE', 'PARTIAL'].includes(video.analysisStatus)" class="report-actions" aria-label="分析报告操作">
        <button type="button" class="report-link" :aria-label="`查看 ${video.title} 的分析报告`" @click.stop="emit('report')"><VIcon name="file" :size="13" />查看报告</button>
        <button type="button" class="delete-report" :aria-label="`删除 ${video.title} 的分析报告`" @click.stop="emit('deleteReport')"><VIcon name="trash" :size="13" />删除报告</button>
      </div>
    </div>
  </article>
</template>

<style scoped>
.vc { position: relative; min-width: 0; border: 1px solid var(--border); border-radius: 12px; background: var(--surface); cursor: pointer; transition: border-color .15s, background .15s; }
.vc:hover { border-color: var(--accent); }
.vc.selected { border-color: var(--accent); background: var(--surface-soft); }
.cover { position: relative; aspect-ratio: 16 / 9; overflow: hidden; background: var(--surface-muted); display: grid; place-items: center; border-radius: 10px; }
.cover img { width: 100%; height: 100%; object-fit: cover; position: absolute; inset: 0; }
.cover-placeholder { color: var(--muted); }
.dur { position: absolute; right: 6px; bottom: 6px; background: #101010b3; color: #fff; font-size: 11px; line-height: 1.5; padding: 1px 5px; border-radius: 4px; font-variant-numeric: tabular-nums; }
.sel { position: absolute; z-index: 1; top: 10px; right: 10px; width: 22px; height: 22px; border-radius: 6px; border: 1.5px solid #fff; background: #17171740; color: #fff; display: grid; place-items: center; padding: 0; box-shadow: 0 1px 5px #0002; }
.sel.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.card-body { min-width: 0; display: grid; gap: 8px; }
.cards .cover { border-radius: 11px 11px 0 0; }
.cards .card-body { padding: 10px 12px 12px; }
.t { margin: 0; font-size: 14.5px; font-weight: 600; line-height: 1.45; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; }
.cards .t { min-height: 42px; }
.byline { display: flex; align-items: center; gap: 6px; min-width: 0; }
.author { flex: 1; min-width: 0; font-size: 12px; color: var(--text-2); }
.dy { width: 15px; height: 15px; border-radius: 4px; background: #111; color: #fff; font-size: 9px; display: grid; place-items: center; flex: none; }
.st { display: inline-flex; align-items: center; gap: 3px; padding: 3px 6px; border-radius: 6px; background: var(--surface-muted); font-size: 11px; line-height: 1.4; color: var(--muted); white-space: nowrap; flex: none; }
.st.DONE { background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.st.RUNNING { background: var(--info-soft); color: var(--info); }
.st.FAILED { background: var(--danger-soft); color: var(--danger); }
.st.PARTIAL { background: var(--warning-soft); color: var(--warning); }
.meta { display: flex; align-items: center; gap: 10px; min-width: 0; color: var(--muted); font-size: 11.5px; white-space: nowrap; font-variant-numeric: tabular-nums; }
.metric { display: inline-flex; align-items: center; gap: 4px; }
.recreate { display: inline-flex; align-items: center; justify-content: center; gap: 4px; height: 26px; padding: 0 6px; margin-left: auto; border: 0; border-radius: 6px; background: var(--primary-soft); color: var(--primary-text); font-size: 11.5px; flex: none; }
.recreate:hover { background: var(--primary-soft-2); }
.report-actions { display: flex; align-items: center; justify-content: space-between; gap: 8px; border-top: 1px solid var(--border); padding-top: 7px; }
.report-actions button { display: inline-flex; align-items: center; gap: 5px; border: 0; border-radius: 5px; background: none; padding: 4px 2px; color: var(--text-2); font-size: 12px; }
.report-actions button:hover { background: var(--surface-muted); color: var(--text); }
.report-actions .delete-report { color: var(--muted); }
.report-actions .delete-report:hover { color: var(--danger); background: var(--danger-soft); }
.compact .report-actions { grid-column: 1 / -1; justify-content: flex-end; gap: 18px; padding-top: 4px; }
.list, .compact { display: grid; align-items: center; grid-template-columns: 22px 152px minmax(0, 1fr); gap: 16px; padding: 12px 14px; }
.list .sel, .compact .sel { position: static; border-color: var(--border-strong); background: var(--surface); box-shadow: none; }
.list .sel.on, .compact .sel.on { background: var(--primary); border-color: var(--primary); }
.list .meta { font-size: 12px; }
.list .recreate { padding: 0 10px; }
.compact { grid-template-columns: 22px 88px minmax(0, 1fr); gap: 12px; padding: 8px 12px; }
.compact .cover { aspect-ratio: 16 / 10; border-radius: 7px; }
.compact .dur { right: 4px; bottom: 4px; font-size: 10px; }
.compact .card-body { grid-template-columns: minmax(0, 1fr) auto; column-gap: 20px; row-gap: 5px; align-items: center; }
.compact .t { grid-column: 1; grid-row: 1; -webkit-line-clamp: 1; font-size: 14px; }
.compact .byline { grid-column: 1; grid-row: 2; }
.compact .meta { grid-column: 2; grid-row: 1 / 3; gap: 14px; }
.compact .recreate { height: 28px; padding: 0 10px; }
@container (max-width: 760px) {
  .compact .card-body { grid-template-columns: minmax(0, 1fr); }
  .compact .meta { grid-column: 1; grid-row: 3; gap: 10px; }
  .list { grid-template-columns: 22px 120px minmax(0, 1fr); gap: 12px; }
}
@media (prefers-reduced-motion: reduce) { .vc { transition: none; } }
</style>
