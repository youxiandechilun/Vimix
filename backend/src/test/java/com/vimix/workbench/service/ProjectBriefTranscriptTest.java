package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.model.AnalysisModels.CreatorTranscriptRow;
import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.model.AnalysisModels.TranscriptionCoverage;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.model.AnalysisTranscriptText;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.RuleService;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProjectBriefTranscriptTest {
    private final ProjectService projects = mock(ProjectService.class);
    private final AnalysisService analyses = mock(AnalysisService.class);
    private final ReferenceService references = mock(ReferenceService.class);
    private final ProjectBriefService service = new ProjectBriefService(projects, mock(PlanService.class),
            mock(CreatorService.class), references, analyses, mock(RuleService.class), mock(AssetService.class),
            mock(ProfileService.class));

    @BeforeEach void prepare() {
        when(projects.get(7, 9)).thenReturn(new ProjectRow(9, 7, null, "SAME_STYLE", "NONE", "创作项目", "DRAFT",
                null, null, null, null, null, Instant.EPOCH, Instant.EPOCH));
    }

    @Test void selectedAnalysisUsesItsExactVersionInsteadOfLatestReportOrPublishingTitle() {
        when(projects.selections(7, 9)).thenReturn(List.of(new SelectionRow(9, "ANALYSIS", 101)));
        when(analyses.selectedTranscripts(7, List.of(101L))).thenReturn(List.of(
                new CreatorTranscriptRow(33, 101, "视频发布标题", 2, "saved-report")));
        when(analyses.transcriptText("saved-report")).thenReturn(AnalysisTranscriptText.read(report("该精确版本的实际音频文案")));
        var result = service.brief(7, 9);
        assertEquals(1, result.selectedAnalyses().size());
        var item = result.selectedAnalyses().getFirst();
        assertEquals(101, item.analysisId()); assertEquals(33, item.referenceVideoId()); assertEquals(2, item.versionNo());
        assertEquals("视频发布标题", item.title()); assertEquals("ASR", item.source());
        assertEquals("该精确版本的实际音频文案", item.text());
        assertFalse(item.truncated()); assertFalse(result.selectedAnalysesTruncated());
        assertTrue(result.factPolicy().contains("不是音频文案"));
        verify(analyses, never()).latest(anyLong(), anyLong());
        verifyNoInteractions(references);
    }

    @Test void contextDisclosesTranscriptAndSelectionCountTruncation() {
        var ids = LongStream.rangeClosed(100, 130).boxed().toList();
        when(projects.selections(7, 9)).thenReturn(ids.stream().map(id -> new SelectionRow(9, "ANALYSIS", id)).toList());
        when(analyses.selectedTranscripts(7, ids.subList(0, 30))).thenReturn(List.of(
                new CreatorTranscriptRow(33, 100, "标题", 1, "long-report")));
        when(analyses.transcriptText("long-report")).thenReturn(AnalysisTranscriptText.read(report("文".repeat(13_000))));
        var result = service.brief(7, 9);
        assertTrue(result.selectedAnalysesTruncated());
        assertTrue(result.selectedAnalyses().getFirst().truncated());
        assertEquals(12_000, result.selectedAnalyses().getFirst().text().length());
        verify(analyses).selectedTranscripts(7, ids.subList(0, 30));
    }

    @Test void noTranscriptionEvidenceNeverBecomesTheReportTemplate() {
        when(projects.selections(7, 9)).thenReturn(List.of(new SelectionRow(9, "ANALYSIS", 101)));
        when(analyses.selectedTranscripts(7, List.of(101L))).thenReturn(List.of(
                new CreatorTranscriptRow(33, 101, "发布标题", 1, "without-asr")));
        when(analyses.transcriptText("without-asr")).thenReturn(AnalysisTranscriptText.read(new VideoAnalysisReport(
                "覆盖说明", null, null, null, "可复用模板", null, null, null, new TranscriptionCoverage(false, "尚未转写"))));
        var result = service.brief(7, 9);
        assertEquals("", result.selectedAnalyses().getFirst().text());
    }

    private static VideoAnalysisReport report(String text) {
        return new VideoAnalysisReport("覆盖说明", List.of(new TranscriptSegment(0.0, 1.0, text, "ASR")), null,
                null, "模型改写模板", null, null, null, new TranscriptionCoverage(true, "实际ASR"));
    }
}
