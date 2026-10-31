package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.audio.model.AudioModels.Mix;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.time.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class SpeechTimingServiceTest {
    private final Instant now=Instant.parse("2026-10-29T07:05:00Z");
    private final JsonMapper json=JsonMapper.builder().build();
    private final TaskMapper tasks=mock(TaskMapper.class);
    private final GenerationInputMapper inputs=mock(GenerationInputMapper.class);
    private final StorageService storage=mock(StorageService.class);
    private final SpeechTimingService service=new SpeechTimingService(tasks,inputs,storage,json);
    private TaskRow task() { return new TaskRow(100,2,31L,null,"GENERATE","PARTIAL","generate:42:smart:test",42L,
            null,null,null,null,246,246,null,null,"AUDIO_TIMING_BLOCKED","旧提示",false,now,now); }
    private StepRow step(long id,int no,String type,String status) { return new StepRow(id,100,no,type,302L,status,null,null,null,null,now,now); }
    private CandidateRow audio() { return new CandidateRow(181,2,31,100,359L,1,"AUDIO","完整配音",1871L,"完整原句", "AVAILABLE",false,false,now,now.plusSeconds(3600)); }
    private ObjectRow object(Long duration) { return new ObjectRow(1871,2,"TEMPORARY","hash",123,"audio/mpeg","temporary/original.mp3",null,null,duration,now); }
    private InputRow speech() {
        var cue=new VideoExecution.Speech("旁白","alloy","完整原句",0,3100,"SYNTHESIZED","NARRATION");
        return new InputRow(359,"SPEECH",9,"完整原句",3100,1,null,null,null,"[]",now,null,"DIRECT","9:16",json.writeValueAsString(cue));
    }
    private void fixture(Long duration) {
        when(tasks.steps(100)).thenReturn(List.of(step(359,1,"SPEECH","SUCCEEDED"),step(360,2,"VIDEO","FAILED")));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(audio()));
        when(inputs.find(359)).thenReturn(Optional.of(speech()));
        when(inputs.find(360)).thenReturn(Optional.of(new InputRow(360,"VIDEOS",7,"视频",3170,1,null,null,null,"[]",now)));
        when(storage.object(1871)).thenReturn(object(duration));
    }

    @Test void actualTask100EvidenceReportsExactOverrunWithoutChangingFrozenInputOrAudio() {
        fixture(3760L);
        var repair=service.repair(task());
        assertEquals(new SpeechTimingService.Repair(1,3100,3760L,3170,0,3100,1,1.22),repair);
        String message=SpeechTimingService.message(repair.shotNo(),repair.windowDurationMs(),repair.actualDurationMs());
        assertTrue(message.contains("3.76 秒")); assertTrue(message.contains("3.1 秒")); assertTrue(message.contains("0.66 秒"));
        assertTrue(message.contains("完整原音频已保留")); assertTrue(message.contains("未裁掉台词"));
        verify(storage,never()).deleteIfUnreferenced(anyLong());
        verify(inputs,never()).insert(any()); verify(tasks,never()).updateStatus(anyLong(),any(),any(),any(),any());
    }

    @Test void exactBoundaryPreservesWholeAudioAndUnknownDurationsNeverCountAsSuccess() {
        assertTrue(SpeechTimingService.fits(3100,3100L)); assertTrue(SpeechTimingService.fits(3100,3099L));
        assertFalse(SpeechTimingService.fits(3100,3101L)); assertFalse(SpeechTimingService.fits(3100,3200L));
        assertFalse(SpeechTimingService.fits(3100,null)); assertFalse(SpeechTimingService.fits(3100,0L));
        assertFalse(SpeechTimingService.fits(0,1L));
        fixture(null); var repair=service.repair(task());
        assertNull(repair.actualDurationMs()); assertNull(repair.suggestedSpeed());
        assertNull(SpeechTimingService.suggestedSpeed(1,100,1000L));
        assertNull(SpeechTimingService.suggestedSpeed(Double.NaN,3100,3760L));
    }

    @Test void deliveredSpeechThatFitsDoesNotCreateARepairAndForeignCandidatesAreNeverRead() {
        fixture(3000L); assertNull(service.repair(task()));
        var foreign=new CandidateRow(181,3,32,101,359L,1,"AUDIO","foreign",999L,null,"AVAILABLE",false,false,now,now.plusSeconds(3600));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(foreign));
        assertNull(service.repair(task()).actualDurationMs()); verify(storage,never()).object(999);
    }

    @Test void runnerPausesOnlyUnsubmittedStepsAndKeepsTheDeliveredSpeech() {
        fixture(3760L);
        var speech=step(359,1,"SPEECH","SUCCEEDED"); var image=step(360,2,"IMAGE","QUEUED"); var pending=step(361,3,"VIDEO","UNKNOWN");
        when(tasks.steps(100)).thenReturn(List.of(speech,image,pending));
        var completion=mock(MediaTaskCompletionService.class); var projects=mock(ProjectMapper.class);
        var runner=mock(GenerationRunner.class,CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(runner,"tasks",tasks); ReflectionTestUtils.setField(runner,"storage",storage);
        ReflectionTestUtils.setField(runner,"completion",completion); ReflectionTestUtils.setField(runner,"projectMapper",projects);
        ReflectionTestUtils.setField(runner,"clock",Clock.fixed(now,ZoneOffset.UTC));
        assertEquals(false,ReflectionTestUtils.invokeMethod(runner,"speechFits",task(),speech,speech()));
        verify(completion).finish(eq(100L),eq(360L),eq("FAILED"),isNull(),eq("AUDIO_TIMING_BLOCKED"),anyString());
        verify(completion,never()).finish(eq(100L),eq(359L),any(),any(),any(),any());
        verify(completion,never()).finish(eq(100L),eq(361L),any(),any(),any(),any());
        verify(tasks).updateStatus(eq(100L),eq("PARTIAL"),eq("AUDIO_TIMING_BLOCKED"),contains("0.66 秒"),eq(now));
        verify(storage,never()).deleteIfUnreferenced(anyLong());
    }

    @Test void compositionRejectsEvenASmallOverrunInsteadOfCroppingAndKeepsEverySampleWhenItFits() {
        fixture(3101L);
        var plans=mock(PlanService.class); var audio=mock(AudioTimelineService.class);
        var composer=mock(ComposeService.class,CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(composer,"generationInputs",inputs); ReflectionTestUtils.setField(composer,"tasks",tasks);
        ReflectionTestUtils.setField(composer,"storage",storage); ReflectionTestUtils.setField(composer,"json",json);
        ReflectionTestUtils.setField(composer,"plans",plans); ReflectionTestUtils.setField(composer,"audio",audio);
        when(plans.planRow(42)).thenReturn(new PlanRow(42,31,1,"CONFIRMED","原方案",null,null,null,null,null,null,"AGENT",false,now,now));
        var cue=new VideoExecution.Speech("旁白","alloy","完整原句",0,3100,"SYNTHESIZED","NARRATION");
        var execution=new VideoExecution("REBUILD","室内","中景","静态首帧","站立","点头",true,List.of(cue),List.of(),List.of("点头"));
        var shot=new ShotRow(302,42,1,3170,"画面","完整原句",null,null,"IMAGE_TO_VIDEO","动作",null,false,execution.json());
        var mix=new Mix(1,List.of(),List.of());
        assertThrows(BusinessException.class,()->ReflectionTestUtils.invokeMethod(composer,"generatedVoice",2L,31L,100L,900L,List.of(shot),List.of(),mix));
        verifyNoInteractions(audio);
        var fitting=object(3099L); when(storage.object(1871)).thenReturn(fitting);
        when(storage.path(fitting)).thenReturn(Path.of("complete-original.mp3"));
        Mix result=ReflectionTestUtils.invokeMethod(composer,"generatedVoice",2L,31L,100L,900L,List.of(shot),List.of(),mix);
        assertEquals(1,result.tracks().size());
        assertEquals(3099,result.tracks().getFirst().sourceEndMs());
        assertEquals(3099,result.tracks().getFirst().projectEndMs());
        verify(audio).pin(900L,1871L); verify(storage,never()).deleteIfUnreferenced(anyLong());
    }
    @Test void cancelledTaskIsNotOverwrittenWithAnAudioPauseWhenAWorkerFinishesLate() {
        fixture(3760L); var cancelled=new TaskRow(100,2,31L,null,"GENERATE","CANCELLED","fixture",42L,null,null,null,null,1,1,null,null,null,null,false,now,now);
        when(tasks.find(100)).thenReturn(Optional.of(cancelled));
        var runner=mock(GenerationRunner.class,CALLS_REAL_METHODS);var completion=mock(MediaTaskCompletionService.class);
        ReflectionTestUtils.setField(runner,"tasks",tasks); ReflectionTestUtils.setField(runner,"storage",storage);ReflectionTestUtils.setField(runner,"completion",completion);
        assertEquals(false,ReflectionTestUtils.invokeMethod(runner,"speechFits",task(),step(359,1,"SPEECH","SUCCEEDED"),speech()));
        verifyNoInteractions(completion); verify(tasks,never()).updateStatus(anyLong(),any(),any(),any(),any());
    }
}
