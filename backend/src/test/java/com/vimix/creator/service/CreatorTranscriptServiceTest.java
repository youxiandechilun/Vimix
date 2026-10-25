package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.CreatorTranscriptRow;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.common.web.BusinessException;
import com.vimix.creator.mapper.ReferenceMapper;
import java.time.Clock;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CreatorTranscriptServiceTest {
    private static final String MISSING = "{\"transcription\":{\"available\":false},\"transcript\":[]}";
    private static final String ACTUAL = "{\"transcription\":{\"available\":true},\"transcript\":[{\"source\":\"ASR\",\"text\":\"实际台词\"}]}";
    private final CreatorService creators = mock(CreatorService.class);
    private final AnalysisMapper mapper = mock(AnalysisMapper.class);
    private final AnalysisService analyses = new AnalysisService(mapper, mock(ReferenceMapper.class), mock(ReferenceService.class),
            JsonMapper.builder().build(), Clock.systemUTC());
    private final CreatorTranscriptService service = new CreatorTranscriptService(creators, mapper, analyses);

    @Test void emptyTranscriptBatchesDoNotHideRealTranscriptsInLaterBatches() {
        when(mapper.latestTranscriptCandidates(7, 9, null, 30)).thenReturn(rows(100, MISSING));
        when(mapper.latestTranscriptCandidates(7, 9, 71L, 30)).thenReturn(rows(70, MISSING));
        when(mapper.latestTranscriptCandidates(7, 9, 41L, 30)).thenReturn(List.of(row(40, ACTUAL)));
        var result = service.list(7, 9);
        assertEquals(1, result.size()); assertEquals(40, result.getFirst().analysisId());
        assertEquals("实际台词", result.getFirst().text());
        verify(mapper).latestTranscriptCandidates(7, 9, null, 30);
        verify(mapper).latestTranscriptCandidates(7, 9, 71L, 30);
        verify(mapper).latestTranscriptCandidates(7, 9, 41L, 30);
        verifyNoMoreInteractions(mapper);
    }

    @Test void scanningHasAnExplicitUpperBoundEvenWhenEveryLatestReportHasNoAudioWords() {
        Long before = null;
        for (int scanned = 0; scanned < CreatorTranscriptService.MAX_SCANNED_REPORTS; scanned += 30) {
            long first = 1000L - scanned;
            when(mapper.latestTranscriptCandidates(7, 9, before, 30)).thenReturn(rows(first, MISSING));
            before = first - 29;
        }
        assertTrue(service.list(7, 9).isEmpty());
        verify(mapper, times(CreatorTranscriptService.MAX_SCANNED_REPORTS / 30))
                .latestTranscriptCandidates(eq(7L), eq(9L), nullable(Long.class), eq(30));
    }

    @Test void ownerCheckPrecedesEveryReportRead() {
        when(creators.get(7, 9)).thenThrow(BusinessException.notFound());
        assertThrows(BusinessException.class, () -> service.list(7, 9));
        verifyNoInteractions(mapper);
    }

    private static List<CreatorTranscriptRow> rows(long first, String report) {
        return LongStream.range(0, 30).mapToObj(offset -> row(first - offset, report)).toList();
    }
    private static CreatorTranscriptRow row(long id, String report) {
        return new CreatorTranscriptRow(id, id, "发布标题不是正文", 1, report);
    }
}
