package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.*;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.ReferenceService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class AnalysisTranscriptionCoverageTest {
    @Test
    void noSpeechDoesNotMeanAnalysisIsIncomplete() {
        assertEquals("COMPLETE", save(new TranscriptionCoverage(true, "未检测到人声")));
        assertEquals("PARTIAL", save(new TranscriptionCoverage(false, "转写失败")));
        assertEquals("PARTIAL", save(null));
    }

    @Test
    void historicalReportWithoutCoverageRemainsReadable() {
        var json = JsonMapper.builder().build();
        var report = json.readValue("{\"coverage\":\"旧版报告\",\"transcript\":[]}", VideoAnalysisReport.class);
        assertNull(report.transcription());
    }

    private String save(TranscriptionCoverage coverage) {
        var mapper = mock(AnalysisMapper.class);
        var referenceMapper = mock(ReferenceMapper.class);
        var references = mock(ReferenceService.class);
        when(mapper.lockReference(7, 2)).thenReturn(Optional.of(2L));
        doAnswer(invocation -> { ((GeneratedId) invocation.getArgument(0)).setId(1L); return 1; })
                .when(mapper).insert(any(), any(), any());
        when(mapper.find(7, 1)).thenReturn(Optional.of(new AnalysisRow(1, 2, 7, 1, "COMPLETE", null, "摘要", "{}",
                "model", null, false, false, Instant.EPOCH)));
        var service = new AnalysisService(mapper, referenceMapper, references, JsonMapper.builder().build(), Clock.systemUTC());
        service.save(7, 2, null, "摘要", new VideoAnalysisReport("覆盖", List.of(), List.of(), null, null,
                List.of(), List.of(), List.of(), coverage), "model", null, false, false);
        var row = ArgumentCaptor.forClass(AnalysisRow.class);
        verify(mapper).insert(any(GeneratedId.class), row.capture(), any());
        return row.getValue().status();
    }
}
