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

    @Test void canvasPlanCannotStartWhileGenerationRunsOrIsPaused() {
        var request=new ChatService.SendRequest("生成画布方案","canvas",1L,null,20L,null,List.of(),"ARRANGE",List.of(),"CANVAS_PLAN");
        when(messages.hasUnfinishedWork(7,3)).thenReturn(true);
        assertThrows(BusinessException.class,()->service.send(7,3,request));
        when(messages.hasUnfinishedWork(7,3)).thenReturn(false);
        when(messages.hasPausedGeneration(7,3)).thenReturn(true);
        assertThrows(BusinessException.class,()->service.send(7,3,request));
        verifyNoInteractions(billing,units,taskCreation);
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
