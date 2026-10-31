package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.mapper.AgentTranscriptMapper;
import com.vimix.agent.service.AgentToolService;
import com.vimix.analysis.model.AnalysisModels.*;
import com.vimix.asset.service.StorageService;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.creator.service.CommentService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.ElementCanvasService;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.ProjectBriefService;
import java.time.Instant;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class AgentTranscriptionEvidenceTest {
    @Test void absentAudioModelStillReturnsActualVisualEvidenceAndExplicitUnavailableCoverage() {
        var json=JsonMapper.builder().build();
        var tasks=mock(TaskMapper.class);var references=mock(ReferenceService.class);var frames=mock(MediaEvidenceService.class);
        var storage=mock(StorageService.class);var models=mock(ModelCatalogService.class);var transcripts=mock(TranscriptService.class);
        var persisted=mock(AgentTranscriptMapper.class);var comments=mock(CommentService.class);
        var unit=new AgentUnitRow("u-visual-audio",7,3,null,"ANALYSIS","hash","RUNNING",8L,null,null,null,null,null,null,false,null,Instant.EPOCH,null);
        var ref=mock(ReferenceRow.class);when(ref.mediaObjectId()).thenReturn(10L);when(references.get(7,8)).thenReturn(ref);
        var object=new ObjectRow(10,7,"PERSISTENT","hash",100,"video/mp4","persistent/video",720,1280,3000L,Instant.EPOCH);
        Path video=Path.of("reference.mp4");when(storage.object(10)).thenReturn(object);when(storage.path(object)).thenReturn(video);
        when(frames.extractPage(video,3,24,1,List.of())).thenReturn(new MediaEvidenceService.Evidence(3,true,
                List.of(new MediaEvidenceService.Shot(0,3)),List.of(new MediaEvidenceService.Frame("frame-1",1,1.5,"jpeg-base64")),"actual-test"));
        when(tasks.find(3)).thenReturn(Optional.of(new TaskRow(3,7,null,null,"ANALYSIS","RUNNING","key",null,8L,1L,9L,null,null,null,"u-visual-audio",null,null,null,false,Instant.EPOCH,Instant.EPOCH)));
        var model=mock(ModelRow.class);when(model.acceptsImages()).thenReturn(true);when(models.model(9)).thenReturn(model);
        when(transcripts.transcribe(7,10,video,true,3000L)).thenThrow(new BusinessException(ErrorCode.MODEL_UNAVAILABLE,"请先在设置中选择语音转写模型或本机 Whisper"));
        var service=new AgentToolService(tasks,mock(ProjectBriefService.class),mock(PlanService.class),mock(AnalysisService.class),
                mock(RuleService.class),references,frames,comments,storage,models,json,transcripts,mock(ElementCanvasService.class),persisted,
                mock(com.vimix.agent.service.AgentCreativeToolService.class),mock(com.vimix.agent.service.AgentAudioToolService.class),
                mock(com.vimix.workbench.service.ProjectAgentContextService.class),mock(com.vimix.workbench.service.ProjectCanvasElementService.class));
        var reply=service.handle(unit,"vimix_media_evidence",json.readTree("{\"referenceId\":8}"));
        assertFalse(reply.isError());assertTrue(reply.content().stream().anyMatch(part->"image".equals(part.type())&&"jpeg-base64".equals(part.data())));
        var summary=json.readTree(reply.content().getFirst().text());assertFalse(summary.path("transcript").path("available").asBoolean());
        assertTrue(summary.path("transcript").path("note").asString().contains("语音转写模型"));
        assertEquals("frame-1",summary.path("frames").get(0).path("label").asString());
        var actual=ArgumentCaptor.forClass(String.class);verify(persisted).save(eq("u-visual-audio"),eq(7L),actual.capture());
        assertFalse(json.readValue(actual.getValue(),TranscriptService.Transcript.class).available());
        verify(persisted).mergeVisual(eq("u-visual-audio"),eq(7L),contains("frame-1"));
        verify(transcripts,times(1)).transcribe(anyLong(),anyLong(),any(),anyBoolean(),any());
    }
    @Test
    void modelCannotInventTranscriptOrClaimCompleteCoverage() {
        var report = save(null);
        assertTrue(report.transcript().isEmpty());
        assertFalse(report.transcription().available());
        assertEquals("尚未取得实际转写证据", report.transcription().note());
    }

    @Test
    void storedEvidenceOverridesModelSuppliedWords() {
        var actual = new TranscriptService.Transcript(true, "zh", List.of(
                new TranscriptSegment(null, null, "实际录音", "ASR")), "服务未提供分句时间");
        var report = save(JsonMapper.builder().build().writeValueAsString(actual));
        assertEquals("实际录音", report.transcript().getFirst().text());
        assertNull(report.transcript().getFirst().startSec());
        assertTrue(report.transcription().available());
    }

    private VideoAnalysisReport save(String evidenceJson) {
        var json = JsonMapper.builder().build();
        var tasks = mock(TaskMapper.class);
        var analyses = mock(AnalysisService.class);
        var evidence = mock(AgentTranscriptMapper.class);
        var unit = new AgentUnitRow("u-test", 7, 3, null, "ANALYSIS", "hash", "RUNNING", 8L, null,
                null, null, null, null, null, false, null, Instant.EPOCH, null);
        when(tasks.find(3)).thenReturn(Optional.of(new TaskRow(3, 7, null, null, "ANALYSIS", "RUNNING", "key",
                null, 8L, 1L, null, null, null, null, "u-test", null, null, null, false, Instant.EPOCH, Instant.EPOCH)));
        when(evidence.find("u-test", 7)).thenReturn(evidenceJson);
        when(analyses.save(eq(7L), eq(8L), isNull(), eq("摘要"), any(), isNull(), eq(3L), eq(false), eq(false)))
                .thenReturn(new AnalysisRow(9, 8, 7, 1, "PARTIAL", null, "摘要", "{}", null, 3L, false, false, Instant.EPOCH));
        var service = new AgentToolService(tasks, mock(ProjectBriefService.class), mock(PlanService.class), analyses,
                mock(RuleService.class), mock(ReferenceService.class), mock(MediaEvidenceService.class),
                mock(CommentService.class), mock(StorageService.class), mock(ModelCatalogService.class), json,
                mock(TranscriptService.class), mock(ElementCanvasService.class), evidence,
                mock(com.vimix.agent.service.AgentCreativeToolService.class), mock(com.vimix.agent.service.AgentAudioToolService.class),
                mock(com.vimix.workbench.service.ProjectAgentContextService.class),
                mock(com.vimix.workbench.service.ProjectCanvasElementService.class));
        var reply = service.handle(unit, "vimix_analysis_save", json.readTree(
                "{\"referenceId\":8,\"summary\":\"摘要\",\"coverage\":\"模型声称已听取\","
                + "\"transcript\":[{\"startSec\":0,\"endSec\":1,\"text\":\"模型编造的内容\",\"source\":\"ASR\"}]}"));
        assertFalse(reply.isError());
        var report = ArgumentCaptor.forClass(VideoAnalysisReport.class);
        verify(analyses).save(eq(7L), eq(8L), isNull(), eq("摘要"), report.capture(), isNull(), eq(3L), eq(false), eq(false));
        return report.getValue();
    }
}
