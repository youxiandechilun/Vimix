package com.vimix.agent.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.mapper.AgentTranscriptMapper;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.MediaEvidenceService;
import com.vimix.analysis.service.RuleService;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.service.StorageService;
import com.vimix.creator.service.CommentService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.ElementCanvasService;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.ProjectBriefService;
import com.vimix.workbench.service.ProjectBriefService.Brief;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** project_get 返回完整最新方案；来源过时的单图优化不能覆盖另一轮新方案。 */
class CandidateFeedbackToolTest {
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final ProjectBriefService briefs = mock(ProjectBriefService.class);
    private final PlanService plans = mock(PlanService.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentAudioToolService audio = mock(AgentAudioToolService.class);
    private final ModelCatalogService catalog = mock(ModelCatalogService.class);
    private final ElementCanvasService canvas = mock(ElementCanvasService.class);
    private final com.vimix.workbench.service.ProjectAgentContextService contexts = mock(com.vimix.workbench.service.ProjectAgentContextService.class);
    private final com.vimix.workbench.service.ProjectCanvasElementService elements = mock(com.vimix.workbench.service.ProjectCanvasElementService.class);
    private final AgentToolService service = new AgentToolService(tasks, briefs, plans, mock(AnalysisService.class),
            mock(RuleService.class), mock(ReferenceService.class), mock(MediaEvidenceService.class),
            mock(CommentService.class), mock(StorageService.class), catalog, json,
            mock(TranscriptService.class), canvas, mock(AgentTranscriptMapper.class), mock(AgentCreativeToolService.class), audio, contexts, elements);

    @BeforeEach
    void prepare() {
        var referenceCanvas = mock(ElementCanvasService.CanvasView.class);
        when(referenceCanvas.source()).thenReturn("REFERENCE");
        when(canvas.view(7, 3)).thenReturn(referenceCanvas);
        when(catalog.resolve(anyLong(), any(), any())).thenThrow(new com.vimix.common.web.BusinessException(
                com.vimix.common.web.ErrorCode.MODEL_UNAVAILABLE, "测试账号尚未配置媒体模型"));
        when(audio.handle(any(), eq("vimix_audio_get"), any())).thenReturn(com.vimix.agent.model.AgentModels.ToolReply.ok("{}"));
        when(plans.planRow(30)).thenReturn(plan(30));
        when(tasks.find(300)).thenReturn(Optional.of(new TaskRow(300, 7, 3L, 102L, "CHAT", "RUNNING", "chat:3:current-request", 30L,
                null, 40L, 1L, 2L, null, null, "unit", "run", null, null, false, Instant.EPOCH, Instant.EPOCH)));
        when(briefs.brief(7, 3)).thenReturn(new Brief(3, "STYLE", "NONE", "项目", null, null, null, null,
                List.of(), null, null, List.of(), List.of(), "方案标题", 1, "CONFIRMED", "事实约束", List.of(), false));
    }

    @Test
    void projectGetContainsCompleteLatestScriptShotsAndAssetLinks() {
        var latest = plan(30);
        when(plans.latest(3)).thenReturn(latest);
        when(plans.detail(7, 30)).thenReturn(detail(latest));
        var context = json.createObjectNode(); context.set("latestPlanDetail", json.valueToTree(detail(latest)));
        when(contexts.context(7, 3, "current-request")).thenReturn(context);
        var reply = service.handle(unit(null), "vimix_project_get", json.createObjectNode());
        assertFalse(reply.isError());
        var data = json.readTree(reply.content().getFirst().text());
        assertEquals("完整脚本文字", data.path("latestPlanDetail").path("plan").path("scriptText").asText());
        assertEquals("必须保留的第二镜头", data.path("latestPlanDetail").path("shots").get(1).path("prompt").asText());
        assertEquals(200, data.path("latestPlanDetail").path("shotAssets").path("302").get(0).asLong());
        assertFalse(data.path("mediaWorkflow").path("video").path("available").asBoolean());
        assertEquals(720, data.path("mediaWorkflow").path("output").path("width").asInt());
        verify(contexts).context(7, 3, "current-request");
    }

    @Test
    void newerPlanFromAnotherRoundBlocksOldFeedbackSave() {
        when(plans.latest(3)).thenReturn(plan(40));
        var reply = service.handle(unit(null), "vimix_plan_save", planArgs());
        assertTrue(reply.isError());
        assertTrue(reply.content().getFirst().text().contains("方案已在本轮优化期间更新"));
        verify(plans, never()).save(anyLong(), anyLong(), any(), anyString(), any(), anyBoolean(), any());
        verify(tasks, never()).unitSaved(anyString(), any(), any(), any());
    }

    @Test
    void matchingSourceOrThisUnitsOwnDraftCanBeSavedAsNewDraft() {
        when(plans.latest(3)).thenReturn(plan(30));
        when(plans.save(eq(7L), eq(3L), any(), eq("AGENT"), eq(30L), eq(false), eq(30L))).thenReturn(detail(plan(31)));
        var first = service.handle(unit(null), "vimix_plan_save", planArgs());
        assertFalse(first.isError());
        verify(tasks).unitSaved("unit", 31L, null, null);
        when(plans.latest(3)).thenReturn(plan(31));
        when(plans.save(eq(7L), eq(3L), any(), eq("AGENT"), eq(31L), eq(false), eq(31L))).thenReturn(detail(plan(32)));
        var second = service.handle(unit(31L), "vimix_plan_save", planArgs());
        assertFalse(second.isError());
        assertTrue(second.content().getFirst().text().contains("用户一次确认模型和整条费用"));
        assertTrue(second.content().getFirst().text().contains("尚未开始生成"));
    }

    @Test
    void explicitDurationMustMatchTimelineBeforeAnyDraftIsSaved() {
        when(plans.latest(3)).thenReturn(plan(30));
        var args = (tools.jackson.databind.node.ObjectNode) planArgs();
        args.put("targetDurationSec", 10);
        var reply = service.handle(unit(null), "vimix_plan_save", args);
        assertTrue(reply.isError());
        assertTrue(reply.content().getFirst().text().contains("时长"));
        verify(plans, never()).save(anyLong(), anyLong(), any(), anyString(), any(), anyBoolean(), any());
        verify(tasks, never()).unitSaved(anyString(), any(), any(), any());
    }

    @Test
    void explicitLandscapeAndMatchingDurationAreSavedForReview() {
        when(plans.latest(3)).thenReturn(plan(30));
        when(plans.save(eq(7L), eq(3L), any(), eq("AGENT"), eq(30L), eq(false), eq(30L)))
                .thenReturn(detail(plan(31)));
        var args = (tools.jackson.databind.node.ObjectNode) planArgs();
        args.put("targetDurationSec", 3);
        args.put("aspectRatio", "16:9");
        var reply = service.handle(unit(null), "vimix_plan_save", args);
        assertFalse(reply.isError());
        var draft = org.mockito.ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).save(eq(7L), eq(3L), draft.capture(), eq("AGENT"), eq(30L), eq(false), eq(30L));
        assertEquals("16:9", draft.getValue().aspectRatio());
        assertEquals(3000, draft.getValue().shots().getFirst().durationMs());
        assertTrue(reply.content().getFirst().text().contains("尚未开始生成"));
    }

    @Test
    void fullLengthDraftCanBeSavedWithoutPreexistingAudioOrConfiguredMediaModels() {
        when(plans.latest(3)).thenReturn(plan(30));
        when(plans.save(eq(7L), eq(3L), any(), eq("AGENT"), eq(30L), eq(false), eq(30L)))
                .thenReturn(detail(plan(31)));
        var args = (tools.jackson.databind.node.ObjectNode) planArgs();
        args.put("targetDurationSec", 379);
        var shots = args.putArray("shots");
        // Six-minute reference remains complete while every generated segment fits the six-second model.
        for (int i = 0; i < 64; i++) {
            var shot = planArgs().path("shots").get(0).deepCopy();
            ((tools.jackson.databind.node.ObjectNode) shot).put("durationSec", i == 63 ? 1 : 6);
            shots.add(shot);
        }
        var reply = service.handle(unit(null), "vimix_plan_save", args);
        assertFalse(reply.isError());
        var draft = org.mockito.ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).save(eq(7L), eq(3L), draft.capture(), eq("AGENT"), eq(30L), eq(false), eq(30L));
        assertEquals(379_000, draft.getValue().shots().stream().mapToInt(PlanService.ShotDraft::durationMs).sum());
        assertEquals(64, draft.getValue().shots().size());
        verifyNoInteractions(audio, catalog);
        verify(tasks).unitSaved("unit", 31L, null, null);
    }

    @Test
    void nativeAndFutureSynthesizedSpeechDoNotRequireAudioFilesToSaveDraft() {
        when(plans.latest(3)).thenReturn(plan(30));
        when(plans.save(eq(7L), eq(3L), any(), eq("AGENT"), eq(30L), eq(false), eq(30L)))
                .thenReturn(detail(plan(31)));
        for (String source : List.of("NATIVE", "SYNTHESIZED")) {
            var args = (tools.jackson.databind.node.ObjectNode) planArgs();
            var shot = (tools.jackson.databind.node.ObjectNode) args.path("shots").get(0);
            shot.put("copy", "小心河边");
            var execution = (tools.jackson.databind.node.ObjectNode) shot.path("execution");
            var speech = execution.putArray("speech").addObject();
            speech.put("speaker", "男友").put("voice", "ash").put("text", "小心河边")
                    .put("startMs", 0).put("endMs", 2500).put("source", source)
                    .put("kind", "NATIVE".equals(source) ? "DIALOGUE" : "OFFSCREEN_DIALOGUE");
            assertFalse(service.handle(unit(null), "vimix_plan_save", args).isError());
        }
        verifyNoInteractions(audio, catalog);
        verify(tasks, times(2)).unitSaved("unit", 31L, null, null);
    }

    @Test
    void planAndDistinctCharactersScenesUseOneRevisionCheckedSave() {
        when(plans.latest(3)).thenReturn(plan(30));
        when(elements.savePlanAndElements(eq(7L), eq(3L), any(), eq("AGENT"), eq(30L), eq(false), eq(30L), any()))
                .thenReturn(detail(plan(31)));
        var args = (tools.jackson.databind.node.ObjectNode) planArgs();
        args.put("expectedCanvasRevision", "a".repeat(64));
        args.set("elements", json.readTree("""
                [{"id":"CEperson1","type":"CHARACTER","name":"人物甲","description":"彩色与黑白是同一人","assetIds":[100,101],"shotNos":[1]},
                 {"type":"CHARACTER","name":"人物乙","description":"第二人物主视图","assetIds":[200],"shotNos":[2]},
                 {"type":"SCENE","name":"侧廊","description":"只有文字设定","assetIds":[],"shotNos":[2]}]
                """));
        var reply = service.handle(unit(null), "vimix_plan_save", args);
        assertFalse(reply.isError());
        var request = org.mockito.ArgumentCaptor.forClass(com.vimix.workbench.service.ProjectCanvasElementService.SaveRequest.class);
        verify(elements).savePlanAndElements(eq(7L), eq(3L), any(), eq("AGENT"), eq(30L), eq(false), eq(30L), request.capture());
        assertEquals("a".repeat(64), request.getValue().expectedRevision());
        assertEquals(3, request.getValue().elements().size());
        assertEquals(List.of(100L, 101L), request.getValue().elements().getFirst().assetIds());
        assertNull(request.getValue().elements().get(1).id());
        assertTrue(request.getValue().elements().get(2).assetIds().isEmpty());
        verify(plans, never()).save(anyLong(), anyLong(), any(), anyString(), any(), anyBoolean(), any());
        verify(tasks).unitSaved("unit", 31L, null, null);
    }

    @Test
    void canvasConflictDoesNotReportNewPlanSaved() {
        when(plans.latest(3)).thenReturn(plan(30));
        when(elements.savePlanAndElements(anyLong(), anyLong(), any(), anyString(), any(), anyBoolean(), any(), any()))
                .thenThrow(new com.vimix.common.web.BusinessException(com.vimix.common.web.ErrorCode.VERSION_CONFLICT, "画布已更新"));
        var args = (tools.jackson.databind.node.ObjectNode) planArgs();
        args.put("expectedCanvasRevision", "a".repeat(64));
        args.set("elements", json.readTree("[{\"type\":\"SCENE\",\"name\":\"侧廊\",\"description\":\"文字设定\",\"assetIds\":[],\"shotNos\":[1]}]"));
        var reply = service.handle(unit(null), "vimix_plan_save", args);
        assertTrue(reply.isError());
        assertEquals("画布已更新", reply.content().getFirst().text());
        verify(tasks, never()).unitSaved(anyString(), any(), any(), any());
    }

    @Test
    void creationPlanCannotLeavePeopleAndScenesOnlyInChatText() {
        var creation = mock(ElementCanvasService.CanvasView.class);
        when(creation.source()).thenReturn("CREATION");
        when(canvas.view(7, 3)).thenReturn(creation);
        var reply = service.handle(unit(null), "vimix_plan_save", planArgs());
        assertTrue(reply.isError());
        assertTrue(reply.content().getFirst().text().contains("同步画布元素"));
        verify(plans, never()).save(anyLong(), anyLong(), any(), anyString(), any(), anyBoolean(), any());
        verify(tasks, never()).unitSaved(anyString(), any(), any(), any());
    }

    @Test
    void workflowExposesCurrentLandscapeAndBothAvailableOutputModes() {
        var context = json.createObjectNode();
        var detail = json.createObjectNode();
        detail.putObject("plan").put("aspectRatio", "16:9");
        context.set("latestPlanDetail", detail);
        when(contexts.context(7, 3, "current-request")).thenReturn(context);
        var reply = service.handle(unit(null), "vimix_project_get", json.createObjectNode());
        assertFalse(reply.isError());
        var workflow = json.readTree(reply.content().getFirst().text()).path("mediaWorkflow");
        assertEquals("16:9", workflow.path("output").path("aspectRatio").asText());
        assertEquals(1280, workflow.path("output").path("width").asInt());
        assertEquals(720, workflow.path("output").path("height").asInt());
        assertEquals(2, workflow.path("outputModes").size());
    }

    private tools.jackson.databind.JsonNode planArgs() {
        return json.readTree("{\"title\":\"优化方案\",\"script\":\"完整脚本\",\"shots\":[{\"durationSec\":3,"
                + "\"visual\":\"优化后的画面\",\"method\":\"IMAGE_TO_VIDEO\",\"prompt\":\"调亮背景\",\"assetIds\":[100],"
                + "\"execution\":{\"transition\":\"REBUILD\",\"scene\":\"室内\",\"camera\":\"平视\",\"firstFramePrompt\":\"起始构图\","
                + "\"startState\":\"正面站立\",\"endState\":\"向右转身\",\"motionRequired\":true,\"speech\":[],\"effects\":[],\"acceptance\":[\"完成转身\"]}}]}");
    }
    private static PlanDetail detail(PlanRow plan) {
        return new PlanDetail(plan, List.of(
                new ShotRow(301, plan.id(), 1, 3000, "目标画面", "第一镜口播", "字幕", "音效", "IMAGE_TO_VIDEO", "目标提示词", null, false),
                new ShotRow(302, plan.id(), 2, 3000, "第二镜画面", "第二镜口播", "字幕2", "音乐", "IMAGE_TO_VIDEO", "必须保留的第二镜头", null, false)),
                Map.of(301L, List.of(100L), 302L, List.of(200L)));
    }
    private static PlanRow plan(long id) {
        return new PlanRow(id, 3, 1, "DRAFT", "方案标题", "主题", "完整脚本文字", "声音", "字幕", "保留", "修改",
                "AGENT", false, Instant.EPOCH, null);
    }
    private static AgentUnitRow unit(Long savedPlan) {
        return new AgentUnitRow("unit", 7, 300, 3L, "CHAT", "hash", "RUNNING", null, null, savedPlan, null, null,
                102L, "run", false, null, Instant.EPOCH, null);
    }
}
