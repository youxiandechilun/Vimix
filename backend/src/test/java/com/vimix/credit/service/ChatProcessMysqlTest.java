package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.workbench.model.ChatStreamModels.*;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import com.vimix.workbench.service.*;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Isolated MySQL + real HTTP/SSE. No model, generation or billing requests. */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatProcessMysqlTest extends ChatStreamHttpFixture {
    private ChatShot writing(int no, String visual) { return new ChatShot(no, 6.0, visual, "走向河边", "小心河边", "", "环境声", "WRITING"); }
    private ChatProcess process(List<ChatShot> shots) {
        return new ChatProcess(List.of(new ChatActivity("activity-1", "正在编写分镜（未保存）", "RUNNING", 123)),
                new ChatDraft("主机标题", 18.0, 120, 7200, true, shots));
    }
    private UnitChatSnapshot snapshot(long revision, ChatProcess process) { return new UnitChatSnapshot(revision, List.of(), "正在准备下一步操作…", process); }
    private void page(AgentUnitRow unit, boolean complete, int count, String visual) {
        var state = json.createObjectNode(); state.put("complete", complete);
        var metadata = state.putObject("metadata"); metadata.put("title", "真实已保存方案"); metadata.put("targetDurationSec", 18);
        var p = state.putArray("pages").addObject(); p.put("startShot", 1); p.put("finalBatch", complete);
        var rows = p.putArray("shots");
        for (int i = 0; i < count; i++) {
            var s = rows.addObject(); s.put("durationSec", 6); s.put("visual", visual); s.put("copy", "已保存原句");
            s.put("subtitle", "已保存字幕"); s.put("audioNote", "雨声");
            var e = s.putObject("execution"); e.put("firstFramePrompt", "静态起始"); e.put("startState", "站在门口"); e.put("endState", "转身离开");
        }
        assertEquals(1, planDrafts.save(unit.unitId(), unit.userId(), json.writeValueAsString(state)));
    }
    private WorkbenchViewService views() {
        var views = new WorkbenchViewService(projects, tasks, mock(PlanService.class), mock(CandidateMediaAccess.class),
                json, Clock.systemUTC(), mock(GenerationReviewMapper.class));
        views.configureProcesses(chatProcesses); return views;
    }

    @Test void processOnlyStreamPersistsWithoutBodyAndSavedRowsOnlyComeFromUnitOwnedDatabasePages() throws Exception {
        var owner = chatting(); var other = chatting();
        sql("UPDATE project_message SET payload_json=JSON_OBJECT('existing','keep') WHERE id=" + owner.agentMessageId());
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, process(List.of(writing(1, "未保存画面"))))).statusCode());
            var first = stream.next("chat.snapshot");
            assertEquals("", first.path("content").asString());
            assertEquals("WRITING", first.path("process").path("draft").path("shots").get(0).path("state").asString());
            assertEquals(0, first.path("process").path("draft").path("savedShots").asInt());
            assertFalse(first.path("process").path("draft").path("complete").asBoolean());
            var row = projects.message(owner.agentMessageId()).orElseThrow();
            assertEquals("", row.content()); assertEquals("keep", json.readTree(row.payloadJson()).path("existing").asString());
            assertEquals(1, chatProcesses.stored(row.payloadJson()).activities().size());
            page(owner, false, 2, "真实保存画面");
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(2, process(List.of(writing(1, "伪造覆盖"), writing(3, "正在写第三镜"))))).statusCode());
            var process = stream.next("chat.snapshot").path("process");
            assertEquals(2, process.path("draft").path("savedShots").asInt());
            assertEquals(12, process.path("draft").path("durationSec").asDouble());
            assertEquals("真实已保存方案", process.path("draft").path("title").asString());
            assertEquals("真实保存画面", process.path("draft").path("shots").get(0).path("visual").asString());
            assertEquals("SAVED", process.path("draft").path("shots").get(0).path("state").asString());
            assertEquals("WRITING", process.path("draft").path("shots").get(2).path("state").asString());
            chatStreams.flush(owner);
            assertEquals(json.treeToValue(process, ChatProcess.class), views().messages(owner.projectId()).getFirst().process());
            try (var reconnect = connect(server, owner, "owner")) {
                assertEquals(process, reconnect.next("chat.sync").path("drafts").get(0).path("process"));
            }
            assertEquals(0, planDrafts.find(other.unitId(), other.userId()) == null ? 0 : 1);
            assertNull(chatProcesses.merge(other, null));
            assertEquals(0, scalar("SELECT COUNT(*) FROM usage_call WHERE authorization_id=" + owner.userId()));
        }
    }

    @Test void finalFlushRefreshesLatestDatabasePageAndTerminalViewsStopRunningActivities() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, process(List.of(writing(3, "最后一镜草稿"))))).statusCode());
            stream.next("chat.snapshot"); page(owner, true, 3, "最终数据库画面");
            chatStreams.flush(owner);
            var persisted = chatProcesses.stored(projects.message(owner.agentMessageId()).orElseThrow().payloadJson());
            assertEquals(3, persisted.draft().savedShots()); assertTrue(persisted.draft().complete());
            assertTrue(persisted.draft().shots().stream().allMatch(s -> "SAVED".equals(s.state())));
            sql("UPDATE business_task SET status='SUCCEEDED' WHERE id=" + owner.taskId());
            sql("UPDATE project_message SET status='DONE',content='完成' WHERE id=" + owner.agentMessageId());
            assertEquals("DONE", views().messages(owner.projectId()).getFirst().process().activities().getFirst().status());
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(2, process(List.of(writing(1, "终态迟到旧草稿"))))).statusCode());
            assertEquals(persisted, chatProcesses.stored(projects.message(owner.agentMessageId()).orElseThrow().payloadJson()));
        }
    }

    @Test void cancellationRequestKeepsProcessFlushableButLateHostEventsCannotReplaceIt() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId()); var stream = connect(server, owner, "owner")) {
            stream.next("chat.sync");
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(1, process(List.of(writing(1, "中断保留的草稿"))))).statusCode());
            stream.next("chat.snapshot");
            assertTrue(units(mock(com.vimix.agent.service.AgentHostClient.class)).cancel(owner.userId(), owner.taskId()));
            stream.noEvent(); page(owner, false, 1, "取消确认前已持久镜头"); chatStreams.flush(owner);
            assertEquals(1, chatProcesses.stored(projects.message(owner.agentMessageId()).orElseThrow().payloadJson()).draft().savedShots());
            assertEquals(200, post(server, owner, "/chat-stream", snapshot(2, process(List.of(writing(1, "不该覆盖"))))).statusCode());
            try (var reconnect = connect(server, owner, "owner")) {
                assertEquals("中断保留的草稿", reconnect.next("chat.sync").path("drafts").get(0).path("process").path("draft").path("shots").get(0).path("visual").asString());
            }
            sql("UPDATE business_task SET status='CANCELLED' WHERE id=" + owner.taskId());
            sql("UPDATE project_message SET status='FAILED' WHERE id=" + owner.agentMessageId());
            assertEquals("FAILED", views().messages(owner.projectId()).getFirst().process().activities().getFirst().status());
        }
    }

    @Test void escapedSavedPagesStayBoundedWithoutLosingSavedShotNumbers() {
        var owner = chatting(); page(owner, false, 120, "\u0001".repeat(1000));
        var process = chatProcesses.merge(owner, null);
        assertEquals(120, process.draft().savedShots()); assertEquals(120, process.draft().shots().size());
        assertTrue(ChatProcessService.serializedChars(process) <= ChatProcessService.MAX_JSON_CHARS);
        assertDoesNotThrow(() -> ChatProcessService.validate(process));
    }

    @Test void legacySavedPlanUsesActualShotsAndRefusesAnotherProjectsPlan() {
        var owner = chatting(); var other = chatting();
        var key = new GeneratedId();
        chatPlans.insert(key, new PlanRow(0, owner.projectId(), 1, "DRAFT", "旧接口真实完整方案", null, "原句", null,
                null, null, null, "AGENT", false, Instant.now(), null), Instant.now());
        chatPlans.insertShot(new GeneratedId(), new ShotRow(0, key.getId(), 1, 6000, "真实首帧", "真实原句", "字幕", "男友 NATIVE 0—6000ms",
                "IMAGE_TO_VIDEO", "从门口慢慢走到河边并回头", null, false));
        sql("UPDATE agent_unit SET saved_plan_id=" + key.getId() + " WHERE unit_id='" + owner.unitId() + "'");
        var result = chatProcesses.refresh(owner, process(List.of(writing(1, "主机未保存内容"))));
        assertEquals(1, result.draft().savedShots()); assertTrue(result.draft().complete());
        assertEquals("真实首帧", result.draft().shots().getFirst().visual());
        assertEquals("从门口慢慢走到河边并回头", result.draft().shots().getFirst().action());
        assertEquals("男友 视频原生对白 0—6000ms", result.draft().shots().getFirst().audioNote());
        assertEquals("SAVED", result.draft().shots().getFirst().state());
        sql("UPDATE agent_unit SET saved_plan_id=" + key.getId() + " WHERE unit_id='" + other.unitId() + "'");
        assertNull(chatProcesses.refresh(other, null));
    }

    @Test void hostProcessBoundsAndOwnershipAreEnforcedByTheActualCallback() throws Exception {
        var owner = chatting(); var other = chatting();
        try (var server = http(owner.userId(), other.userId())) {
            var hiddenLabel = new ChatProcess(List.of(new ChatActivity("a", "tool arguments secret", "RUNNING", 0)), null);
            var longTitle = new ChatProcess(List.of(), new ChatDraft("x".repeat(101), 18.0, 0, 0, false, List.of()));
            var tooMany = new ChatProcess(java.util.stream.IntStream.range(0,65)
                    .mapToObj(i -> new ChatActivity("a"+i, "正在思考", "RUNNING", 0)).toList(), null);
            for (var invalid : List.of(hiddenLabel, longTitle, tooMany))
                assertEquals(400, post(server, owner, "/chat-stream", snapshot(1, invalid)).statusCode());
            assertEquals(401, post(server, owner, "/chat-stream", snapshot(1, process(List.of(writing(1, "私有")))), "internal-fixture", unitToken(other)).statusCode());
            assertNull(projects.message(owner.agentMessageId()).orElseThrow().payloadJson());
            // Old hosts omit process and continue to use the existing protocol successfully.
            assertEquals(200, post(server, owner, "/chat-stream", new UnitChatSnapshot(1, List.of(new AssistantDraft("old", "旧客户端正文")), null)).statusCode());
            assertEquals("旧客户端正文", projects.message(owner.agentMessageId()).orElseThrow().content());
        }
    }

    @Test void failedMessageRetainsUnsavedPublicStoryboardWithoutClaimingSavedOrCompleted() {
        var owner = chatting();
        chatStreams.snapshot(owner, snapshot(1, process(List.of(writing(1, "失败前正在写的镜头")))));
        sql("UPDATE business_task SET status='FAILED' WHERE id=" + owner.taskId());
        sql("UPDATE project_message SET status='FAILED' WHERE id=" + owner.agentMessageId());
        var result = views().messages(owner.projectId()).getFirst().process();
        assertEquals("FAILED", result.activities().getFirst().status());
        assertFalse(result.draft().complete()); assertEquals(0, result.draft().savedShots());
        assertEquals("WRITING", result.draft().shots().getFirst().state());
        assertEquals("失败前正在写的镜头", result.draft().shots().getFirst().visual());
    }

    @Test void aggregateSseBudgetIncludesActualSerializedProcessAndCanOmitPreviewWithoutBlockingText() {
        var owner = chatting();
        var events = new ArrayList<ChatActivity>();
        for (int i = 0; i < 64; i++) events.add(new ChatActivity("e" + i, "正在思考", "RUNNING", i));
        var rows = new ArrayList<ChatShot>();
        for (int i = 1; i <= 120; i++) rows.add(writing(i, "x".repeat(500)));
        var largeProcess = new ChatProcess(events, new ChatDraft("大过程", 7200.0, 0, 0, false, rows));
        ChatProcessService.validate(largeProcess);
        try (var hub = new ChatStreamHub(Clock.systemUTC())) {
            String control = "\u0001".repeat(262_144);
            hub.publish("a", owner.userId(), new ChatSnapshot(owner.projectId(), owner.taskId(), owner.agentMessageId(), 1, control, "正在生成回复…"));
            hub.publish("b", owner.userId(), new ChatSnapshot(owner.projectId(), owner.taskId() + 1, owner.agentMessageId() + 1, 1,
                    "x".repeat(120_000), "正在生成回复…", largeProcess));
            assertEquals("x".repeat(120_000), hub.current("b", owner.userId()).orElseThrow().content());
            assertNull(hub.current("b", owner.userId()).orElseThrow().process());
        }
    }
}
