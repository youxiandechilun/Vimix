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

    private static TaskRow task(String type, Long plan, String key) {
        return new TaskRow(10, 1, 3L, 5L, type, "SUCCEEDED", key, plan, null, null, null, null,
                1, 1, null, null, null, null, false, NOW, NOW);
    }
    private static MessageRow message(String kind) {
        return new MessageRow(5, 3, "AGENT", kind, "任务结果", "TASK".equals(kind) ? "{\"taskId\":10}" : null,
                null, "DONE", NOW);
    }
}
