package com.vimix.workbench.model;

import java.util.List;

/** 临时聊天预览；与正式 project_message 和终态计费记录分离。 */
public final class ChatStreamModels {
    private ChatStreamModels() { }

    public record AssistantDraft(String sdkMessageId, String text) {
        @Override public String toString() { return "AssistantDraft[sdkMessageId=" + sdkMessageId + ", text=[REDACTED]]"; }
    }

    public record UnitChatSnapshot(long sequence, List<AssistantDraft> messages, String progressText) {
        @Override public String toString() { return "UnitChatSnapshot[sequence=" + sequence + ", messages=[REDACTED]]"; }
    }

    public record ChatSnapshot(long projectId, long taskId, long messageId, long revision, String content,
            String progressText) {
        @Override public String toString() { return "ChatSnapshot[messageId=" + messageId + ", content=[REDACTED]]"; }
    }

    public record ChatSync(long projectId, List<ChatSnapshot> drafts) { }

    public record ChatFinished(long projectId, long taskId, long messageId, String status) { }
}
