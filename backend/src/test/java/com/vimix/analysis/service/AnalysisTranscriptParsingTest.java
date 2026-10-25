package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.ReferenceService;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AnalysisTranscriptParsingTest {
    private final AnalysisService service = new AnalysisService(mock(AnalysisMapper.class), mock(ReferenceMapper.class),
            mock(ReferenceService.class), JsonMapper.builder().build(), Clock.systemUTC());

    @Test void typedBooleanEvidenceAndAsrAreRequiredWithoutAnyPublishingTextFallback() {
        String report = "{\"transcription\":{\"available\":true},\"transcript\":[{\"source\":\"ASR\",\"text\":\"实际转写\"}],"
                + "\"template\":\"改写模板\"}";
        assertEquals("实际转写", service.transcriptText(report).text());
        assertEquals("", service.transcriptText(report.replace("\"available\":true", "\"available\":\"true\"")).text());
        assertEquals("", service.transcriptText(report.replace("\"available\":true", "\"available\":1")).text());
        assertEquals("", service.transcriptText(report.replace("\"ASR\"", "\"INFERRED\"")).text());
        assertEquals("", service.transcriptText(report.replace("\"text\":\"实际转写\"", "\"text\":123")).text());
        assertEquals("", service.transcriptText("{\"template\":\"模板\",\"title\":\"标题\",\"summary\":\"摘要\"}").text());
    }

    @Test void missingOrMalformedReportsHaveNoTranscriptAndDoNotBreakDirectoryReading() {
        assertEquals("", service.transcriptText(null).text());
        assertEquals("", service.transcriptText("invalid-json").text());
        assertEquals("", service.transcriptText("null").text());
        assertEquals("", service.transcriptText("{\"transcription\":{\"available\":true},\"transcript\":{}}").text());
    }
}
