package com.vimix.workbench.model;

import java.util.List;

/** 公开聊天接收快照；已显示正文有界落盘，预览不改变任务终态与计费记录。 */
public final class ChatStreamModels {
    private ChatStreamModels() { }

    public record AssistantDraft(String sdkMessageId, String text) {
        @Override public String toString() { return "AssistantDraft[sdkMessageId=" + sdkMessageId + ", text=[REDACTED]]"; }
    }

    public record ChatActivity(String id, String label, String status, long elapsedMs) { }
    public record ChatShot(int shotNo, Double durationSec, String visual, String action, String copy,
            String subtitle, String audioNote, String state) { }
    public record ChatDraft(String title, Double targetDurationSec, int savedShots, double durationSec,
            boolean complete, List<ChatShot> shots) { }
    /** Only public activity labels and user-facing storyboard fields; never model reasoning or raw tool arguments. */
    public record ChatProcess(List<ChatActivity> activities, ChatDraft draft) { }

    public record UnitChatSnapshot(long sequence, List<AssistantDraft> messages, String progressText, ChatProcess process) {
        public UnitChatSnapshot(long sequence, List<AssistantDraft> messages, String progressText) {
            this(sequence, messages, progressText, null);
        }
        @Override public String toString() { return "UnitChatSnapshot[sequence=" + sequence + ", messages=[REDACTED]]"; }
    }

    public record ChatSnapshot(long projectId, long taskId, long messageId, long revision, String content,
            String progressText, ChatProcess process) {
        public ChatSnapshot(long projectId, long taskId, long messageId, long revision, String content, String progressText) {
            this(projectId, taskId, messageId, revision, content, progressText, null);
        }
        @Override public String toString() { return "ChatSnapshot[messageId=" + messageId + ", content=[REDACTED]]"; }
    }

    public record ChatSync(long projectId, List<ChatSnapshot> drafts) { }

    public record ChatFinished(long projectId, long taskId, long messageId, String status) { }
}
