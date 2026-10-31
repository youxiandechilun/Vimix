package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentHostClient;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.ChatStreamModels.ChatSnapshot;
import com.vimix.workbench.model.ChatStreamModels.AssistantDraft;
import com.vimix.workbench.model.ChatStreamModels.UnitChatSnapshot;
import com.vimix.workbench.service.ChatProgressText;
import java.time.Duration;
import java.io.ByteArrayInputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 真实 HTTP 首块、重连、撤销、最终发布、租户隔离和慢读者，不调用收费模型。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatStreamMysqlTest extends ChatStreamHttpFixture {
    private UnitChatSnapshot snapshot(long sequence, String id, String text) {
        return new UnitChatSnapshot(sequence, List.of(new AssistantDraft(id, text)), "正在生成回复…");
    }

    @Test
    void smallHostUpdatesFlushThroughHttpSseBeforeModelCompletionAndKeepActivityStages() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            String text = ""; long revision = 0;
            for (String delta : List.of("真", "实", "逐", "块")) {
                Thread.sleep(25);
                text += delta;
                assertEquals(200, post(server, owner, "/chat-stream", snapshot(++revision, "live", text)).statusCode());
                assertEquals(text, stream.next("chat.snapshot").get("content").asString());
                assertEquals("RUNNING", tasks.find(owner.taskId()).orElseThrow().status());
                assertTrue(projects.message(owner.agentMessageId()).orElseThrow().content().startsWith("真"));
            }
            for (String stage : List.of("正在思考并组织回复…", "正在准备下一步操作…")) {
                var activity = new UnitChatSnapshot(++revision, List.of(new AssistantDraft("live", text)), stage);
                assertEquals(200, post(server, owner, "/chat-stream", activity).statusCode());
                assertEquals(stage, stream.next("chat.snapshot").get("progressText").asString());
            }
            chatStreams.flush(owner);
            assertEquals("真实逐块", projects.message(owner.agentMessageId()).orElseThrow().content());
        }
    }

    @Test
    void receivedTextIsDurableAndEmptyActivityCannotEraseItBeforeTheFinalResult() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            assertEquals(0, stream.next("chat.sync").get("drafts").size());
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, "m1", "已经开始输出")).statusCode());
            var first = stream.next("chat.snapshot");
            assertEquals(owner.agentMessageId(), first.get("messageId").asLong());
            assertEquals(owner.taskId(), first.get("taskId").asLong());
            assertEquals("已经开始输出", first.get("content").asString());
            assertEquals("RUNNING", tasks.find(owner.taskId()).orElseThrow().status());
            assertEquals("已经开始输出", projects.message(owner.agentMessageId()).orElseThrow().content());
            assertEquals(0, scalar("SELECT COUNT(*) FROM usage_call WHERE authorization_id=" + owner.userId()));
            var segments = new UnitChatSnapshot(2, List.of(new AssistantDraft("m1", "前一步已完成"),
                    new AssistantDraft("m2", "本步断流前草稿")), "正在生成回复…");
            assertEquals(200, post(server, owner, "/chat-stream", segments).statusCode());
            assertEquals("前一步已完成\n\n本步断流前草稿", stream.next("chat.snapshot").get("content").asString());
            // SDK discard is retained and clearly marked as incomplete, without persisting reasoning or tool parameters.
            var discarded = new UnitChatSnapshot(3, List.of(new AssistantDraft("m1", "前一步已完成"),
                    new AssistantDraft("m2", "本步断流前草稿\n\n（本段输出未完成，已保留收到的文字；正在继续原任务。）")),
                    "模型连接暂时中断，正在自动重连（第 1/3 次）");
            assertEquals(200, post(server, owner, "/chat-stream", discarded).statusCode());
            assertTrue(stream.next("chat.snapshot").get("content").asString().contains("本段输出未完成"));
            chatStreams.flush(owner);
            assertTrue(projects.message(owner.agentMessageId()).orElseThrow().content().contains("本步断流前草稿"));
            assertEquals(200, post(server, owner, "/chat-stream", new UnitChatSnapshot(4, List.of(), "正在连接模型…")).statusCode());
            assertTrue(stream.next("chat.snapshot").get("content").asString().contains("本步断流前草稿"));
            // A delayed older frame cannot roll back persisted text or the latest preview.
            assertEquals(200, post(server, owner, "/chat-stream", segments).statusCode());
            try (var reconnected = connect(server, owner, "owner")) {
                var resumed = reconnected.next("chat.sync").get("drafts").get(0);
                assertEquals(4, resumed.get("revision").asLong());
                assertTrue(resumed.get("content").asString().contains("本步断流前草稿"));
                assertFalse(resumed.toString().contains("token"));
                assertFalse(resumed.toString().contains("sdkMessageId"));
            }
        }
    }

    @Test
    void internalAndSessionCredentialsProjectOwnershipAndMessageBindingAreEnforced() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId())) {
            for (String token : new String[] { null, "other" }) {
                var response = open(server, streamPath(owner), token);
                try (var body = response.body()) { assertEquals(token == null ? 401 : 404, response.statusCode()); }
            }
            assertEquals(401, post(server, owner, "/chat-stream", snapshot(1, "m", "private"), "wrong", unitToken(owner)).statusCode());
            assertEquals(401, post(server, owner, "/chat-stream", snapshot(1, "m", "private"), "internal-fixture", unitToken(other)).statusCode());
            try (var owned = connect(server, other, "other")) {
                assertEquals(0, owned.next("chat.sync").get("drafts").size());
                assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, "m", "private")).statusCode());
                owned.noEvent();
                try (var second = connect(server, other, "other")) {
                    assertEquals(0, second.next("chat.sync").get("drafts").size());
                }
            }
            sql("UPDATE agent_unit SET agent_message_id=" + other.agentMessageId() + " WHERE unit_id='" + owner.unitId() + "'");
            assertEquals(404, post(server, owner, "/chat-stream", snapshot(2, "m", "private")).statusCode());
            sql("UPDATE agent_unit SET agent_message_id=" + owner.agentMessageId() + " WHERE unit_id='" + owner.unitId() + "'");
            sql("UPDATE project_message SET kind='NOTICE' WHERE id=" + owner.agentMessageId());
            assertEquals(404, post(server, owner, "/chat-stream", snapshot(2, "m", "private")).statusCode());
        }
    }

    @Test
    void aRolledBackCompletionAndCancellationRequestKeepDraftUntilConfirmedTerminal() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, "m", "保留的草稿")).statusCode());
            stream.next("chat.snapshot");
            var failed = mock(CompletionHandler.class); when(failed.supports("CHAT")).thenReturn(true);
            doThrow(new IllegalStateException("fixture rollback")).when(failed).complete(any(), any(), any());
            assertThrows(IllegalStateException.class, () -> units(failed).complete(owner,
                    new UnitResult(owner.unitId(), "completed", "不得发布", null, "run-failed", false)));
            assertEquals("RUNNING", tasks.unit(owner.unitId()).orElseThrow().status());
            assertEquals("RESERVED", billing.authorization(owner.userId()).status());
            assertEquals("保留的草稿", projects.message(owner.agentMessageId()).orElseThrow().content());
            try (var reconnected = connect(server, owner, "owner")) {
                assertEquals("保留的草稿", reconnected.next("chat.sync").get("drafts").get(0).get("content").asString());
            }
            assertTrue(units(mock(AgentHostClient.class)).cancel(owner.userId(), owner.taskId()));
            stream.noEvent();
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(2, "m", "取消后的旧输出")).statusCode());
            try (var reconnected = connect(server, owner, "owner")) {
                assertEquals("保留的草稿", reconnected.next("chat.sync").get("drafts").get(0).get("content").asString());
            }
            chatStreams.flush(owner);
            assertEquals("保留的草稿", projects.message(owner.agentMessageId()).orElseThrow().content());
            sql("UPDATE business_task SET status='CANCELLED' WHERE id=" + owner.taskId());
            sql("UPDATE project_message SET status='FAILED' WHERE id=" + owner.agentMessageId());
            chatStreams.finished(tasks.find(owner.taskId()).orElseThrow());
            assertEquals("CANCELLED", stream.next("chat.finished").get("status").asString());
        }
    }

    @Test
    void requestBodyAndAggregateSyncLimitsAreBoundedBeforeLargeDraftsCanAccumulate() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId())) {
            var oversized = snapshot(1, "m", "x".repeat(2_000_001));
            assertEquals(400, post(server, owner, "/chat-stream", oversized).statusCode());
            byte[] bytes = json.writeValueAsBytes(oversized);
            var request = HttpRequest.newBuilder(server.base().resolve("/internal/agent/units/" + owner.unitId() + "/chat-stream"))
                    .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                    .header("X-Internal-Token", "internal-fixture").header("X-Unit-Token", unitToken(owner))
                    .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))).build();
            assertEquals(400, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            String controls = "\u0001".repeat(262_144);
            // 直接测试广播边界：一帧转义后约1.57M字符，两条聚合会超过客户端上限。
            chatStreamHub.publish("frame-a", owner.userId(), new ChatSnapshot(owner.projectId(), owner.taskId(),
                    owner.agentMessageId(), 1, controls, "正在生成回复…"));
            assertThrows(BusinessException.class, () -> chatStreamHub.publish("frame-b", owner.userId(),
                    new ChatSnapshot(owner.projectId(), owner.taskId() + 1, owner.agentMessageId() + 1, 1, controls, "正在生成回复…")));
            try (var stream = connect(server, owner, "owner")) {
                var sync = stream.next("chat.sync");
                assertEquals(1, sync.get("drafts").size());
                assertTrue(sync.toString().length() < 1_750_000);
            }
            assertEquals("", projects.message(owner.agentMessageId()).orElseThrow().content());
        }
    }

    @Test
    void completePreservesAlreadyReceivedPublicTextAndLateSnapshotsCannotResurrectDrafts() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, "m", "临时草稿")).statusCode());
            stream.next("chat.snapshot");
            var result = new UnitResult(owner.unitId(), "completed", "完整正式结果", null, "run-1", false);
            assertEquals(200, post(server, owner, "/result", result).statusCode());
            assertEquals("SUCCEEDED", stream.next("chat.finished").get("status").asString());
            assertEquals("临时草稿\n\n完整正式结果", projects.message(owner.agentMessageId()).orElseThrow().content());
            assertEquals("DONE", projects.message(owner.agentMessageId()).orElseThrow().status());
            assertEquals("RELEASED", billing.authorization(owner.userId()).status());
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(2, "m", "过期内容")).statusCode());
            try (var reconnected = connect(server, owner, "owner")) {
                assertEquals(0, reconnected.next("chat.sync").get("drafts").size());
            }
            assertEquals("临时草稿\n\n完整正式结果", projects.message(owner.agentMessageId()).orElseThrow().content());
        }
    }

    @Test
    void previewValidationLimitsAndControlledProgressDoNotExposeToolIdentifiers() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            for (var invalid : List.of(new UnitChatSnapshot(0, List.of(), null),
                    new UnitChatSnapshot(1, List.of(new AssistantDraft("m", "a"), new AssistantDraft("m", "b")), null),
                    snapshot(1, "m", "x".repeat(65_537)),
                    new UnitChatSnapshot(1, java.util.Collections.nCopies(65, new AssistantDraft("m", "")), null),
                    new UnitChatSnapshot(1, List.of(new AssistantDraft("a", "x".repeat(65_536)),
                            new AssistantDraft("b", "x".repeat(65_536)), new AssistantDraft("c", "x".repeat(65_536)),
                            new AssistantDraft("d", "x".repeat(65_536)), new AssistantDraft("e", "x")), null))) {
                assertEquals(400, post(server, owner, "/chat-stream", invalid).statusCode());
            }
            var safe = new UnitChatSnapshot(1, List.of(new AssistantDraft("m", "有效内容")), "正在执行：vimix_project_get");
            assertEquals(200, post(server, owner, "/chat-stream", safe).statusCode());
            assertEquals(ChatProgressText.GENERATING, stream.next("chat.snapshot").get("progressText").asString());
            assertEquals("有效内容", projects.message(owner.agentMessageId()).orElseThrow().content());
        }
    }

    @Test
    void slowReaderDoesNotBlockHostUpdatesAndConnectionCountIsBounded() throws Exception {
        var owner = chatting(); var other = chatting();
        var bodies = new ArrayList<java.io.InputStream>();
        try (var server = http(owner.userId(), other.userId())) {
            try {
                for (int i = 0; i < 8; i++) {
                    var response = open(server, streamPath(owner), "owner");
                    assertEquals(200, response.statusCode()); bodies.add(response.body());
                }
                var rejected = open(server, streamPath(owner), "owner");
                try (var body = rejected.body()) { assertEquals(409, rejected.statusCode()); }
                String text = "输出内容".repeat(8_000);
                assertTimeout(Duration.ofSeconds(8), () -> {
                    for (int sequence = 1; sequence <= 50; sequence++) {
                        assertEquals(200, post(server, owner, "/chat-stream", snapshot(sequence, "m", text)).statusCode());
                    }
                });
                assertEquals("RUNNING", tasks.find(owner.taskId()).orElseThrow().status());
                assertEquals(text, projects.message(owner.agentMessageId()).orElseThrow().content());
            } finally { for (var body : bodies) body.close(); }
        }
    }
}
