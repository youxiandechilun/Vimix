package com.vimix.analysis.model;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.model.AnalysisModels.TranscriptionCoverage;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisTranscriptTextTest {
    @Test void onlyActualAsrWordsAreReturnedAndNeverGeneratedCopyOrScreenSubtitles() {
        var value = AnalysisTranscriptText.read(report(true, List.of(
                new TranscriptSegment(null, null, " 真实台词第一句 ", "ASR"),
                new TranscriptSegment(null, null, "模型猜测的台词", "INFERRED"),
                new TranscriptSegment(null, null, "画面上的字", "OCR"),
                new TranscriptSegment(null, null, "真实台词第二句", "ASR"))));
        assertEquals("真实台词第一句\n真实台词第二句", value.text());
        assertFalse(value.truncated());
    }

    @Test void missingCoverageOrUnavailableAudioDoesNotTurnOtherReportFieldsIntoTranscript() {
        var words = List.of(new TranscriptSegment(null, null, "未经确认的分句", "ASR"));
        assertEquals("", AnalysisTranscriptText.read(report(false, words)).text());
        var legacy = new VideoAnalysisReport("标题与摘要不是台词", words, null, null, "模板也不是台词", null,
                null, null, null);
        assertEquals("", AnalysisTranscriptText.read(legacy).text());
        assertEquals("", AnalysisTranscriptText.read(null).text());
        assertEquals("", AnalysisTranscriptText.read(report(true, List.of())).text());
    }

    @Test void longTranscriptIsBoundedAndTruncationIsExplicitWithoutBrokenSurrogates() {
        String text = "音".repeat(11_999) + "😀剩余内容";
        var value = AnalysisTranscriptText.read(report(true, List.of(new TranscriptSegment(null, null, text, "ASR"))));
        assertTrue(value.truncated());
        assertEquals("音".repeat(11_999), value.text());
        var exact = AnalysisTranscriptText.read(report(true, List.of(
                new TranscriptSegment(null, null, "音".repeat(12_000), "ASR"))));
        assertEquals(12_000, exact.text().length()); assertFalse(exact.truncated());
    }

    @Test void extraNonemptySegmentsMarkTruncationWhileNullAndBlankSegmentsAreIgnored() {
        var value = AnalysisTranscriptText.read(report(true, Arrays.asList(null,
                new TranscriptSegment(null, null, null, "ASR"),
                new TranscriptSegment(null, null, " ", "ASR"),
                new TranscriptSegment(null, null, "音".repeat(12_000), "ASR"),
                new TranscriptSegment(null, null, " ", "ASR"),
                new TranscriptSegment(null, null, "还有台词", "ASR"))));
        assertEquals(12_000, value.text().length()); assertTrue(value.truncated());
    }

    private static VideoAnalysisReport report(boolean available, List<TranscriptSegment> words) {
        return new VideoAnalysisReport("视频覆盖说明", words, null, null, "创作模板", null, null, null,
                new TranscriptionCoverage(available, "转写证据"));
    }
}
