package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.mapper.AgentPlanDraftMapper;
import com.vimix.agent.model.AgentModels.ToolReply;
import com.vimix.agent.service.AgentPlanDraftService;
import com.vimix.agent.service.AgentToolService.PlanArgs;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Isolated real MySQL: partial plans, deduplication, rollback and cancellation. No models or billing. */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentPlanDraftMysqlTest extends ProjectConversationMysqlFixture {
    private AgentPlanDraftService drafts;
    private AgentPlanDraftMapper draftRows;
    private final com.vimix.workbench.mapper.AutomaticVideoRepairMapper repairs=mock(com.vimix.workbench.mapper.AutomaticVideoRepairMapper.class);
    private final AtomicReference<String> revision = new AtomicReference<>("a".repeat(64));

    @BeforeAll void draftServices() {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()"
                + " AND table_name='agent_unit' AND column_name='transcription_json'", Integer.class) == 0)
            jdbc.execute("ALTER TABLE agent_unit ADD COLUMN transcription_json JSON NULL");
        draftRows = mapper(AgentPlanDraftMapper.class);
        var canvas = mock(ElementCanvasService.class);
        when(canvas.view(anyLong(), anyLong())).thenAnswer(call -> {
            var result = mock(ElementCanvasService.CanvasView.class);
            when(result.revision()).thenReturn(revision.get()); return result;
        });
        drafts = proxy(new AgentPlanDraftService(draftRows, projects, tasks, canvas, json), AgentPlanDraftService.class);
        drafts.configureAutomaticRepairs(repairs);
    }

    @Test void repairRejectsSixPhaseJobsAndAcceptsThreeWholeActionSegmentsWithoutPublishingRejectedDraft() {
        var unit=unit(); var calls=new AtomicInteger();
        when(repairs.contextForPlanTask(unit.taskId())).thenReturn(repairContext());
        var tooMany=repairBatch(2,2,2,2.03,1.79,1.78);
        var rejected=assertThrows(BusinessException.class,()->drafts.save(unit,tooMany,save(unit,calls)));
        assertTrue(rejected.getMessage().contains("最多3"));
        assertNull(draftRows.find(unit.unitId(),unit.userId())); assertEquals(0,calls.get());
        var actual=repairBatch(6,2.03,3.57);
        assertTrue(reply(drafts.save(unit,actual,save(unit,calls))).path("complete").asBoolean());
        assertEquals(1,calls.get());
        var plan=planService.detail(unit.userId(),tasks.unit(unit.unitId()).orElseThrow().savedPlanId());
        assertEquals(11600,plan.totalDurationMs()); assertEquals(3,plan.shots().size());
        assertEquals("男友沿河边向前走",plan.shots().getFirst().prompt());
    }

    @Test void repairCannotReduceDurationCrossPhysicalCutChangeCanvasOrPartiallyFreezeSmallPlan() {
        var unit=unit(); var calls=new AtomicInteger();
        when(repairs.contextForPlanTask(unit.taskId())).thenReturn(repairContext());
        var partial=repairBatch(6,2.03,3.57); partial.put("finalBatch",false);
        assertThrows(BusinessException.class,()->drafts.save(unit,partial,save(unit,calls)));
        var crossed=repairBatch(6,5.6);
        assertTrue(assertThrows(BusinessException.class,()->drafts.save(unit,crossed,save(unit,calls)))
                .getMessage().contains("8030ms"));
        var shorter=repairBatch(6,2.03); shorter.put("targetDurationSec",8.03);
        assertThrows(BusinessException.class,()->drafts.save(unit,shorter,save(unit,calls)));
        var changed=repairBatch(6,2.03,3.57); changed.put("expectedCanvasRevision","b".repeat(64));
        assertThrows(BusinessException.class,()->drafts.save(unit,changed,save(unit,calls)));
        var mutate=repairBatch(6,2.03,3.57); mutate.putObject("elements");
        assertThrows(BusinessException.class,()->drafts.save(unit,mutate,save(unit,calls)));
        assertNull(draftRows.find(unit.unitId(),unit.userId())); assertEquals(0,calls.get());
    }

    private String repairContext() {
        var node=json.createObjectNode().put("sourceTaskId",127).put("maxShots",3).put("targetDurationMs",11600)
                .put("maxShotDurationMs",6000).put("expectedCanvasRevision",revision.get());
        node.putArray("physicalCutEndsMs").add(8030);
        return json.writeValueAsString(node);
    }

    private ObjectNode repairBatch(double... durations) {
        var value=batch(1,durations.length,true,11.6);
        for(int i=0;i<durations.length;i++) {
            var shot=(ObjectNode)value.path("shots").get(i); shot.put("durationSec",durations[i]);
            ((ObjectNode)shot.path("execution")).putArray("speech");
        }
        return value;
    }

    @Test void threePagesPersistWithoutPublishingAndFinalSaveIsIdempotent() {
        var unit = unit(); var finalCalls = new AtomicInteger();
        var first = batch(1, 12, false, 150.0);
        JsonNode progress = reply(drafts.save(unit, first, save(unit, finalCalls)));
        assertEquals(12, progress.path("savedShots").asInt()); assertEquals(13, progress.path("nextStartShot").asInt());
        assertFalse(progress.path("complete").asBoolean()); assertEquals(0, count("plan_version", unit.projectId()));
        assertEquals("DRAFT", projects.find(unit.userId(), unit.projectId()).orElseThrow().status());
        assertEquals(12, reply(drafts.save(unit, first, save(unit, finalCalls))).path("savedShots").asInt());
        var second = batch(13, 12, false, null);
        assertEquals(24, reply(drafts.save(unit, second, save(unit, finalCalls))).path("savedShots").asInt());
        var last = batch(25, 1, true, null);
        var done = reply(drafts.save(unit, last, save(unit, finalCalls)));
        assertTrue(done.path("complete").asBoolean()); assertEquals(150, done.path("durationSec").asInt());
        assertEquals(1, finalCalls.get()); assertEquals(1, count("plan_version", unit.projectId()));
        var saved = planService.detail(unit.userId(), tasks.unit(unit.unitId()).orElseThrow().savedPlanId());
        assertEquals(25, saved.shots().size()); assertEquals(150_000, saved.totalDurationMs());
        assertEquals("小心河边", saved.shots().getFirst().copyText());
        assertEquals("IMAGE_TO_VIDEO", saved.shots().getFirst().generationMethod());
        assertEquals("河边静态起始画面", saved.shots().getFirst().visual());
        assertTrue(saved.shots().getFirst().audioNote().contains("NATIVE"));
        assertEquals(25, saved.plan().scriptText().split("\n").length);
        assertTrue(reply(drafts.save(unit, last, save(unit, finalCalls))).path("complete").asBoolean());
        assertTrue(reply(drafts.save(unit, first, save(unit, finalCalls))).path("complete").asBoolean());
        assertEquals(1, finalCalls.get()); assertEquals(1, count("plan_version", unit.projectId()));
        assertEquals("完整方案已保存，正在整理结果…", tasks.unit(unit.unitId()).orElseThrow().progressText());
    }

    @Test void publicProcessUsesActualNormalizedPagesAndFinalPublishedPlan() {
        var unit = unit(); var calls = new AtomicInteger();
        var process = new ChatProcessService(draftRows, tasks, json); process.configurePlans(plans, projects);
        drafts.save(unit, batch(1, 1, false, 12.0), save(unit, calls));
        var saved = process.merge(unit, null);
        assertEquals(1, saved.draft().savedShots()); assertFalse(saved.draft().complete());
        assertEquals("SAVED", saved.draft().shots().getFirst().state());
        assertEquals("河边静态起始画面", saved.draft().shots().getFirst().visual());
        assertEquals("小心河边", saved.draft().shots().getFirst().copy());
        assertEquals("男友沿河边向前走", saved.draft().shots().getFirst().action());
        assertTrue(saved.draft().shots().getFirst().audioNote().contains("视频原生对白"));
        drafts.save(unit, batch(2, 1, true, null), save(unit, calls));
        var complete = process.refresh(unit, saved);
        assertTrue(complete.draft().complete()); assertEquals(2, complete.draft().savedShots());
        assertEquals(12, complete.draft().durationSec());
        assertTrue(complete.draft().shots().stream().allMatch(shot -> "SAVED".equals(shot.state())));
    }

    @Test void conflictingSkippedOversizedAndPartialFinalPagesDoNotOverwriteSavedPages() {
        var unit = unit(); var calls = new AtomicInteger();
        drafts.save(unit, batch(1, 1, false, 18.0), save(unit, calls));
        String before = draftRows.find(unit.unitId(), unit.userId());
        assertThrows(BusinessException.class, () -> drafts.save(unit, batch(3, 1, false, null), save(unit, calls)));
        var changed = batch(1, 1, false, 18.0); changed.put("title", "更改标题");
        assertThrows(BusinessException.class, () -> drafts.save(unit, changed, save(unit, calls)));
        assertThrows(BusinessException.class, () -> drafts.save(unit, batch(2, 13, false, null), save(unit, calls)));
        assertThrows(BusinessException.class, () -> drafts.save(unit, batch(2, 1, true, null), save(unit, calls)));
        assertEquals(before, draftRows.find(unit.unitId(), unit.userId())); assertEquals(0, calls.get());
        var metadata = batch(2, 1, false, null); metadata.put("targetDurationSec", 19);
        assertThrows(BusinessException.class, () -> drafts.save(unit, metadata, save(unit, calls)));
        assertEquals(0, count("plan_version", unit.projectId()));
    }

    @Test void fullSixMinuteTimelineUsesMillisecondPrecisionWithoutRepeatingScript() {
        var unit = unit(); var calls = new AtomicInteger();
        for (int start = 1; start <= 49; start += 12)
            drafts.save(unit, batch(start, 12, false, start == 1 ? 378.583333333 : null), save(unit, calls));
        var last = batch(61, 4, true, null);
        ((ObjectNode) last.path("shots").get(2)).put("durationSec", 4);
        ((ObjectNode) last.path("shots").get(3)).put("durationSec", 2.583);
        var done = reply(drafts.save(unit, last, save(unit, calls)));
        assertEquals(64, done.path("savedShots").asInt());
        assertEquals(378.583, done.path("durationSec").asDouble());
        assertEquals(378.583, done.path("targetDurationSec").asDouble());
        assertEquals(378583, done.path("targetDurationMs").asLong());
        assertEquals(378583, done.path("savedDurationMs").asLong());
        assertEquals(0, done.path("remainingDurationMs").asLong());
        assertEquals(378_583, planService.detail(unit.userId(), tasks.unit(unit.unitId()).orElseThrow().savedPlanId()).totalDurationMs());
        assertEquals(1, calls.get());
    }

    @Test void finalFailureRollsBackPlanAndLastPageAndCanRetryCorrectedLastPage() {
        var unit = unit(); var calls = new AtomicInteger();
        drafts.save(unit, batch(1, 1, false, 12.0), save(unit, calls));
        String before = draftRows.find(unit.unitId(), unit.userId());
        assertThrows(BusinessException.class, () -> drafts.save(unit, batch(2, 1, true, null), args -> {
            save(unit, calls).apply(args); return ToolReply.error("最终验收失败");
        }));
        assertEquals(0, count("plan_version", unit.projectId()));
        assertNull(tasks.unit(unit.unitId()).orElseThrow().savedPlanId());
        assertEquals(before, draftRows.find(unit.unitId(), unit.userId()));
        assertTrue(reply(drafts.save(unit, batch(2, 1, true, null), save(unit, calls))).path("complete").asBoolean());
        assertEquals(1, count("plan_version", unit.projectId()));
    }

    @Test void creationElementsCanBeMappedOnTheFinalPageWithoutRepeatingAllShotsOnTheFirst() {
        var unit = unit(); var calls = new AtomicInteger();
        drafts.save(unit, batch(1, 1, false, 12.0), save(unit, calls));
        var last = batch(2, 1, true, null);
        last.set("elements", json.readTree("""
                [{"type":"CHARACTER","name":"男友","description":"用户指定的男友","assetIds":[],"shotNos":[1,2]},
                 {"type":"SCENE","name":"河边","description":"安静的河边","assetIds":[],"shotNos":[1,2]}]
                """));
        assertTrue(reply(drafts.save(unit, last, args -> {
            assertEquals(2, args.elements().size());
            assertEquals(List.of(1, 2), args.elements().getFirst().shotNos());
            return save(unit, calls).apply(args);
        })).path("complete").asBoolean());
        assertEquals(1, calls.get());
    }

    @Test void canvasChangesAndCancellationStopTheOriginalDraftWithoutPublishing() {
        var unit = unit(); var calls = new AtomicInteger();
        drafts.save(unit, batch(1, 1, false, 12.0), save(unit, calls));
        revision.set("b".repeat(64));
        try { assertThrows(BusinessException.class, () -> drafts.save(unit, batch(2, 1, true, null), save(unit, calls))); }
        finally { revision.set("a".repeat(64)); }
        jdbc.update("UPDATE business_task SET status='CANCEL_REQUESTED' WHERE id=?", unit.taskId());
        assertThrows(BusinessException.class, () -> drafts.save(unit, batch(2, 1, true, null), save(unit, calls)));
        assertEquals(0, calls.get()); assertEquals(0, count("plan_version", unit.projectId()));
        assertEquals(1, json.readTree(draftRows.find(unit.unitId(), unit.userId())).path("pages").size());
    }

    @Test void draftJsonPreservesExistingTranscriptionAndVisualEvidence() {
        var unit = unit();
        jdbc.update("UPDATE agent_unit SET transcription_json=CAST(? AS JSON) WHERE unit_id=?",
                "{\"available\":true,\"segments\":[{\"text\":\"原转写\"}],\"visualEvidence\":{\"frame-1\":{\"atSec\":1.5}}}", unit.unitId());
        drafts.save(unit, batch(1, 1, false, 12.0), save(unit, new AtomicInteger()));
        String raw = jdbc.queryForObject("SELECT transcription_json FROM agent_unit WHERE unit_id=?", String.class, unit.unitId());
        assertTrue(json.readTree(raw).path("available").asBoolean());
        assertEquals("原转写", json.readTree(raw).path("segments").get(0).path("text").asString());
        assertEquals(1.5, json.readTree(raw).path("visualEvidence").path("frame-1").path("atSec").asDouble());
    }

    @Test void parallelRetryOfTheSameFinalPageSavesOnlyOnePlan() throws Exception {
        var unit = unit(); var calls = new AtomicInteger(); var page = batch(1, 2, true, 12.0);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> drafts.save(unit, page.deepCopy(), save(unit, calls)));
            var b = pool.submit(() -> drafts.save(unit, page.deepCopy(), save(unit, calls)));
            assertTrue(reply(a.get()).path("complete").asBoolean()); assertTrue(reply(b.get()).path("complete").asBoolean());
        }
        assertEquals(1, calls.get()); assertEquals(1, count("plan_version", unit.projectId()));
    }

    @Test void aNewAuthorizedTurnCanResumeEndedDraftWithoutRewritingSavedShots() {
        var original = unit(); var calls = new AtomicInteger();
        drafts.save(original, batch(1, 1, false, 12.0), save(original, calls));
        finish(original, "FAILED");
        String frozen = draftRows.find(original.unitId(), original.userId());
        var hint = drafts.resumeContext(original.userId(), original.projectId());
        assertEquals(original.unitId(), hint.path("unitId").asString());
        assertEquals(1, hint.path("savedShots").asInt()); assertEquals(2, hint.path("nextStartShot").asInt());
        assertEquals(1, hint.path("lastShots").size()); assertFalse(hint.has("pages"));
        assertEquals(6000, hint.path("savedDurationMs").asLong());
        assertEquals(12000, hint.path("targetDurationMs").asLong());
        assertEquals(6000, hint.path("remainingDurationMs").asLong());
        var next = unit(original.userId(), original.projectId());
        var page = batch(2, 1, true, null); page.put("resumeFromUnitId", original.unitId());
        assertTrue(reply(drafts.save(next, page, save(next, calls))).path("complete").asBoolean());
        assertEquals(1, calls.get()); assertEquals(2, planService.detail(next.userId(), tasks.unit(next.unitId()).orElseThrow().savedPlanId()).shots().size());
        assertEquals(frozen, draftRows.find(original.unitId(), original.userId()));
        assertEquals(2, json.readTree(draftRows.find(next.unitId(), next.userId())).path("pages").size());
    }

    @Test void continuationInheritsFrozenNullMetadataAndBuildsScriptFromAllActualSpeech() {
        var original = unit(); var calls = new AtomicInteger();
        drafts.save(original, batch(1, 1, false, 12.0), save(original, calls)); finish(original, "FAILED");
        var next = unit(original.userId(), original.projectId());
        var page = batch(2, 1, true, null); page.put("resumeFromUnitId", original.unitId());
        page.put("script", "试图在最后一批补写的脚本");
        var rejected = assertThrows(BusinessException.class, () -> drafts.save(next, page, save(next, calls)));
        assertTrue(rejected.getMessage().contains("请省略script"));
        assertNull(draftRows.find(next.unitId(), next.userId()));
        page.remove("script");
        var done = reply(drafts.save(next, page, save(next, calls)));
        assertEquals(0, done.path("remainingDurationMs").asLong()); assertEquals(12000, done.path("savedDurationMs").asLong());
        var plan = planService.detail(next.userId(), tasks.unit(next.unitId()).orElseThrow().savedPlanId());
        assertEquals("小心河边\n小心河边", plan.plan().scriptText()); assertEquals(1, calls.get());
    }

    @Test void unpersistedLastPageCanRetryOnlyTheFinalBatchFlagWithoutPublishingAHalfPlan() {
        var unit = unit(); var calls = new AtomicInteger();
        drafts.save(unit, batch(1, 1, false, 12.0), save(unit, calls));
        String saved = draftRows.find(unit.unitId(), unit.userId());
        var last = batch(2, 1, false, null);
        assertThrows(BusinessException.class, () -> drafts.save(unit, last, save(unit, calls)));
        assertEquals(saved, draftRows.find(unit.unitId(), unit.userId())); assertEquals(0, calls.get());
        last.put("finalBatch", true);
        assertTrue(reply(drafts.save(unit, last, save(unit, calls))).path("complete").asBoolean());
        assertEquals(1, calls.get()); assertEquals(2, planService.detail(unit.userId(), tasks.unit(unit.unitId()).orElseThrow().savedPlanId()).shots().size());
    }

    @Test void resumeRejectsOtherProjectRunningSourceAndChangedCanvas() {
        var original = unit(); var calls = new AtomicInteger();
        drafts.save(original, batch(1, 1, false, 12.0), save(original, calls));
        assertNull(drafts.resumeContext(original.userId(), original.projectId()));
        var next = unit(original.userId(), original.projectId());
        var page = batch(2, 1, true, null); page.put("resumeFromUnitId", original.unitId());
        assertThrows(BusinessException.class, () -> drafts.save(next, page, save(next, calls)));
        finish(original, "FAILED");
        var other = unit(original.userId(), project(original.userId()).id());
        assertThrows(BusinessException.class, () -> drafts.save(other, page, save(other, calls)));
        revision.set("b".repeat(64));
        try {
            assertNull(drafts.resumeContext(original.userId(), original.projectId()));
            assertThrows(BusinessException.class, () -> drafts.save(next, page, save(next, calls)));
        } finally { revision.set("a".repeat(64)); }
        assertNull(draftRows.find(next.unitId(), next.userId())); assertEquals(0, calls.get());
    }

    @Test void failedContinuationRollsBackTheCloneAndNewPlanButPreservesOriginalPages() {
        var original = unit(); var calls = new AtomicInteger();
        drafts.save(original, batch(1, 1, false, 12.0), save(original, calls)); finish(original, "CANCELLED");
        String frozen = draftRows.find(original.unitId(), original.userId());
        var next = unit(original.userId(), original.projectId());
        var page = batch(2, 1, true, null); page.put("resumeFromUnitId", original.unitId());
        assertThrows(BusinessException.class, () -> drafts.save(next, page, args -> {
            save(next, calls).apply(args); return ToolReply.error("最终保存未通过");
        }));
        assertNull(draftRows.find(next.unitId(), next.userId()));
        assertNull(tasks.unit(next.unitId()).orElseThrow().savedPlanId());
        assertEquals(0, count("plan_version", next.projectId()));
        assertEquals(frozen, draftRows.find(original.unitId(), original.userId()));
    }

    private AgentUnitRow unit() {
        long owner = user(); return unit(owner, project(owner).id());
    }

    private AgentUnitRow unit(long owner, long project) {
        long task = task(owner, project, "CHAT", "RUNNING");
        String id = "draft-" + key();
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,project_id,purpose,token_hash,status,created_at)"
                + " VALUES(?,?,?,?,'CHAT',?,'RUNNING',UTC_TIMESTAMP(3))", id, owner, task, project, "a".repeat(64));
        return tasks.unit(id).orElseThrow();
    }

    private void finish(AgentUnitRow unit, String status) {
        jdbc.update("UPDATE business_task SET status=? WHERE id=?", status, unit.taskId());
        jdbc.update("UPDATE agent_unit SET status=? WHERE unit_id=?", status, unit.unitId());
    }

    private Function<PlanArgs, ToolReply> save(AgentUnitRow unit, AtomicInteger calls) {
        return args -> {
            calls.incrementAndGet();
            var shots = args.shots().stream().map(shot -> new PlanService.ShotDraft((int) Math.round(shot.durationSec() * 1000),
                    shot.visual(), shot.copy(), shot.subtitle(), shot.audioNote(), shot.method(), shot.prompt(),
                    shot.sourceRange(), shot.assetIds(), shot.execution())).toList();
            var result = planService.save(unit.userId(), unit.projectId(), new PlanService.PlanDraft(args.title(), args.topic(),
                    args.script(), args.voicePlan(), args.subtitlePlan(), args.keepNotes(), args.changeNotes(), shots,
                    args.aspectRatio()), "AGENT", null, false);
            tasks.unitSaved(unit.unitId(), result.plan().id(), null, null); return ToolReply.ok("真实方案已保存");
        };
    }

    private ObjectNode batch(int start, int count, boolean last, Double total) {
        var node = json.createObjectNode(); node.put("startShot", start); node.put("finalBatch", last);
        if (start == 1) { node.put("title", "长片分批方案"); node.put("targetDurationSec", total); }
        var shots = node.putArray("shots");
        for (int i = 0; i < count; i++) {
            var shot = shots.addObject(); shot.put("durationSec", 6); shot.put("prompt", "男友沿河边向前走");
            var execution = shot.putObject("execution");
            execution.put("transition", "REBUILD").put("scene", "河边").put("camera", "平视中景")
                    .put("firstFramePrompt", "河边静态起始画面").put("startState", "男友站在河边")
                    .put("endState", "男友向前走两步").put("motionRequired", true);
            execution.putArray("effects"); execution.putArray("acceptance").add("男友完成向前两步");
            execution.putArray("speech").addObject().put("speaker", "男友").put("text", "小心河边")
                    .put("startMs", 0).put("endMs", 2500).put("source", "NATIVE").put("kind", "DIALOGUE");
        }
        return node;
    }

    private JsonNode reply(ToolReply value) { assertFalse(value.isError()); return json.readTree(value.content().getFirst().text()); }
}
