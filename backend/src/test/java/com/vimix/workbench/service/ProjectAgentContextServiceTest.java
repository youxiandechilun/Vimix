package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.ShotObservation;
import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.model.AnalysisModels.TranscriptionCoverage;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.audio.model.AudioModels.Timeline;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.CreativeStateMapper;
import com.vimix.workbench.model.CreativeStateModels.State;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class ProjectAgentContextServiceTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final ProjectBriefService briefs = mock(ProjectBriefService.class);
    private final PlanService plans = mock(PlanService.class);
    private final ElementCanvasService canvas = mock(ElementCanvasService.class);
    private final AudioTimelineService audio = mock(AudioTimelineService.class);
    private final CreativeStateMapper messages = mock(CreativeStateMapper.class);
    private final ModelCatalogService catalog = mock(ModelCatalogService.class);
    private final com.vimix.workbench.mapper.TaskMapper sourceTasks = mock(com.vimix.workbench.mapper.TaskMapper.class);
    private final com.vimix.agent.mapper.AgentTranscriptMapper sourceTranscripts = mock(com.vimix.agent.mapper.AgentTranscriptMapper.class);
    private final ProjectAgentContextService service = new ProjectAgentContextService(briefs, plans, canvas, audio, messages, json);

    @BeforeEach void prepare() {
        service.configureCatalog(catalog);
        service.configurePhysicalEvidence(sourceTasks,sourceTranscripts);
        var brief = json.readValue("""
                {"projectId":20,"mode":"REFERENCE","referenceId":1280,"title":"完整复刻","selectedAnalysesTruncated":false}
                """, ProjectBriefService.Brief.class);
        when(briefs.brief(7, 20)).thenReturn(brief);
        when(messages.conversation(20, "current-request")).thenReturn(List.of());
        when(audio.get(7, 20)).thenReturn(new Timeline(3, 1.0, List.of()));
        ModelRow video = json.readValue("""
                {"id":5,"displayName":"当前视频模型","kind":"VIDEO","protocol":"yuanai-video",
                 "inputTypes":"text,image","maxDurationSeconds":12,"acceptsImages":true,
                 "supportsCancel":false,"enabled":true,"isDev":false}
                """, ModelRow.class);
        for (var kind : List.of(Kind.VIDEO, Kind.IMAGE, Kind.SPEECH)) {
            when(catalog.resolve(7, kind, null)).thenReturn(new ModelCatalogService.Resolved(video, null, "USER"));
        }
        when(canvas.view(7, 20)).thenReturn(view());
        when(canvas.planningIntent(any(ElementCanvasService.CanvasView.class))).thenCallRealMethod();
        when(canvas.brief(any(ElementCanvasService.CanvasView.class))).thenReturn(Map.of("elements", List.of("duplicate"), "revision", "r3"));
    }

    @Test void firstQuickAndDetailedRequestsUseActualPhysicalCutsInsteadOfSixNarrativePhases() {
        var current=physicalReference();
        assertEquals(6,current.report().shots().size());
        JsonNode originalReport=json.valueToTree(current.report());
        sourceEvidence("""
                {"visualEvidence":{"durationSec":11.6,"shots":[{"startSec":0,"endSec":8.03},{"startSec":8.03,"endSec":11.6}],
                  "frames":{"frame-1":{"label":"frame-1","shotIndex":1,"atSec":0.1}}}}
                """);
        for(var context:List.of(service.contextForQuickPlan(7,20,"current-request"),service.contextForChat(7,20,"current-request"))) {
            var actual=context.path("actualPhysicalShots");
            assertEquals(2,actual.size());assertEquals(1,actual.get(0).path("shotIndex").asInt());
            assertEquals(0,actual.get(0).path("startMs").asLong());assertEquals(8030,actual.get(0).path("endMs").asLong());
            assertEquals(8030,actual.get(1).path("startMs").asLong());assertEquals(11600,actual.get(1).path("endMs").asLong());
            var budget=context.path("referenceExecutionBudget");
            assertTrue(budget.path("available").asBoolean());assertEquals(3,budget.path("recommendedMaxShots").asInt());
            assertEquals(6000,budget.path("maxShotDurationMs").asLong());assertEquals(11600,budget.path("targetDurationMs").asLong());
            assertEquals(777,budget.path("analysisTaskId").asLong());assertEquals(4,budget.path("analysisId").asLong());
            assertEquals("ANALYSIS_UNIT_VISUAL_EVIDENCE",budget.path("source").asString());
            assertTrue(context.path("contextPolicy").asString().contains("本轮用户明确修改切镜、剧情或总时长的要求优先"));
            assertFalse(json.writeValueAsString(actual).contains("frame-1"),"physical timing must not load images or copy frame metadata");
        }
        assertEquals(originalReport,json.valueToTree(current.report()),"saved authored report remains intact");
        verify(sourceTranscripts,times(2)).find("current-analysis-unit",7);
    }

    @Test void physicalBudgetUsesCurrentProviderLimitAndNotOldPlanDuration() {
        physicalReference();sourceEvidence("""
                {"visualEvidence":{"shots":[{"startSec":0,"endSec":8.03},{"startSec":8.03,"endSec":11.6}]}}
                """);
        var oldPlan=new com.vimix.workbench.model.WorkbenchRows.PlanRow(42,20,1,"CONFIRMED","旧方案",null,"原句",
                null,null,null,null,"AGENT",false,Instant.EPOCH,null,"VIDEO","16:9");
        var detail=mock(PlanService.PlanDetail.class);when(plans.latest(20)).thenReturn(oldPlan);when(plans.detail(7,42)).thenReturn(detail);
        when(detail.plan()).thenReturn(oldPlan);when(detail.totalDurationMs()).thenReturn(20000);
        ModelRow video=json.readValue("""
                {"id":8,"displayName":"新视频模型","kind":"VIDEO","protocol":"ark-video","inputTypes":"text,image","maxDurationSeconds":30,
                 "acceptsImages":true,"supportsCancel":false,"enabled":true,"isDev":false}
                """,ModelRow.class);
        when(catalog.resolve(7,Kind.VIDEO,null)).thenReturn(new ModelCatalogService.Resolved(video,null,"USER"));
        var context=service.contextForQuickPlan(7,20,"current-request");
        assertEquals(20,context.path("targetDurationSec").asInt(),"old plan remains visible as authored source");
        assertEquals(11600,context.path("referenceExecutionBudget").path("targetDurationMs").asLong());
        assertEquals(10000,context.path("referenceExecutionBudget").path("maxShotDurationMs").asLong());
        assertEquals(2,context.path("referenceExecutionBudget").path("recommendedMaxShots").asInt());
    }

    @Test void absentInvalidAndUnownedPhysicalEvidenceNeverTurnsNarrativePhasesIntoCuts() {
        physicalReference();
        for(String evidence:List.of("{}","not-json","{\"visualEvidence\":{\"shots\":[]}}","""
                {"visualEvidence":{"shots":[{"startSec":0,"endSec":8.03},{"startSec":8.04,"endSec":11.6}]}}
                ""","""
                {"visualEvidence":{"shots":[{"startSec":0,"endSec":8.03},{"startSec":8.03,"endSec":11.1}]}}
                ""","""
                {"visualEvidence":{"shots":[{"startSec":0,"endSec":0},{"startSec":0,"endSec":11.6}]}}
                ""","""
                {"visualEvidence":{"durationSec":20,"shots":[{"startSec":0,"endSec":11.6}]}}
                ""","""
                {"visualEvidence":{"shots":[{"startSec":"0","endSec":11.6}]}}
                """)) {
            sourceEvidence(evidence);
            for(var context:List.of(service.contextForQuickPlan(7,20,"current-request"),service.contextForChat(7,20,"current-request"))) {
                assertFalse(context.has("actualPhysicalShots"),evidence);assertFalse(context.has("referenceExecutionBudget"),evidence);
            }
        }
        var unit=sourceEvidence("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":11.6}]}}");
        when(unit.userId()).thenReturn(8L);
        clearInvocations(sourceTranscripts);
        assertFalse(service.contextForQuickPlan(7,20,"current-request").has("actualPhysicalShots"));
        verifyNoInteractions(sourceTranscripts);
        when(unit.userId()).thenReturn(7L);when(unit.referenceVideoId()).thenReturn(9L);
        assertFalse(service.contextForQuickPlan(7,20,"current-request").has("actualPhysicalShots"));
        verifyNoInteractions(sourceTranscripts);
    }

    @Test void physicalTimesRemainAvailableWithoutInventingBudgetWhenVideoModelIsUnavailable() {
        physicalReference();sourceEvidence("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":11.6}]}}");
        when(catalog.resolve(7,Kind.VIDEO,null)).thenThrow(new com.vimix.common.web.BusinessException(com.vimix.common.web.ErrorCode.BAD_REQUEST,"未配置视频模型"));
        var context=service.contextForQuickPlan(7,20,"current-request");
        assertEquals(1,context.path("actualPhysicalShots").size());
        var budget=context.path("referenceExecutionBudget");assertFalse(budget.path("available").asBoolean());
        assertFalse(budget.has("recommendedMaxShots"));assertFalse(budget.has("maxShotDurationMs"));
        assertEquals("未配置视频模型",budget.path("reason").asString());
    }

    @Test void auditedOwnedImportedEvidenceRestoresPhysicalCutsWithoutInventingAnAnalysisTask() {
        importedPhysicalReference(7,1280);
        var imports=mock(com.vimix.workbench.mapper.ProjectImportEvidenceMapper.class);service.configureImportedEvidence(imports);
        when(imports.find(7,4,1280)).thenReturn("""
                {"visualEvidence":{"durationSec":11.6,"shots":[{"startSec":0,"endSec":8.03},{"startSec":8.03,"endSec":11.6}]}}
                """);
        for(var context:List.of(service.contextForQuickPlan(7,20,"current-request"),service.contextForChat(7,20,"current-request"))) {
            assertEquals(2,context.path("actualPhysicalShots").size());
            var budget=context.path("referenceExecutionBudget");assertEquals("IMPORTED_ANALYSIS_EVIDENCE",budget.path("source").asString());
            assertEquals(4,budget.path("analysisId").asLong());assertEquals(11600,budget.path("targetDurationMs").asLong());
            assertEquals(3,budget.path("recommendedMaxShots").asInt());assertFalse(budget.has("analysisTaskId"));
            assertTrue(context.path("contextPolicy").asString().contains("不代表导入后又执行了分析"));
        }
        verifyNoInteractions(sourceTasks,sourceTranscripts);
        verify(imports,times(2)).find(7,4,1280);
    }

    @Test void importFallbackRequiresTrustedProjectionAndCurrentOwnerReferenceBeforeReading() {
        var imports=mock(com.vimix.workbench.mapper.ProjectImportEvidenceMapper.class);service.configureImportedEvidence(imports);
        importedPhysicalReference(7,1280);
        // Missing, wrong-owner, bad-hash or unaudited rows have no result in the trusted SQL projection.
        assertFalse(service.contextForChat(7,20,"current-request").has("actualPhysicalShots"));
        clearInvocations(imports);
        importedPhysicalReference(8,1280);assertFalse(service.contextForQuickPlan(7,20,"current-request").has("actualPhysicalShots"));
        importedPhysicalReference(7,9000);assertFalse(service.contextForQuickPlan(7,20,"current-request").has("actualPhysicalShots"));
        verifyNoInteractions(imports,sourceTasks,sourceTranscripts);
    }

    @Test void invalidImportedTimelineIsRejectedAndNarrativeEditsCannotReplacePhysicalSource() {
        var imports=mock(com.vimix.workbench.mapper.ProjectImportEvidenceMapper.class);service.configureImportedEvidence(imports);
        var current=importedPhysicalReference(7,1280);
        assertEquals(6,current.report().shots().size(),"current report narrative differs from the original cut evidence");
        for(String stored:List.of("not-json","{}","""
                {"visualEvidence":{"shots":[{"startSec":0,"endSec":5},{"startSec":6,"endSec":11.6}]}}
                ""","""
                {"visualEvidence":{"shots":[{"startSec":0,"endSec":9}]}}
                """)) {
            when(imports.find(7,4,1280)).thenReturn(stored);
            assertFalse(service.contextForChat(7,20,"current-request").has("actualPhysicalShots"));
        }
        when(imports.find(7,4,1280)).thenReturn("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":11.6}]}}");
        var context=service.contextForChat(7,20,"current-request");
        assertEquals(6,context.path("referenceAnalysis").path("report").path("shots").size());
        assertEquals(1,context.path("actualPhysicalShots").size());
        assertEquals(2,context.path("referenceExecutionBudget").path("recommendedMaxShots").asInt());
    }

    @Test void originalAnalysisTaskAlwaysUsesOwnedUnitAndNeverFallsBackToImportedRows() {
        physicalReference();sourceEvidence("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":11.6}]}}");
        var imports=mock(com.vimix.workbench.mapper.ProjectImportEvidenceMapper.class);service.configureImportedEvidence(imports);
        var context=service.contextForChat(7,20,"current-request");
        assertEquals("ANALYSIS_UNIT_VISUAL_EVIDENCE",context.path("referenceExecutionBudget").path("source").asString());
        assertEquals(777,context.path("referenceExecutionBudget").path("analysisTaskId").asLong());verifyNoInteractions(imports);
        when(sourceTasks.unitByTask(777)).thenReturn(java.util.Optional.empty());
        assertFalse(service.contextForChat(7,20,"current-request").has("actualPhysicalShots"));verifyNoInteractions(imports);
    }

    private ElementCanvasService.CanvasView importedPhysicalReference(long analysisOwner,long analysisReference) {
        var old=physicalReference();
        var analysis=new AnalysisRow(4,analysisReference,analysisOwner,2,"READY",null,"用户已修改的叙事描述","{}",null,null,true,false,Instant.EPOCH);
        var current=new ElementCanvasService.CanvasView(old.projectId(),old.projectTitle(),old.source(),old.projectMode(),old.referenceId(),old.referenceTitle(),old.durationMs(),
                analysis,old.report(),old.planId(),old.planVersionNo(),old.shots(),old.elements(),old.revision(),old.creativeState(),old.selectedMaterials());
        when(canvas.view(7,20)).thenReturn(current);return current;
    }

    private ElementCanvasService.CanvasView physicalReference() {
        var old=view();
        var phases=IntStream.range(0,6).mapToObj(i->new ShotObservation(i*11.6/6,(i+1)*11.6/6,
                "中景","人物","叙事动作阶段"+i,"场景",null,null,null)).toList();
        var report=new VideoAnalysisReport("六个叙事动作阶段",old.report().transcript(),phases,null,null,List.of(),List.of(),old.report().elements(),null);
        var analysis=new AnalysisRow(4,1280,7,2,"READY",null,"原片节奏","{}",null,777L,false,false,Instant.EPOCH);
        var current=new ElementCanvasService.CanvasView(20,old.projectTitle(),old.source(),old.projectMode(),1280L,old.referenceTitle(),11600L,
                analysis,report,null,null,List.of(),old.elements(),old.revision(),old.creativeState(),old.selectedMaterials());
        when(canvas.view(7,20)).thenReturn(current);return current;
    }

    private com.vimix.workbench.model.WorkbenchRows.AgentUnitRow sourceEvidence(String stored) {
        var unit=mock(com.vimix.workbench.model.WorkbenchRows.AgentUnitRow.class);
        when(unit.unitId()).thenReturn("current-analysis-unit");when(unit.userId()).thenReturn(7L);when(unit.taskId()).thenReturn(777L);
        when(unit.referenceVideoId()).thenReturn(1280L);when(unit.purpose()).thenReturn("ANALYSIS");
        when(sourceTasks.unitByTask(777)).thenReturn(java.util.Optional.of(unit));when(sourceTranscripts.find("current-analysis-unit",7)).thenReturn(stored);
        return unit;
    }

    @Test void quickAndDetailedPlanningShareFrozenWholeAppearanceIntentAndOwnedPublicFailureEvidence(){
        var projects=mock(com.vimix.workbench.mapper.ProjectMapper.class);var tasks=mock(com.vimix.workbench.mapper.TaskMapper.class);
        var quality=mock(com.vimix.workbench.mapper.GenerationQualityMapper.class);var inputs=mock(com.vimix.workbench.mapper.GenerationInputMapper.class);
        service.configureRepairEvidence(projects,tasks,quality,inputs);
        var task=mock(com.vimix.workbench.model.WorkbenchRows.TaskRow.class);when(task.id()).thenReturn(127L);when(task.userId()).thenReturn(7L);when(task.projectId()).thenReturn(20L);when(task.planVersionId()).thenReturn(42L);
        when(task.status()).thenReturn("PARTIAL");when(task.errorCode()).thenReturn("VIDEO_QUALITY_BLOCKED");when(task.errorMessage()).thenReturn("原提案与替换素材矛盾");
        when(projects.correctableQualityRuns(7,20)).thenReturn(List.of(task));var step=mock(com.vimix.workbench.model.WorkbenchRows.StepRow.class);when(step.id()).thenReturn(900L);when(step.status()).thenReturn("SUCCEEDED");when(tasks.steps(127)).thenReturn(List.of(step));
        when(inputs.find(900)).thenReturn(java.util.Optional.of(new com.vimix.workbench.mapper.GenerationInputMapper.InputRow(900,"VIDEOS",5,"旧提案：强加原服装",6000,1,null,null,null,"[]",Instant.EPOCH)));
        when(quality.byTask(127)).thenReturn(List.of(new com.vimix.workbench.mapper.GenerationQualityMapper.Row(900,127,7,1,9,"{}",128L,"REWORK","{\"issues\":[\"与已确认替换素材冲突\",\"动作结束未兑现\"]}",Instant.EPOCH,Instant.EPOCH)));
        for(var context:List.of(service.contextForQuickPlan(7,20,"current-request"),service.contextForChat(7,20,"current-request"))){
            assertTrue(context.path("confirmedIntent").path("wholeAppearanceRule").asString().contains("默认KEEP不是重新指定原服装"));
            var failure=context.path("generationRepairEvidence").get(0);assertEquals(127,failure.path("taskId").asInt());assertEquals("REWORK",failure.path("state").asString());assertEquals(2,failure.path("report").path("issues").size());
            assertEquals("旧提案：强加原服装",failure.path("previousProposalPrompt").asString());assertFalse(failure.has("authorizationId"));assertTrue(context.path("contextPolicy").asString().contains("不是新的用户要求"));
        }
        when(step.status()).thenReturn("UNKNOWN");assertFalse(service.contextForChat(7,20,"current-request").has("generationRepairEvidence"));
        when(step.status()).thenReturn("SUCCEEDED");when(task.userId()).thenReturn(8L);assertFalse(service.contextForChat(7,20,"current-request").has("generationRepairEvidence"));
    }

    @Test void firstRequestContainsExactReportCapabilitiesAndCanvasReplacementImages() {
        var context = service.contextForChat(7, 20, "current-request");
        var analysis = context.path("referenceAnalysis");
        assertEquals(4, analysis.path("analysisId").asLong());
        assertEquals(2, analysis.path("version").asInt());
        assertEquals(79, analysis.path("report").path("shots").size());
        assertEquals(360.0, analysis.path("report").path("shots").get(78).path("endSec").asDouble());
        assertEquals("最后一句原片口播", restoreTranscript(analysis.path("report").path("transcript")).get(1).path("text").asString());
        assertEquals("106.76–133.46秒缺失，过渡画面不新增台词", analysis.path("report").path("uncertainties").get(0).asString());
        assertFalse(analysis.path("report").path("shots").get(0).has("subtitle"));
        assertEquals(6, context.path("mediaWorkflow").path("video").path("maxDurationSeconds").asInt());
        assertTrue(context.path("mediaWorkflow").path("video").path("continuation").asBoolean());
        assertEquals(720, context.path("mediaWorkflow").path("output").path("width").asInt());
        assertEquals(3, context.path("audioTimeline").path("revision").asLong());
        var images = context.path("initialImageAssets");
        assertEquals(List.of(21L, 22L, 24L, 30L), IntStream.range(0, images.size())
                .mapToObj(index -> images.get(index).path("id").asLong()).toList());
        assertEquals("canvas.elements", context.path("elementCanvas").path("elementsSource").asString());
        assertEquals(4, context.path("canvas").path("elements").size());
        verify(canvas, times(1)).view(7, 20);
        verify(messages).conversation(20, "current-request");
    }

    @Test void ordinaryContextKeepsExistingProjectGetShape() {
        var context = service.context(7, 20, "current-request");
        assertFalse(context.has("referenceAnalysis"));
        assertFalse(context.has("mediaWorkflow"));
        assertTrue(context.path("elementCanvas").has("elements"));
        assertTrue(context.path("canvas").path("elements").get(0).path("replacement").has("previewUrl"));
        verifyNoInteractions(catalog);
    }

    @Test void quickPlanKeepsEverySourceWordButDoesNotSerializeExecutableShotsOrAutomaticImages() {
        String script=IntStream.range(0,400).mapToObj(i->"第"+i+"句原台词：标点、换行与🌙都保留。\n").collect(java.util.stream.Collectors.joining());
        var row=new com.vimix.workbench.model.WorkbenchRows.PlanRow(42,20,1,"CONFIRMED","旧分镜",null,script,
                null,null,null,null,"AGENT",false,Instant.EPOCH,null,"VIDEO","16:9");
        var detail=mock(PlanService.PlanDetail.class);
        when(plans.latest(20)).thenReturn(row);when(plans.detail(7,42)).thenReturn(detail);
        when(detail.plan()).thenReturn(row);when(detail.totalDurationMs()).thenReturn(378580);
        var context=service.contextForQuickPlan(7,20,"current-request");
        assertEquals(script,context.path("sourceScript").asString());
        assertEquals("最后一句原片口播",context.path("referenceText").path("transcript").get(1).path("text").asString());
        assertTrue(context.path("referenceText").path("visualParagraphs").size()<=20);
        assertEquals(4,context.path("confirmedElements").size());
        assertEquals(21,context.path("confirmedElements").get(0).path("replacementAssetIds").get(0).asInt());
        assertEquals(378.58,context.path("targetDurationSec").asDouble());
        assertEquals("16:9",context.path("aspectRatio").asString());
        String serialized=json.writeValueAsString(context);
        for(String forbidden:List.of("latestPlanDetail","firstFramePrompt","execution","acceptance","initialImageAssets","previewUrl","thumbnailUrl"))
            assertFalse(serialized.contains("\""+forbidden+"\""),forbidden);
        verify(detail,never()).shots();verifyNoInteractions(audio,catalog);
    }

    @Test void initialChatAndProjectGetBothExposeTheSameExactEndedDraftContinuationHint() {
        var drafts = mock(com.vimix.agent.service.AgentPlanDraftService.class);
        service.configurePlanDrafts(drafts);
        var hint = json.createObjectNode(); hint.put("unitId", "ended-unit-96");
        hint.put("savedShots", 40); hint.put("nextStartShot", 41);
        hint.put("savedDurationMs", 162200); hint.put("targetDurationMs", 378580); hint.put("remainingDurationMs", 216380);
        hint.putObject("metadata").putNull("script").put("targetDurationSec", 378.58);
        when(drafts.resumeContext(7, 20)).thenAnswer(ignored -> hint.deepCopy());
        for (var context : List.of(service.contextForChat(7, 20, "current-request"), service.context(7, 20, "current-request"))) {
            assertEquals(hint, context.path("planDraftResume"));
            assertTrue(context.path("planDraftResume").path("metadata").path("script").isNull());
            assertTrue(context.path("contextPolicy").asString().contains("remainingDurationMs"));
            assertTrue(context.path("contextPolicy").asString().contains("null同样冻结"));
            assertTrue(context.path("contextPolicy").asString().contains("优先该receipt"));
        }
    }

    @Test void quickPlanUsesCompleteTextAssetBeforeCanvasSummaryAndKeepsEverySourceCharacter() {
        String complete="原剧本第一句：保留🌙、标点与换行。\n".repeat(2000)+"最后一句不能截断。";
        var assets=mock(com.vimix.asset.service.AssetService.class);
        service.configureOutlineSources(assets,mock(com.vimix.analysis.service.AnalysisService.class));
        when(briefs.brief(7,20)).thenReturn(json.readValue("""
                {"projectId":20,"mode":"CREATION","selectedAnalysesTruncated":false,"assets":[{"id":501,"type":"TEXT","name":"完整剧本TXT","description":"只是文件摘要"}]}
                """,ProjectBriefService.Brief.class));
        when(assets.get(7,501)).thenReturn(new com.vimix.asset.model.AssetRows.AssetRow(501,7,"TEXT","完整剧本TXT",
                "只是文件摘要",null,complete,"UPLOAD",null,Instant.EPOCH,Instant.EPOCH));
        var plot=new VideoElement("CB1","PLOT","剧情","画布中只有很短的剧情摘要",List.of(),null,null,null);
        var view=mock(ElementCanvasService.CanvasView.class);
        when(view.elements()).thenReturn(List.of(new ElementCanvasService.ElementView(plot,"KEEP",null,false)));
        when(canvas.view(7,20)).thenReturn(view);
        var context=service.contextForQuickPlan(7,20,"current-request");
        assertTrue(complete.length()>24_000,"fixture must exceed conversation/text-preview limits");
        assertEquals(complete,context.path("sourceScript").asString());
        assertEquals(complete,context.path("sourceTextAssets").get(0).path("text").asString());
        assertEquals(complete.length(),context.path("sourceScript").asString().length());
        assertTrue(context.path("sourceScript").asString().endsWith("最后一句不能截断。"));
        assertEquals("画布中只有很短的剧情摘要",context.path("canvasScript").asString());
        verify(assets).get(7,501);
    }

    @Test void quickPlanStillPrefersActualTranscriptToSelectedTextAndRetainsTextAsSourceMaterial() {
        var assets=mock(com.vimix.asset.service.AssetService.class);
        service.configureOutlineSources(assets,mock(com.vimix.analysis.service.AnalysisService.class));
        when(briefs.brief(7,20)).thenReturn(json.readValue("""
                {"projectId":20,"mode":"REFERENCE","selectedAnalysesTruncated":false,"assets":[{"id":501,"type":"TEXT","name":"参考正文"}]}
                """,ProjectBriefService.Brief.class));
        when(assets.get(7,501)).thenReturn(new com.vimix.asset.model.AssetRows.AssetRow(501,7,"TEXT","参考正文",null,null,
                "完整选中TXT正文", "UPLOAD",null,Instant.EPOCH,Instant.EPOCH));
        var context=service.contextForQuickPlan(7,20,"current-request");
        assertEquals("开场原片口播\n最后一句原片口播",context.path("sourceScript").asString());
        assertEquals("完整选中TXT正文",context.path("sourceTextAssets").get(0).path("text").asString());
    }

    @Test void compactContextOnlyDeduplicatesExactBodiesAndPresentationUrls() {
        ObjectNode context = (ObjectNode) json.readTree("""
                {"elementCanvas":{"elements":[{"id":"P1"}],"revision":"r3"},
                 "canvas":{"elements":[{"element":{"id":"P1","shots":[1,79]},"action":"REPLACE",
                     "replacement":{"assetIds":[21],"text":"用户替换要求","previewUrl":"signed-url"}}],
                    "creativeState":{"copyBlocks":[{"messageId":1,"text":"完整正文"},{"messageId":2,"text":"长正文尚有后半段"}],
                        "candidates":[{"id":44,"thumbnailUrl":"signed-thumb","videoUrl":"execution-url"}]}},
                 "conversation":{"turns":[{"messageId":1,"text":"完整正文"},{"messageId":2,"text":"长正文"}]}}
                """);
        ProjectAgentContextService.compactForChat(context);
        assertFalse(context.path("elementCanvas").has("elements"));
        assertEquals("r3", context.path("elementCanvas").path("revision").asString());
        var replacement = context.path("canvas").path("elements").get(0).path("replacement");
        assertEquals("用户替换要求", replacement.path("text").asString());
        assertEquals(21, replacement.path("assetIds").get(0).asInt());
        assertFalse(replacement.has("previewUrl"));
        assertEquals(79, context.path("canvas").path("elements").get(0).path("element").path("shots").get(1).asInt());
        var state = context.path("canvas").path("creativeState");
        assertEquals(1, state.path("copyBlocksInConversation").get(0).asLong());
        assertEquals(1, state.path("copyBlocks").size());
        assertEquals("长正文尚有后半段", state.path("copyBlocks").get(0).path("text").asString());
        assertEquals("execution-url", state.path("candidates").get(0).path("videoUrl").asString());
        assertFalse(state.path("candidates").get(0).has("thumbnailUrl"));
        assertEquals(2, context.path("conversation").path("turns").size());
    }

    @Test void transcriptTableRoundTripsEveryOriginalValueAndOnlyUsesLessSpace() {
        ObjectNode context = (ObjectNode) json.readTree("""
                {"referenceAnalysis":{"report":{"transcript":[
                  {"startSec":0.125,"endSec":3.456,"text":"原话：你好🌙\\n保留换行与标点。","source":"ASR","speaker":null},
                  {"source":"USER_CORRECTED","text":"第二句，不能删字！","endSec":7.875,"startSec":3.456,"speaker":"甲"},
                  {"startSec":7.875,"endSec":9.001,"text":"最后一句","source":"ASR","speaker":null}]}}}
                """);
        JsonNode original = context.path("referenceAnalysis").path("report").path("transcript").deepCopy();
        ProjectAgentContextService.compactForChat(context);
        JsonNode table = context.path("referenceAnalysis").path("report").path("transcript");
        assertEquals("columns-rows-v1", table.path("format").asString());
        assertEquals(original, restoreTranscript(table));
        assertTrue(json.writeValueAsString(table).length() < json.writeValueAsString(original).length());
        assertTrue(context.path("contextPolicy").asString().contains("完整保留每句原话、原始时码和来源"));
    }

    @Test void mixedLegacyMissingFieldsAndAlreadyTabularTranscriptsStayIntact() {
        for (String payload : List.of("""
                [{"startSec":0,"text":"旧版缺结束时码"},{"startSec":2,"endSec":3,"text":"字段不同"}]
                """, """
                ["旧版整句字符串",{"text":"混合字段不能冒充统一时码"}]
                """, """
                {"segments":[{"start":0,"end":1,"text":"未知旧结构"}]}
                """, "[]", "[{\"text\":\"只有一句\"}]", """
                {"format":"columns-rows-v1","columns":["text"],"rows":[["已经转换"]]}
                """)) {
            ObjectNode context = json.createObjectNode();
            context.putObject("referenceAnalysis").putObject("report").set("transcript", json.readTree(payload));
            JsonNode original = context.deepCopy();
            ProjectAgentContextService.compactForChat(context);
            assertEquals(original, context);
        }
    }

    @Test void exactElementsUseUniqueCanvasSourceButEditsVersionsAndNullSchemaAreRetained() {
        ObjectNode context = (ObjectNode) json.readTree("""
                {"referenceAnalysis":{"report":{"elements":[{"id":"P1","type":"CHARACTER","name":"原人物",
                   "description":"完整原始描述与镜头关系必须保留","shots":[1,80],"evidence":"frame-1"}]}},
                 "canvas":{"elements":[{"element":{"id":"P1","type":"CHARACTER","name":"原人物",
                   "description":"完整原始描述与镜头关系必须保留","shots":[1,80],"evidence":"frame-1","startSec":null},
                   "action":"REPLACE","replacement":{"text":"用户新人物"}}]}}
                """);
        JsonNode original = context.path("referenceAnalysis").path("report").path("elements").deepCopy();
        ProjectAgentContextService.compactForChat(context);
        JsonNode report = context.path("referenceAnalysis").path("report");
        assertFalse(report.has("elements"));
        assertEquals("canvas.elements[].element", report.path("elementsSource").asString());
        ObjectNode element = (ObjectNode) context.path("canvas").path("elements").get(0).path("element").deepCopy();
        assertFalse(element.has("startSec"));
        assertEquals(original, json.createArrayNode().add(element));
        assertEquals("用户新人物", context.path("canvas").path("elements").get(0).path("replacement").path("text").asString());
        assertTrue(context.path("contextPolicy").asString().contains("不能当作原片事实"));
        for (String changed : List.of("""
                {"id":"P1","type":"CHARACTER","name":"另一版本人物","description":"描述不能被改写",
                 "shots":[1,80],"evidence":"frame-1"}
                """, """
                {"id":"P1","type":"CHARACTER","name":"原人物","description":"完整原始描述与镜头关系必须保留",
                 "shots":[1,80],"evidence":"frame-1","startSec":null}
                """)) {
            ObjectNode legacy = context.deepCopy();
            ObjectNode legacyReport = (ObjectNode) legacy.path("referenceAnalysis").path("report");
            legacyReport.remove("elementsSource"); legacyReport.set("elements", json.createArrayNode().add(json.readTree(changed)));
            JsonNode expected = legacyReport.deepCopy();
            ProjectAgentContextService.compactForChat(legacy);
            assertEquals(expected, legacy.path("referenceAnalysis").path("report"));
        }
    }

    @Test void longTranscriptAndElementsSaveCharactersWithExactSemanticRestoration() {
        ObjectNode context = json.createObjectNode();
        ObjectNode report = context.putObject("referenceAnalysis").putObject("report");
        ArrayNode transcript = report.putArray("transcript");
        for (int i = 0; i < 218; i++) transcript.addObject().put("startSec", i * 1.25).put("endSec", (i + 1) * 1.25)
                .put("text", "第" + i + "句真实口播，保留每一句、时码与来源。").put("source", "ASR");
        ArrayNode elements = report.putArray("elements"), selected = context.putObject("canvas").putArray("elements");
        for (int i = 1; i <= 21; i++) {
            ObjectNode element = elements.addObject().put("id", "S" + i).put("type", "SCENE").put("name", "场景" + i)
                    .put("description", "完整场景事实与证据，不做有损摘录。").put("evidence", "frame-" + i);
            element.putArray("shots").add(i).add(80);
            selected.addObject().set("element", element.deepCopy());
        }
        JsonNode originalTranscript = transcript.deepCopy(), originalElements = elements.deepCopy();
        int before = json.writeValueAsString(context).length();
        ProjectAgentContextService.compactForChat(context);
        int after = json.writeValueAsString(context).length();
        assertEquals(originalTranscript, restoreTranscript(report.path("transcript")));
        ArrayNode restored = json.createArrayNode();
        for (JsonNode value : context.path("canvas").path("elements")) restored.add(value.path("element").deepCopy());
        assertEquals(originalElements, restored);
        assertTrue(after < before - 8_000, "原/后字符数=" + before + "/" + after);
        System.out.println("CHAT_CONTEXT_COMPACTION sample=218-transcripts-21-elements beforeChars=" + before + " afterChars=" + after);
    }

    private ArrayNode restoreTranscript(JsonNode value) {
        if (value instanceof ArrayNode array) return array.deepCopy();
        assertEquals("columns-rows-v1", value.path("format").asString());
        ArrayNode result = json.createArrayNode();
        for (JsonNode row : value.path("rows")) {
            assertEquals(value.path("columns").size(), row.size());
            ObjectNode item = result.addObject();
            for (int i = 0; i < row.size(); i++) item.set(value.path("columns").get(i).asString(), row.get(i).deepCopy());
        }
        return result;
    }

    private ElementCanvasService.CanvasView view() {
        var person = new VideoElement("P1", "CHARACTER", "男友", "保留人物动作", List.of(1, 79), null, null, "frame-1");
        var scene = new VideoElement("S1", "SCENE", "咖啡店", "替换门店", List.of(8), null, null, "frame-8");
        var removed = new VideoElement("G1", "PRODUCT", "移除物品", "不用于生成", List.of(3), null, null, null);
        var shots = IntStream.range(0, 79).mapToObj(i -> new ShotObservation(i * 360.0 / 79, (i + 1) * 360.0 / 79,
                "中景", "人物", "镜头动作" + i, "场景", null, "切镜", "frame-" + i)).toList();
        var report = new VideoAnalysisReport("完整镜头，部分口播缺失", List.of(
                new TranscriptSegment(0.0, 3.0, "开场原片口播", "ASR"),
                new TranscriptSegment(355.0, 360.0, "最后一句原片口播", "ASR")), shots, null, null, List.of(),
                List.of("106.76–133.46秒缺失，过渡画面不新增台词"), List.of(person, scene, removed),
                new TranscriptionCoverage(true, "部分转写"));
        var analysis = new AnalysisRow(4, 1280, 7, 2, "PARTIAL", null, "原片完整节奏", "{}", null, null, false, false, Instant.EPOCH);
        var elements = List.of(
                new ElementCanvasService.ElementView(person, "REPLACE", new ElementCanvasService.Replacement(
                        "PROFILE", 8L, "替换人物", "PERSON", "/signed-person", null, List.of(21L, 22L)), false),
                new ElementCanvasService.ElementView(scene, "REPLACE", new ElementCanvasService.Replacement(
                        "ASSET", 24L, "新咖啡店", "IMAGE", "/signed-scene", null, List.of(24L)), false),
                new ElementCanvasService.ElementView(removed, "REMOVE", new ElementCanvasService.Replacement(
                        "ASSET", 99L, "移除素材", "IMAGE", "/removed", null, List.of(99L)), false),
                new ElementCanvasService.ElementView(person, "KEEP", null, false,
                        List.of(new ElementCanvasService.ElementAsset(21, "重复人物", "IMAGE", "/duplicate")), "REFERENCE", null, List.of()));
        return new ElementCanvasService.CanvasView(20, "完整复刻", "REFERENCE", "REFERENCE", 1280L, "原片", 360_000L,
                analysis, report, null, null, List.of(), elements, "r3", new State(null, List.of(), List.of(), List.of(), false, false, false),
                List.of(new ElementCanvasService.SelectedMaterial("ASSET", 30, "已选商品", "IMAGE", "/selected", List.of(30L), true),
                        new ElementCanvasService.SelectedMaterial("ASSET", 31, "音轨", "AUDIO", "/audio", List.of(31L), true)));
    }
}
