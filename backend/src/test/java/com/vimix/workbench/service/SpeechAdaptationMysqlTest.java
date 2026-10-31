package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.*;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.work.service.WorkService;
import com.vimix.work.mapper.WorkMapper;
import com.vimix.work.model.WorkRows.WorkRow;
import com.vimix.workbench.service.GenerationPlanner.*;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.nio.file.*;
import java.io.*;
import java.time.*;
import java.util.*;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** Real private MySQL, FFmpeg, ffprobe and storage. No TTS, remote model or billing calls. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpeechAdaptationMysqlTest extends ProjectConversationMysqlFixture {
    @TempDir static Path data;
    SpeechTimingAdaptationMapper adaptations; AutomaticVideoMapper automatic;
    StorageService storage; SpeechTimingService timing; VimixProperties props;
    CandidateMediaAccess media;
    @BeforeAll void setupAdaptation() throws Exception {
        try(var connection=jdbc.getDataSource().getConnection();var source=Files.newBufferedReader(Path.of("../database/upgrade/046_speech_timing_adaptation.sql"))) {
            var runner=new ScriptRunner(connection); runner.setLogWriter(null); runner.setStopOnError(true); runner.runScript(source);
        }
        jdbc.execute("ALTER TABLE reference_comment ADD COLUMN author_avatar_object_id BIGINT NULL");
        adaptations=mapper(SpeechTimingAdaptationMapper.class); automatic=mapper(AutomaticVideoMapper.class);
        props=mock(VimixProperties.class); when(props.dataPath()).thenReturn(data);
        when(props.ffmpegTool(anyString())).thenAnswer(call->"E:/tools/ffmpeg-9.0.2-essentials_build/bin/"+call.getArgument(0)+".exe");
        storage=new StorageService(mapper(StorageMapper.class),new MediaProbe(props),props,clock);
        ReflectionTestUtils.setField(storage,"speechAdaptations",adaptations);
        timing=new SpeechTimingService(tasks,generationInputs,storage,json); timing.configureAdaptation(adaptations,automatic,props,clock);
        var works=new WorkService(mapper(WorkMapper.class),null,null,storage,transaction(),clock);
        media=new CandidateMediaAccess(tasks,storage,works,clock);
        ReflectionTestUtils.setField(media,"continuations",mapper(GenerationContinuationMapper.class)); timing.configureMedia(media);
    }
    record Sample(TaskRow task,StepRow step,ObjectRow original,long candidate,String inputJson) { }
    private Sample sample(int windowMs,double seconds,String mode) throws Exception {
        long user=user(); var project=project(user); long plan=plan(project.id(),1);
        long id=task(user,project.id(),"GENERATE","RUNNING"); jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,id);
        long shot=planService.detail(user,plan).shots().getFirst().id();
        var stepId=new GeneratedId(); tasks.insertStep(stepId,id,1,"SPEECH",shot,"model:9"); tasks.updateStep(stepId.value(),"SUCCEEDED",null,null,null,clock.instant());
        var cue=new VideoExecution.Speech("旁白","alloy","保留全部原句",0,windowMs,"SYNTHESIZED","NARRATION");
        var execution=new VideoExecution("REBUILD","室内","中景","站立","站立","点头",true,List.of(cue),List.of(),List.of("点头完成"));
        jdbc.update("UPDATE plan_shot SET duration_ms=?,copy_text=?,execution_json=CAST(? AS JSON) WHERE id=?",Math.max(3170,windowMs),"保留全部原句",execution.json(),shot);
        var input=new InputRow(stepId.value(),"SPEECH",9,"保留全部原句",windowMs,1,null,null,null,"[]",clock.instant(),null,"DIRECT","9:16",json.writeValueAsString(cue));
        generationInputs.insert(input); automatic.insert(id,user,project.id(),plan,mode,clock.instant());
        Path file=data.resolve("original-"+id+".wav");
        run(List.of(props.ffmpegTool("ffmpeg"),"-hide_banner","-loglevel","error","-y","-f","lavfi","-i","sine=frequency=440:duration="+(seconds-.31),
                "-f","lavfi","-i","sine=frequency=1500:duration=0.31","-filter_complex","[0:a][1:a]concat=n=2:v=0:a=1[a]","-map","[a]","-ar","48000","-c:a","pcm_s16le",file.toString()));
        ObjectRow object; try(var stream=Files.newInputStream(file)) { object=storage.commit(user,Scope.TEMPORARY,storage.stage(stream,64L*1024*1024)); }
        var candidate=new GeneratedId(); tasks.insertCandidate(candidate,new CandidateRow(0,user,project.id(),id,stepId.value(),1,"AUDIO","完整配音",object.id(),"保留全部原句","AVAILABLE",false,false,clock.instant(),clock.instant().plusSeconds(3600)));
        return new Sample(tasks.find(id).orElseThrow(),tasks.steps(id).getFirst(),object,candidate.value(),json.writeValueAsString(generationInputs.find(stepId.value()).orElseThrow()));
    }
    private ObjectRow saveSample(Sample s) throws Exception {
        ObjectRow persistent; try(var stream=Files.newInputStream(storage.path(s.original))) { persistent=storage.commit(s.task.userId(),Scope.PERSISTENT,storage.stage(stream,64L*1024*1024)); }
        mapper(WorkMapper.class).insert(new GeneratedId(),new WorkRow(0,s.task.userId(),"AUDIO","已保存完整配音",persistent.id(),null,"ungrouped","未分组",null,null,
                s.task.projectId(),s.candidate,clock.instant(),null,true,0,null,null,"PERMANENT",null,0,false));
        jdbc.update("UPDATE candidate SET status='SAVED' WHERE id=?",s.candidate); return persistent;
    }
    @Test void fullAudio3760To3100IsAdaptedWithoutCroppingItsDistinctTailAndOriginalStaysUntouched() throws Exception {
        var s=sample(3100,3.76,"SMART"); byte[] original=Files.readAllBytes(storage.path(s.original));
        var effective=timing.adapt(s.task,s.step,s.original);
        assertNotEquals(s.original.id(),effective.id()); assertTrue(effective.durationMs()<=3100); assertTrue(effective.durationMs()>2900);
        assertArrayEquals(original,Files.readAllBytes(storage.path(s.original)));
        assertEquals(s.inputJson,json.writeValueAsString(generationInputs.find(s.step.id()).orElseThrow()));
        assertEquals(s.original.id(),tasks.candidatesByTask(s.task.id()).getFirst().objectId());
        var row=adaptations.find(s.step.id(),s.task.id(),s.task.userId()).orElseThrow();
        assertTrue(row.tempo()>1.21 && row.tempo()<=1.35); assertEquals("atempo-full-v1",row.algorithmVersion());
        assertEquals(effective.id(),timing.adapt(s.task,s.step,s.original).id());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM speech_timing_adaptation WHERE step_id=?",Integer.class,s.step.id()));
        // The last 310ms contain 1500Hz, after the original 3.1s window. A naive trim loses them entirely.
        Path pcm=data.resolve("tail.pcm"); run(List.of(props.ffmpegTool("ffmpeg"),"-v","error","-y","-i",storage.path(effective).toString(),"-ac","1","-ar","8000","-f","s16le",pcm.toString()));
        byte[] samples=Files.readAllBytes(pcm); int n=1200; double high=0,low=0,highCos=0,lowCos=0;
        for(int i=0;i<n;i++) { int at=samples.length-2*n+2*i; short value=(short)((samples[at]&255)|(samples[at+1]<<8));
            high+=value*Math.sin(2*Math.PI*1500*i/8000);low+=value*Math.sin(2*Math.PI*440*i/8000);
            highCos+=value*Math.cos(2*Math.PI*1500*i/8000);lowCos+=value*Math.cos(2*Math.PI*440*i/8000); }
        assertTrue(Math.hypot(high,highCos)>Math.hypot(low,lowCos)*2,"The distinct final syllable-frequency must still be present after full-input adaptation");
        jdbc.update("UPDATE candidate SET status='EXPIRED' WHERE id=?",s.candidate);
        assertFalse(storage.deleteIfUnreferenced(s.original.id())); assertFalse(storage.deleteIfUnreferenced(effective.id()));
        assertTrue(Files.exists(storage.path(s.original))); assertTrue(Files.exists(storage.path(effective)));
    }
    @Test void quoteReadinessIsReadOnlyAndLargeOrNonAutomaticAudioCannotBeSilentlyAdapted() throws Exception {
        var s=sample(3100,3.76,"SMART"); jdbc.update("UPDATE business_task SET status='PARTIAL',error_code='AUDIO_TIMING_BLOCKED' WHERE id=?",s.task.id());
        var paused=tasks.find(s.task.id()).orElseThrow(); assertTrue(timing.canAutoResume(paused)); assertTrue(timing.canAutoResume(paused));
        assertTrue(adaptations.find(s.step.id(),s.task.id(),s.task.userId()).isEmpty());
        assertEquals(s.original.id(),timing.adapt(paused,s.step,s.original).id(),"A terminal source task may not receive an adaptation record");
        var tooLong=sample(2000,3.76,"SMART"); assertEquals(tooLong.original.id(),timing.adapt(tooLong.task,tooLong.step,tooLong.original).id());
        assertTrue(adaptations.find(tooLong.step.id(),tooLong.task.id(),tooLong.task.userId()).isEmpty());
        var direct=sample(3100,3.76,"DIRECT_VIDEO"); assertEquals(direct.original.id(),timing.adapt(direct.task,direct.step,direct.original).id());
        assertFalse(SpeechTimingService.canAdapt(3100,null)); assertFalse(SpeechTimingService.canAdapt(3100,0L));
        assertTrue(SpeechTimingService.canAdapt(2000,2700L)); assertFalse(SpeechTimingService.canAdapt(2000,2701L));
    }
    @Test void oldPausedTaskQuotesReadOnlyAndConfirmationReusesSpeechBeforeAdaptingOnlyTheChild() throws Exception {
        var s=sample(3100,3.76,"SMART"); var now=clock.instant();
        var video=new GeneratedId(); tasks.insertStep(video,s.task.id(),2,"VIDEO",s.step.shotId(),"model:42");
        tasks.updateStep(video.value(),"FAILED",null,"AUDIO_TIMING_BLOCKED","未提交",now);
        generationInputs.insert(new InputRow(video.value(),"VIDEOS",42,"视频冻结",3170,1,null,null,null,"[]",now));
        jdbc.update("UPDATE business_task SET status='PARTIAL',error_code='AUDIO_TIMING_BLOCKED',progress_done=2,progress_total=2 WHERE id=?",s.task.id());
        automatic.finish(s.task.id(),"FAILED","配音暂停",now);
        var planner=mock(GenerationPlanner.class);
        when(planner.quoteRetry(anyLong(),anyLong(),anyList(),any(),any(),any(),eq("SMART"),anyList(),anyBoolean())).thenAnswer(call->{
            List<UnitPlan> missing=call.getArgument(2);
            return new Quote(s.task.planVersionId(),List.of(new QuoteLine("VIDEO",42,"模型",91,1000,missing.size(),1000L*missing.size(),false,"EXPLICIT")),
                    1000L*missing.size(),100000,0,call.getArgument(7),missing,"SMART");
        });
        var billing=mock(BillingService.class); var authorization=mock(AuthorizationRow.class); when(authorization.id()).thenReturn(700L); when(billing.authorize(any())).thenReturn(authorization);
        var catalog=mock(ModelCatalogService.class);var model=mock(ModelRow.class);when(model.protocol()).thenReturn("yuanai-video");when(catalog.model(anyLong())).thenReturn(model);
        ObjectRow saved=saveSample(s); assertTrue(storage.deleteIfUnreferenced(s.original.id()),"Saved source temporary object can already be gone, as in real task100");
        assertEquals(saved.id(),timing.source(tasks.find(s.task.id()).orElseThrow(),s.step).id());
        var runner=mock(GenerationRunner.class);
        var resume=new GenerationResumeService(tasks,projects,mapper(GenerationReviewMapper.class),generationInputs,mapper(GenerationContinuationMapper.class),automatic,planner,billing,
                new TaskCreationService(tasks,userTasks,projects,transaction()),runner,storage,catalog,media,transaction(),json,clock);
        ReflectionTestUtils.setField(resume,"speechTiming",timing);
        var quote=resume.quote(s.task.userId(),s.task.id()); assertTrue(quote.blockers().isEmpty());
        assertEquals(List.of("VIDEO"),quote.units().stream().map(UnitPlan::stepType).toList());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM speech_timing_adaptation",Integer.class)); verifyNoInteractions(billing,runner);
        var child=resume.resume(s.task.userId(),s.task.id(),new GenerationResumeService.Request("explicit-confirmation",quote.totalMicro()));
        var childSpeech=tasks.steps(child.id()).getFirst(); assertEquals("SUCCEEDED",childSpeech.status());
        var reused=tasks.candidatesByTask(child.id()).getFirst(); assertEquals(saved.id(),reused.objectId());
        var fitted=timing.adapt(child,childSpeech,timing.source(child,childSpeech)); assertNotEquals(saved.id(),fitted.id());
        assertTrue(adaptations.find(s.step.id(),s.task.id(),s.task.userId()).isEmpty());
        assertTrue(adaptations.find(childSpeech.id(),child.id(),child.userId()).isPresent());
        assertEquals(s.original.id(),tasks.candidatesByTask(s.task.id()).getFirst().objectId(),"Original SAVED candidate's historical pointer is not rewritten");
        assertEquals(s.inputJson,json.writeValueAsString(generationInputs.find(s.step.id()).orElseThrow()));
        var request=org.mockito.ArgumentCaptor.forClass(BillingService.AuthorizationRequest.class);verify(billing).authorize(request.capture());
        assertEquals("GENERATION",request.getValue().purpose());assertEquals(1,request.getValue().mediaUnits());verify(runner).start(child.id());
    }
    @Test void expiredTerminalAdaptationsReleaseBothFilesWhileActiveAndSavedSourcesRemainProtected() throws Exception {
        var s=sample(3100,3.76,"SMART"); var fitted=timing.adapt(s.task,s.step,s.original);
        Path sourceFile=storage.path(s.original),derivedFile=storage.path(fitted);
        var expired=java.sql.Timestamp.from(clock.instant().minusSeconds(60));
        jdbc.update("UPDATE speech_timing_adaptation SET expires_at=? WHERE step_id=?",expired,s.step.id());
        jdbc.update("UPDATE candidate SET status='EXPIRED',expires_at=? WHERE id=?",expired,s.candidate);
        assertFalse(storage.deleteIfUnreferenced(fitted.id())); timing.expireAdaptations();
        assertTrue(adaptations.find(s.step.id(),s.task.id(),s.task.userId()).isPresent(),"Active automatic execution keeps complete source and derived audio");
        jdbc.update("UPDATE business_task SET status='SUCCEEDED' WHERE id=?",s.task.id()); automatic.finish(s.task.id(),"SUCCEEDED",null,clock.instant());
        saveSample(s);
        timing.expireAdaptations(); assertFalse(storage.deleteIfUnreferenced(fitted.id()));
        assertTrue(Files.exists(sourceFile));assertTrue(Files.exists(derivedFile));
        jdbc.update("UPDATE candidate SET status='EXPIRED' WHERE id=?",s.candidate);
        jdbc.update("UPDATE final_work SET status='USER_DELETED' WHERE candidate_id=?",s.candidate);
        timing.expireAdaptations();
        assertTrue(adaptations.find(s.step.id(),s.task.id(),s.task.userId()).isEmpty());
        assertFalse(Files.exists(sourceFile));assertFalse(Files.exists(derivedFile));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM storage_object WHERE id IN (?,?)",Integer.class,s.original.id(),fitted.id()));
    }
    @Test void localAdapterFailureNeverChangesOrDiscardsTheDeliveredOriginal() throws Exception {
        var s=sample(3100,3.76,"SMART"); byte[] bytes=Files.readAllBytes(storage.path(s.original));
        when(props.ffmpegTool("ffmpeg")).thenReturn(data.resolve("missing-ffmpeg.exe").toString());
        try {
            assertEquals(s.original.id(),timing.adapt(s.task,s.step,s.original).id());
            assertTrue(adaptations.find(s.step.id(),s.task.id(),s.task.userId()).isEmpty());
            assertArrayEquals(bytes,Files.readAllBytes(storage.path(s.original)));
        } finally { when(props.ffmpegTool("ffmpeg")).thenReturn("E:/tools/ffmpeg-9.0.2-essentials_build/bin/ffmpeg.exe"); }
    }
    @Test void savedSourceProofAllowsPersistentCopyWithoutChangingTheCandidatePointer() throws Exception {
        var s=sample(3100,3.76,"SMART"); var persistent=saveSample(s);
        var original=timing.source(s.task,s.step);assertEquals(persistent.id(),original.id());
        var fitted=timing.adapt(s.task,s.step,original); assertNotEquals(original.id(),fitted.id());
        var row=adaptations.find(s.step.id(),s.task.id(),s.task.userId()).orElseThrow();
        assertEquals(s.candidate,row.sourceWorkCandidateId()); assertEquals(persistent.id(),row.sourceObjectId());
        assertEquals(s.original.id(),tasks.candidatesByTask(s.task.id()).getFirst().objectId());
    }
    @Test void automaticRunnerContinuesAndCompositionUsesTheSameFittedFileWithoutRewritingTheCandidate() throws Exception {
        var s=sample(3100,3.76,"SMART");
        var runner=mock(GenerationRunner.class,CALLS_REAL_METHODS); var completion=mock(MediaTaskCompletionService.class);
        ReflectionTestUtils.setField(runner,"tasks",tasks); ReflectionTestUtils.setField(runner,"storage",storage);
        ReflectionTestUtils.setField(runner,"speechTiming",timing);ReflectionTestUtils.setField(runner,"completion",completion);
        assertEquals(true,ReflectionTestUtils.invokeMethod(runner,"speechFits",s.task,s.step,generationInputs.find(s.step.id()).orElseThrow()));
        verifyNoInteractions(completion);
        var fitted=timing.effective(s.task,s.step,timing.source(s.task,s.step));
        var composer=mock(ComposeService.class,CALLS_REAL_METHODS);var audio=mock(com.vimix.audio.service.AudioTimelineService.class);
        ReflectionTestUtils.setField(composer,"generationInputs",generationInputs);ReflectionTestUtils.setField(composer,"tasks",tasks);
        ReflectionTestUtils.setField(composer,"storage",storage);ReflectionTestUtils.setField(composer,"speechTiming",timing);
        ReflectionTestUtils.setField(composer,"plans",planService);ReflectionTestUtils.setField(composer,"audio",audio);ReflectionTestUtils.setField(composer,"json",json);
        com.vimix.audio.model.AudioModels.Mix mix=ReflectionTestUtils.invokeMethod(composer,"generatedVoice",s.task.userId(),s.task.projectId(),s.task.id(),999L,
                planService.detail(s.task.userId(),s.task.planVersionId()).shots(),List.of(),new com.vimix.audio.model.AudioModels.Mix(1,List.of(),List.of()));
        assertEquals(storage.path(fitted),mix.tracks().getFirst().file());
        assertEquals(fitted.durationMs(),mix.tracks().getFirst().sourceEndMs());
        verify(audio).pin(999L,fitted.id());
        assertEquals(s.original.id(),tasks.candidatesByTask(s.task.id()).getFirst().objectId());
    }
    private void run(List<String> command) throws Exception {
        var process=new ProcessBuilder(command).redirectErrorStream(true).start(); var output=new String(process.getInputStream().readAllBytes());
        assertEquals(0,process.waitFor(),output);
    }
}
