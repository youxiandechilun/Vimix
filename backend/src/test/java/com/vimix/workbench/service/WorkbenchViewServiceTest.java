package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.workbench.mapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** 通过真实消息视图装配验证非生成任务；必须注入自动成片 mapper，覆盖生产构造路径。 */
class WorkbenchViewServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-26T00:00:00Z");
    private final ProjectMapper projects = mock(ProjectMapper.class);
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final PlanService plans = mock(PlanService.class);
    private final CandidateMediaAccess media = mock(CandidateMediaAccess.class);
    private final GenerationReviewMapper review = mock(GenerationReviewMapper.class);
    private final AutomaticVideoMapper automatic = mock(AutomaticVideoMapper.class);
    private final WorkbenchViewService views = new WorkbenchViewService(projects, tasks, plans, media,
            JsonMapper.builder().build(), Clock.fixed(NOW, ZoneOffset.UTC), review, automatic);

    @Test void completedSpeechMessageIncludesPlayableAudioWithoutAGenerationStage() {
        var task = task("SPEECH", null, "speech:3:fixture");
        when(projects.recentMessages(3, 200)).thenReturn(List.of(message("TASK")));
        when(tasks.byProject(3)).thenReturn(List.of(task));
        when(tasks.find(10)).thenReturn(Optional.of(task));
        when(tasks.steps(10)).thenReturn(List.of(new StepRow(20, 10, 1, "SPEECH", null, "SUCCEEDED",
                "openai-speech", null, null, null, NOW, NOW)));
        var audio = new CandidateRow(30, 1, 3, 10, 20L, null, "AUDIO", "口播配音.mp3", 40L,
                "本机中文口播", "AVAILABLE", false, false, NOW, NOW.plusSeconds(3600));
        when(tasks.candidatesByTask(10)).thenReturn(List.of(audio));
        when(media.recovery(audio)).thenReturn(new CandidateMediaAccess.Recovery(false, null));
        when(media.previewUrl(audio)).thenReturn("/api/v1/storage/40/media?signed=fixture");

        var result = assertDoesNotThrow(() -> views.messages(3)).getFirst().task();
        assertEquals("SPEECH", result.taskType()); assertEquals("SUCCEEDED", result.status());
        assertNull(result.generationStage()); assertNull(result.planVersionId());
        assertEquals("SPEECH", result.steps().getFirst().stepType());
        var candidate = result.candidates().getFirst();
        assertEquals("AUDIO", candidate.kind()); assertEquals("AVAILABLE", candidate.status());
        assertEquals("/api/v1/storage/40/media?signed=fixture", candidate.url());
        verifyNoInteractions(automatic);
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPOSE", "CHAT"})
    void ordinaryCompositionAndChatMessagesWithNullStageRemainReadable(String type) {
        boolean chat = "CHAT".equals(type);
        var task = task(type, null, "fixture-" + type);
        when(projects.recentMessages(3, 200)).thenReturn(List.of(message(chat ? "TEXT" : "TASK")));
        when(tasks.byProject(3)).thenReturn(List.of(task));
        when(tasks.find(10)).thenReturn(Optional.of(task));
        if (!chat) when(tasks.steps(10)).thenReturn(List.of(new StepRow(20, 10, 1, "COMPOSE", null, "SUCCEEDED",
                "ffmpeg", null, null, null, NOW, NOW)));

        var message = assertDoesNotThrow(() -> views.messages(3)).getFirst();
        var result = chat ? message.chatTask() : message.task();
        assertNotNull(result); assertEquals(type, result.taskType());
        assertEquals("SUCCEEDED", result.status()); assertNull(result.generationStage());
        verifyNoInteractions(automatic);
    }

    @Test void automaticVideoStillProjectsRunningWhileCompositionIsPending() {
        var task = task("GENERATE", 9L, "generate:9:continuous:fixture");
        when(plans.planRow(9)).thenReturn(new PlanRow(9, 3, 1, "CONFIRMED", "视频", null, null, null,
                null, null, null, "USER", false, NOW, NOW));
        when(automatic.find(10)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(10, 1, 3, 9, "CONTINUOUS",
                11L, "COMPOSING", null, NOW, NOW)));
        var result = views.task(task);
        assertEquals("CONTINUOUS", result.generationStage()); assertEquals("RUNNING", result.status());
        assertEquals("片段已生成，正在自动拼接", result.progressText());
        verify(automatic).find(10);
    }

    @Test void providerCompletedDownloadPendingIsNotReportedAsGenerating() {
        var source=new TaskRow(10,1,3L,5L,"GENERATE","UNKNOWN","generate:9:direct-video:fixture",null,
                null,null,null,null,0,1,"RESULT_UNKNOWN","private upstream detail",null,null,false,NOW,NOW);
        when(tasks.steps(10)).thenReturn(List.of(new StepRow(20,10,1,"VIDEO",null,"UNKNOWN",null,"provider-fixture",
                "RESULT_DOWNLOAD_FAILED","private upstream url",NOW,null)));
        var result=views.task(source);
        assertEquals("上游已完成，正在取回视频文件",result.progressText());
        assertTrue(result.errorMessage().contains("按原任务重试取回"));
        assertFalse(result.errorMessage().contains("private"));
        assertTrue(result.steps().getFirst().errorMessage().contains("尚未成功下载"));
    }

    @Test void pausedNoticeAttachesOnlyItsOwnedProjectTaskAndContinuationMetadata() {
        var source=new TaskRow(10,1,3L,5L,"GENERATE","PARTIAL","generate:9:continuous:fixture",9L,
                null,null,null,null,2,2,null,null,null,null,false,NOW,NOW);
        when(plans.planRow(9)).thenReturn(new PlanRow(9,3,1,"CONFIRMED","原方案",null,null,null,null,null,null,"USER",false,NOW,NOW));
        when(plans.shot(90)).thenReturn(new ShotRow(90,9,1,3000,"画面",null,null,null,"IMAGE_TO_VIDEO","原提示",null,false));
        when(tasks.find(10)).thenReturn(Optional.of(source));
        when(tasks.steps(10)).thenReturn(List.of(new StepRow(20,10,1,"IMAGE",90L,"SUCCEEDED",null,null,null,null,NOW,NOW),
                new StepRow(21,10,2,"VIDEO",90L,"FAILED",null,null,"MEDIA_RECONCILIATION_EXPIRED","未交付",NOW,NOW)));
        when(automatic.find(10)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(10,1,3,9,"CONTINUOUS",null,"FAILED","暂停",NOW,NOW)));
        when(projects.recentMessages(3,200)).thenReturn(List.of(new MessageRow(5,3,"AGENT","NOTICE","暂停",null,"automatic-video-paused:10","DONE",NOW)));
        var continuations=mock(GenerationContinuationMapper.class);
        org.springframework.test.util.ReflectionTestUtils.setField(views,"continuations",continuations);
        var result=views.messages(3).getFirst().task();
        assertNotNull(result); assertTrue(result.canResume()); assertEquals(9L,result.planVersionId());
        assertEquals("MEDIA_RECONCILIATION_EXPIRED",result.steps().get(1).errorCode());
        when(continuations.next(10)).thenReturn(Optional.of(11L));
        result=views.messages(3).getFirst().task(); assertFalse(result.canResume()); assertEquals(11L,result.continuationTaskId());
        when(tasks.find(10)).thenReturn(Optional.of(new TaskRow(10,2,4L,5L,"GENERATE","PARTIAL","foreign",9L,null,null,null,null,2,2,null,null,null,null,false,NOW,NOW)));
        assertNull(views.messages(3).getFirst().task());
    }

    @Test void audioTimingPauseOffersRepairEvidenceAndDoesNotAdvertiseAnImpossibleContinuation() {
        var source=new TaskRow(10,1,3L,5L,"GENERATE","PARTIAL","generate:9:smart:fixture",9L,
                null,null,null,null,2,2,null,null,"AUDIO_TIMING_BLOCKED","旧错误",false,NOW,NOW);
        when(plans.planRow(9)).thenReturn(new PlanRow(9,3,1,"CONFIRMED","原方案",null,null,null,null,null,null,"USER",false,NOW,NOW));
        when(tasks.steps(10)).thenReturn(List.of(new StepRow(20,10,1,"SPEECH",null,"SUCCEEDED",null,null,null,null,NOW,NOW),
                new StepRow(21,10,2,"VIDEO",null,"FAILED",null,null,"AUDIO_TIMING_BLOCKED","未提交",NOW,NOW)));
        when(automatic.find(10)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(10,1,3,9,"SMART",null,"FAILED","暂停",NOW,NOW)));
        var timing=mock(SpeechTimingService.class);
        var repair=new SpeechTimingService.Repair(1,3100,3760L,3170,0,3100,1,1.22);
        when(timing.repair(source)).thenReturn(repair); views.configureSpeechTiming(timing);
        var result=views.task(source);
        assertFalse(result.canResume()); assertTrue(result.resumeUnavailableReason().contains("保存新方案"));
        assertEquals(repair,result.audioTimingRepair()); assertTrue(result.errorMessage().contains("超出 0.66 秒"));
    }

    @Test void boundedAutomaticAudioRepairOffersContinuationWithoutManualPlanFields() {
        var source=new TaskRow(10,1,3L,5L,"GENERATE","PARTIAL","generate:9:smart:fixture",9L,
                null,null,null,null,2,2,null,null,"AUDIO_TIMING_BLOCKED","旧错误",false,NOW,NOW);
        when(plans.planRow(9)).thenReturn(new PlanRow(9,3,1,"CONFIRMED","原方案",null,null,null,null,null,null,"USER",false,NOW,NOW));
        when(tasks.steps(10)).thenReturn(List.of(new StepRow(20,10,1,"SPEECH",null,"SUCCEEDED",null,null,null,null,NOW,NOW),
                new StepRow(21,10,2,"VIDEO",null,"FAILED",null,null,"AUDIO_TIMING_BLOCKED","未提交",NOW,NOW)));
        when(automatic.find(10)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(10,1,3,9,"SMART",null,"FAILED","暂停",NOW,NOW)));
        var timing=mock(SpeechTimingService.class);
        var repair=new SpeechTimingService.Repair(1,3100,3760L,3170,0,3100,1,1.22,true);
        when(timing.repair(source)).thenReturn(repair);when(timing.canAutoResume(source)).thenReturn(true);
        views.configureSpeechTiming(timing);
        var result=views.task(source);
        assertTrue(result.canResume());assertNull(result.resumeUnavailableReason());
        assertTrue(result.audioTimingRepair().autoAdaptable());assertTrue(result.errorMessage().contains("自动适配"));
        assertFalse(result.errorMessage().contains("请调整"));
    }

    private static TaskRow task(String type, Long plan, String key) {
        return new TaskRow(10, 1, 3L, 5L, type, "SUCCEEDED", key, plan, null, null, null, null,
                1, 1, null, null, null, null, false, NOW, NOW);
    }
    private static MessageRow message(String kind) {
        return new MessageRow(5, 3, "AGENT", kind, "任务结果", "TASK".equals(kind) ? "{\"taskId\":10}" : null,
                null, "DONE", NOW);
    }

    @Test void mediaWorkshopReadsOnlyItsOwnMessages() {
        when(projects.recentMediaMessages(3,200)).thenReturn(List.of());
        when(tasks.byProject(3)).thenReturn(List.of());
        assertTrue(views.messages(3,true,true).isEmpty());
        verify(projects).recentMediaMessages(3,200);
        verify(projects,never()).recentStudioMessages(anyLong(),anyInt());
        verify(projects,never()).recentMessages(anyLong(),anyInt());
    }
}
