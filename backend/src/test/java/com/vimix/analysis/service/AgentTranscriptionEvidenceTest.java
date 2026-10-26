package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.mapper.AgentTranscriptMapper;
import com.vimix.agent.service.AgentToolService;
import com.vimix.analysis.model.AnalysisModels.*;
import com.vimix.asset.service.StorageService;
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
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class AgentTranscriptionEvidenceTest {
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
