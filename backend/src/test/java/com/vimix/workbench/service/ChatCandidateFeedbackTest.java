package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.CandidateFeedbackContextService.Context;
import com.vimix.workbench.service.ChatAudioService.AudioInput;
import com.vimix.workbench.service.ChatAudioService.Preparation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 反馈走同一 CHAT 授权和 SDK 输入；原文、临时图片、异步取消与后续生成边界可观察。 */
class ChatCandidateFeedbackTest {
    private final ProjectService projects = mock(ProjectService.class);
    private final ProjectBriefService briefs = mock(ProjectBriefService.class);
    private final ProjectMapper messages = mock(ProjectMapper.class);
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final ModelCatalogService catalog = mock(ModelCatalogService.class);
    private final BillingService billing = mock(BillingService.class);
    private final AgentUnitService units = mock(AgentUnitService.class);
    private final AssetService assets = mock(AssetService.class);
    private final StorageService storage = mock(StorageService.class);
    private final RepeatConfigService repeats = mock(RepeatConfigService.class);
    private final ChatAudioService audio = mock(ChatAudioService.class);
    private final TaskCreationService taskCreation = mock(TaskCreationService.class);
    private final ChatStreamService streams = mock(ChatStreamService.class);
    private final CandidateFeedbackContextService feedback = mock(CandidateFeedbackContextService.class);
    private final PlanService plans = mock(PlanService.class);
    private final AtomicReference<TaskRow> currentTask = new AtomicReference<>();
    private final List<Runnable> queued = new ArrayList<>();
    private final Context context = new Context("目标图片和完整方案资料", List.of(new UnitImage("目标图", "image/png", "AQ==")), 30L);
    @TempDir Path directory;
    private ChatService service;

    @BeforeEach
    void setUp() {
        Executor executor = queued::add;
        service = new ChatService(projects, briefs, messages, tasks, catalog, billing, units, assets, storage,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), repeats, JsonMapper.builder().build(),
                Clock.systemUTC(), audio, executor, taskCreation, streams, feedback, mock(CreativeReferenceService.class), plans);
        service.configureAttachments(new ChatAttachmentService(assets,storage,JsonMapper.builder().build()));
        when(plans.planRow(anyLong())).thenAnswer(inv -> new com.vimix.workbench.model.WorkbenchRows.PlanRow(
                inv.getArgument(0), 3, 1, "DRAFT", "测试", null, "文案", null, null, null, null, "AGENT", false, Instant.EPOCH, null));
        when(projects.get(7, 3)).thenReturn(new ProjectRow(3, 7, null, "STYLE", "NONE", "项目", "PLAN_READY", null,
                null, null, 1L, null, Instant.EPOCH, Instant.EPOCH));
        when(messages.lock(3)).thenAnswer(ignored -> Optional.of(projects.get(7, 3)));
        when(messages.messageByClientId(3, "feedback-key")).thenReturn(Optional.empty());
        AtomicLong ids = new AtomicLong(100);
        when(messages.insertMessage(any(), eq(3L), anyString(), anyString(), anyString(), nullable(String.class),
                nullable(String.class), anyString(), any())).thenAnswer(inv -> {
                    inv.<GeneratedId>getArgument(0).setId(ids.incrementAndGet()); return 1;
                });
        ModelRow model = new ModelRow(1, "text", "看图模型", "TEXT", "openai-chat", "test", "http://local", null,
                "text", true, null, 128000, 8000, "text,image", null, false, null, true, false, true, Instant.EPOCH, null);
        when(catalog.resolve(7, Kind.TEXT, 1L)).thenReturn(new Resolved(model,
                new PriceRow(2, 1, 1, null, null, null, null, null, null, Instant.EPOCH, true, Instant.EPOCH), "USER"));
        when(billing.authorize(any())).thenReturn(new AuthorizationRow(40, 7, "feedback-key", "CHAT", 3L, null,
                null, 1, 2, 20_000_000, 0, 0, "ACTIVE", 0, 0, null, true, Instant.EPOCH));
        doAnswer(inv -> {
            inv.<GeneratedId>getArgument(0).setId(300L);
            TaskRow draft = inv.getArgument(1);
            currentTask.set(task(draft.planVersionId(), "RUNNING")); return null;
        }).when(taskCreation).create(any(), any(), any());
        when(tasks.find(300)).thenAnswer(inv -> Optional.ofNullable(currentTask.get()));
        when(audio.prepare(7, 3)).thenReturn(new Preparation(List.of(), null));
        when(feedback.prepare(7, 3, 50L, true)).thenReturn(context);
        when(feedback.prepare(7, 3, null, true)).thenReturn(Context.none());
        when(projects.selections(7, 3)).thenReturn(List.of());
        when(assets.byIds(eq(7L), anyList())).thenReturn(List.of());
    }

    @Test
    void targetImageIsFirstAndUserMessageContainsOnlyFeedbackText() throws Exception {
        Path imageFile = directory.resolve("asset.png"); Files.write(imageFile, new byte[] { 2 });
        when(projects.selections(7, 3)).thenReturn(List.of(1L, 2L, 3L, 4L).stream()
                .map(id -> new SelectionRow(3, "ASSET", id)).toList());
        when(assets.byIds(7, List.of(1L, 2L, 3L, 4L))).thenReturn(List.of(1L, 2L, 3L, 4L).stream()
                .map(id -> new AssetListRow(id, "IMAGE", "素材" + id, null, id, null, "UPLOAD", 1L,
                        "image/png", 1, 1, null, Instant.EPOCH)).toList());
        when(storage.object(anyLong())).thenAnswer(inv -> new ObjectRow(inv.getArgument(0), 7, "PERSISTENT",
                "hash", 1, "image/png", "persistent/7/hash.png", 1, 1, null, Instant.EPOCH));
        when(storage.path(any())).thenReturn(imageFile);
        service.send(7, 3, request(50L));
        var request = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(request.capture());
        assertEquals(4, request.getValue().images().size());
        assertEquals("目标图", request.getValue().images().getFirst().name());
        assertEquals("请把背景调亮\n\n目标图片和完整方案资料", request.getValue().text());
        assertEquals(30L, request.getValue().task().planVersionId());
        assertFalse(request.getValue().tools().stream().anyMatch(t -> t.contains("generate")));
        verify(messages).insertMessage(any(), eq(3L), eq("USER"), eq("TEXT"), eq("请把背景调亮"), isNull(),
                eq("feedback-key"), eq("DONE"), any());
        verify(messages, never()).updateDraft(anyLong(), anyLong(), any());
        var authorization = ArgumentCaptor.forClass(BillingService.AuthorizationRequest.class);
        verify(billing).authorize(authorization.capture());
        assertEquals("CHAT", authorization.getValue().purpose());
        assertEquals(20_000_000, authorization.getValue().maxMicro());
        assertEquals(0, authorization.getValue().mediaUnits());
    }

    @Test void optionalContextImagesCompactForTransportWithoutDisplacingTargetOrChangingFiles() throws Exception {
        byte[] original = ChatImageEncoderTest.fixturePng(false);
        Path file = directory.resolve("context-original.png"); Files.write(file, original);
        when(projects.selections(7, 3)).thenReturn(List.of(new SelectionRow(3, "ASSET", 1)));
        when(assets.byIds(7, List.of(1L))).thenReturn(List.of(new AssetListRow(1, "IMAGE", "资料图", null, 1L,
                null, "UPLOAD", (long) original.length, "image/png", 1024, 768, null, Instant.EPOCH)));
        when(storage.object(1)).thenReturn(new ObjectRow(1, 7, "PERSISTENT", "hash", original.length,
                "image/png", "persistent/1.png", 1024, 768, null, Instant.EPOCH));
        when(storage.path(any())).thenReturn(file);
        service.send(7, 3, request(50L));
        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertEquals("目标图", start.getValue().images().getFirst().name());
        var transported = start.getValue().images().get(1);
        assertEquals("ASSET:1 资料图", transported.name()); assertEquals("image/jpeg", transported.mimeType());
        assertTrue(java.util.Base64.getDecoder().decode(transported.base64()).length < original.length);
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test
    void unavailableImageIsRejectedBeforeAuthorizationOrMessageCreation() {
        when(feedback.prepare(7, 3, 50L, true)).thenThrow(new BusinessException(ErrorCode.CANDIDATE_EXPIRED));
        assertThrows(BusinessException.class, () -> service.send(7, 3, request(50L)));
        verifyNoInteractions(billing, units, taskCreation);
        verify(messages, never()).insertMessage(any(), anyLong(), anyString(), anyString(), anyString(),
                nullable(String.class), nullable(String.class), anyString(), any());
    }

    @Test
    void audioPreparationPassesSameImageAndContextToSdk() {
        withAudio();
        when(audio.text(eq(7L), eq("请把背景调亮"), any(), any())).thenReturn("请把背景调亮\n录音补充");
        service.send(7, 3, request(50L));
        verifyNoInteractions(units);
        assertEquals(1, queued.size()); queued.getFirst().run();
        var request = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(request.capture());
        assertEquals(context.images(), request.getValue().images());
        assertEquals("请把背景调亮\n录音补充\n\n目标图片和完整方案资料", request.getValue().text());
    }

    @Test
    void cancelledAudioPreparationNeverStartsSdkOrReleasesTwice() {
        withAudio();
        when(audio.text(anyLong(), anyString(), any(), any())).thenReturn("转写完成");
        service.send(7, 3, request(50L));
        currentTask.set(task(30L, "CANCELLED")); queued.getFirst().run();
        verifyNoInteractions(units);
        verify(billing, never()).releaseUnused(anyLong());
    }

    @Test
    void fiveArgumentRequestRemainsOrdinaryChatWithoutCandidateInput() {
        var request = new ChatService.SendRequest("请把背景调亮", "feedback-key", 1L, null, 20L);
        assertNull(request.candidateId()); service.send(7, 3, request);
        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertEquals("请把背景调亮", start.getValue().text());
        assertTrue(start.getValue().images().isEmpty());
        assertNull(start.getValue().task().planVersionId());
        verify(messages).updateDraft(7, 3, null);
        verify(tasks, never()).insertStep(any(), anyLong(), anyInt(), anyString(), any(), any());
    }

    @Test
    void preparedContextIncludesCurrentCanvasImagesWithoutAReadOnlyModelRound() throws Exception {
        var contextService = mock(ProjectAgentContextService.class);
        service.configureAgentContext(contextService);
        var snapshot = JsonMapper.builder().build().createObjectNode();
        snapshot.putObject("referenceAnalysis").put("summary", "完整参考片：缺失段106.76–133.46秒已按剧情过渡");
        var canvasImages = snapshot.putArray("initialImageAssets");
        canvasImages.addObject().put("id", 24);
        canvasImages.addObject().put("id", 24);
        when(contextService.contextForChat(7, 3, "feedback-key")).thenReturn(snapshot);
        doAnswer(inv -> {
            inv.<GeneratedId>getArgument(0).setId(300L);
            currentTask.set(new TaskRow(300, 7, 3L, 102L, "CHAT", "RUNNING", "chat:3:feedback-key", null,
                    null, 40L, 1L, 2L, null, null, null, null, null, null, false, Instant.EPOCH, Instant.EPOCH));
            return null;
        }).when(taskCreation).create(any(), any(), any());
        when(projects.selections(7, 3)).thenReturn(List.of(new SelectionRow(3, "ASSET", 1)));
        Path file = directory.resolve("canvas.png"); Files.write(file, new byte[] { 2 });
        when(assets.byIds(7, List.of(24L, 1L))).thenReturn(List.of(1L, 24L).stream()
                .map(id -> new AssetListRow(id, "IMAGE", "画布素材" + id, null, id, null, "UPLOAD", 1L,
                        "image/png", 1, 1, null, Instant.EPOCH)).toList());
        when(storage.object(anyLong())).thenAnswer(inv -> new ObjectRow(inv.getArgument(0), 7, "PERSISTENT",
                "hash", 1, "image/png", "persistent/7/hash.png", 1, 1, null, Instant.EPOCH));
        when(storage.path(any())).thenReturn(file);

        service.send(7, 3, request(null));

        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertTrue(start.getValue().text().startsWith("请把背景调亮\n\n<vimix_project_context>"));
        assertTrue(start.getValue().text().contains("106.76–133.46"));
        assertTrue(start.getValue().instructions().contains("不先重复调用project_get"));
        assertEquals(List.of("ASSET:24 画布素材24", "ASSET:1 画布素材1"), start.getValue().images().stream().map(UnitImage::name).toList());
        verify(contextService).contextForChat(7, 3, "feedback-key");
    }

    @Test
    void dedicatedPlanRequestTracksItsRequiredSavedArtifact() {
        var prepared = mock(ProjectAgentContextService.class);
        var context = JsonMapper.builder().build().createObjectNode();
        var sourceShots = context.putObject("referenceAnalysis").putObject("report").putArray("shots");
        for (int i = 0; i < 13; i++) sourceShots.addObject().put("startSec", i * 6);
        when(prepared.contextForChat(eq(7L), eq(3L), nullable(String.class))).thenReturn(context);
        service.configureAgentContext(prepared);
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400, 300, 1, "PLAN_SAVE", null, "QUEUED",
                null, null, null, null, null, null)));
        var request = new ChatService.SendRequest("按已确认过渡补全方案", "canvas", 1L, null, 20L,
                null, List.of(), null, null, "CANVAS_PLAN");

        service.send(7, 3, request);

        verify(tasks).insertStep(any(), eq(300L), eq(1), eq("PLAN_SAVE"), isNull(), isNull());
        verify(tasks).updateProgress(eq(300L), eq(0), eq(1), any());
        verify(tasks).updateStep(eq(400L), eq("RUNNING"), isNull(), isNull(), isNull(), any());
        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertTrue(start.getValue().instructions().contains("超过12镜必须用vimix_plan_save_batch"));
        assertTrue(start.getValue().tools().contains("vimix_plan_save_batch"));
        assertFalse(start.getValue().tools().contains("vimix_plan_save"), "长方案只能走分批保存，防止模型再次一次输出整片JSON");
        assertFalse(start.getValue().tools().stream().anyMatch(tool -> tool.contains("generate")));
    }

    @Test
    void dedicatedPlanUsesScriptAndCanvasBindingsWithoutImplicitImageReads() throws Exception {
        var prepared = mock(ProjectAgentContextService.class);
        var snapshot = JsonMapper.builder().build().createObjectNode();
        snapshot.putObject("referenceAnalysis").put("summary", "按原剧本保留河边到咖啡店的顺序");
        snapshot.putArray("initialImageAssets").addObject().put("id", 24);
        var person = snapshot.putObject("canvas").putArray("elements").addObject();
        person.put("name", "已确认的男友"); person.put("description", "沿用用户文字设定");
        person.putArray("assetIds").add(24);
        when(prepared.contextForChat(eq(7L), eq(3L), nullable(String.class))).thenReturn(snapshot);
        service.configureAgentContext(prepared);
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400, 300, 1, "PLAN_SAVE", null, "QUEUED",
                null, null, null, null, null, null)));

        service.send(7, 3, new ChatService.SendRequest("按剧本编排方案", "text-plan", 1L, null, 20L,
                null, List.of(), null, null, "CANVAS_PLAN"));

        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertTrue(start.getValue().images().isEmpty());
        assertTrue(start.getValue().text().contains("河边到咖啡店"));
        assertTrue(start.getValue().text().contains("已确认的男友"));
        assertTrue(start.getValue().text().contains("\"assetIds\":[24]"));
        assertTrue(start.getValue().text().contains("imageInputPolicy"));
        assertFalse(start.getValue().tools().contains("vimix_asset_inspect"), "方案阶段不能用工具重新拉取项目图片");
        assertFalse(start.getValue().tools().contains("vimix_image_design_save"), "文字视频方案不应进入独立图片设计分支");
        assertFalse(start.getValue().text().contains("initialImageAssets"));
        assertTrue(snapshot.has("initialImageAssets"), "不要修改上下文服务返回的原始快照");
        verify(projects, never()).selections(anyLong(), anyLong());
        verifyNoInteractions(assets, storage);
    }

    @Test
    void dedicatedPlanRetainsExplicitImageTargetWithoutFillingProjectImages() {
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400, 300, 1, "PLAN_SAVE", null, "QUEUED",
                null, null, null, null, null, null)));
        service.send(7, 3, new ChatService.SendRequest("依据我明确引用的目标图调整方案", "target-plan", 1L, null, 20L,
                50L, List.of(), null, null, "CANVAS_PLAN"));

        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertEquals(context.images(), start.getValue().images());
        assertTrue(start.getValue().text().contains(context.text()));
        verify(projects, never()).selections(anyLong(), anyLong());
        verifyNoInteractions(assets, storage);
    }

    @Test
    void dedicatedPlanRetainsCurrentMessageImageAndNeverAddsOtherProjectImages() throws Exception {
        Path file = directory.resolve("plan-attachment.png"); Files.write(file, new byte[] {5});
        when(assets.byIds(7, List.of(31L))).thenReturn(List.of(new AssetListRow(31, "IMAGE", "本轮明确附图.png", null, 131L,
                null, "UPLOAD", 1L, "image/png", 1, 1, null, Instant.EPOCH)));
        when(storage.object(131)).thenReturn(new ObjectRow(131, 7, "PERSISTENT", "hash", 1, "image/png",
                "persistent/attachment.png", 1, 1, null, Instant.EPOCH));
        when(storage.path(any())).thenReturn(file);
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400, 300, 1, "PLAN_SAVE", null, "QUEUED",
                null, null, null, null, null, null)));

        service.send(7, 3, new ChatService.SendRequest("按剧本和本轮图片编排", "attached-plan", 1L, null, 20L,
                null, List.of(), null, null, "CANVAS_PLAN", List.of(31L)));

        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertEquals(List.of("ASSET:31 本轮明确附图.png"), start.getValue().images().stream().map(UnitImage::name).toList());
        verify(projects, never()).selections(anyLong(), anyLong());
    }

    @Test void shortDedicatedPlanUsesTheSameCompactSingleBatchContract() {
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400, 300, 1, "PLAN_SAVE", null, "QUEUED",
                null, null, null, null, null, null)));
        service.send(7, 3, new ChatService.SendRequest("24秒4镜方案", "short-plan", 1L, null, 20L,
                null, List.of(), null, null, "CANVAS_PLAN"));
        var start = ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertTrue(start.getValue().tools().contains("vimix_plan_save_batch"));
        assertFalse(start.getValue().tools().contains("vimix_plan_save"));
        assertTrue(start.getValue().instructions().contains("短方案从startShot=1并finalBatch=true一批保存"));
        assertTrue(start.getValue().instructions().contains("首批先编排最多4镜立即落盘"));
    }

    @Test void automaticRepairHasDurableConstraintContextNoImagesNoCanvasWritesAndNoInventedUserMessage() {
        var repairs=mock(com.vimix.workbench.mapper.AutomaticVideoRepairMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"automaticRepairs",repairs);
        var root=mock(com.vimix.workbench.mapper.AutomaticVideoRepairMapper.Root.class);
        when(root.userId()).thenReturn(7L); when(root.projectId()).thenReturn(3L); when(root.state()).thenReturn("PLANNING");
        when(root.attemptNo()).thenReturn(1);
        when(repairs.lock(127)).thenReturn(Optional.of(root));
        var attempt=mock(com.vimix.workbench.mapper.AutomaticVideoRepairMapper.Attempt.class);
        when(attempt.state()).thenReturn("PLANNING");
        String frozen="{\"sourceTaskId\":127,\"maxShots\":3,\"targetDurationMs\":11600,\"maxShotDurationMs\":6000}";
        when(attempt.contextJson()).thenReturn(frozen); when(repairs.attempt(127,1)).thenReturn(Optional.of(attempt));
        when(repairs.attachPlanTask(eq(127L),eq(1),eq(300L),any())).thenReturn(1);
        when(repairs.contextForPlanTask(300)).thenReturn(frozen);
        when(repairs.isRepairPlanTask(300)).thenReturn(true);
        when(tasks.findByKey(7,"chat:3:feedback-key")).thenAnswer(ignored->Optional.of(currentTask.get()));
        var prepared=mock(ProjectAgentContextService.class);
        var snapshot=JsonMapper.builder().build().createObjectNode();
        snapshot.putObject("planDraftResume").put("nextStartShot",7);
        snapshot.putArray("initialImageAssets").addObject().put("id",24);
        when(prepared.contextForChat(eq(7L),eq(3L),nullable(String.class))).thenReturn(snapshot);
        service.configureAgentContext(prepared);
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400,300,1,"PLAN_SAVE",null,"QUEUED",null,null,null,null,null,null)));

        assertEquals(300,service.sendAutomaticRepair(7,3,127,1,new ChatService.SendRequest("依据验收证据修复完整方案",
                "feedback-key",1L,null,2L,null,List.of(),null,List.of(),"CANVAS_PLAN",List.of())).id());

        var start=ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertTrue(start.getValue().text().contains("\"automaticRepair\""));
        assertTrue(start.getValue().text().contains("\"maxShots\":3"));
        assertFalse(start.getValue().text().contains("planDraftResume")); assertTrue(start.getValue().images().isEmpty());
        assertTrue(start.getValue().instructions().contains("不能为通过验收省略原动作"));
        assertFalse(start.getValue().tools().contains("vimix_canvas_bind"));
        assertFalse(start.getValue().tools().contains("vimix_canvas_save"));
        assertFalse(start.getValue().tools().contains("vimix_audio_save"));
        verify(messages,never()).insertMessage(any(),anyLong(),eq("USER"),anyString(),anyString(),nullable(String.class),nullable(String.class),anyString(),any());
        verify(messages,never()).updateDraft(anyLong(),anyLong(),any());
        verify(messages,never()).updateTextModel(anyLong(),anyLong(),anyLong(),any());
        verifyNoInteractions(audio,assets,storage);
        service.afterComplete(new AgentUnitRow("repair",7,300,3L,"CHAT","hash","COMPLETED",null,null,56L,null,null,102L,null,false,null,Instant.EPOCH,null),
                new UnitResult("repair","completed","保存完成",null,"run",true));
        verifyNoInteractions(repeats);
    }

    @Test void fileOnlyMessageStoresNoInventedUserTextButSuppliesInternalFileInstructions() throws Exception {
        Path file=directory.resolve("sent.png"); Files.write(file,new byte[]{5});
        when(assets.byIds(7,List.of(31L))).thenReturn(List.of(new AssetListRow(31,"IMAGE","截图.png",null,131L,
                null,"UPLOAD",1L,"image/png",1,1,null,Instant.EPOCH)));
        when(storage.object(131)).thenReturn(new ObjectRow(131,7,"PERSISTENT","hash",1,"image/png","persistent/sent.png",1,1,null,Instant.EPOCH));
        when(storage.path(any())).thenReturn(file);
        service.send(7,3,new ChatService.SendRequest("", "file-only",1L,null,20L,null,List.of(),null,null,null,List.of(31L)));
        var payload=ArgumentCaptor.forClass(String.class);
        verify(messages).insertMessage(any(),eq(3L),eq("USER"),eq("TEXT"),eq(""),payload.capture(),eq("file-only"),eq("DONE"),any());
        assertEquals(31,JsonMapper.builder().build().readTree(payload.getValue()).path("attachments").get(0).path("id").asLong());
        var start=ArgumentCaptor.forClass(StartRequest.class);verify(units).start(start.capture());
        assertTrue(start.getValue().text().contains("请查看本条消息所附的文件"));
        assertTrue(start.getValue().text().contains("截图.png"));
        assertEquals(List.of("ASSET:31 截图.png"),start.getValue().images().stream().map(UnitImage::name).toList());
    }

    @Test void textFileOnlySendsActualBodyToModelAndKeepsUserMessageTextEmpty() {
        when(assets.byIds(7,List.of(32L))).thenReturn(List.of(new AssetListRow(32,"TEXT","剧本.md",null,null,
                "旧摘要","UPLOAD",null,null,null,null,null,Instant.EPOCH)));
        when(assets.get(7,32)).thenReturn(new com.vimix.asset.model.AssetRows.AssetRow(32,7,"TEXT","剧本.md",null,
                null,"实际正文：她拆开三年前留下的信。","UPLOAD",null,Instant.EPOCH,null));
        service.send(7,3,new ChatService.SendRequest("", "text-only",1L,null,20L,null,List.of(),null,null,null,List.of(32L)));
        var start=ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertTrue(start.getValue().text().contains("实际正文：她拆开三年前留下的信。"));
        assertFalse(start.getValue().text().contains("旧摘要"));
        verify(messages).insertMessage(any(),eq(3L),eq("USER"),eq("TEXT"),eq(""),anyString(),eq("text-only"),eq("DONE"),any());
    }

    @Test void allFourCurrentImagesReachSdkAndOlderSelectedImagesCannotDisplaceThem() throws Exception {
        var ids=List.of(31L,32L,33L,34L);
        when(assets.byIds(7,ids)).thenReturn(ids.stream().map(id->new AssetListRow(id,"IMAGE","本轮图"+id,null,id,
                null,"UPLOAD",1L,"image/png",1,1,null,Instant.EPOCH)).toList());
        when(projects.selections(7,3)).thenReturn(List.of(new SelectionRow(3,"ASSET",1)));
        when(assets.byIds(7,List.of(1L))).thenReturn(List.of(new AssetListRow(1,"IMAGE","历史图",null,1L,
                null,"UPLOAD",1L,"image/png",1,1,null,Instant.EPOCH)));
        Path file=directory.resolve("four.png"); Files.write(file,new byte[]{9});
        when(storage.object(anyLong())).thenAnswer(inv->new ObjectRow(inv.getArgument(0),7,"PERSISTENT","hash",1,
                "image/png","persistent/four.png",1,1,null,Instant.EPOCH));
        when(storage.path(any())).thenReturn(file);
        service.send(7,3,new ChatService.SendRequest("比较本轮四张图", "four-current",1L,null,20L,null,List.of(),null,null,null,ids));
        var start=ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertEquals(ids.stream().map(id->"ASSET:"+id+" 本轮图"+id).toList(),start.getValue().images().stream().map(UnitImage::name).toList());
        verify(storage,never()).object(1);
    }

    @Test void audioPreparationUsesTheImageBytesValidatedBeforeAuthorizationEvenIfFileDisappears() throws Exception {
        var ids=List.of(31L);
        when(assets.byIds(7,ids)).thenReturn(List.of(new AssetListRow(31,"IMAGE","已发送.png",null,131L,
                null,"UPLOAD",1L,"image/png",1,1,null,Instant.EPOCH)));
        Path file=directory.resolve("before-audio.png"); Files.write(file,new byte[]{7});
        when(storage.object(131)).thenReturn(new ObjectRow(131,7,"PERSISTENT","hash",1,"image/png","persistent/before.png",1,1,null,Instant.EPOCH));
        when(storage.path(any())).thenReturn(file); withAudio();
        when(audio.text(eq(7L),anyString(),any(),any())).thenReturn("真实音频转写");
        service.send(7,3,new ChatService.SendRequest("结合图片和录音", "audio-file",1L,null,20L,null,List.of(),null,null,null,ids));
        verifyNoInteractions(units); Files.delete(file); queued.getFirst().run();
        var start=ArgumentCaptor.forClass(StartRequest.class); verify(units).start(start.capture());
        assertEquals("Bw==",start.getValue().images().getFirst().base64());
        verify(storage,times(1)).object(131);
    }

    @Test void missingOrOversizedOrUnreadableOrExcessTextAttachmentsFailBeforeAuthorization() throws Exception {
        var request=new ChatService.SendRequest("看这个文件", "bad-file",1L,null,20L,null,List.of(),null,null,null,List.of(31L));
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.send(7,3,request)).code());
        when(assets.byIds(7,List.of(31L))).thenReturn(List.of(new AssetListRow(31,"IMAGE","超大.png",null,131L,
                null,"UPLOAD",1L,"image/png",1,1,null,Instant.EPOCH)));
        Path file=directory.resolve("large.png"); Files.write(file,new byte[ChatAttachmentService.MAX_IMAGE_BYTES+1]);
        when(storage.object(131)).thenReturn(new ObjectRow(131,7,"PERSISTENT","hash",1,"image/png","persistent/large.png",1,1,null,Instant.EPOCH));
        when(storage.path(any())).thenReturn(file);
        assertEquals(ErrorCode.FILE_REJECTED,assertThrows(BusinessException.class,()->service.send(7,3,request)).code());
        Files.delete(file);
        assertEquals(ErrorCode.FILE_REJECTED,assertThrows(BusinessException.class,()->service.send(7,3,request)).code());
        when(assets.byIds(7,List.of(31L))).thenReturn(List.of(new AssetListRow(31,"TEXT","长文.md",null,null,
                null,"UPLOAD",null,null,null,null,null,Instant.EPOCH)));
        when(assets.get(7,31)).thenReturn(new com.vimix.asset.model.AssetRows.AssetRow(31,7,"TEXT","长文.md",null,
                null,"正文".repeat(20_000),"UPLOAD",null,Instant.EPOCH,null));
        assertEquals(ErrorCode.FILE_REJECTED,assertThrows(BusinessException.class,()->service.send(7,3,request)).code());
        verifyNoInteractions(billing,units,taskCreation);
        verify(messages,never()).insertMessage(any(),anyLong(),anyString(),anyString(),anyString(),any(),any(),anyString(),any());
    }

    @Test void unsupportedVisionAndCandidatePlusFourAttachmentsFailBeforeAuthorization() {
        var imageIds=List.of(31L,32L,33L,34L);
        when(assets.byIds(7,imageIds)).thenReturn(imageIds.stream().map(id->new AssetListRow(id,"IMAGE","图"+id,
                null,id,null,"UPLOAD",1L,"image/png",1,1,null,Instant.EPOCH)).toList());
        var four=new ChatService.SendRequest("查看四图", "four",1L,null,20L,50L,List.of(),null,null,null,imageIds);
        // The combination exceeds four even though each individual input group fits its own limit.
        var resolved=catalog.resolve(7,Kind.TEXT,1L);
        var model=resolved.model();
        when(catalog.resolve(7,Kind.TEXT,1L)).thenReturn(new Resolved(new ModelRow(model.id(),model.code(),model.displayName(),
                model.kind(),model.protocol(),model.provider(),model.baseUrl(),model.apiKeyEnv(),model.modelId(),false,
                model.reasoningEfforts(),model.contextWindow(),model.maxOutputTokens(),"text",model.maxDurationSeconds(),
                model.supportsCancel(),model.usageMappingVersion(),model.enabled(),false,model.isDev(),model.updatedAt(),model.connectionId()),resolved.price(),resolved.source()));
        when(feedback.prepare(7,3,50L,false)).thenReturn(Context.none());
        assertEquals(ErrorCode.CAPABILITY_UNSUPPORTED,assertThrows(BusinessException.class,()->service.send(7,3,four)).code());
        when(catalog.resolve(7,Kind.TEXT,1L)).thenReturn(resolved);
        assertEquals(ErrorCode.BAD_REQUEST,assertThrows(BusinessException.class,()->service.send(7,3,four)).code());
        verifyNoInteractions(billing,units,taskCreation,storage);
    }

    @Test
    void feedbackCompletionNeverStartsAutomaticGeneration() {
        currentTask.set(task(30L, "SUCCEEDED"));
        service.afterComplete(unit(), new UnitResult("unit", "completed", "已保存优化草稿", null, "run", true));
        verifyNoInteractions(repeats);
        currentTask.set(task(null, "SUCCEEDED"));
        service.afterComplete(unit(), new UnitResult("unit", "completed", "普通方案", null, "run", true));
        verify(repeats).maybeAutoGenerate(7, 3, 31);
    }

    @Test void canvasPlanCannotStartWhileGenerationRunsOrHasUnresolvedPause() {
        var request=new ChatService.SendRequest("生成画布方案","canvas",1L,null,20L,null,List.of(),"ARRANGE",List.of(),"CANVAS_PLAN");
        when(messages.hasUnfinishedWork(7,3)).thenReturn(true);
        assertThrows(BusinessException.class,()->service.send(7,3,request));
        when(messages.hasUnfinishedWork(7,3)).thenReturn(false);
        when(messages.hasPausedGenerationBlockingPlan(7,3)).thenReturn(true);
        assertThrows(BusinessException.class,()->service.send(7,3,request));
        verifyNoInteractions(billing,units,taskCreation);
    }

    @Test void audioTimingPauseAllowsNewTextPlanWithoutChangingOrResumingOldGeneration() {
        when(messages.hasUnfinishedWork(7,3)).thenReturn(false);
        when(messages.hasPausedGeneration(7,3)).thenReturn(true);
        when(messages.hasPausedGenerationBlockingPlan(7,3)).thenReturn(false);
        when(tasks.steps(300)).thenReturn(List.of(new StepRow(400,300,1,"PLAN_SAVE",null,"QUEUED",
                null,null,null,null,null,null)));

        service.send(7,3,new ChatService.SendRequest("调整首镜配音时间后保存新方案","audio-repair",1L,null,20L,
                null,List.of(),null,null,"CANVAS_PLAN"));

        var start=ArgumentCaptor.forClass(StartRequest.class);verify(units).start(start.capture());
        assertTrue(start.getValue().text().contains("调整首镜配音时间"));
        verify(tasks).insertStep(any(),eq(300L),eq(1),eq("PLAN_SAVE"),isNull(),isNull());
        verify(messages,times(2)).hasPausedGenerationBlockingPlan(7,3);
        verifyNoInteractions(repeats);
    }

    @Test void canvasPlanRechecksInsideProjectLockAndReleasesUnusedAuthorization() {
        var request=new ChatService.SendRequest("生成画布方案","canvas",1L,null,20L,null,List.of(),null,null,"CANVAS_PLAN");
        when(messages.hasUnfinishedWork(7,3)).thenReturn(false,true);
        assertThrows(BusinessException.class,()->service.send(7,3,request));
        verify(billing).authorize(any()); verify(billing).releaseUnused(40);
        verifyNoInteractions(units,taskCreation);
        verify(messages,never()).insertMessage(any(),anyLong(),anyString(),anyString(),anyString(),any(),any(),anyString(),any());
    }

    @Test void releasedAuthorizationCannotStartANewChatWithoutAnotherConfirmation() {
        var closed=mock(AuthorizationRow.class); when(closed.status()).thenReturn("RELEASED");
        when(billing.authorize(any())).thenReturn(closed);
        assertEquals(com.vimix.common.web.ErrorCode.AUTHORIZATION_CHANGED,
                assertThrows(BusinessException.class,()->service.send(7,3,request(null))).code());
        verifyNoInteractions(units,taskCreation);
    }

    private void withAudio() {
        var object = new ObjectRow(80, 7, "PERSISTENT", "audio", 1, "audio/wav", "persistent/7/audio.wav",
                null, null, 1000L, Instant.EPOCH);
        when(audio.prepare(7, 3)).thenReturn(new Preparation(List.of(new AudioInput(81, "录音", object)), null));
    }
    private static ChatService.SendRequest request(Long candidateId) {
        return new ChatService.SendRequest("请把背景调亮", "feedback-key", 1L, null, 20L, candidateId);
    }
    private static TaskRow task(Long planId, String status) {
        return new TaskRow(300, 7, 3L, 102L, "CHAT", status, "feedback-key", planId, null, 40L, 1L, 2L,
                null, null, null, null, null, null, false, Instant.EPOCH, Instant.EPOCH);
    }
    private static AgentUnitRow unit() {
        return new AgentUnitRow("unit", 7, 300, 3L, "CHAT", "hash", "COMPLETED", null, null, 31L, null, null,
                102L, "run", true, null, Instant.EPOCH, Instant.EPOCH);
    }
}
