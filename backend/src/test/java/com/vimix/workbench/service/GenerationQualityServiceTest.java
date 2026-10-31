package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationQualityMapper.Row;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class GenerationQualityServiceTest {
    @TempDir Path root;
    final Instant now=Instant.parse("2026-10-26T00:00:00Z");
    final JsonMapper json=JsonMapper.builder().build();
    final GenerationQualityMapper quality=mock(GenerationQualityMapper.class);
    final TaskMapper tasks=mock(TaskMapper.class);
    final GenerationInputMapper inputs=mock(GenerationInputMapper.class);
    final TranscriptService transcripts=mock(TranscriptService.class);
    final StorageService storage=mock(StorageService.class);
    final VideoQualityMedia media=mock(VideoQualityMedia.class);
    final BillingService billing=mock(BillingService.class);
    final AgentUnitService units=mock(AgentUnitService.class);
    final MediaTaskCompletionService completion=mock(MediaTaskCompletionService.class);
    final GenerationRunner runner=mock(GenerationRunner.class);
    final AtomicReference<Row> row=new AtomicReference<>();
    GenerationQualityService service;
    TaskRow parent;
    StepRow video,next;
    @BeforeEach void setup() {
        var props=mock(VimixProperties.class); when(props.dataPath()).thenReturn(root);
        service=new GenerationQualityService(quality,inputs,tasks,storage,transcripts,media,mock(ModelCatalogService.class),billing,
                mock(TaskCreationService.class),units,mock(ProjectMapper.class),completion,mock(TransactionTemplate.class),props,json,Clock.fixed(now,ZoneOffset.UTC));
        ReflectionTestUtils.setField(service,"runner",runner); ReflectionTestUtils.setField(service,"plans",mock(PlanService.class));
        parent=new TaskRow(100,7,3L,null,"GENERATE","RUNNING","fixture",4L,null,null,null,null,1,3,null,null,null,null,false,now,now);
        video=new StepRow(110,100,2,"VIDEO",11L,"SUCCEEDED","model:20",null,null,null,now,now);
        next=new StepRow(111,100,3,"VIDEO",12L,"QUEUED","model:20",null,null,null,null,null);
        when(tasks.find(100)).thenReturn(Optional.of(parent)); when(tasks.steps(100)).thenReturn(List.of(video,next));
        row.set(new Row(110,100,7,44,21,"{}",null,"PENDING",null,now,now));
        when(quality.find(110)).thenAnswer(call->Optional.of(row.get())); when(quality.byTask(100)).thenAnswer(call->List.of(row.get()));
        when(quality.finish(eq(110L),anyString(),any(),any())).thenAnswer(call->{
            var old=row.get(); if (!Set.of("PENDING","RUNNING").contains(old.state())) return 0;
            row.set(new Row(old.stepId(),old.taskId(),old.userId(),old.authorizationId(),old.modelId(),old.policyJson(),old.reviewTaskId(),call.getArgument(1),call.getArgument(2),now,now)); return 1;
        });
    }
    @Test void actualAudioMismatchStopsUnsubmittedUnitsWithoutPayingForVisionOrRegenerating() {
        var execution=new VideoExecution("CONTINUE","场景A","正面","起始画面","站立","转身",true,
                List.of(new VideoExecution.Speech("人物甲","ash","你好。",0,2000,"NATIVE","DIALOGUE")),List.of(),List.of("转身完成"));
        when(inputs.find(110)).thenReturn(Optional.of(new InputRow(110,"VIDEOS",20,"请求原文你好",3000,1,null,null,null,"[]",now,null,"DIRECT","16:9",execution.json())));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(new CandidateRow(90,7,3,100,110L,1,"VIDEO","测试片段",80L,null,"AVAILABLE",false,false,now,now.plusSeconds(3600))));
        var file=new ObjectRow(80,7,"TEMPORARY","hash",100,"video/mp4","temporary/fixture",1280,720,3000L,now);
        when(storage.object(80)).thenReturn(file); when(storage.path(file)).thenReturn(root.resolve("video.mp4"));
        when(media.hasAudio(any())).thenReturn(true);
        when(transcripts.transcribe(eq(7L),eq(80L),any(),eq(true),eq(3000L),isNull())).thenReturn(
                new TranscriptService.Transcript(true,"zh",List.of(new TranscriptSegment(0.1,1.0,"再见。","本机识别")),"本机测试"));
        assertFalse(service.advance(parent,video)); assertEquals("REWORK",row.get().state());
        assertTrue(row.get().reportJson().contains("你好")); assertTrue(row.get().reportJson().contains("再见"));
        verify(completion).finish(100,111,"FAILED",null,"VIDEO_QUALITY_BLOCKED","前段内容验收未通过，本步骤未提交、未扣生成积分");
        verify(tasks).updateStatus(eq(100L),eq("PARTIAL"),eq("VIDEO_QUALITY_BLOCKED"),anyString(),eq(now));
        verify(billing,times(1)).releaseUnused(44); verifyNoInteractions(units,runner); verify(media,never()).frame(any(),any(),anyString(),anyDouble(),anyBoolean());
    }
    @Test void queuedOrRunningReviewDoesNotSubmitAnotherReviewAndExplicitPassIsRequired() {
        var original=row.get();
        row.set(new Row(110,100,7,44,21,"{}",200L,"RUNNING",null,now,now));
        assertFalse(service.advance(parent,video)); verifyNoInteractions(units,transcripts);
        row.set(new Row(110,100,7,44,21,"{}",200L,"PASS","{}",now,now));
        assertTrue(service.advance(parent,video)); verifyNoInteractions(units,billing);
    }
    @Test void actualFileRatioMismatchStopsBeforePayingForAsrOrVisualReview() {
        var execution=new VideoExecution("REBUILD","场景A","竖屏中景","两人站立","站立","点头",false,List.of(),List.of(),List.of());
        when(inputs.find(110)).thenReturn(Optional.of(new InputRow(110,"VIDEOS",20,"竖屏请求",3000,1,null,null,null,"[]",now,null,"DIRECT","9:16",execution.json())));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(new CandidateRow(90,7,3,100,110L,1,"VIDEO","测试片段",80L,null,"AVAILABLE",false,false,now,now.plusSeconds(3600))));
        var file=new ObjectRow(80,7,"TEMPORARY","hash",100,"video/mp4","temporary/fixture",1280,720,3000L,now);
        when(storage.object(80)).thenReturn(file);when(storage.path(file)).thenReturn(root.resolve("video.mp4"));
        assertFalse(service.advance(parent,video));assertEquals("REWORK",row.get().state());
        assertTrue(row.get().reportJson().contains("1280×720"));assertTrue(row.get().reportJson().contains("9:16"));
        verifyNoInteractions(units,transcripts,media);
        verify(completion).finish(100,111,"FAILED",null,"VIDEO_QUALITY_BLOCKED","前段内容验收未通过，本步骤未提交、未扣生成积分");
    }
    @Test void confirmedRatioAndOriginalDimensionsAreAuthorityRatherThanOldCameraProseOrReviewTiles() {
        var input=new InputRow(110,"VIDEOS",20,"竖屏双人中景",3000,1,null,null,null,"[]",now,null,"DIRECT","16:9",null);
        var file=new ObjectRow(80,7,"TEMPORARY","hash",100,"video/mp4","temporary/fixture",1280,720,3000L,now);
        String evidence=GenerationQualityService.framingEvidence(input,file);
        assertTrue(evidence.contains("16:9（横屏）"));assertTrue(evidence.contains("1280×720"));
        assertTrue(evidence.contains("以本参数为准"));assertTrue(evidence.contains("人物头部、留白"));
        var portrait=new InputRow(110,"VIDEOS",20,"画面",3000,1,null,null,null,"[]",now,null,"DIRECT","9:16",null);
        var vertical=new ObjectRow(80,7,"TEMPORARY","hash",100,"video/mp4","temporary/fixture",720,1280,3000L,now);
        assertTrue(GenerationQualityService.framingEvidence(portrait,vertical).contains("9:16（竖屏）"));
    }
    @Test void absentActualDimensionsAreUncertainInsteadOfAssumingTheSampledFrameIsTheVideoSize() {
        var input=new InputRow(110,"VIDEOS",20,"画面",3000,1,null,null,null,"[]",now,null,"DIRECT","9:16",null);
        var file=new ObjectRow(80,7,"TEMPORARY","hash",100,"video/mp4","temporary/fixture",null,null,3000L,now);
        var failure=assertThrows(RuntimeException.class,()->GenerationQualityService.framingEvidence(input,file));
        assertTrue(failure.getMessage().contains("画幅尚未核实"));
    }
    @Test void anotherUserCannotAcceptAFragmentAndClosedUnusedCapsAreReleasedOnce() {
        assertThrows(BusinessException.class,()->service.accept(8,100,110)); verify(quality,never()).accept(anyLong(),anyLong(),any());
        when(quality.closedPending()).thenReturn(List.of(row.get())); when(quality.running()).thenReturn(List.of());
        service.reconcile(); service.reconcile();
        assertEquals("CANCELLED",row.get().state()); verify(billing,times(1)).releaseUnused(44);
    }
    @Test void fullyReplacedOriginalAudioCannotOverrideVerifiedSynthesizedSpeech() {
        var cue=new VideoExecution.Speech("人物甲","ash","你好。",0,3000,"SYNTHESIZED","DIALOGUE");
        var execution=new VideoExecution("REBUILD","场景A","正面","站立","站立","点头",false,List.of(cue),List.of(),List.of("点头完成"));
        var speech=new StepRow(109,100,1,"SPEECH",11L,"SUCCEEDED","model:30",null,null,null,now,now);
        when(tasks.steps(100)).thenReturn(List.of(speech,video,next));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(new CandidateRow(91,7,3,100,109L,1,"AUDIO","配音",81L,"你好。","AVAILABLE",false,false,now,now.plusSeconds(3600))));
        var file=new ObjectRow(81,7,"TEMPORARY","hash",100,"audio/mpeg","temporary/audio",null,null,1500L,now);
        when(storage.object(81)).thenReturn(file); when(storage.path(file)).thenReturn(root.resolve("audio.mp3"));
        when(inputs.find(109)).thenReturn(Optional.of(new InputRow(109,"SPEECH",30,"你好。",3000,1,null,null,null,"[]",now,null,"DIRECT","16:9",json.writeValueAsString(cue))));
        when(transcripts.transcribe(eq(7L),eq(81L),any(),eq(true),eq(1500L),isNull())).thenReturn(new TranscriptService.Transcript(true,"zh",List.of(new TranscriptSegment(0.0,1.5,"你好。","本机测试")),"测试"));
        String evidence=service.audioEvidence(parent,video,execution,80,root.resolve("original.mp4"),3033L,3000);
        assertTrue(evidence.contains("原声全程由独立配音替换")); assertTrue(evidence.contains("原文核对通过"));
        verify(transcripts,never()).transcribe(eq(7L),eq(80L),any(),anyBoolean(),any(),isNull());
        verifyNoInteractions(media);
        var narration=new VideoExecution.Speech("解说","ash","你好。",0,3000,"SYNTHESIZED","NARRATION");
        var narrationExecution=new VideoExecution("REBUILD","场景A","正面","站立","站立","点头",false,List.of(narration),List.of(),List.of());
        when(inputs.find(109)).thenReturn(Optional.of(new InputRow(109,"SPEECH",30,"你好。",3000,1,null,null,null,"[]",now,null,"DIRECT","16:9",json.writeValueAsString(narration))));
        when(media.hasAudio(any())).thenReturn(true);
        when(transcripts.transcribe(eq(7L),eq(80L),any(),eq(true),eq(3033L),isNull())).thenReturn(new TranscriptService.Transcript(true,null,List.of(),"只有音效"));
        assertTrue(service.audioEvidence(parent,video,narrationExecution,80,root.resolve("original.mp4"),3033L,3000).contains("保留环境声和动作音效"));
        var partial=new VideoExecution.Speech("人物甲","ash","你好。",500,3000,"SYNTHESIZED","DIALOGUE");
        var partialExecution=new VideoExecution("REBUILD","场景A","正面","站立","站立","点头",false,List.of(partial),List.of(),List.of());
        when(inputs.find(109)).thenReturn(Optional.of(new InputRow(109,"SPEECH",30,"你好。",2500,1,null,null,null,"[]",now,null,"DIRECT","16:9",json.writeValueAsString(partial))));
        when(media.hasAudio(any())).thenReturn(true);
        when(transcripts.transcribe(eq(7L),eq(80L),any(),eq(true),eq(3033L),isNull())).thenReturn(new TranscriptService.Transcript(false,null,List.of(),"原声转写失败"));
        assertTrue(service.audioEvidence(parent,video,partialExecution,80,root.resolve("original.mp4"),3033L,3000).contains("AUDIO不得判PASS"),"仍有保留原声的窗口时不能忽略取证失败");
    }
    @Test void voiceoverDoesNotPermitAnUnplannedSecondHumanVoiceInTheOriginalVideo() {
        var cue=new VideoExecution.Speech("旁白","alloy","确认的解说。",0,3000,"SYNTHESIZED","NARRATION");
        var execution=new VideoExecution("REBUILD","场景A","中景","站立","站立","点头",false,List.of(cue),List.of(),List.of());
        when(media.hasAudio(any())).thenReturn(true);
        when(transcripts.transcribe(eq(7L),eq(80L),any(),eq(true),eq(3000L),isNull())).thenReturn(new TranscriptService.Transcript(true,"zh",List.of(new TranscriptSegment(0.0,1.5,"视频擅自说话。","本机模拟")),"测试"));
        var failure=assertThrows(RuntimeException.class,()->service.audioEvidence(parent,video,execution,80,root.resolve("video.mp4"),3000L,3000));
        assertTrue(failure.getMessage().contains("未安排的人声")); verifyNoInteractions(units);
    }
    @Test void oversizedOrUnknownSpeechCannotPassReviewThroughTheOldHundredMillisecondTolerance() {
        var cue=new VideoExecution.Speech("旁白","alloy","确认原句",0,3000,"SYNTHESIZED","NARRATION");
        var execution=new VideoExecution("REBUILD","场景A","中景","站立","站立","点头",false,List.of(cue),List.of(),List.of());
        var speech=new StepRow(109,100,1,"SPEECH",11L,"SUCCEEDED","model:30",null,null,null,now,now);
        when(tasks.steps(100)).thenReturn(List.of(speech,video,next));
        when(tasks.candidatesByTask(100)).thenReturn(List.of(new CandidateRow(91,7,3,100,109L,1,"AUDIO","完整配音",81L,"确认原句","AVAILABLE",false,false,now,now.plusSeconds(3600))));
        when(inputs.find(109)).thenReturn(Optional.of(new InputRow(109,"SPEECH",30,"确认原句",3000,1,null,null,null,"[]",now,null,"DIRECT","16:9",json.writeValueAsString(cue))));
        when(transcripts.transcribe(eq(7L),eq(80L),any(),anyBoolean(),eq(3000L),isNull())).thenReturn(new TranscriptService.Transcript(true,null,List.of(),"环境声"));
        for (Long duration : new Long[]{3001L,0L,null}) {
            when(storage.object(81)).thenReturn(new ObjectRow(81,7,"TEMPORARY","hash",100,"audio/mpeg","temporary/audio",null,null,duration,now));
            var failure=assertThrows(RuntimeException.class,()->service.audioEvidence(parent,video,execution,80,root.resolve("video.mp4"),3000L,3000));
            assertTrue(failure.getMessage().contains("完整原音频已保留"));
        }
        verify(transcripts,never()).transcribe(eq(7L),eq(81L),any(),anyBoolean(),any(),isNull());
        verifyNoInteractions(units);
    }
    @Test void invalidModelOutputIsRetainedWithinItsOwnedReviewAndNeverBecomesPass() {
        when(quality.byReviewTask(100)).thenAnswer(call->Optional.of(row.get()));
        String original="```JSON\n模型没有返回约定结构\n```";
        service.complete(null,parent,new com.vimix.agent.model.AgentModels.UnitResult("review-unit","completed",original,null,null,true));
        assertEquals("NEEDS_REVIEW",row.get().state());
        assertEquals(original,json.readTree(row.get().reportJson()).path("rawModelResponse").asString());
        verify(tasks).updateStatus(eq(100L),eq("PARTIAL"),isNull(),anyString(),any());
        verifyNoInteractions(runner);
    }
    @Test void onlyTheEntirelyMutedFrozenReferencePolicyCanSkipEvidenceFromDiscardedNativeAudio() {
        var source=mock(SourceAudioStrategy.class);ReflectionTestUtils.setField(service,"sourceAudio",source);
        var execution=new VideoExecution("REBUILD","室内","中景","站立","站立","点头",true,List.of(),List.of(),List.of());
        when(source.finalAudioEvidence(parent,video,execution,"")).thenReturn("已冻结最终声音策略：REFERENCE_ORIGINAL；生成原生音轨严格静音，保留原文件");
        assertTrue(service.audioEvidence(parent,video,execution,80,root.resolve("generated.mp4"),3000L,3000).contains("REFERENCE_ORIGINAL"));
        verifyNoInteractions(transcripts,media);
        // The same generated unexpected voice remains a failure when it will actually enter the output.
        when(source.finalAudioEvidence(parent,video,execution,"")).thenReturn(null);when(media.hasAudio(any())).thenReturn(true);
        when(transcripts.transcribe(eq(7L),eq(80L),any(),eq(true),eq(3000L),isNull())).thenReturn(new TranscriptService.Transcript(true,"zh",List.of(new TranscriptSegment(.1,1.8,"不应出现的人声","实际")),"本机"));
        assertTrue(assertThrows(RuntimeException.class,()->service.audioEvidence(parent,video,execution,80,root.resolve("generated.mp4"),3000L,3000)).getMessage().contains("未安排的人声"));
    }

    @Test void aCompletedPublicProgressPrefixCannotHideTheOriginalFramingFailureOrUncertainActions(){
        when(quality.byReviewTask(100)).thenAnswer(call->Optional.of(row.get()));
        var checks=VideoQualityReport.REQUIRED.stream().sorted().map(name->new VideoQualityReport.Check(name,
                "FRAMING".equals(name)?"FAIL":"ACTION".equals(name)||"CONTINUITY".equals(name)?"UNCERTAIN":"LIP_SYNC".equals(name)?"NOT_REQUIRED":"PASS","原始模型证据")).toList();
        String raw="我会按时序核对真实动作与构图。"+json.writeValueAsString(new VideoQualityReport("REWORK","头顶安全空间不足，动作路径有待核对",checks));
        service.complete(null,parent,new com.vimix.agent.model.AgentModels.UnitResult("review-unit","completed",raw,null,null,true));
        assertEquals("REWORK",row.get().state());var stored=json.readTree(row.get().reportJson());assertEquals(raw,stored.path("rawModelResponse").asString());
        assertFalse(stored.path("parseFailure").asBoolean());assertFalse(stored.path("rawModelResponseTruncated").asBoolean());assertEquals(2,stored.path("parserVersion").asInt());
        assertEquals(com.vimix.common.auth.Tokens.sha256(raw),stored.path("rawModelResponseSha256").asString());
        var report=json.readValue(row.get().reportJson(),VideoQualityReport.class);assertEquals("REWORK",report.verdict());assertTrue(report.checks().stream().anyMatch(c->"FRAMING".equals(c.name())&&"FAIL".equals(c.result())));
        verifyNoInteractions(billing,units,completion,runner);
    }
    @Test void missingCheckStructureAndTruncatedPublicOutputRetainExplicitRawEvidenceWithoutPassing(){
        when(quality.byReviewTask(100)).thenAnswer(call->Optional.of(row.get()));
        String raw="{\"verdict\":\"PASS\",\"summary\":\"缺项\",\"checks\":[]}";
        service.complete(null,parent,new com.vimix.agent.model.AgentModels.UnitResult("review-unit","completed",raw,null,null,true));
        var stored=json.readTree(row.get().reportJson());assertEquals(raw,stored.path("rawModelResponse").asString());assertTrue(stored.path("parseFailure").asBoolean());assertEquals("NEEDS_REVIEW",row.get().state());
        var prior=row.get();row.set(new Row(prior.stepId(),prior.taskId(),prior.userId(),prior.authorizationId(),prior.modelId(),prior.policyJson(),prior.reviewTaskId(),"RUNNING",null,now,now));
        raw="x".repeat(16001);service.complete(null,parent,new com.vimix.agent.model.AgentModels.UnitResult("review-unit","completed",raw,null,null,true));
        stored=json.readTree(row.get().reportJson());assertEquals(16000,stored.path("rawModelResponse").asString().length());assertTrue(stored.path("rawModelResponseTruncated").asBoolean());assertEquals("NEEDS_REVIEW",row.get().state());
        verifyNoInteractions(billing,units,completion,runner);
    }
}
